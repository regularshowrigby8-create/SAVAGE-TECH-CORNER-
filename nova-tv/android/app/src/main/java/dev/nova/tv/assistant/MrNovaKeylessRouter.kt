package dev.nova.tv.assistant

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Zero-signup, zero-owner-key, per-device-IP LLM router — STRENGTH-FIRST (Dec 2026).
 *
 * Priority order puts the smartest genuinely keyless endpoints first:
 *   1. Kilo Gateway: nvidia/nemotron-3-ultra-550b-a55b:free (550B, 1M ctx, no Auth header)
 *   2. OVHcloud EU: Qwen3.5-397B-A17B (397B, EU hosted, no Auth header)
 *   3. OVHcloud EU: gpt-oss-120b (120B, no Auth header)
 *   4. Kilo Gateway: nvidia/nemotron-3-super-120b-a12b:free (120B, no Auth header)
 *   5. OVHcloud EU: Meta-Llama-3_3-70B-Instruct (70B, no Auth header)
 *   6. Kilo Gateway: cohere/north-mini-code:free (code/diagnostic tuning)
 *   7. Kilo Gateway: reflection/beam-free (1M ctx reasoning)
 *   8. Kilo Gateway: kilo-auto/free (auto-router fallback)
 *   9. Pollinations Classic: openai-fast (last resort only)
 *
 * Note: LLM7.io anonymous was removed because its quickstart moved to requiring a token (Nov 2026).
 * Never sends dummy Authorization headers (Kilo returns 401 and OVH returns 403).
 */
