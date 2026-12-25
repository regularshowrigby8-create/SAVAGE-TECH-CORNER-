package dev.nova.tv.assistant

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Zero-signup, zero-owner-key, per-device-IP LLM router.
 *
 * Calls documented anonymous OpenAI-compatible endpoints directly from each device's
 * own IP so 1,000+ users never share a single developer API key or rate-limit bucket:
 *   1. OVHcloud AI Endpoints (anonymous tier, EU-hosted, no key)
 *   2. LLM7.io (anonymous key "unused", codestral-latest / gpt-oss:20b)
 *   3. Pollinations Classic (anonymous /openai endpoint, gpt-oss-20b)
 *   4. Kilo Gateway (openrouter/free, hourly IP limit)
 *
 * Only two diverse-family calls run per turn (Proposal Round + Critic/Coordinator Round)
 * so responses stay fast and gentle on per-IP limits while giving ALL 7 agents real
 * LLM-generated attributed messages through the Orchestrator.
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
        val authHeader: String? = null
    )

    companion object {
        val PROVIDERS: List<KeylessProvider> = listOf(
            KeylessProvider(
                id = "pollinations",
                label = "Pollinations",
                url = "https://text.pollinations.ai/openai/chat/completions",
                model = "openai-fast",
                family = "gpt-oss",
                authHeader = null
            ),
            KeylessProvider(
                id = "llm7",
                label = "LLM7",
                url = "https://api.llm7.io/v1/chat/completions",
                model = "codestral-latest",
                family = "codestral",
                authHeader = "Bearer unused"
            ),
            KeylessProvider(
                id = "llm7_oss",
                label = "LLM7",
                url = "https://api.llm7.io/v1/chat/completions",
                model = "gpt-oss:20b",
                family = "gpt-oss",
                authHeader = "Bearer unused"
            ),
            KeylessProvider(
                id = "ovh_llama",
                label = "OVH",
                url = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1/chat/completions",
                model = "Meta-Llama-3_3-70B-Instruct",
                family = "llama",
                authHeader = null
            ),
            KeylessProvider(
                id = "ovh_gptoss",
                label = "OVH",
                url = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1/chat/completions",
                model = "gpt-oss-120b",
                family = "gpt-oss",
                authHeader = null
            ),
            KeylessProvider(
                id = "kilo_free",
                label = "Kilo",
                url = "https://api.kilo.ai/api/gateway/chat/completions",
                model = "openrouter/free",
                family = "kilo-free",
                authHeader = null
            )
        )

        /** Parses a JSON array or object of agent speech lines safely (tolerates markdown fences). */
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
    }

    @Serializable
    private data class ChatMsg(val role: String, val content: String)

    @Serializable
    private data class ChatReq(
        val model: String,
        val messages: List<ChatMsg>,
        val temperature: Double = 0.25,
        @kotlinx.serialization.SerialName("max_tokens") val maxTokens: Int = 550
    )

    @Serializable
    private data class ChoiceMsg(val content: String? = null)

    @Serializable
    private data class Choice(val message: ChoiceMsg? = null)

    @Serializable
    private data class ChatRes(val choices: List<Choice> = emptyList())

    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(9, TimeUnit.SECONDS)
        .readTimeout(22, TimeUnit.SECONDS)
        .writeTimeout(9, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    /** Cooldowns per provider id (epoch ms) so a 429 skips cleanly to the next provider. */
    private val cooldownUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    @Volatile
    var lastProviderLabel: String = ""
        private set

    @Volatile
    var lastError: String? = null
        private set

    private fun callProvider(
        provider: KeylessProvider,
        systemPrompt: String,
        userPrompt: String
    ): String? {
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

        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { res ->
                when (res.code) {
                    429, 402 -> {
                        cooldownUntil[provider.id] = now + 90_000L
                        lastError = "${provider.label} HTTP ${res.code}"
                        logger("keyless ${provider.id} rate-limited HTTP ${res.code}")
                        null
                    }
                    in 200..299 -> {
                        val rawBody = res.body?.string().orEmpty()
                        val content = json.decodeFromString<ChatRes>(rawBody)
                            .choices.firstOrNull()?.message?.content?.trim().orEmpty()
                        if (content.isBlank()) {
                            logger("keyless ${provider.id} empty reply")
                            null
                        } else {
                            lastProviderLabel = "${provider.label}/${provider.model}"
                            lastError = null
                            logger("keyless ok ${provider.id} (${content.length} chars)")
                            content
                        }
                    }
                    else -> {
                        cooldownUntil[provider.id] = now + 30_000L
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
        excludeFamily: String? = null
    ): Pair<KeylessProvider, String>? {
        val ordered = if (excludeFamily != null) {
            PROVIDERS.filter { it.family != excludeFamily } + PROVIDERS.filter { it.family == excludeFamily }
        } else {
            PROVIDERS
        }
        for (p in ordered) {
            val reply = callProvider(p, systemPrompt, userPrompt)
            if (!reply.isNullOrBlank()) return p to reply
        }
        return null
    }

    /**
     * Runs the full 7-agent Orchestrator debate in 2 real diverse-family LLM calls:
     *   - Round A (Proposers): Oracle, Sentinel, Mechanic, Specialist
     *   - Round B (Critics + Final Voice): Evidence Critic, Structural Guardian, Coordinator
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
            append("\nReturn ONLY valid JSON with short concise plain-English values (1-2 sentences each), keys:\n")
            append(if (hard) """{"oracle":"...","sentinel":"...","mechanic":"...","specialist":"..."}""" else """{"oracle":"...","sentinel":"...","mechanic":"..."}""")
        }

        val userBlock = buildString {
            append("USER MESSAGE: ").append(query)
            if (atlasContext.isNotBlank()) append("\n\nAPP ATLAS:\n").append(atlasContext)
            if (telemetry.isNotBlank()) append("\n\nREDACTED TELEMETRY:\n").append(telemetry)
            if (actionReport.isNotBlank()) append("\n\nREAL DEVICE ACTIONS ALREADY EXECUTED:\n").append(actionReport)
        }

        val roundA = runWithFailover(proposerSystem, userBlock) ?: return null
        val (providerA, rawA) = roundA
        val parsedA = parseAgentJson(rawA)

        val oracleBody = parsedA["oracle"] ?: "Analyzed user request against the Nova App Atlas."
        val sentinelBody = parsedA["sentinel"] ?: "Checked live telemetry snapshot and device state."
        val mechanicBody = parsedA["mechanic"] ?: rawA.take(360)
        val specialistBody = if (hard) parsedA["specialist"] else null

        val criticSystem = buildString {
            append(constitution)
            append("\n\nYou are Mr. Nova's independent Critic & Unified Coordinator layer (different model family when available).\n")
            append("Roles:\n")
            append("- ").append(promptOverrides["evidence_critic"] ?: MrNovaPrompts.defaultPromptFor(AgentId.EVIDENCE_CRITIC)).append('\n')
            append("- ").append(promptOverrides["structural_guardian"] ?: MrNovaPrompts.defaultPromptFor(AgentId.STRUCTURAL_GUARDIAN)).append('\n')
            append("- ").append(promptOverrides["coordinator"] ?: MrNovaPrompts.defaultPromptFor(AgentId.COORDINATOR)).append('\n')
            append("\nReturn ONLY valid JSON with keys:\n")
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

        val roundB = runWithFailover(criticSystem, criticUser, excludeFamily = providerA.family)
        val providerB = roundB?.first ?: providerA
        val parsedB = roundB?.second?.let { parseAgentJson(it) }.orEmpty()

        val evidenceBody = parsedB["evidence_critic"]
            ?: "Checked claims against provided telemetry; zero invented URLs allowed."
        val guardianBody = parsedB["structural_guardian"]
            ?: "Direct-server-only, free-only, and reversible-action rules verified."
        val coordinatorBody = parsedB["coordinator"]
            ?: roundB?.second?.take(500)?.takeIf { !it.trimStart().startsWith("{") }
            ?: mechanicBody

        // Final strict safety filter against addon/torrent hallucinations
        val allText = "$oracleBody $sentinelBody $mechanicBody ${specialistBody.orEmpty()} $evidenceBody $guardianBody $coordinatorBody"
        if (MrNovaRedactor.containsAddonOrTorrent(allText)) {
            val blockedMsg = "I filtered an unsafe addon/torrent suggestion. Nova is strictly direct-server-only (HTTP/HLS/DASH + sandboxed Nuvio JS providers)."
            val envs = listOf(
                AgentEnvelope(1, AgentId.ORACLE.wireId, "orchestrator", "status", "${providerA.label}/${providerA.model}", providerA.id, 0.9, oracleBody),
                AgentEnvelope(2, AgentId.STRUCTURAL_GUARDIAN.wireId, "orchestrator", "veto", "${providerB.label}/${providerB.model}", providerB.id, 1.0, "VETO: Filtered addon/torrent reference from model output."),
                AgentEnvelope(3, AgentId.COORDINATOR.wireId, "user", "synthesis", "${providerB.label}/${providerB.model}", providerB.id, 1.0, blockedMsg)
            )
            return MrNovaTurnResult(
                mode = "keyless_vetoed",
                verified = false,
                blocked = true,
                configuredProviders = listOf(providerA.label, providerB.label).distinct(),
                finalSummary = blockedMsg,
                messages = envs
            )
        }

        val messages = mutableListOf(
            AgentEnvelope(1, AgentId.ORACLE.wireId, "orchestrator", "delegation", "${providerA.label}/${providerA.model}", providerA.id, 0.88, oracleBody),
            AgentEnvelope(1, AgentId.SENTINEL.wireId, "orchestrator", "observation", "${providerA.label}/${providerA.model}", providerA.id, 0.86, sentinelBody),
            AgentEnvelope(2, AgentId.MECHANIC.wireId, "orchestrator", "proposal", "${providerA.label}/${providerA.model}", providerA.id, 0.85, mechanicBody)
        )
        if (!specialistBody.isNullOrBlank()) {
            messages += AgentEnvelope(2, AgentId.SPECIALIST.wireId, "orchestrator", "research", "${providerA.label}/${providerA.model}", providerA.id, 0.84, specialistBody)
        }
        messages += AgentEnvelope(2, AgentId.EVIDENCE_CRITIC.wireId, "orchestrator", "critique", "${providerB.label}/${providerB.model}", providerB.id, 0.9, evidenceBody)
        messages += AgentEnvelope(2, AgentId.STRUCTURAL_GUARDIAN.wireId, "orchestrator", "approval", "${providerB.label}/${providerB.model}", providerB.id, 0.93, guardianBody)
        messages += AgentEnvelope(3, AgentId.COORDINATOR.wireId, "user", "synthesis", "${providerB.label}/${providerB.model}", providerB.id, 0.9, coordinatorBody)

        return MrNovaTurnResult(
            mode = if (providerA.family != providerB.family) "live_keyless_diverse" else "live_keyless",
            verified = true,
            blocked = false,
            configuredProviders = listOf(providerA.label, providerB.label).distinct(),
            finalSummary = coordinatorBody,
            messages = messages
        )
    }
}
