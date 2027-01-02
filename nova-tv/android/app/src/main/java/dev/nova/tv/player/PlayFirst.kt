package dev.nova.tv.player

import dev.nova.tv.data.repo.DiagTrace
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounds copied from the Nova Stripped play-first harness.
 *
 * The full sweep (192 race workers, 100 probes, site search, addon lane and
 * background harvesters) proved completeness, not time-to-first-frame. This
 * lane deliberately caps work to [MAX_CANDIDATES] candidates at
 * [CONCURRENCY] workers, never probes or deep-validates before play, and
 * cancels resolve as soon as playback starts.
 */
object PlayFirstConfig {
    /** Maximum candidates handed to the player, best past health first. */
    const val MAX_CANDIDATES = 6
    /** Concurrent extractions in the single lane (harness: 6..8). */
    const val CONCURRENCY = 6
    /** Quiet, post-first-frame background fill, capped to the same depth. */
    const val MAX_BACKGROUND_FILL = 6
    const val BACKGROUND_CONCURRENCY = 3
    /**
     * Safety net only: if the single lane has produced NOTHING at all after
     * this long, start the legacy sweep. A play-first resolve that completes
     * with zero candidates falls back immediately (no timer wait).
     * Kept well above normal extractor latency so the legacy burst never
     * overlaps an in-flight play-first attempt.
     */
    const val FALLBACK_AFTER_MS = 12_000L
}

/**
 * Four-timestamp + request-count instrumentation from the stripped harness:
 * `open`, `candidate`, `tap`, `firstFrame`, plus `requests` per resolve.
 *
 * Logged to [DiagTrace] under the PLAYFIRST tag and exposed on screen for A/B
 * comparison against the legacy full sweep on the same title and network.
 */
object PlayFirstMetrics {

    data class Snapshot(
        val mode: String = "off",
        val candidateMs: Long? = null,
        val tapMs: Long? = null,
        val firstFrameMs: Long? = null,
        val requests: Int = 0,
        val candidates: Int = 0,
        val failovers: Int = 0
    ) {
        fun screenLine(): String = buildString {
            append("Play-first")
            if (mode == "legacy") append(" (legacy fallback)")
            append(" · open 0")
            candidateMs?.let { append(" · candidate ${formatMs(it)}") }
            tapMs?.let { append(" · tap ${formatMs(it)}") }
            firstFrameMs?.let { append(" · firstFrame ${formatMs(it)}") }
            append(" · $requests req")
        }

        fun logLine(): String = buildString {
            append("mode=$mode")
            append(" open=0ms")
            append(" candidate=").append(candidateMs?.let { "${it}ms" } ?: "-")
            append(" tap=").append(tapMs?.let { "${it}ms" } ?: "-")
            append(" firstFrame=").append(firstFrameMs?.let { "${it}ms" } ?: "-")
            append(" requests=$requests candidates=$candidates failovers=$failovers")
        }

        private fun formatMs(ms: Long): String =
            if (ms >= 1_000L) "${ms / 1_000}.${(ms % 1_000) / 100}s" else "${ms}ms"
    }

    private val openedAt = AtomicLong(-1L)
    private val candidateAt = AtomicLong(-1L)
    private val tapAt = AtomicLong(-1L)
    private val firstFrameAt = AtomicLong(-1L)
    private val requests = AtomicInteger(0)
    private val candidates = AtomicInteger(0)
    private val failovers = AtomicInteger(0)
    @Volatile private var mode: String = "play-first"

    private val _line = MutableStateFlow("")
    val line: StateFlow<String> = _line.asStateFlow()

    private fun now(): Long = System.nanoTime() / 1_000_000L

    /** Detail screen opened (or episode changed): resets all four timestamps. */
    fun onDetailOpen(playFirst: Boolean) {
        openedAt.set(now())
        candidateAt.set(-1L)
        tapAt.set(-1L)
        firstFrameAt.set(-1L)
        requests.set(0)
        candidates.set(0)
        failovers.set(0)
        mode = if (playFirst) "play-first" else "legacy"
        publish("open")
    }

    /**
     * A resolve leg started. In play-first mode the request counter resets so
     * the number reported is for the resolve that actually fed this playback.
     */
    fun onResolveStart(playFirst: Boolean, backgroundFill: Boolean = false) {
        mode = if (playFirst) "play-first" else "legacy"
        if (!backgroundFill) {
            requests.set(0)
            candidates.set(0)
        }
        publish("resolve start")
    }

    /** Called once per network extraction attempt in the play-first lane. */
    fun addRequests(count: Int = 1) {
        if (count > 0) requests.addAndGet(count)
    }

    /** First candidate became available to the UI / player. */
    fun onFirstCandidate(count: Int) {
        candidates.set(count)
        val start = openedAt.get()
        if (start >= 0L && candidateAt.compareAndSet(-1L, (now() - start).coerceAtLeast(0L))) {
            publish("candidate")
        }
    }

    /** Play tapped — resolve is expected to be cancelled at this instant. */
    fun onPlayTap() {
        val start = openedAt.get()
        if (start >= 0L && tapAt.compareAndSet(-1L, (now() - start).coerceAtLeast(0L))) {
            publish("tap")
        }
    }

    /** ExoPlayer rendered its first frame for this playback. */
    fun onFirstFrame() {
        val start = openedAt.get()
        if (start >= 0L && firstFrameAt.compareAndSet(-1L, (now() - start).coerceAtLeast(0L))) {
            publish("firstFrame")
        }
    }

    /** Player error moved playback to the next queued candidate. */
    fun onFailover(index: Int, errorCode: Int) {
        failovers.incrementAndGet()
        DiagTrace.log("PLAYFIRST", "failover index=$index code=$errorCode " + snapshot().logLine())
        publish("failover")
    }

    fun snapshot(): Snapshot = Snapshot(
        mode = mode,
        candidateMs = candidateAt.get().takeIf { it >= 0L },
        tapMs = tapAt.get().takeIf { it >= 0L },
        firstFrameMs = firstFrameAt.get().takeIf { it >= 0L },
        requests = requests.get(),
        candidates = candidates.get(),
        failovers = failovers.get()
    )

    fun clear() {
        openedAt.set(-1L)
        _line.value = ""
    }

    private fun publish(event: String) {
        val line = snapshot().logLine()
        DiagTrace.log("PLAYFIRST", "$event $line")
        _line.value = snapshot().screenLine()
    }
}
