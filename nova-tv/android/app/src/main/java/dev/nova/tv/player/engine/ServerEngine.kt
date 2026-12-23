// Concepts adapted from ARVIO (https://github.com/ProdigyV21/ARVIO,
// Apache License 2.0). Nova additions are listed in
// nova-tv/android/THIRD_PARTY_NOTICES.md. Upstream references:
//   ui/screens/player/PlayerSourceDiscovery.kt
//     (eligiblePlayerAutoplayStreams / SequentialStreamCandidates:
//      candidate batches are accepted one at a time and judged on the
//      exact request identity, incl. headers)
//   ui/screens/details/AutoPlaySourcePlanner.kt
//     (per-title autoplay planning kept out of the player surface)
// Nova's ServerEngine is the playback-side home for server decisions:
// request-scoped health with decay, stall blame adjudication, the
// per-title source lock behind the keep-or-change prompt, known-bad
// pre-connect skipping, and per-host seekability memory for the
// skipping ladder. Pure decision logic only — no player or UI types —
// so every rule here is unit-testable without a device.
package dev.nova.tv.player.engine

import dev.nova.tv.data.model.Stream
import dev.nova.tv.player.HostHealth
import kotlin.math.pow

/**
 * Server-related playback handling for one player: health memory keyed
 * by exact request identity (URL + headers, via [playbackRequestIdentity]
 * from SourceFailoverPolicy), decaying over time so a recovered source
 * is trusted again; stall blame only when the measured link could have
 * carried the stream; a per-title lock; and seekability per host.
 *
 * Host-level reputation across titles stays in HostHealth (the ranker
 * reads it); this engine answers the in-session questions: have we
 * already failed this exact request, is this source locked, can this
 * host skip?
 */
class ServerEngine {

    private data class Record(
        var ok: Int = 0,
        var failed: Int = 0,
        var stalled: Int = 0,
        var lastTouchMs: Long = 0L
    )

