package dev.nova.tv.assistant

import kotlinx.serialization.Serializable

/**
 * Core contracts for Mr. Nova's 7-agent Orchestrator system.
 *
 * Strict invariants:
 *  - Free-only ($0): zero paid fallback, zero top-ups, zero trial credits.
 *  - Direct-server-only: NO addons, NO torrents, NO magnets, NO debrid.
 *  - All 7 agents speak through typed [AgentEnvelope] messages routed by the Orchestrator.
 *  - Zero upstream provider API keys ever ship in the APK.
 */
object MrNovaConfig {
    /** Live Supabase Edge Function gateway deployed in project wqofotkiajukweuxbamq (eu-west-1). */
    const val GATEWAY_BASE_URL: String = "https://wqofotkiajukweuxbamq.supabase.co/functions/v1/mr-nova-gateway"
    /** Public APK-safe Supabase publishable key (sent on apikey header; zero upstream secrets). */
    const val PUBLISHABLE_KEY: String = "sb_publishable_9yTjUIwE9fXsUumCez8BLg_dRz_M0I8"
    const val DEVICE_HEADER: String = "X-Mr-Nova-Device"
    const val DAILY_QUOTA_FALLBACK: Int = 40
    const val MAX_HISTORY_TURNS: Int = 40
    const val MAX_MAILBOX_MESSAGES: Int = 80
}

enum class MrNovaConnectionState {
    CHECKING,
    LIVE_SUPABASE,
    KEYLESS_ONLINE,
    LOCAL_ONLY,
    OFFLINE
}

enum class AgentId(
    val wireId: String,
    val displayName: String,
    val shortBadge: String,
    val roleSummary: String,
    val accentHex: Long
) {
    ORACLE(
        wireId = "oracle",
        displayName = "Oracle",
        shortBadge = "ORA",
        roleSummary = "Intent & App Atlas guide",
        accentHex = 0xFF38BDF8
    ),
    SENTINEL(
        wireId = "sentinel",
        displayName = "Sentinel",
        shortBadge = "SNT",
        roleSummary = "Telemetry & anomaly watcher",
        accentHex = 0xFF22D3EE
    ),
    MECHANIC(
        wireId = "mechanic",
        displayName = "Mechanic",
        shortBadge = "MCH",
        roleSummary = "Diagnosis & safe repair proposer",
        accentHex = 0xFF818CF8
    ),
    EVIDENCE_CRITIC(
        wireId = "evidence_critic",
        displayName = "Evidence Critic",
        shortBadge = "EVD",
        roleSummary = "Truth & hallucination verifier",
        accentHex = 0xFF34D399
    ),
    STRUCTURAL_GUARDIAN(
        wireId = "structural_guardian",
        displayName = "Structural Guardian",
        shortBadge = "GRD",
        roleSummary = "Safety, policy & architecture gate",
        accentHex = 0xFFFBBF24
    ),
    SPECIALIST(
        wireId = "specialist",
        displayName = "Specialist",
        shortBadge = "SPC",
        roleSummary = "Hard-task & Forge Mesh analyst",
        accentHex = 0xFFC084FC
    ),
    COORDINATOR(
        wireId = "coordinator",
        displayName = "Coordinator",
        shortBadge = "CRD",
        roleSummary = "Unified Mr. Nova voice",
        accentHex = 0xFF00E5FF
    );

    companion object {
        fun fromWireId(id: String): AgentId =
            entries.firstOrNull { it.wireId.equals(id.trim(), ignoreCase = true) } ?: COORDINATOR
    }
}

enum class ChangeZone { GREEN, AMBER, RED, BLACK }

enum class PermissionLevel { L0, L1, L2, L3, L4, L5 }

@Serializable
data class AgentEnvelope(
    val round: Int = 1,
    val fromAgent: String,
    val toAgent: String = "orchestrator",
    val kind: String = "status",
    val modelUsed: String = "local-deterministic",
    val routeId: String? = null,
    val confidence: Double = 0.8,
    val body: String,
    val evidenceRefs: List<String> = emptyList(),
    val timestampMs: Long = System.currentTimeMillis()
) {
    val agent: AgentId get() = AgentId.fromWireId(fromAgent)
}

data class QuotaSnapshot(
    val used: Int = 0,
    val remaining: Int = MrNovaConfig.DAILY_QUOTA_FALLBACK,
    val dailyLimit: Int = MrNovaConfig.DAILY_QUOTA_FALLBACK,
    val cacheHits: Int = 0
)

data class GatewayHealth(
    val online: Boolean = false,
    val mode: String = "local",
    val configuredProviders: List<String> = emptyList(),
    val configuredModels: List<String> = emptyList(),
    val totalFreeRoutes: Int = 0,
    val agents: Int = 7,
    val serverTime: String = ""
)

data class MrNovaDeviceCredentials(
    val deviceId: String,
    val deviceToken: String,
    val dailyLimit: Int = MrNovaConfig.DAILY_QUOTA_FALLBACK
)

data class MrNovaTurnResult(
    val taskId: String? = null,
    val mode: String = "deterministic_fallback",
    val verified: Boolean = true,
    val blocked: Boolean = false,
    val cacheHit: Boolean = false,
    val quotaExhausted: Boolean = false,
    val configuredProviders: List<String> = emptyList(),
    val finalSummary: String,
    val messages: List<AgentEnvelope>,
    val quota: QuotaSnapshot? = null
)

data class MrNovaChatEntry(
    val id: String,
    val speaker: String,
    val text: String,
    val isUser: Boolean,
    val modeLabel: String = "",
    val agentEnvelopes: List<AgentEnvelope> = emptyList(),
    val blocked: Boolean = false
)
