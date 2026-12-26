package dev.nova.tv.assistant

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * HTTP client for the live Supabase Edge Function `mr-nova-gateway`.
 * Zero upstream provider keys exist in this client — only the device's own
 * auto-generated `X-Mr-Nova-Device` token.
 */
class MrNovaGatewayClient(
    baseClient: OkHttpClient,
    private val baseUrl: String = MrNovaConfig.GATEWAY_BASE_URL,
    private val logger: (String) -> Unit = {}
) {
    @Volatile
    var lastError: String? = null
        private set

    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    @Serializable
    private data class HealthWire(
        val ok: Boolean = false,
        val mode: String = "deterministic_fallback",
        @SerialName("configured_providers") val configuredProviders: List<String> = emptyList(),
        @SerialName("configured_models") val configuredModels: List<String> = emptyList(),
        @SerialName("total_free_routes") val totalFreeRoutes: Int = 0,
        val agents: Int = 7,
        @SerialName("server_time") val serverTime: String = ""
    )

    @Serializable
    private data class RegisterReq(
        val platform: String,
        @SerialName("app_version") val appVersion: String
    )

    @Serializable
    private data class RegisterRes(
        val ok: Boolean = false,
        @SerialName("device_id") val deviceId: String = "",
        @SerialName("device_token") val deviceToken: String = "",
        @SerialName("daily_limit") val dailyLimit: Int = MrNovaConfig.DAILY_QUOTA_FALLBACK
    )

    @Serializable
    private data class PromptRow(
        @SerialName("agent_id") val agentId: String = "",
        @SerialName("system_prompt") val systemPrompt: String = ""
    )

    @Serializable
    private data class PromptsRes(
        val ok: Boolean = false,
        val prompts: List<PromptRow> = emptyList()
    )

    @Serializable
    private data class QuotaWire(
        val used: Int = 0,
        val remaining: Int = MrNovaConfig.DAILY_QUOTA_FALLBACK,
        @SerialName("daily_limit") val dailyLimit: Int = MrNovaConfig.DAILY_QUOTA_FALLBACK,
        @SerialName("cache_hits") val cacheHits: Int = 0
    )

    @Serializable
    private data class AskReq(
        val query: String,
        val telemetry: String,
        @SerialName("atlas_context") val atlasContext: String
    )

    @Serializable
    private data class MessageWire(
        val round: Int = 1,
        @SerialName("from_agent") val fromAgent: String = "coordinator",
        @SerialName("to_agent") val toAgent: String = "orchestrator",
        val kind: String = "status",
        @SerialName("model_used") val modelUsed: String = "local-deterministic",
        @SerialName("route_id") val routeId: String? = null,
        val confidence: Double = 0.8,
        val body: String = "",
        @SerialName("evidence_refs") val evidenceRefs: List<String> = emptyList()
    )

    @Serializable
    private data class AskRes(
        val ok: Boolean = false,
        @SerialName("task_id") val taskId: String? = null,
        val mode: String = "deterministic_fallback",
        val verified: Boolean = true,
        val blocked: Boolean = false,
        @SerialName("cache_hit") val cacheHit: Boolean = false,
        @SerialName("quota_exhausted") val quotaExhausted: Boolean = false,
        @SerialName("configured_providers") val configuredProviders: List<String> = emptyList(),
        @SerialName("final_summary") val finalSummary: String = "",
        val messages: List<MessageWire> = emptyList(),
        val quota: QuotaWire? = null
    )

    fun health(): GatewayHealth? = runCatching {
        val req = Request.Builder()
            .url("$baseUrl/health")
            .header("apikey", MrNovaConfig.PUBLISHABLE_KEY)
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                lastError = "health HTTP ${res.code}"
                logger("health failed HTTP ${res.code}")
                return null
            }
            val body = res.body?.string().orEmpty()
            val w = json.decodeFromString<HealthWire>(body)
            lastError = null
            logger("health ok mode=${w.mode} providers=${w.configuredProviders.size}")
            GatewayHealth(
                online = w.ok,
                mode = w.mode,
                configuredProviders = w.configuredProviders,
                configuredModels = w.configuredModels,
                totalFreeRoutes = w.totalFreeRoutes,
                agents = w.agents,
                serverTime = w.serverTime
            )
        }
    }.onFailure { err ->
        lastError = "${err.javaClass.simpleName}: ${err.message?.take(60) ?: "error"}"
        logger("health exception: $lastError")
    }.getOrNull()

    fun registerDevice(platform: String, appVersion: String): MrNovaDeviceCredentials? = runCatching {
        val payload = json.encodeToString(RegisterReq(platform, appVersion))
        val req = Request.Builder()
            .url("$baseUrl/register-device")
            .header("apikey", MrNovaConfig.PUBLISHABLE_KEY)
            .post(payload.toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                lastError = "register HTTP ${res.code}"
                logger("register-device failed HTTP ${res.code}")
                return null
            }
            val body = res.body?.string().orEmpty()
            val w = json.decodeFromString<RegisterRes>(body)
            if (!w.ok || w.deviceToken.isBlank() || w.deviceId.isBlank()) {
                lastError = "register invalid body"
                logger("register-device invalid body")
                return null
            }
            lastError = null
            logger("register-device ok id=${w.deviceId.take(8)}")
            MrNovaDeviceCredentials(
                deviceId = w.deviceId,
                deviceToken = w.deviceToken,
                dailyLimit = w.dailyLimit
            )
        }
    }.onFailure { err ->
        lastError = "${err.javaClass.simpleName}: ${err.message?.take(60) ?: "error"}"
        logger("register-device exception: $lastError")
    }.getOrNull()

    fun fetchPrompts(): Map<String, String> = runCatching {
        val req = Request.Builder()
            .url("$baseUrl/prompts")
            .header("apikey", MrNovaConfig.PUBLISHABLE_KEY)
            .get()
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return emptyMap()
            val body = res.body?.string().orEmpty()
            val w = json.decodeFromString<PromptsRes>(body)
            w.prompts.filter { it.agentId.isNotBlank() && it.systemPrompt.isNotBlank() }
                .associate { it.agentId to it.systemPrompt }
        }
    }.getOrDefault(emptyMap())

    @Serializable
    private data class ProposalReq(
        val title: String,
        val rationale: String,
        @SerialName("change_zone") val changeZone: String = "red",
        @SerialName("action_id") val actionId: String = "queue_source_patch",
        @SerialName("rollback_plan") val rollbackPlan: String = "Proposal-only; review and verify via CI."
    )

    @Serializable
    private data class ProposalRes(
        val ok: Boolean = false,
        @SerialName("proposal_id") val proposalId: String? = null
    )

    fun queueProposal(
        deviceToken: String,
        title: String,
        rationale: String,
        changeZone: String = "red",
        actionId: String = "queue_source_patch"
    ): String? = runCatching {
        val payload = json.encodeToString(
            ProposalReq(
                title = title.take(160),
                rationale = rationale.take(2000),
                changeZone = changeZone,
                actionId = actionId
            )
        )
        val req = Request.Builder()
            .url("$baseUrl/proposals")
            .header("apikey", MrNovaConfig.PUBLISHABLE_KEY)
            .header(MrNovaConfig.DEVICE_HEADER, deviceToken)
            .post(payload.toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return null
            val body = res.body?.string().orEmpty()
            json.decodeFromString<ProposalRes>(body).proposalId
        }
    }.getOrNull()

    fun ask(
        deviceToken: String,
        query: String,
        telemetry: String,
        atlasContext: String
    ): Pair<Int, MrNovaTurnResult?> {
        val payload = json.encodeToString(AskReq(query = query, telemetry = telemetry, atlasContext = atlasContext))
        val req = Request.Builder()
            .url("$baseUrl/ask")
            .header("apikey", MrNovaConfig.PUBLISHABLE_KEY)
            .header(MrNovaConfig.DEVICE_HEADER, deviceToken)
            .post(payload.toRequestBody(jsonMedia))
            .build()
        return runCatching {
            client.newCall(req).execute().use { res ->
                val code = res.code
                if (!res.isSuccessful) {
                    lastError = "ask HTTP $code"
                    logger("ask failed HTTP $code")
                    return code to null
                }
                val body = res.body?.string().orEmpty()
                val w = json.decodeFromString<AskRes>(body)
                if (!w.ok) {
                    lastError = "ask ok=false"
                    logger("ask ok=false")
                    return code to null
                }
                lastError = null
                logger("ask ok mode=${w.mode} providers=${w.configuredProviders.size} msgs=${w.messages.size}")
                val envelopes = w.messages.map { m ->
                    AgentEnvelope(
                        round = m.round,
                        fromAgent = m.fromAgent,
                        toAgent = m.toAgent,
                        kind = m.kind,
                        modelUsed = m.modelUsed,
                        routeId = m.routeId,
                        confidence = m.confidence,
                        body = m.body,
                        evidenceRefs = m.evidenceRefs
                    )
                }
                val quota = w.quota?.let {
                    QuotaSnapshot(
                        used = it.used,
                        remaining = it.remaining,
                        dailyLimit = it.dailyLimit,
                        cacheHits = it.cacheHits
                    )
                }
                code to MrNovaTurnResult(
                    taskId = w.taskId,
                    mode = w.mode,
                    verified = w.verified,
                    blocked = w.blocked,
                    cacheHit = w.cacheHit,
                    quotaExhausted = w.quotaExhausted,
                    configuredProviders = w.configuredProviders,
                    finalSummary = w.finalSummary,
                    messages = envelopes,
                    quota = quota
                )
            }
        }.getOrElse { err ->
            lastError = "${err.javaClass.simpleName}: ${err.message?.take(60) ?: "error"}"
            logger("ask exception: $lastError")
            -1 to null
        }
    }
}