    // Bounded LRU-style (access-order) so a marathon session cannot grow
    // these without limit; the eldest entry is evicted past MAX_ENTRIES.
    private val records = object : LinkedHashMap<PlaybackRequestIdentity, Record>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<PlaybackRequestIdentity, Record>
        ): Boolean = size > MAX_ENTRIES
    }
    private val seekableByHost = object : LinkedHashMap<String, Boolean>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>): Boolean =
            size > MAX_ENTRIES
    }

    /** Identity of the source the viewer chose to keep for this title. */
    @Volatile private var lockedIdentity: PlaybackRequestIdentity? = null

    // -- title scope ---------------------------------------------------------

    /** A new title starts unlocked; health and seekability carry over. */
    fun resetForTitle() {
        lockedIdentity = null
    }

    fun lock(stream: Stream?) {
        lockedIdentity = stream?.let { playbackRequestIdentity(it) }
    }

    fun unlock() {
        lockedIdentity = null
    }

    fun isLocked(stream: Stream?): Boolean {
        val locked = lockedIdentity ?: return false
        return stream != null && playbackRequestIdentity(stream) == locked
    }

    val hasLock: Boolean get() = lockedIdentity != null

    // -- health --------------------------------------------------------------

    fun noteSuccess(stream: Stream?, nowMs: Long = System.currentTimeMillis()) {
        val key = stream?.let { playbackRequestIdentity(it) } ?: return
        synchronized(this) { touch(key, nowMs).ok++ }
    }

    /** Caller gates on [isNetworkFailure]: codec/audio failures never land here. */
    fun noteNetworkFailure(stream: Stream?, nowMs: Long = System.currentTimeMillis()) {
        val key = stream?.let { playbackRequestIdentity(it) } ?: return
        synchronized(this) { touch(key, nowMs).failed++ }
    }

    fun noteStall(stream: Stream?, nowMs: Long = System.currentTimeMillis()) {
        val key = stream?.let { playbackRequestIdentity(it) } ?: return
        synchronized(this) { touch(key, nowMs).stalled++ }
    }

    /**
     * Decayed health of this exact request. Positive is good. Records
     * fade with a [HALF_LIFE_MS] half-life, so a source that failed ten
     * minutes ago counts for half and is fully forgiven after ~40.
     */
    fun score(stream: Stream?, nowMs: Long = System.currentTimeMillis()): Int {
        val key = stream?.let { playbackRequestIdentity(it) } ?: return 0
        return synchronized(this) {
            val record = records[key] ?: return 0
            decayed(record, nowMs)
        }
    }

    /** Recently failed hard enough that pre-connecting it is wasted bandwidth. */
    fun isKnownBad(stream: Stream?, nowMs: Long = System.currentTimeMillis()): Boolean =
        score(stream, nowMs) <= KNOWN_BAD_SCORE

    /**
     * ARVIO's candidate-acceptance rule, adapted: a batch counts only if
     * it carries a playable source that is not already known-bad.
     */
    fun acceptBatch(streams: List<Stream>, nowMs: Long = System.currentTimeMillis()): Boolean =
        streams.any { it.isPlayable && !isKnownBad(it, nowMs) }

    private fun touch(key: PlaybackRequestIdentity, nowMs: Long): Record =
        records.getOrPut(key) { Record() }.also { it.lastTouchMs = nowMs }

    private fun decayed(record: Record, nowMs: Long): Int {
        val age = (nowMs - record.lastTouchMs).coerceAtLeast(0L)
        if (age > HALF_LIFE_MS * 4) return 0
        val raw = record.ok * 10 - record.failed * 25 - record.stalled * 15
        val factor = 0.5.pow(age.toDouble() / HALF_LIFE_MS.toDouble())
        return (raw * factor).toInt()
    }

    // -- stall adjudication ----------------------------------------------------

    /**
     * A stall counts against the source only when the measured link
     * could have carried this stream — otherwise the link is the
     * problem and the answer is to lower quality, not to blame (and
     * abandon) the host. Unknown measurement keeps today's behaviour:
     * blame, because a probed source that stalls with no contrary
     * evidence is most likely itself slow.
     */
    fun blameStall(measuredBps: Long, neededBps: Long): Boolean {
        if (measuredBps <= 0L || neededBps <= 0L) return true
        return measuredBps >= STALL_BLAME_RATIO * neededBps
    }

    /** Only genuine network problems count against a host. */
    fun isNetworkFailure(reason: String): Boolean =
        reason == REASON_NETWORK || reason == REASON_TIMEOUT || reason == REASON_BAD_HTTP

    // -- seekability ------------------------------------------------------------

    /**
     * null = never tested on this host. Keyed by host: signed URLs rotate.
     * Session-local verdicts win; otherwise the cross-title memory in
     * HostHealth (seeded by probes' Range answers) speaks first.
     */
    fun seekable(stream: Stream?): Boolean? {
        val host = hostOf(stream?.url) ?: return null
        return synchronized(this) { seekableByHost[host] } ?: HostHealth.seekable(stream?.url)
    }

    fun noteSeek(stream: Stream?, honoured: Boolean) {
        val host = hostOf(stream?.url) ?: return
        synchronized(this) { seekableByHost[host] = honoured }
        HostHealth.noteSeek(stream?.url, honoured)
    }

    private fun hostOf(url: String?): String? =
        url?.let { runCatching { java.net.URI(it).host?.lowercase() }.getOrNull() }
            ?.removePrefix("www.")?.takeIf { it.isNotBlank() }

    companion object {
        const val HALF_LIFE_MS = 10 * 60_000L
        const val KNOWN_BAD_SCORE = -25
        const val MAX_ENTRIES = 256
        const val STALL_BLAME_RATIO = 0.75

        const val REASON_NETWORK = "network"
        const val REASON_TIMEOUT = "timeout"
        const val REASON_BAD_HTTP = "bad-http"
    }
}
