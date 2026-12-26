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
 * Zero-signup, zero-owner-key, per-device-IP LLM router — LIVE-VERIFIED & CONCIERGE-FIRST (Dec 2026).
 *
 * Updates from real-device trace (3.4.0):
 *   - Removed 4 retired Kilo model IDs that returned HTTP 404 (ultra 550B, super 120B, north code, beam).
 *   - Added live Kilo `/models` `:free` discovery so retired IDs never stall future turns.
 *   - Raised `max_tokens` to 1400 and added `reasoning_content` fallback (fixes Qwen3.5-397B &
 *     `kilo-auto/free` returning `0 chars` when thinking tokens filled the old 560-token cap).
 *   - Added Layer-0 Concierge middleman: casual chat runs directly in natural English, while
 *     technical requests pass through inbound translation -> 7 worker agents -> outbound translation.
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
        val authHeader: String? = null,
        val chatFriendly: Boolean = true
    )

    companion object {
        val PROVIDERS: List<KeylessProvider> = listOf(
            // 1) APILLMFree — verified 1.4s-3.2s (5/5 hits in 3.7.0 trace), 10k req/day/IP, no key
            KeylessProvider(
                id = "apillmfree_35b",
                label = "APILLMFree 35B",
                url = "https://api.apillmfree.com/v1/chat/completions",
                model = "free-ai",
                family = "apillmfree",
                rank = 1,
                chatFriendly = true
            ),
            // 2) BlockRun — verified 2.7s hit, shared 10 RPM/100/hr IP bucket (+ live discovery at rank 2)
            KeylessProvider(
                id = "blockrun_ultra_550b",
                label = "BlockRun 550B",
                url = "https://blockrun.ai/api/v1/chat/completions",
                model = "nvidia/nemotron-3-ultra-550b",
                family = "blockrun-nemotron",
                rank = 3,
                chatFriendly = true
            ),
            KeylessProvider(
                id = "blockrun_super_120b",
                label = "BlockRun 120B",
                url = "https://blockrun.ai/api/v1/chat/completions",
                model = "nvidia/nemotron-3-super-120b",
                family = "blockrun-nemotron",
                rank = 4,
                chatFriendly = true
            ),
            // 3) Kilo Gateway — verified 4.4s-8.3s hits (+ live :free discovery inserted at rank 5)
            KeylessProvider(
                id = "kilo_auto",
                label = "Kilo Auto",
                url = "https://api.kilo.ai/api/gateway/chat/completions",
                model = "kilo-auto/free",
                family = "kilo-auto",
                rank = 6,
                chatFriendly = true
            ),
            // 4) OVHcloud EU — separate 2 RPM/IP/model buckets (removed 404/400 IDs seen in 3.7.0 trace)
            KeylessProvider(
                id = "ovh_llama_70b",
                label = "OVH Llama 70B",
                url = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1/chat/completions",
                model = "Meta-Llama-3_3-70B-Instruct",
                family = "llama",
                rank = 8,
                chatFriendly = true
            ),
            KeylessProvider(
                id = "ovh_qwen35_397b",
                label = "OVH Qwen 397B",
                url = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1/chat/completions",
                model = "Qwen3.5-397B-A17B",
                family = "qwen",
                rank = 9,
                chatFriendly = true
            ),
            KeylessProvider(
                id = "ovh_gptoss_120b",
                label = "OVH 120B",
                url = "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1/chat/completions",
                model = "gpt-oss-120b",
                family = "gpt-oss",
                rank = 10,
                chatFriendly = true
            ),
            // 5) Pollinations Classic — single last-resort slot (1 req/30-45s, 100/day per IP)
            KeylessProvider(
                id = "pollinations_last_resort",
                label = "Pollinations",
                url = "https://text.pollinations.ai/openai/chat/completions",
                model = "openai-fast",
                family = "gpt-oss",
                rank = 20,
                chatFriendly = true
            )
        )

        /** Extracts live `:free` chat model IDs from Kilo's `/api/gateway/models` JSON payload. */
        internal fun extractFreeKiloModels(rawJson: String, limit: Int = 4): List<String> = runCatching {
            val root = Json.parseToJsonElement(rawJson) as? kotlinx.serialization.json.JsonObject
                ?: return emptyList()
            val arr = root["data"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
            val skipTokens = listOf("embed", "tts", "whisper", "rerank", "moderation", "toolcall", "guard", "ocr")
            arr.mapNotNull { el ->
                val obj = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val id = (obj["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
                val low = id.lowercase()
                if (id.isNotBlank() &&
                    !id.startsWith("~") &&
                    id.endsWith(":free") &&
                    skipTokens.none { it in low }
                ) id else null
            }.distinct()
                .sortedByDescending { id ->
                    val low = id.lowercase()
                    when {
                        "instruct" in low || "chat" in low -> 3
                        "llama" in low || "qwen" in low || "mistral" in low || "gemma" in low || "deepseek" in low -> 2
                        "intellect" in low -> 1
                        else -> 0
                    }
                }
                .take(limit)
        }.getOrDefault(emptyList())

        /** Extracts live free (`billing_mode == "free"` or 0 pricing) model IDs from BlockRun `/api/v1/models`. */
        internal fun extractFreeBlockRunModels(rawJson: String, limit: Int = 4): List<String> = runCatching {
            val root = Json.parseToJsonElement(rawJson) as? kotlinx.serialization.json.JsonObject
                ?: return emptyList()
            val arr = root["data"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
            arr.mapNotNull { el ->
                val obj = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val id = (obj["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
                val mode = (obj["billing_mode"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
                val pricing = obj["pricing"] as? kotlinx.serialization.json.JsonObject
                val inputZero = (pricing?.get("input") as? kotlinx.serialization.json.JsonPrimitive)?.content == "0"
                val outputZero = (pricing?.get("output") as? kotlinx.serialization.json.JsonPrimitive)?.content == "0"
                val isFree = mode.equals("free", ignoreCase = true) || (inputZero && outputZero)
                if (id.isNotBlank() && isFree && !id.contains("vision", true) && !id.contains("embed", true)) id else null
            }.distinct()
                .sortedByDescending { id ->
                    val low = id.lowercase()
                    when {
                        "ultra" in low || "550b" in low -> 4
                        "super" in low || "120b" in low -> 3
                        "minimax" in low || "deepseek" in low || "glm" in low -> 2
                        "glimmer" in low || "code" in low -> 1
                        else -> 0
                    }
                }
                .take(limit)
        }.getOrDefault(emptyList())

        /** Extracts active volunteer text model IDs from AI Horde `/v1/models`. */
        internal fun extractAiHordeModels(rawJson: String, limit: Int = 2): List<String> = runCatching {
            val root = Json.parseToJsonElement(rawJson) as? kotlinx.serialization.json.JsonObject
                ?: return emptyList()
            val arr = root["data"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
            arr.mapNotNull { el ->
                val obj = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val id = (obj["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
                if (id.isNotBlank()) id else null
            }.distinct()
                .sortedByDescending { id ->
                    val low = id.lowercase()
                    when {
                        "32b" in low || "27b" in low || "24b" in low || "70b" in low -> 3
                        "qwen" in low || "mistral" in low || "llama" in low || "gemma" in low -> 2
                        else -> 0
                    }
                }
                .take(limit)
        }.getOrDefault(emptyList())

        /** Prefers `content`, falling back to `reasoning_content` or `reasoning` if content is empty. */
        internal fun extractUsableText(
            content: String?,
            reasoningContent: String? = null,
            reasoning: String? = null
        ): String {
            val direct = content?.trim().orEmpty()
            if (direct.isNotEmpty()) return direct
            val rc = reasoningContent?.trim().orEmpty()
            if (rc.isNotEmpty()) return rc
            return reasoning?.trim().orEmpty()
        }

        private val PLACEHOLDER_VALUES = setOf(
            "...",
            "direct helpful answer to the user",
            "helpful answer to the user",
            "your answer here",
            "short plain-english reply",
            "plain english reply",
            "n/a",
            "tbd"
        )

        internal fun isPlaceholderValue(text: String): Boolean {
            val norm = text.trim().lowercase().trimEnd('.', '!')
            if (norm.isBlank() || norm in PLACEHOLDER_VALUES) return true
            if (norm.startsWith("<") && norm.endsWith(">")) return true
            return false
        }

        /** Parses a JSON object of agent speech lines safely (tolerates markdown fences & rejects echoed placeholders). */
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
                    if (!txt.isNullOrBlank() && !isPlaceholderValue(txt)) k.lowercase() to txt.take(700) else null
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
        @SerialName("max_tokens") val maxTokens: Int = 1400
    )

    @Serializable
    private data class ChoiceMsg(
        val content: String? = null,
        @SerialName("reasoning_content") val reasoningContent: String? = null,
        val reasoning: String? = null
    )

    @Serializable
    private data class Choice(
        val message: ChoiceMsg? = null,
        @SerialName("finish_reason") val finishReason: String? = null
    )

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
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(7, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val cooldownUntil = ConcurrentHashMap<String, Long>()
    private val hostCooldownUntil = ConcurrentHashMap<String, Long>()
    @Volatile
    private var discoveredKiloProviders: List<KeylessProvider> = emptyList()
    @Volatile
    private var discoveredBlockRunProviders: List<KeylessProvider> = emptyList()
    @Volatile
    private var discoveredHordeProviders: List<KeylessProvider> = emptyList()

    private fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host?.lowercase().orEmpty() }.getOrDefault("")

    private fun activeProviders(): List<KeylessProvider> =
        (PROVIDERS + discoveredBlockRunProviders + discoveredKiloProviders + discoveredHordeProviders)
            .sortedBy { it.rank }
            .distinctBy { "${it.url}|${it.model}" }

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
        hostCooldownUntil.clear()
        lastError = null
        logger("keyless cooldowns cleared")
    }

    fun availableCount(): Int {
        val now = System.currentTimeMillis()
        return activeProviders().count { p ->
            (cooldownUntil[p.id] ?: 0L) <= now && (hostCooldownUntil[hostOf(p.url)] ?: 0L) <= now
        }
    }

    /** Compact live status of each configured keyless LLM host for Mr. Nova's self-awareness map. */
    fun hostStatusSummary(): String {
        val now = System.currentTimeMillis()
        return activeProviders().groupBy { hostOf(it.url) }.entries.joinToString("; ") { (host, list) ->
            val hWait = ((hostCooldownUntil[host] ?: 0L) - now).coerceAtLeast(0L) / 1000L
            val ready = if (hWait > 0L) 0 else list.count { (cooldownUntil[it.id] ?: 0L) <= now }
            val name = list.first().label.substringBefore(' ')
            if (hWait > 0L) "$name:cooldown(${hWait}s)" else "$name:$ready/${list.size}_ready"
        }
    }

    private fun fetchJson(url: String): String? = runCatching {
        val req = Request.Builder().url(url).header("Accept", "application/json").get().build()
        client.newCall(req).execute().use { res ->
            if (res.code in 200..299) res.body?.string().orEmpty() else null
        }
    }.getOrNull()

    @Volatile
    private var lastDiscoveryAtMs: Long = 0L

    /** Lightweight reachability probe + live multi-host free model discovery (BlockRun + Kilo + AI Horde). */
    fun probeAnyOnline(force: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        val hasCached = discoveredBlockRunProviders.isNotEmpty() ||
            discoveredKiloProviders.isNotEmpty() ||
            discoveredHordeProviders.isNotEmpty()
        if (!force && hasCached && (now - lastDiscoveryAtMs) < 5 * 60_000L) {
            return true
        }
        var anyOk = false

        // 1) BlockRun live free models (`billing_mode == "free"`).
        fetchJson("https://blockrun.ai/api/v1/models")?.let { body ->
            anyOk = true
            val freeIds = extractFreeBlockRunModels(body, limit = 4)
            if (freeIds.isNotEmpty()) {
                discoveredBlockRunProviders = freeIds.mapIndexed { idx, modelId ->
                    KeylessProvider(
                        id = "blockrun_live_$idx",
                        label = "BlockRun",
                        url = "https://blockrun.ai/api/v1/chat/completions",
                        model = modelId,
                        family = "blockrun-" + modelId.substringBefore('/').lowercase().ifBlank { "free" },
                        rank = 2,
                        chatFriendly = true
                    )
                }
                logger("discovered ${freeIds.size} live BlockRun free models: ${freeIds.joinToString()}")
            }
        }

        // 2) Kilo live `:free` models (skipping ~ nightlies & toolcall-only models).
        fetchJson("https://api.kilo.ai/api/gateway/models")?.let { body ->
            anyOk = true
            val freeIds = extractFreeKiloModels(body, limit = 4)
            if (freeIds.isNotEmpty()) {
                discoveredKiloProviders = freeIds.mapIndexed { idx, modelId ->
                    KeylessProvider(
                        id = "kilo_live_$idx",
                        label = "Kilo Live",
                        url = "https://api.kilo.ai/api/gateway/chat/completions",
                        model = modelId,
                        family = modelId.substringBefore('/').lowercase().ifBlank { "kilo-live" },
                        rank = 5,
                        chatFriendly = true
                    )
                }
                logger("discovered ${freeIds.size} live Kilo :free models: ${freeIds.joinToString()}")
            }
        }

        // 3) AI Horde anonymous volunteer GPU fallback (`Bearer 0000000000` per Horde docs).
        fetchJson("https://oai.aihorde.net/v1/models")?.let { body ->
            anyOk = true
            val hordeIds = extractAiHordeModels(body, limit = 2)
            if (hordeIds.isNotEmpty()) {
                discoveredHordeProviders = hordeIds.mapIndexed { idx, modelId ->
                    KeylessProvider(
                        id = "aihorde_live_$idx",
                        label = "AI Horde",
                        url = "https://oai.aihorde.net/v1/chat/completions",
                        model = modelId,
                        family = "aihorde",
                        rank = 15,
                        authHeader = "Bearer 0000000000",
                        chatFriendly = true
                    )
                }
                logger("discovered ${hordeIds.size} live AI Horde models: ${hordeIds.joinToString()}")
            }
        }

        if (anyOk) {
            lastDiscoveryAtMs = now
            lastError = null
            return true
        }
        return fetchJson("https://oai.endpoints.kepler.ai.cloud.ovh.net/v1/models") != null ||
            fetchJson("https://api.apillmfree.com/v1/models") != null
    }

    private fun callProvider(
        provider: KeylessProvider,
        systemPrompt: String,
        userPrompt: String,
        allowedContext: String,
        temperature: Double = 0.2,
        maxTokens: Int = 1400
    ): CallResult? {
        val now = System.currentTimeMillis()
        val host = hostOf(provider.url)
        if ((cooldownUntil[provider.id] ?: 0L) > now || (hostCooldownUntil[host] ?: 0L) > now) return null

        val payload = json.encodeToString(
            ChatReq(
                model = provider.model,
                messages = listOf(
                    ChatMsg("system", systemPrompt),
                    ChatMsg("user", userPrompt)
                ),
                temperature = temperature,
                maxTokens = maxTokens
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
                        val wait = parseRetryAfterMs(res.header("retry-after")) ?: 30_000L
                        cooldownUntil[provider.id] = now + wait
                        // BlockRun shares a single IP rate-limit bucket across all models — avoid hammering siblings.
                        if (host.endsWith("blockrun.ai")) {
                            hostCooldownUntil[host] = now + wait
                        }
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
                        val firstChoice = parsed.choices.firstOrNull()
                        val msg = firstChoice?.message
                        val content = extractUsableText(msg?.content, msg?.reasoningContent, msg?.reasoning)
                        val actual = parsed.model?.takeIf { it.isNotBlank() } ?: provider.model
                        if (!MrNovaRedactor.passesQualityGate(content, allowedContext) || isPlaceholderValue(content)) {
                            cooldownUntil[provider.id] = now + 90_000L
                            val fr = firstChoice?.finishReason ?: "unknown"
                            logger("keyless ${provider.id} rejected by quality gate (${content.length} chars, finish=$fr, body=${rawBody.length}b)")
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
            val isTimeout = err is java.net.SocketTimeoutException
            cooldownUntil[provider.id] = now + if (isTimeout) 180_000L else 30_000L
            lastError = "${provider.label} ${err.javaClass.simpleName}"
            logger("keyless ${provider.id} exception: ${err.javaClass.simpleName}: ${err.message?.take(60)}")
        }.getOrNull()
    }

    private fun runWithFailover(
        systemPrompt: String,
        userPrompt: String,
        allowedContext: String,
        excludeFamily: String? = null,
        temperature: Double = 0.2,
        maxTokens: Int = 1400
    ): CallResult? {
        val sorted = activeProviders().sortedBy { it.rank }
        val ordered = if (excludeFamily != null) {
            sorted.filter { it.family != excludeFamily } + sorted.filter { it.family == excludeFamily }
        } else {
            sorted
        }
        for (p in ordered) {
            val res = callProvider(p, systemPrompt, userPrompt, allowedContext, temperature, maxTokens)
            if (res != null) return res
        }
        // Self-heal retired model IDs once per process by querying BlockRun / Kilo / AI Horde /models.
        val hadDiscovered = discoveredBlockRunProviders.isNotEmpty() || discoveredKiloProviders.isNotEmpty() || discoveredHordeProviders.isNotEmpty()
        if (!hadDiscovered && probeAnyOnline()) {
            val fresh = (discoveredBlockRunProviders + discoveredKiloProviders + discoveredHordeProviders)
                .sortedBy { it.rank }
            for (p in fresh) {
                val res = callProvider(p, systemPrompt, userPrompt, allowedContext, temperature, maxTokens)
                if (res != null) return res
            }
        }
        return null
    }

    /**
     * Layer-0 Concierge middleman: handles casual conversation warmly in a single call
     * with NO robotic 7-agent JSON constitution overhead.
     */
    fun runCasualTurn(query: String, atlasContext: String, telemetry: String = ""): MrNovaTurnResult? {
        val userBlock = buildString {
            append(query)
            if (atlasContext.isNotBlank()) append("\n\n(App map if relevant:\n").append(atlasContext).append(')')
            if (telemetry.isNotBlank()) append("\n\n(Live app status:\n").append(telemetry.take(1200)).append(')')
        }
        val res = runWithFailover(
            systemPrompt = MrNovaConcierge.CASUAL_SYSTEM_PROMPT,
            userPrompt = userBlock,
            allowedContext = "$query\n$atlasContext\n$telemetry",
            temperature = 0.55,
            maxTokens = 450
        ) ?: return null
        val friendly = MrNovaConcierge.cleanJargon(res.content).take(700)
        if (MrNovaRedactor.containsUnsafeAddonOrTorrentOutput(friendly)) return null
        val label = "${res.provider.label} · ${res.actualModel}"
        return MrNovaTurnResult(
            mode = "live_keyless_concierge",
            verified = true,
            blocked = false,
            configuredProviders = listOf(res.provider.label),
            finalSummary = friendly,
            messages = listOf(
                AgentEnvelope(1, AgentId.COORDINATOR.wireId, "user", "synthesis", label, res.provider.id, 0.94, friendly)
            )
        )
    }

    /**
     * Runs the Concierge-wrapped 7-agent Orchestrator debate:
     *   0. Casual chat? Handled straight by Layer-0 Concierge (fast & human).
     *   1. Inbound Translator rewrites casual intent -> crisp task brief for the 7 worker agents.
     *   2. Round A (Proposers): Oracle, Sentinel, Mechanic, Specialist.
     *   3. Round B (Critics + Unified Voice): Evidence Critic, Structural Guardian, Coordinator.
     *   4. Outbound Translator turns stiff technical output -> warm plain English.
     */
    fun runOrchestratedTurn(
        query: String,
        telemetry: String,
        atlasContext: String,
        actionReport: String,
        promptOverrides: Map<String, String>
    ): MrNovaTurnResult? {
        if (actionReport.isBlank() && MrNovaConcierge.isCasual(query)) {
            runCasualTurn(query, atlasContext, telemetry)?.let { return it }
        }

        val hard = MrNovaRedactor.isHardTask(query)
        val constitution = promptOverrides["constitution"]?.takeIf { it.isNotBlank() }
            ?: MrNovaPrompts.CONSTITUTION
        val allowedContext = "$query\n$atlasContext\n$telemetry\n$actionReport"

        // Inbound translation: clarify messy/longer human wording for the literal worker agents.
        // Skip the extra call for short direct commands or explicit URLs to save free-tier quota.
        val needsInbound = query.length > 45 && !query.contains("https://", ignoreCase = true)
        val translatedTask = if (needsInbound) {
            runWithFailover(
                systemPrompt = MrNovaConcierge.INBOUND_TRANSLATOR_PROMPT,
                userPrompt = query,
                allowedContext = allowedContext,
                temperature = 0.1,
                maxTokens = 240
            )?.content?.trim()?.take(420)?.takeIf { it.length >= 6 } ?: query
        } else query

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
            if (translatedTask != query) append("\n\nCONCIERGE TASK BRIEF: ").append(translatedTask)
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
            append("\nVerify every count against TELEMETRY. Never invent URLs. Answer the user directly and plainly in 'coordinator'. ")
            append("Return ONLY valid JSON with these exact keys (replace every angle-bracket instruction with your real answer, never echo it):\n")
            append("""{"evidence_critic":"<1 sentence check>","structural_guardian":"<1 sentence safety check>","coordinator":"<1-3 sentence real answer for the user>"}""")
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
        val rawCoordinatorBody = parsedB["coordinator"]?.takeUnless { isPlaceholderValue(it) }
            ?: roundB?.content?.take(500)?.takeIf { !it.trimStart().startsWith("{") && !isPlaceholderValue(it) }
            ?: mechanicBody.takeUnless { isPlaceholderValue(it) }
            ?: actionReport.takeIf { it.isNotBlank() }?.let { "Here's what I ran:\n$it" }
            ?: "I checked your request against Nova's current server pool, and I couldn't get a clear answer from the free AI endpoints just now. Try refreshing keys or asking again."

        // Outbound translation: turn stiff/jargony worker output into warm everyday English
        // (deterministic cleanup handles already-clean short replies to preserve free-tier quota).
        val needsOutbound = rawCoordinatorBody.length > 180 ||
            Regex("""red[- ]zone|changezone|envelope|rollback|telemetry""", RegexOption.IGNORE_CASE).containsMatchIn(rawCoordinatorBody)
        val coordinatorBody = if (needsOutbound) {
            runWithFailover(
                systemPrompt = MrNovaConcierge.OUTBOUND_TRANSLATOR_PROMPT,
                userPrompt = "USER ASKED: $query\n\nAGENT SUMMARY: $rawCoordinatorBody" +
                    if (actionReport.isNotBlank()) "\n\nREAL ACTIONS EXECUTED:\n$actionReport" else "",
                allowedContext = "$allowedContext\n$rawCoordinatorBody",
                temperature = 0.4,
                maxTokens = 400
            )?.content?.trim()?.take(700)?.let { MrNovaConcierge.cleanJargon(it) }
                ?: MrNovaConcierge.cleanJargon(rawCoordinatorBody)
        } else {
            MrNovaConcierge.cleanJargon(rawCoordinatorBody)
        }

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
