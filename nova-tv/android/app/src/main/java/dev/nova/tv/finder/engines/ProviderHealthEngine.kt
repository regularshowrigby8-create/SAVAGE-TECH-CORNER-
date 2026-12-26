package dev.nova.tv.finder.engines

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Engine 1 — Provider Health & Circuit Breaker Engine
 *
 * Inspired by `NuvioCS` ("Down" provider markers + Test status),
 * `live-sport-plugin` (Opossum circuit breakers + negative caching), and
 * `NuvioTV-Fork#155` (cached latency/health scoring).
 *
 * Pure Kotlin (no Android framework imports) so it runs identically in JVM
 * unit tests and on TV/Mobile devices.
 */
class ProviderHealthEngine(
    private val store: HealthStore = InMemoryHealthStore(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    enum class CircuitState { CLOSED, OPEN, HALF_OPEN }

    enum class FailureType {
        DNS_DEAD,
        TIMEOUT,
        HTTP_FORBIDDEN,
        HTTP_NOT_FOUND,
        HTTP_SERVER_ERROR,
        INVALID_MEDIA,
        OTHER
    }

    @Serializable
    data class Record(
        val id: String,
        val successes: Int = 0,
        val failures: Int = 0,
        val consecutiveFailures: Int = 0,
        val ewmaLatencyMs: Double = 0.0,
        val openUntilMs: Long = 0L,
        val lastSuccessMs: Long = 0L,
        val lastFailureMs: Long = 0L,
        val lastFailureReason: String = "",
        val lastFailureType: String = ""
    ) {
        fun score(nowMs: Long): Int {
            if (openUntilMs > nowMs) return 0
            val total = successes + failures
            // Unknown providers start at a neutral 55 so new sources get tried.
            if (total == 0) return 55
            val rate = successes.toDouble() / total.toDouble()
            val ratePts = (rate * 60.0).toInt()
            val latencyPts = when {
                ewmaLatencyMs <= 0.0 -> 15
                ewmaLatencyMs < 700.0 -> 30
                ewmaLatencyMs < 1_500.0 -> 24
                ewmaLatencyMs < 3_000.0 -> 16
                ewmaLatencyMs < 8_000.0 -> 8
                else -> 2
            }
            val recencyPts = if (lastSuccessMs > 0 && nowMs - lastSuccessMs < 24 * 60 * 60 * 1000L) 10 else 0
            val penalty = (consecutiveFailures * 12).coerceAtMost(45)
            return (ratePts + latencyPts + recencyPts - penalty).coerceIn(1, 100)
        }
    }

    interface HealthStore {
        fun load(): Map<String, Record>
        fun save(records: Map<String, Record>)
    }

    class InMemoryHealthStore : HealthStore {
        private var data: Map<String, Record> = emptyMap()
        override fun load(): Map<String, Record> = data
        override fun save(records: Map<String, Record>) {
            data = records.toMap()
        }
    }

    class FileHealthStore(private val file: File) : HealthStore {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        override fun load(): Map<String, Record> = runCatching {
            if (!file.exists()) return emptyMap()
            json.decodeFromString<Map<String, Record>>(file.readText(Charsets.UTF_8))
        }.getOrDefault(emptyMap())

        override fun save(records: Map<String, Record>) {
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(json.encodeToString(records), Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(json.encodeToString(records), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    private val records = ConcurrentHashMap<String, Record>().apply {
        putAll(store.load())
    }

    @Volatile private var lastPersistMs: Long = 0L

    fun state(providerId: String): CircuitState {
        val rec = records[providerId] ?: return CircuitState.CLOSED
        val now = clock()
        return when {
            rec.openUntilMs > now -> CircuitState.OPEN
            rec.consecutiveFailures > 0 && rec.openUntilMs > 0L -> CircuitState.HALF_OPEN
            else -> CircuitState.CLOSED
        }
    }

    fun isOpen(providerId: String): Boolean = state(providerId) == CircuitState.OPEN

    fun score(providerId: String): Int =
        (records[providerId] ?: Record(providerId)).score(clock())

    /**
     * Reliability in `0.05..1.0` with a 14-day half-life: old evidence decays
     * smoothly toward `0.5` so one bad week never permanently bans a host.
     */
    fun reliability(providerId: String, nowMs: Long = clock()): Double {
        val rec = records[providerId] ?: return 0.5
        val total = rec.successes + rec.failures
        if (total == 0) return 0.5
        val raw = rec.successes.toDouble() / total.toDouble()
        val lastEvent = maxOf(rec.lastSuccessMs, rec.lastFailureMs)
        val ageDays = (nowMs - lastEvent).coerceAtLeast(0L) / 86_400_000.0
        val decay = Math.pow(0.5, ageDays / 14.0)
        return (raw * decay + 0.5 * (1.0 - decay)).coerceIn(0.05, 1.0)
    }

    fun ewmaLatencyMs(providerId: String): Double =
        records[providerId]?.ewmaLatencyMs ?: 0.0

    fun snapshot(): Map<String, Record> = records.toMap()

    fun recordSuccess(providerId: String, latencyMs: Long) {
        if (providerId.isBlank()) return
        val now = clock()
        val safeLatency = latencyMs.coerceAtLeast(1L).toDouble()
        records.compute(providerId) { _, prev ->
            val p = prev ?: Record(providerId)
            val nextLatency = if (p.ewmaLatencyMs <= 0.0) {
                safeLatency
            } else {
                p.ewmaLatencyMs * 0.65 + safeLatency * 0.35
            }
            p.copy(
                successes = p.successes + 1,
                consecutiveFailures = 0,
                ewmaLatencyMs = nextLatency,
                openUntilMs = 0L,
                lastSuccessMs = now,
                lastFailureReason = "",
                lastFailureType = ""
            )
        }
        persist(force = false)
    }

    fun recordFailure(providerId: String, type: FailureType, reason: String) {
        if (providerId.isBlank()) return
        val now = clock()
        records.compute(providerId) { _, prev ->
            val p = prev ?: Record(providerId)
            val streak = p.consecutiveFailures + 1
            val cooldownMs = when (type) {
                // Only DNS-dead domains (vidspark.to, net27.cc) open immediately.
                FailureType.DNS_DEAD -> DNS_COOLDOWN_MS
                // A 404 is title-specific (handled per-title by TitleStreamCacheEngine),
                // never kill a working provider globally for missing one show.
                FailureType.HTTP_NOT_FOUND -> 0L
                // A 403 may be a single bad CDN token (e.g. VidLink); only back off
                // briefly after a long streak.
                FailureType.HTTP_FORBIDDEN -> if (streak >= 5) SHORT_COOLDOWN_MS else 0L
                // Transient mobile timeouts / 5xx / bad responses require 4 consecutive
                // failures before a short 60s backoff so healthy providers stay live.
                FailureType.TIMEOUT, FailureType.HTTP_SERVER_ERROR, FailureType.INVALID_MEDIA ->
                    if (streak >= 4) SHORT_COOLDOWN_MS else 0L
                FailureType.OTHER -> if (streak >= 5) SHORT_COOLDOWN_MS else 0L
            }
            val openUntil = if (cooldownMs > 0L) now + cooldownMs else p.openUntilMs
            p.copy(
                failures = p.failures + 1,
                consecutiveFailures = streak,
                openUntilMs = openUntil,
                lastFailureMs = now,
                lastFailureReason = reason.take(180),
                lastFailureType = type.name
            )
        }
        persist(force = type == FailureType.DNS_DEAD)
    }

    fun classifyError(error: Throwable?, httpStatus: Int? = null): FailureType {
        val msg = (error?.message ?: "").lowercase()
        val cls = error?.javaClass?.simpleName?.lowercase().orEmpty()
        return when {
            httpStatus == 404 || httpStatus == 410 -> FailureType.HTTP_NOT_FOUND
            httpStatus == 403 || httpStatus == 401 -> FailureType.HTTP_FORBIDDEN
            httpStatus != null && httpStatus >= 500 -> FailureType.HTTP_SERVER_ERROR
            "unknownhost" in cls || "unable to resolve host" in msg -> FailureType.DNS_DEAD
            "timeout" in cls || "timed out" in msg -> FailureType.TIMEOUT
            "http 403" in msg || "response code: 403" in msg -> FailureType.HTTP_FORBIDDEN
            "http 404" in msg || "response code: 404" in msg -> FailureType.HTTP_NOT_FOUND
            "html" in msg || "not media" in msg || "container" in msg -> FailureType.INVALID_MEDIA
            else -> FailureType.OTHER
        }
    }

    fun flush() = persist(force = true)

    fun reset() {
        records.clear()
        store.save(emptyMap())
    }

    private fun persist(force: Boolean) {
        val now = clock()
        if (!force && now - lastPersistMs < PERSIST_THROTTLE_MS) return
        lastPersistMs = now
        store.save(records.toMap())
    }

    companion object {
        const val SHORT_COOLDOWN_MS = 60L * 1000L
        const val DEFAULT_COOLDOWN_MS = 2L * 60 * 1000L
        const val DNS_COOLDOWN_MS = 15L * 60 * 1000L
        const val DEAD_COOLDOWN_MS = 30L * 60 * 1000L
        private const val PERSIST_THROTTLE_MS = 2_000L
    }
}
