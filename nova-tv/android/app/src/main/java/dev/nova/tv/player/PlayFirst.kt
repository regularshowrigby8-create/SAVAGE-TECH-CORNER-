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
    /** Invariant: hard cap on the candidate queue (seed, lane, player, fill). */
    const val MAX_CANDIDATES = 6
    /** Concurrent extractions in the single lane (harness: 6..8). */
    const val CONCURRENCY = 6
    /** Upper bound on extraction attempts across refill waves in the lane. */
    const val MAX_LANE_ATTEMPTS = 18
    /**
     * Fast/slow lane split. A direct/JSON/API extraction answers in
     * milliseconds; a WebView sniff needs its own browser, its own 12 s
     * timeout and often 30 s of blocked navigations. Sharing one gate meant a
     * single sniff starved five API slots and the queue advanced a wave every
     * ~5.4 s. Fast workers only ever take fast providers, so a slow resolver
     * can never occupy a fast slot.
     */
    const val FAST_WORKERS = 4
    /**
     * Diverse candidates that end the *foreground* resolve. The lane keeps
     * filling afterwards (bench work), but the detail screen stops waiting on
     * the slowest WebView the moment a playable queue exists.
     */
    const val FOREGROUND_TARGET = 3
    /**
     * Idle verifier bounds (separate producer, separate budget): how many
     * candidates are proven down to a media segment while the detail screen is
     * open, and how long each may take before it is left unproven.
     */
    const val PREVERIFY_LIMIT = 3
    const val PREVERIFY_BUDGET_MS = 8_000L
    const val SLOW_WORKERS = 2
    /** Per-attempt wall clock, so one hung extraction cannot block its lane. */
    /**
     * 6 s cut VidLink off mid-fallback (its JSON API answers 4 bytes, then the
     * extractor needs a WebView hop) while it later resolved in 3.07 s on a
     * clean run; 9 s still fits two full waves inside the 12 s fallback.
     */
    const val FAST_ATTEMPT_MS = 9_000L
    const val SLOW_ATTEMPT_MS = 12_000L
    /** Quiet, post-first-frame background fill (never exceeds MAX_CANDIDATES total). */
    const val MAX_BACKGROUND_FILL = MAX_CANDIDATES
    const val BACKGROUND_CONCURRENCY = 3
    /**
     * Safety net only: if the single lane has produced NOTHING at all after
     * this long, start the legacy sweep. A play-first resolve that completes
     * with zero candidates falls back immediately (no timer wait).
     * Kept well above normal extractor latency so the legacy burst never
     * overlaps an in-flight play-first attempt.
     */
    const val FALLBACK_AFTER_MS = 12_000L

    /**
     * Host-side grace before the WebView embed fallback: join the recovery
     * producer (failure fill, then legacy escalation) instead of guessing a
     * fixed delay. Counted from failure publication and spent *inside* the
     * §49 45 s budget, never added after it.
     */
    const val FAILURE_FILL_JOIN_MS = 20_000L

    /**
     * Failure-fill ordering for one provider family.
     *
     * [failed] is the session's whole-family exclusion list: a family that
     * produced no frame is not bought again, no matter which mirror mints the
     * URL (Vidzee's DCloud/Tik/V4/V6 are one family in the registry). [queued]
     * families are not removed — mirrors stay in the pool — they are only
     * scheduled behind families the queue has not represented yet, so a slot is
     * never left empty while a distinct provider is still available.
     */
    fun <T> familyOrdered(
        items: List<T>,
        family: (T) -> String,
        queued: Set<String>,
        failed: Set<String>
    ): List<T> {
        val kept = if (failed.isEmpty()) items else items.filter { family(it) !in failed }
        if (queued.isEmpty()) return kept
        return kept.filter { family(it) !in queued } + kept.filter { family(it) in queued }
    }

    /** Take at most [cap] items — used at every queue boundary. */
    fun <T> capQueue(items: List<T>, cap: Int = MAX_CANDIDATES): List<T> =
        if (cap >= items.size) items else items.take(cap.coerceAtLeast(0))

    /**
     * Append distinct new items without letting the queue exceed [cap].
     * Keying by [key] (URL for streams) also prevents duplicates from eating
     * slots before dedupe.
     */
    fun <T> appendCapped(
        current: List<T>,
        incoming: List<T>,
        key: (T) -> String?,
        cap: Int = MAX_CANDIDATES
    ): List<T> {
        val out = current.toMutableList()
        val known = current.mapNotNull(key).toHashSet()
        for (item in incoming) {
            if (out.size >= cap) break
            val k = key(item) ?: continue
            if (known.add(k)) out += item
        }
        return out
    }
}

