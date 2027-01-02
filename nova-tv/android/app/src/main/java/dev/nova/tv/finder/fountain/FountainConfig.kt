package dev.nova.tv.finder.fountain

import dev.nova.tv.data.model.Stream
import kotlin.math.ceil
import kotlin.math.ln

/**
 * Fountain sizing (`nova-source-fountain.md`).
 *
 * The bet: most providers do not carry a given title, so "try six and stop"
 * answers nothing. If a provider carries the title with probability `p`, the
 * trials needed for a 95% chance of at least one hit are 149 at p=2%, 299 at
 * p=1%, 598 at p=0.5%. The unit of work is therefore hundreds to thousands of
 * *cheap* checks, spread across families — providers inside one family are
 * correlated, so the target counts distinct families, not raw rows.
 */
object FountainConfig {
    /** Unique streams in the detail reservoir before trickle mode. */
    const val TARGET_STREAMS = 36

    /** …or this many distinct families, whichever comes first. */
    const val TARGET_FAMILIES = 18

    /** Trickle ceiling while the viewer is watching. */
    const val TRICKLE_TARGET_STREAMS = 72

    /** Hard stop on checks per title session. */
    const val MAX_CHECKED = 6_000
    const val MAX_WAVES = 60

    /** Detail reservoir cap; the sheet's own MAX_SHOWN still governs display. */
    const val RESERVOIR_CAP = 1_200

    /** Untried sources admitted to the player queue; the rest wait in pending. */
    const val PLAYER_BENCH = 40
    const val PLAYER_PENDING_CAP = 600

    const val DETAIL_CONCURRENCY = 64
    const val BUFFERING_CONCURRENCY = 8
    const val PLAYING_CONCURRENCY = 32
    const val STRAINED_CONCURRENCY = 4
    const val FAILOVER_CONCURRENCY = 64

    const val TRICKLE_EVERY_MS = 20_000L
    const val EMIT_COALESCE_MS = 250L
    const val EMIT_COALESCE_COUNT = 8

    /** Growing wave sizes: cheap certainty first, then volume. */
    fun waveSize(wave: Int): Int = when (wave) {
        0 -> 48
        1 -> 96
        2 -> 192
        else -> 384
    }

    /** Trials for a 95% chance of at least one hit at hit-rate [p]. */
    fun trialsFor95(p: Double): Int =
        if (p <= 0.0) Int.MAX_VALUE else ceil(ln(0.05) / ln(1.0 - p)).toInt()
}

/**
 * One gate across every lane. The concurrency is a *phase*, not a constant:
 * play tap drops it to [FountainPhase.BUFFERING] without cancelling anything
 * already in flight, and it opens again to 32 (or 64 on failover) once a frame
 * is up. This is the seam that lets the resolve stop being killed at the tap —
 * the trace's "play tap cancelled N in-flight resolutions" was inflow stopping
 * exactly when failover depth started to matter.
 */
enum class FountainPhase(val concurrency: Int) {
    DETAIL(FountainConfig.DETAIL_CONCURRENCY),
    BUFFERING(FountainConfig.BUFFERING_CONCURRENCY),
    PLAYING(FountainConfig.PLAYING_CONCURRENCY),
    STRAINED(FountainConfig.STRAINED_CONCURRENCY),
    FAILOVER(FountainConfig.FAILOVER_CONCURRENCY)
}

/**
 * Per-session record of who was actually **checked**.
 *
 * The old lanes excluded everyone *queued*: `alreadyQueuedIds` marked all 10,000
 * provider ids as tried, so anything not reached inside the 22 s hard cap was
 * blacklisted forever. Queued was treated as tried. Only completed checks land
 * here, so an unchecked provider comes first next wave.
 */
class FountainLedger {
    private val lock = Any()
    private val tried = HashSet<String>()
    private var found = 0
    private var absent = 0
    private var failed = 0

    /** True if this provider had not been checked yet in this session. */
    fun markChecked(providerId: String): Boolean = synchronized(lock) {
        if (providerId.isBlank()) false else tried.add(providerId)
    }

    fun isChecked(providerId: String): Boolean = synchronized(lock) { providerId in tried }
    fun triedIds(): Set<String> = synchronized(lock) { tried.toSet() }
    val checkedCount: Int get() = synchronized(lock) { tried.size }

    fun recordFound() = synchronized(lock) { found++ }
    fun recordAbsent() = synchronized(lock) { absent++ }
    fun recordFailed() = synchronized(lock) { failed++ }

    data class Stats(val checked: Int, val found: Int, val absent: Int, val failed: Int) {
        val hitRate: Double get() = if (checked == 0) 0.0 else found.toDouble() / checked
        val line: String
            get() = "checked=$checked found=$found absent=$absent failed=$failed " +
                "hitRate=" + "%.1f".format(hitRate * 100) + "%"
    }

    fun stats(): Stats = synchronized(lock) { Stats(tried.size, found, absent, failed) }
}

/** Family identity for diversity counting/admission: bingeGroup, else the source name. */
fun Stream.fountainFamily(): String =
    behaviorHints?.bingeGroup?.takeIf { it.isNotBlank() }
        ?: sourceName.ifBlank { name.orEmpty() }.lowercase()

/**
 * Picks up to [max] streams round-robin across families, so a bench of 40 is 40
 * independent chances, not 40 mirrors of one CDN.
 */
fun admitDiverse(candidates: List<Stream>, max: Int): List<Stream> {
    if (max <= 0 || candidates.isEmpty()) return emptyList()
    val byFamily = LinkedHashMap<String, ArrayDeque<Stream>>()
    for (s in candidates) byFamily.getOrPut(s.fountainFamily()) { ArrayDeque() }.addLast(s)
    val out = ArrayList<Stream>(minOf(max, candidates.size))
    while (out.size < max) {
        var progressed = false
        for (queue in byFamily.values) {
            if (out.size >= max) break
            val next = queue.removeFirstOrNull() ?: continue
            out += next
            progressed = true
        }
        if (!progressed) break
    }
    return out
}