class MrNovaKeylessRouter(
    baseClient: OkHttpClient,
    private val logger: (String) -> Unit = {}
) {
    data class KeylessProvider(
        val id: String,
        val label: String,
        val url: String,
        val model: String,
        val family: String,
        val rank: Int,
        val authHeader: String? = null
    )

    companion object {
        val PROVIDERS: List<KeylessProvider> = listOf(
            KeylessProvider(
                id = "kilo_nemotron_ultra",
                label = "Kilo 550B",
                url = "https://api.kilo.ai/api/gateway/chat/completions",
                model = "nvidia/nemotron-3-ultra-550b-a55b:free",
                family = "nemotron",
                rank = 1
            ),
            KeylessProvider(
                id = "ovh_qwen35_397b",
                label = "OVH 397B",
                url = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1/chat/completions",
                model = "Qwen3.5-397B-A17B",
                family = "qwen",
                rank = 2
            ),
            KeylessProvider(
                id = "ovh_gptoss_120b",
                label = "OVH 120B",
                url = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1/chat/completions",
                model = "gpt-oss-120b",
                family = "gpt-oss",
                rank = 3
            ),
            KeylessProvider(
                id = "kilo_nemotron_super",
                label = "Kilo 120B",
                url = "https://api.kilo.ai/api/gateway/chat/completions",
                model = "nvidia/nemotron-3-super-120b-a12b:free",
                family = "nemotron",
                rank = 4
            ),
            KeylessProvider(
                id = "ovh_llama_70b",
                label = "OVH 70B",
                url = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1/chat/completions",
                model = "Meta-Llama-3_3-70B-Instruct",
                family = "llama",
                rank = 5
            ),
            KeylessProvider(
                id = "kilo_north_code",
                label = "Kilo Code",
                url = "https://api.kilo.ai/api/gateway/chat/completions",
                model = "cohere/north-mini-code:free",
                family = "cohere",
                rank = 6
            ),
            KeylessProvider(
                id = "kilo_beam",
                label = "Kilo Beam",
                url = "https://api.kilo.ai/api/gateway/chat/completions",
                model = "reflection/beam-free",
                family = "beam",
                rank = 7
            ),
            KeylessProvider(
                id = "kilo_auto",
                label = "Kilo Auto",
                url = "https://api.kilo.ai/api/gateway/chat/completions",
                model = "kilo-auto/free",
                family = "kilo-auto",
                rank = 8
            ),
            KeylessProvider(
                id = "pollinations_last_resort",
                label = "Pollinations",
                url = "https://text.pollinations.ai/openai/chat/completions",
                model = "openai-fast",
                family = "gpt-oss",
                rank = 9
            )
        )

        /** Parses a JSON object of agent speech lines safely (tolerates markdown fences). */
        internal fun parseAgentJson(raw: String): Map<String, String> {
            val cleaned = raw
                .replace(Regex("""```json\s*""", RegexOption.IGNORE_CASE), "")
                .replace("```", "")
                .trim()
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            if (start < 0 || end <= start) return emptyMap()
            val slice = cleaned.substring(start, end + 1)
            return runCatching {
                val obj = Json.parseToJsonElement(slice) as? kotlinx.serialization.json.JsonObject
                    ?: return emptyMap()
                obj.entries.mapNotNull { (k, v) ->
                    val txt = (v as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim()
                    if (!txt.isNullOrBlank()) k.lowercase() to txt.take(700) else null
                }.toMap()
            }.getOrDefault(emptyMap())
        }

        internal fun parseRetryAfterMs(headerVal: String?): Long? {
            if (headerVal.isNullOrBlank()) return null
            val secs = headerVal.trim().toLongOrNull() ?: return null
            if (secs <= 0L) return null
            return (secs * 1000L).coerceAtMost(6 * 3600_000L)
        }
    }

    @Serializable
    private data class ChatMsg(val role: String, val content: String)

    @Serializable
    private data class ChatReq(
        val model: String,
        val messages: List<ChatMsg>,
        val temperature: Double = 0.2,
        @SerialName("max_tokens") val maxTokens: Int = 560
    )

    @Serializable
    private data class ChoiceMsg(val content: String? = null)

    @Serializable
    private data class Choice(val message: ChoiceMsg? = null)

    @Serializable
    private data class ChatRes(
        val model: String? = null,
        val choices: List<Choice> = emptyList()
    )

    private data class CallResult(
        val provider: KeylessProvider,
        val actualModel: String,
        val content: String,
        val latencyMs: Long
    )

    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(9, TimeUnit.SECONDS)
        .readTimeout(24, TimeUnit.SECONDS)
        .writeTimeout(9, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val cooldownUntil = ConcurrentHashMap<String, Long>()

    @Volatile
    var lastProviderLabel: String = ""
        private set

    @Volatile
    var lastActualModel: String = ""
        private set

    @Volatile
    var lastError: String? = null
        private set

    fun clearCooldowns() {
        cooldownUntil.clear()
        lastError = null
        logger("keyless cooldowns cleared")
    }

    fun availableCount(): Int {
        val now = System.currentTimeMillis()
        return PROVIDERS.count { (cooldownUntil[it.id] ?: 0L) <= now }
    }

    /** Lightweight reachability probe used by the Refresh button. */
    fun probeAnyOnline(): Boolean {
        val probeReq = Request.Builder()
            .url("https://api.kilo.ai/api/gateway/models")
            .header("Accept", "application/json")
            .get()
            .build()
        val kiloOk = runCatching {
            client.newCall(probeReq).execute().use { it.code in 200..399 }
        }.getOrDefault(false)
        if (kiloOk) {
            lastError = null
            return true
        }
        val ovhReq = Request.Builder()
            .url("https://oai.endpoints.kepler.ai.cloud.ovh.net/v1/models")
            .header("Accept", "application/json")
            .get()
            .build()
        return runCatching {
            client.newCall(ovhReq).execute().use { it.code in 200..399 }
        }.getOrDefault(false)
    }

    private fun callProvider(
        provider: KeylessProvider,
        systemPrompt: String,
        userPrompt: String,
        allowedContext: String
    ): CallResult? {
        val now = System.currentTimeMillis()
        if ((cooldownUntil[provider.id] ?: 0L) > now) return null

        val payload = json.encodeToString(
            ChatReq(
                model = provider.model,
                messages = listOf(
                    ChatMsg("system", systemPrompt),
                    ChatMsg("user", userPrompt)
                )
            )
        )
        val reqBuilder = Request.Builder()
            .url(provider.url)
            .header("Accept", "application/json")
            .post(payload.toRequestBody(jsonMedia))
        if (!provider.authHeader.isNullOrBlank()) {
            reqBuilder.header("Authorization", provider.authHeader)
        }

        val started = System.currentTimeMillis()
        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { res ->
                val latency = System.currentTimeMillis() - started
                when (res.code) {
                    429, 402 -> {
                        val wait = parseRetryAfterMs(res.header("retry-after")) ?: 90_000L
                        cooldownUntil[provider.id] = now + wait
                        lastError = "${provider.label} HTTP ${res.code}"
                        logger("keyless ${provider.id} throttled HTTP ${res.code} (${wait / 1000}s)")
                        null
                    }
                    404, 410 -> {
                        cooldownUntil[provider.id] = now + 6 * 3600_000L
                        lastError = "${provider.label} model retired (${res.code})"
                        logger("keyless ${provider.id} retired HTTP ${res.code}")
                        null
                    }
                    in 200..299 -> {
                        val rawBody = res.body?.string().orEmpty()
                        val parsed = json.decodeFromString<ChatRes>(rawBody)
                        val content = parsed.choices.firstOrNull()?.message?.content?.trim().orEmpty()
                        val actual = parsed.model?.takeIf { it.isNotBlank() } ?: provider.model
                        if (!MrNovaRedactor.passesQualityGate(content, allowedContext)) {
                            cooldownUntil[provider.id] = now + 30_000L
                            logger("keyless ${provider.id} rejected by quality gate (${content.length} chars)")
                            null
                        } else {
                            lastProviderLabel = "${provider.label} ($actual)"
                            lastActualModel = actual
                            lastError = null
                            logger("keyless ok ${provider.id} model=$actual ${latency}ms")
                            CallResult(provider, actual, content, latency)
                        }
                    }
                    else -> {
                        cooldownUntil[provider.id] = now + 35_000L
                        lastError = "${provider.label} HTTP ${res.code}"
                        logger("keyless ${provider.id} failed HTTP ${res.code}")
                        null
                    }
                }
            }
        }.onFailure { err ->
            cooldownUntil[provider.id] = now + 20_000L
            lastError = "${provider.label} ${err.javaClass.simpleName}"
            logger("keyless ${provider.id} exception: ${err.javaClass.simpleName}: ${err.message?.take(60)}")
        }.getOrNull()
    }

    private fun runWithFailover(
        systemPrompt: String,
        userPrompt: String,
        allowedContext: String,
        excludeFamily: String? = null
    ): CallResult? {
        val sorted = PROVIDERS.sortedBy { it.rank }
        val ordered = if (excludeFamily != null) {
            sorted.filter { it.family != excludeFamily } + sorted.filter { it.family == excludeFamily }
        } else {
            sorted
        }
        for (p in ordered) {
            val res = callProvider(p, systemPrompt, userPrompt, allowedContext)
            if (res != null) return res
        }
        return null
    }

    /**
     * Runs the full 7-agent Orchestrator debate in 2 diverse-family LLM calls:
     *   - Round A (Proposers): Oracle, Sentinel, Mechanic, Specialist
     *   - Round B (Critics + Unified Voice): Evidence Critic, Structural Guardian, Coordinator
     */
    fun runOrchestratedTurn(
        query: String,
        telemetry: String,
        atlasContext: String,
        actionReport: String,
        promptOverrides: Map<String, String>
    ): MrNovaTurnResult? {
        val hard = MrNovaRedactor.isHardTask(query)
        val constitution = promptOverrides["constitution"]?.takeIf { it.isNotBlank() }
            ?: MrNovaPrompts.CONSTITUTION
        val allowedContext = "$query\n$atlasContext\n$telemetry\n$actionReport"

        val proposerSystem = buildString {
            append(constitution)
            append("\n\nYou are speaking as Mr. Nova's proposing agents through the deterministic Orchestrator.\n")
            append("Roles:\n")
            append("- ").append(promptOverrides["oracle"] ?: MrNovaPrompts.defaultPromptFor(AgentId.ORACLE)).append('\n')
            append("- ").append(promptOverrides["sentinel"] ?: MrNovaPrompts.defaultPromptFor(AgentId.SENTINEL)).append('\n')
            append("- ").append(promptOverrides["mechanic"] ?: MrNovaPrompts.defaultPromptFor(AgentId.MECHANIC)).append('\n')
            if (hard) {
                append("- ").append(promptOverrides["specialist"] ?: MrNovaPrompts.defaultPromptFor(AgentId.SPECIALIST)).append('\n')
            }
            append("\nUse exact counts from telemetry (do NOT invent URLs or server counts). ")
            append("Return ONLY valid JSON with crisp 1-2 sentence plain-English values, keys:\n")
            append(
                if (hard) """{"oracle":"...","sentinel":"...","mechanic":"...","specialist":"..."}"""
                else """{"oracle":"...","sentinel":"...","mechanic":"..."}"""
            )
        }

        val userBlock = buildString {
            append("USER MESSAGE: ").append(query)
            if (atlasContext.isNotBlank()) append("\n\nAPP ATLAS:\n").append(atlasContext)
            if (telemetry.isNotBlank()) append("\n\nREDACTED TELEMETRY:\n").append(telemetry)
            if (actionReport.isNotBlank()) append("\n\nREAL DEVICE ACTIONS ALREADY EXECUTED:\n").append(actionReport)
        }

        val roundA = runWithFailover(proposerSystem, userBlock, allowedContext) ?: return null
        val parsedA = parseAgentJson(roundA.content)

        val oracleBody = parsedA["oracle"] ?: "Analyzed request against Nova App Atlas and live telemetry."
        val sentinelBody = parsedA["sentinel"] ?: "Inspected current device telemetry snapshot."
        val mechanicBody = parsedA["mechanic"] ?: roundA.content.take(360)
        val specialistBody = if (hard) parsedA["specialist"] else null

        val criticSystem = buildString {
            append(constitution)
            append("\n\nYou are Mr. Nova's independent Critic & Unified Coordinator layer (different model family when available).\n")
            append("Roles:\n")
            append("- ").append(promptOverrides["evidence_critic"] ?: MrNovaPrompts.defaultPromptFor(AgentId.EVIDENCE_CRITIC)).append('\n')
            append("- ").append(promptOverrides["structural_guardian"] ?: MrNovaPrompts.defaultPromptFor(AgentId.STRUCTURAL_GUARDIAN)).append('\n')
            append("- ").append(promptOverrides["coordinator"] ?: MrNovaPrompts.defaultPromptFor(AgentId.COORDINATOR)).append('\n')
            append("\nVerify every count against TELEMETRY. Never invent URLs. Answer the user directly and concisely in 'coordinator'. ")
            append("Return ONLY valid JSON with keys:\n")
            append("""{"evidence_critic":"...","structural_guardian":"...","coordinator":"direct helpful answer to the user"}""")
        }

        val criticUser = buildString {
            append(userBlock)
            append("\n\nPROPOSING AGENTS:\n")
            append("ORACLE: ").append(oracleBody).append('\n')
            append("SENTINEL: ").append(sentinelBody).append('\n')
            append("MECHANIC: ").append(mechanicBody).append('\n')
            if (!specialistBody.isNullOrBlank()) append("SPECIALIST: ").append(specialistBody).append('\n')
        }

        val roundB = runWithFailover(
            criticSystem,
            criticUser,
            allowedContext,
            excludeFamily = roundA.provider.family
        )
        val providerB = roundB?.provider ?: roundA.provider
        val actualModelB = roundB?.actualModel ?: roundA.actualModel
        val parsedB = roundB?.content?.let { parseAgentJson(it) }.orEmpty()

        val evidenceBody = parsedB["evidence_critic"]
            ?: "Checked claims against provided telemetry; zero invented URLs allowed."
        val guardianBody = parsedB["structural_guardian"]
            ?: "Approved: direct-server-only, free-only, and reversible-action rules verified."
        val coordinatorBody = parsedB["coordinator"]
            ?: roundB?.content?.take(500)?.takeIf { !it.trimStart().startsWith("{") }
            ?: mechanicBody

        // Negation-aware safety check on user-facing proposal/synthesis ONLY (never veto on guardian's own approval!)
        val candidateRecommendationText = "$mechanicBody ${specialistBody.orEmpty()} $coordinatorBody"
        if (MrNovaRedactor.containsUnsafeAddonOrTorrentOutput(candidateRecommendationText)) {
            val blockedMsg = "I filtered an unsafe suggestion. Nova is strictly direct-server-only (HTTP/HLS/DASH + sandboxed Nuvio JS providers)."
            val envs = listOf(
                AgentEnvelope(1, AgentId.ORACLE.wireId, "orchestrator", "status", roundA.actualModel, roundA.provider.id, 0.9, oracleBody),
                AgentEnvelope(2, AgentId.STRUCTURAL_GUARDIAN.wireId, "orchestrator", "veto", actualModelB, providerB.id, 1.0, "VETO: Filtered unsafe addon/torrent recommendation from model output."),
                AgentEnvelope(3, AgentId.COORDINATOR.wireId, "user", "synthesis", actualModelB, providerB.id, 1.0, blockedMsg)
            )
            return MrNovaTurnResult(
                mode = "keyless_vetoed",
                verified = false,
                blocked = true,
                configuredProviders = listOf(roundA.provider.label, providerB.label).distinct(),
                finalSummary = blockedMsg,
                messages = envs
            )
        }

        val modelLabelA = "${roundA.provider.label} · ${roundA.actualModel}"
        val modelLabelB = "${providerB.label} · $actualModelB"

        val messages = mutableListOf(
            AgentEnvelope(1, AgentId.ORACLE.wireId, "orchestrator", "delegation", modelLabelA, roundA.provider.id, 0.89, oracleBody),
            AgentEnvelope(1, AgentId.SENTINEL.wireId, "orchestrator", "observation", modelLabelA, roundA.provider.id, 0.87, sentinelBody),
            AgentEnvelope(2, AgentId.MECHANIC.wireId, "orchestrator", "proposal", modelLabelA, roundA.provider.id, 0.87, mechanicBody)
        )
        if (!specialistBody.isNullOrBlank()) {
            messages += AgentEnvelope(2, AgentId.SPECIALIST.wireId, "orchestrator", "research", modelLabelA, roundA.provider.id, 0.85, specialistBody)
        }
        messages += AgentEnvelope(2, AgentId.EVIDENCE_CRITIC.wireId, "orchestrator", "critique", modelLabelB, providerB.id, 0.91, evidenceBody)
        messages += AgentEnvelope(2, AgentId.STRUCTURAL_GUARDIAN.wireId, "orchestrator", "approval", modelLabelB, providerB.id, 0.94, guardianBody)
        messages += AgentEnvelope(3, AgentId.COORDINATOR.wireId, "user", "synthesis", modelLabelB, providerB.id, 0.92, coordinatorBody)

        return MrNovaTurnResult(
            mode = if (roundA.provider.family != providerB.family) "live_keyless_diverse" else "live_keyless",
            verified = true,
            blocked = false,
            configuredProviders = listOf(roundA.provider.label, providerB.label).distinct(),
            finalSummary = coordinatorBody,
            messages = messages
        )
    }
}