/**
 * Four-timestamp + request-count instrumentation from the stripped harness:
 * `open`, `candidate`, `tap`, `firstFrame`, plus `requests` per resolve.
 *
 * [countHttp] is toggled only while the play-first lane is running and
 * [addHttpRequest] is called by the tagged scraper interceptor in [dev.nova.tv.data.remote.HttpClient],
 * so the number is actual HTTP requests (including retries/redirects), not
 * extraction attempts and not ExoPlayer media segment traffic.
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

    /** Request tag attached to scraper calls so playback traffic is never counted. */
    const val HTTP_TAG = "nova-play-first-count"

    /** True only while a play-first resolve or fill is in flight. */
    @Volatile var countHttp: Boolean = false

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

    /**
     * Detail screen opened OR episode changed: resets all four timestamps and
     * counters via CAS so a new episode never inherits the previous one's.
     */
    fun onDetailOpen(playFirst: Boolean) {
        openedAt.set(now())
        candidateAt.set(-1L)
        tapAt.set(-1L)
        firstFrameAt.set(-1L)
        requests.set(0)
        candidates.set(0)
        failovers.set(0)
        countHttp = false
        mode = if (playFirst) "play-first" else "legacy"
        publish("open")
    }

    /**
     * A resolve leg started. Never resets counters — a metadata re-resolve or
     * legacy fallback must keep the original open timestamp and request total
     * so the on-screen numbers stay comparable to the harness.
     */
    fun onResolveStart(playFirst: Boolean, backgroundFill: Boolean = false) {
        mode = if (playFirst) "play-first" else "legacy"
        publish("resolve start${if (backgroundFill) " (background fill)" else ""}")
    }

    /** Called by the tagged scraper interceptor for every actual HTTP request. */
    fun addHttpRequest() {
        requests.incrementAndGet()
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

    /**
     * A source was dropped on the shared probe verdict instead of waiting out
     * [NovaPlayer.STARTUP_TIMEOUT_MS]. Counted as a failover because that is
     * what it saves: the trace that motivated this spent 46.3 s and 4 failovers
     * on sources whose probe had already answered `ok=false` in under a second.
     */
    fun onProbeDead() {
        failovers.incrementAndGet()
        DiagTrace.log("PLAYFIRST", "probe-dead failover " + snapshot().logLine())
        publish("probe-dead")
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
        countHttp = false
        _line.value = ""
    }

    private fun publish(event: String) {
        val line = snapshot().logLine()
        DiagTrace.log("PLAYFIRST", "$event $line")
        _line.value = snapshot().screenLine()
    }
}

/**
 * Why the automatic failover ladder stopped (§49 vs. true exhaustion).
 *
 * The player used to conflate three different states behind one `_failure`
 * value, so "the source is locked", "the budget ran out" and "every queued
 * source failed" all looked like exhaustion. Only the last one may start a
 * recovery producer: a locked source is the viewer's choice, and a spent §49
 * budget is the documented stop rule ("pick another source"), not a reason to
 * quietly keep extracting in the background.
 */
enum class ExhaustionKind {
    /** Viewer locked this source; never produce, never embed. */
    LOCKED,
    /** Untried sources remain but the §49 count/time budget stopped the walk. */
    AUTO_BUDGET,
    /** Every queued source was tried and none is left. */
    QUEUE_EMPTY
}

internal fun classifyExhaustion(locked: Boolean, next: Int): ExhaustionKind = when {
    locked -> ExhaustionKind.LOCKED
    next < 0 -> ExhaustionKind.QUEUE_EMPTY
    else -> ExhaustionKind.AUTO_BUDGET
}

/**
 * Recovery producer eligibility: true exhaustion, before the first frame
 * (after it, the quiet background fill owns the job), once per session, and
 * only when a producer is actually wired.
 */
internal fun producerEligible(
    kind: ExhaustionKind,
    firstFrameReported: Boolean,
    alreadyNotified: Boolean,
    hasProducer: Boolean
): Boolean = kind == ExhaustionKind.QUEUE_EMPTY &&
    !firstFrameReported &&
    !alreadyNotified &&
    hasProducer

/**
 * WebView embed fallback candidate, from stream identity — never from headers.
 *
 * The old rule matched a `Referer` header or a provider-name substring in the
 * URL, which launched the VidRock *documentation* page in the embed WebView on
 * the From trace. A stream is an embed candidate only when the queue itself
 * says so: an unchecked native-server entry (its URL is still the embed page)
 * or an intact `webpage:` stream.
 */
internal fun embedCandidate(
    pool: List<dev.nova.tv.data.model.Stream>,
    triedIndices: Set<Int>,
    queue: List<dev.nova.tv.data.model.Stream>
): dev.nova.tv.data.model.Stream? {
    val eligible = pool.filter { stream ->
        val url = stream.url.orEmpty()
        url.startsWith("https://") &&
            (stream.isNativeServerEntry ||
                stream.behaviorHints?.bingeGroup?.startsWith("webpage:") == true)
    }
    if (eligible.isEmpty()) return null
    // An embed candidate is untried-first: a stream already tried by ExoPlayer
    // is still a valid WebView candidate (different mechanism), but prefer one
    // the viewer has not been shown failing yet.
    val triedUrls = triedIndices.mapNotNull { queue.getOrNull(it)?.url }.toHashSet()
    val untried = eligible.firstOrNull { stream ->
        val url = stream.url.orEmpty()
        url.isNotEmpty() && url !in triedUrls
    }
    return untried ?: eligible.first()
}

/**
 * The probe's verdict, made useful to the player.
 *
 * The From trace proved the two halves disagreed: every source logged
 * `PROBE ... -> ok=false status=0` within a second, and playback still sat on
 * the 8 s startup timeout and then reported `timeout` — five sources, 46.3 s,
 * zero first frames. A definitive answer means the host said no (4xx/5xx), or
 * answered 200 with something that is not media, or refused/could-not-resolve
 * so fast that no timeout was involved. Everything else (a slow read, a 4 s
 * probe timeout, a redirect chain still working) stays inconclusive: only the
 * player may judge those, because the provider minted the URL for this title.
 */
internal fun definitivelyDead(result: ProbeResult, probeTookMs: Long): Boolean = when {
    result.ok -> false
    result.status in 400..599 -> true
    // Answered 2xx but the body was an HTML page / JSON blob, not a manifest.
    result.status in 200..299 -> true
    // status == 0: no HTTP answer at all. A connect/DNS/refused failure
    // returns in milliseconds; a read timeout burns the whole probe budget, so
    // only the fast case is definitive.
    result.status == 0 -> probeTookMs < CONNECT_DEATH_MS
    else -> false
}

/** A `status = 0` probe faster than this never waited on a socket read. */
internal const val CONNECT_DEATH_MS = 1_500L
