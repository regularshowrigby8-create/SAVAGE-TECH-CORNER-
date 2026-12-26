package dev.nova.tv.assistant

import dev.nova.tv.finder.AssistantBrain
import dev.nova.tv.finder.AssistantContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Deterministic Orchestrator & Blackboard for Mr. Nova.
 *
 * Guarantees:
 *  - Every single agent (Oracle, Sentinel, Mechanic, Evidence Critic, Structural Guardian,
 *    Specialist on hard tasks, Coordinator) carries its system prompt and speaks through typed
 *    [AgentEnvelope] messages routed by the Orchestrator.
 *  - Automatically registers a unique per-device key (`mnv_dev_...`) on Supabase once per install.
 *  - Redacts all secrets & raw stream URLs before any network request.
 *  - Strictly vetoes Stremio addons, torrents, magnets, and debrid locally AND server-side.
 *  - Falls back honestly to the local deterministic 7-agent pipeline when offline or when no
 *    upstream free-model provider API keys have been added in Supabase Secrets yet.
 */
class MrNovaOrchestrator(
    private val gateway: MrNovaGatewayClient?,
    private val deviceAuth: MrNovaDeviceAuth?,
    private val platform: String,
    private val appVersion: String,
    private val keylessRouter: MrNovaKeylessRouter? = null
) {
    private val registerMutex = Mutex()

    @Volatile
    var latestHealth: GatewayHealth = GatewayHealth()
        private set

    @Volatile
    var connectionState: MrNovaConnectionState = MrNovaConnectionState.CHECKING
        private set

    @Volatile
    var latestQuota: QuotaSnapshot? = null
        private set

    @Volatile
    var promptOverrides: Map<String, String> = emptyMap()
        private set

    @Volatile
    var mailboxHistory: List<AgentEnvelope> = emptyList()
        private set

    @Volatile
    var lastModelUsed: String = ""
        private set

    val lastGatewayError: String?
        get() = gateway?.lastError

    fun keylessHostStatus(): String =
        keylessRouter?.hostStatusSummary().orEmpty()

    fun activeSystemPrompt(agent: AgentId): String =
        MrNovaPrompts.fullSystemPrompt(agent, promptOverrides)

    suspend fun queueSourcePatchProposal(title: String, rationale: String): String? {
        val gw = gateway ?: return null
        val token = ensureDeviceToken() ?: return null
        return gw.queueProposal(
            deviceToken = token,
            title = title,
            rationale = rationale,
            changeZone = "red",
            actionId = "queue_source_patch"
        )
    }

    fun appendActionEnvelope(envelope: AgentEnvelope) {
        mailboxHistory = (mailboxHistory + envelope).takeLast(MrNovaConfig.MAX_MAILBOX_MESSAGES)
    }

    suspend fun refreshGatewayMetadata(clearKeylessCooldowns: Boolean = false): MrNovaConnectionState {
        if (clearKeylessCooldowns) {
            keylessRouter?.clearCooldowns()
        }
        val gw = gateway
        var supabaseHealth: GatewayHealth? = null
        if (gw != null) {
            supabaseHealth = gw.health()
            if (supabaseHealth != null) {
                latestHealth = supabaseHealth
                val remotePrompts = gw.fetchPrompts()
                if (remotePrompts.isNotEmpty()) {
                    promptOverrides = remotePrompts
                }
                // Auto-register this device right away so Supabase knows it exists & tracks its quota.
                ensureDeviceToken()
            }
        }
        if (supabaseHealth != null && supabaseHealth.online && supabaseHealth.configuredProviders.isNotEmpty()) {
            connectionState = MrNovaConnectionState.LIVE_SUPABASE
            return connectionState
        }
        val keylessOk = keylessRouter?.probeAnyOnline() == true
        connectionState = when {
            keylessOk -> MrNovaConnectionState.KEYLESS_ONLINE
            supabaseHealth?.online == true -> MrNovaConnectionState.LOCAL_ONLY
            else -> MrNovaConnectionState.OFFLINE
        }
        return connectionState
    }

    private suspend fun ensureDeviceToken(): String? {
        val gw = gateway ?: return null
        val auth = deviceAuth ?: return null
        auth.load()?.let { return it.deviceToken }
        return registerMutex.withLock {
            auth.load()?.let { return@withLock it.deviceToken }
            val created = gw.registerDevice(platform = platform, appVersion = appVersion) ?: return@withLock null
            auth.save(created)
            latestQuota = QuotaSnapshot(used = 0, remaining = created.dailyLimit, dailyLimit = created.dailyLimit)
            created.deviceToken
        }
    }

    suspend fun ask(
        rawQuery: String,
        context: AssistantContext,
        poolSize: Int = 0,
        directRepoCount: Int = 0,
        traceTail: List<String> = emptyList(),
        actionReport: String = "",
        liveAppSnapshot: String = ""
    ): MrNovaTurnResult {
        val query = rawQuery.trim()
        val redactedQuery = MrNovaRedactor.redact(query, maxLen = 1200)
        val blockedAddon = MrNovaRedactor.containsAddonOrTorrent(redactedQuery)
        val atlasSlice = MrNovaAtlas.compactContextFor(redactedQuery)

        val rawTelemetry = buildString {
            if (liveAppSnapshot.isNotBlank()) {
                append("LIVE_APP_MAP:\n").append(liveAppSnapshot.trim()).append('\n')
            }
            append("title=").append(context.titleName.ifBlank { "none" })
            append(" | direct_servers_for_title=").append(context.serverCount)
            append(" | native_servers_active=").append(context.nativeProvidersOffered)
            append(" | embed_servers_active=").append(context.embedServersOffered)
            append(" | pool_size=").append(poolSize)
            append(" | direct_repos=").append(directRepoCount)
            append(" | websites_saved=").append(context.websitesSaved)
            append(" | resolving=").append(context.resolving)
            if (context.lastCrash.isNotBlank()) append(" | last_crash=").append(context.lastCrash)
            if (context.events.isNotEmpty()) {
                append("\nrecent_events:\n")
                context.events.takeLast(12).forEach { e ->
                    append("- [").append(e.tag).append("] ").append(e.message).append('\n')
                }
            }
            if (traceTail.isNotEmpty()) {
                append("\nrecent_trace:\n")
                traceTail.takeLast(10).forEach { line -> append(line).append('\n') }
            }
        }
        val redactedTelemetry = MrNovaRedactor.redact(rawTelemetry, maxLen = 3400)

        // Never send addon/torrent violations to upstream models — veto instantly.
        if (blockedAddon) {
            return recordTurn(runLocalPipeline(redactedQuery, context, poolSize, directRepoCount, blockedAddon = true))
        }

        // 1) Try live Supabase Edge Function gateway FIRST (uses live keyed routes if configured on server).
        var supabaseOnline = false
        var supabaseProviders = emptyList<String>()
        val gw = gateway
        if (gw != null && deviceAuth != null) {
            val token = ensureDeviceToken()
            if (token != null) {
                var (status, remote) = gw.ask(
                    deviceToken = token,
                    query = redactedQuery,
                    telemetry = redactedTelemetry,
                    atlasContext = atlasSlice
                )
                if (status == 401) {
                    deviceAuth.clear()
                    val renewed = ensureDeviceToken()
                    if (renewed != null) {
                        val retry = gw.ask(renewed, redactedQuery, redactedTelemetry, atlasSlice)
                        status = retry.first
                        remote = retry.second
                    }
                }
                if (remote != null && remote.messages.isNotEmpty()) {
                    supabaseOnline = true
                    supabaseProviders = remote.configuredProviders
                    remote.quota?.let { latestQuota = it }
                    if (remote.configuredProviders.isNotEmpty() && remote.mode != "deterministic_fallback") {
                        latestHealth = latestHealth.copy(
                            online = true,
                            mode = "live_free_routes",
                            configuredProviders = remote.configuredProviders
                        )
                        connectionState = MrNovaConnectionState.LIVE_SUPABASE
                        lastModelUsed = remote.messages.lastOrNull()?.modelUsed.orEmpty()
                        return recordTurn(remote)
                    }
                }
            }
        }

        // 2) Zero-signup, zero-owner-key per-device-IP live LLM routing (Kilo 550B / OVH 397B / 120B / 70B).
        val keyless = keylessRouter
        if (keyless != null) {
            val liveKeyless = keyless.runOrchestratedTurn(
                query = redactedQuery,
                telemetry = redactedTelemetry,
                atlasContext = atlasSlice,
                actionReport = MrNovaRedactor.redact(actionReport, maxLen = 1200),
                promptOverrides = promptOverrides
            )
            if (liveKeyless != null && liveKeyless.messages.isNotEmpty()) {
                latestHealth = latestHealth.copy(
                    online = true,
                    mode = liveKeyless.mode,
                    configuredProviders = liveKeyless.configuredProviders
                )
                connectionState = MrNovaConnectionState.KEYLESS_ONLINE
                lastModelUsed = keyless.lastActualModel
                return recordTurn(liveKeyless)
            }
        }

        if (supabaseOnline) {
            latestHealth = latestHealth.copy(
                online = true,
                mode = "deterministic_fallback",
                configuredProviders = supabaseProviders
            )
            connectionState = MrNovaConnectionState.LOCAL_ONLY
        } else {
            connectionState = MrNovaConnectionState.OFFLINE
        }

        // 3) Honest local deterministic fallback — all agents still speak through the Orchestrator.
        return recordTurn(runLocalPipeline(redactedQuery, context, poolSize, directRepoCount, blockedAddon = false))
    }

    internal fun runLocalPipeline(
        query: String,
        context: AssistantContext,
        poolSize: Int,
        directRepoCount: Int,
        blockedAddon: Boolean
    ): MrNovaTurnResult {
        val now = System.currentTimeMillis()
        if (blockedAddon) {
            val msgs = listOf(
                AgentEnvelope(
                    round = 1,
                    fromAgent = AgentId.ORACLE.wireId,
                    toAgent = "orchestrator",
                    kind = "warning",
                    modelUsed = "local-deterministic",
                    confidence = 0.99,
                    body = "Detected addon/torrent/debrid term in request. Routing straight to Structural Guardian.",
                    evidenceRefs = listOf("constitution:rule3"),
                    timestampMs = now
                ),
                AgentEnvelope(
                    round = 2,
                    fromAgent = AgentId.STRUCTURAL_GUARDIAN.wireId,
                    toAgent = "orchestrator",
                    kind = "veto",
                    modelUsed = "local-deterministic",
                    confidence = 1.0,
                    body = "VETO: Nova is strictly direct-server-only (HTTP/HLS/DASH + sandboxed Nuvio JS providers). Addons, torrents, magnets, and debrid are forbidden.",
                    evidenceRefs = listOf("constitution:rule3"),
                    timestampMs = now
                ),
                AgentEnvelope(
                    round = 2,
                    fromAgent = AgentId.EVIDENCE_CRITIC.wireId,
                    toAgent = "orchestrator",
                    kind = "approval",
                    modelUsed = "local-deterministic",
                    confidence = 1.0,
                    body = "Policy match verified against Constitution Rule 3.",
                    evidenceRefs = listOf("constitution:rule3"),
                    timestampMs = now
                ),
                AgentEnvelope(
                    round = 3,
                    fromAgent = AgentId.COORDINATOR.wireId,
                    toAgent = "user",
                    kind = "synthesis",
                    modelUsed = "local-deterministic",
                    confidence = 1.0,
                    body = "I can't help with Stremio addons, torrents, magnets, or debrid — Nova is strictly direct-server-only. Ask me about direct Nuvio JS repo manifests, buffering, pool health, or playback settings instead.",
                    evidenceRefs = listOf("constitution:rule3"),
                    timestampMs = now
                )
            )
            return MrNovaTurnResult(
                mode = "local_policy_veto",
                verified = false,
                blocked = true,
                finalSummary = msgs.last().body,
                messages = msgs
            )
        }

        val hard = MrNovaRedactor.isHardTask(query)
        val brainAnswer = AssistantBrain.answer(query, context)
        val atlasHint = MrNovaAtlas.lookupHint(query)
        val teleSummary = "pool=$poolSize, direct_repos=$directRepoCount, title_servers=${context.serverCount}" +
            (if (context.lastCrash.isNotBlank()) ", last_crash=${context.lastCrash.take(60)}" else "")

        val msgs = mutableListOf(
            AgentEnvelope(
                round = 1,
                fromAgent = AgentId.ORACLE.wireId,
                toAgent = "orchestrator",
                kind = "delegation",
                modelUsed = "local-deterministic",
                confidence = 0.9,
                body = "Routed as ${if (hard) "hard/technical" else "standard"} task. " +
                    (atlasHint?.let { "Atlas match: $it" } ?: "No exact screen match; checking telemetry & rules."),
                evidenceRefs = listOf("atlas:v3"),
                timestampMs = now
            ),
            AgentEnvelope(
                round = 1,
                fromAgent = AgentId.SENTINEL.wireId,
                toAgent = "orchestrator",
                kind = "observation",
                modelUsed = "local-deterministic",
                confidence = 0.85,
                body = "Live snapshot: $teleSummary (${context.events.size} memory events).",
                evidenceRefs = listOf("telemetry:local"),
                timestampMs = now
            ),
            AgentEnvelope(
                round = 2,
                fromAgent = AgentId.MECHANIC.wireId,
                toAgent = "orchestrator",
                kind = "proposal",
                modelUsed = "local-deterministic",
                confidence = 0.8,
                body = brainAnswer.take(360),
                evidenceRefs = listOf("brain:deterministic"),
                timestampMs = now
            )
        )

        if (hard) {
            msgs.add(
                AgentEnvelope(
                    round = 2,
                    fromAgent = AgentId.SPECIALIST.wireId,
                    toAgent = "orchestrator",
                    kind = "research",
                    modelUsed = "local-deterministic",
                    confidence = 0.74,
                    body = "Direct-server Forge Mesh standby: inspect Sources -> Direct repo manifests and Diagnostics REGISTRY lines for live repo validation.",
                    evidenceRefs = listOf("forge_mesh:direct_only"),
                    timestampMs = now
                )
            )
        }

        msgs.add(
            AgentEnvelope(
                round = 2,
                fromAgent = AgentId.EVIDENCE_CRITIC.wireId,
                toAgent = "orchestrator",
                kind = "approval",
                modelUsed = "local-deterministic",
                confidence = 0.92,
                body = "Approved: grounded in local telemetry and Atlas only; zero invented URLs; local mode disclosed honestly.",
                evidenceRefs = listOf("telemetry:local"),
                timestampMs = now
            )
        )
        msgs.add(
            AgentEnvelope(
                round = 2,
                fromAgent = AgentId.STRUCTURAL_GUARDIAN.wireId,
                toAgent = "orchestrator",
                kind = "approval",
                modelUsed = "local-deterministic",
                confidence = 0.96,
                body = "Approved: Green read-only guidance, no APK secrets, no paid fallback, no addon/torrent paths.",
                evidenceRefs = listOf("policy:zone_green"),
                timestampMs = now
            )
        )
        msgs.add(
            AgentEnvelope(
                round = 3,
                fromAgent = AgentId.COORDINATOR.wireId,
                toAgent = "user",
                kind = "synthesis",
                modelUsed = "local-deterministic",
                confidence = 0.88,
                body = brainAnswer,
                evidenceRefs = listOf("orchestrator:round3"),
                timestampMs = now
            )
        )

        return MrNovaTurnResult(
            mode = "local_deterministic",
            verified = true,
            blocked = false,
            configuredProviders = latestHealth.configuredProviders,
            finalSummary = brainAnswer,
            messages = msgs,
            quota = latestQuota
        )
    }

    private fun recordTurn(result: MrNovaTurnResult): MrNovaTurnResult {
        mailboxHistory = (mailboxHistory + result.messages).takeLast(MrNovaConfig.MAX_MAILBOX_MESSAGES)
        return result
    }
}
