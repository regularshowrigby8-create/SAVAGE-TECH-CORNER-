// Seek decisions, split out of NovaPlayer/ServerEngine (Dec 2026):
// the player executes, this engine decides. Owns per-host seekability
// memory (session verdicts first, then the cross-title HostHealth
// memory seeded by probes' Range answers), the skipping ladder for
// hosts that cannot jump, and adjudication of whether a seek was
// honoured (some servers answer a Range seek by restarting from the
// beginning — the viewer must never be stranded at zero for it).
// Pure decision logic over primitives — no player or UI types — so
// every rule is unit-testable without a device (SeekEngineTest).
package dev.nova.tv.player.engine

import dev.nova.tv.data.model.Stream
import dev.nova.tv.player.HostHealth

class SeekEngine {

    sealed interface Decision {
        /** Seek the current source to [targetMs]; schedule a check. */
        data class SeekTo(val targetMs: Long) : Decision

        /** Switch to another source at [index], resuming at [targetMs]. */
        data class SwitchTo(val index: Int, val targetMs: Long) : Decision

        /** Play at double speed until [targetMs] on the current source. */
        data class FastForward(val targetMs: Long) : Decision

        /** Stay put and tell the viewer why. */
        data class Notice(val message: String) : Decision

        object Ignore : Decision
    }

    // Bounded LRU-style (access-order), same discipline as ServerEngine.
    private val seekableByHost = object : LinkedHashMap<String, Boolean>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Boolean>
        ): Boolean = size > MAX_ENTRIES
    }

    /**
     * null = never tested on this host. Keyed by host: signed URLs rotate.
     * Session verdicts win; the probe-seeded HostHealth memory (Range
     * answered 206 or not) speaks before any painful first skip.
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

    /**
     * The skipping ladder for one skip request. A host that can jump
     * (or is untested) simply seeks. A proven-unseekable host: land
     * inside what is already buffered, else switch to a source that
     * can skip (resuming at the exact target), else double-speed a
     * short hop, else say so. A forward skip never sends the viewer
     * backwards.
     */
    fun decide(
        current: Stream?,
        targetMs: Long,
        deltaMs: Long,
        bufferedPositionMs: Long,
        sources: List<Stream>,
        currentIndex: Int,
        tried: Set<Int>
    ): Decision {
        if (current == null) return Decision.SeekTo(targetMs)
        if (seekable(current) != false) return Decision.SeekTo(targetMs)
        if (targetMs <= bufferedPositionMs) return Decision.SeekTo(targetMs)
        if (deltaMs > 0L) {
            nextSeekableIndex(sources, currentIndex, tried)?.let { return Decision.SwitchTo(it, targetMs) }
            if (deltaMs <= SHORT_FF_MAX_MS) return Decision.FastForward(targetMs)
            return Decision.Notice("This source can't skip ahead here")
        }
        return Decision.Notice("This source can't skip back")
    }

    /** Next untried source not already proven unable to skip, or null. */
    fun nextSeekableIndex(sources: List<Stream>, currentIndex: Int, tried: Set<Int>): Int? {
        if (sources.isEmpty()) return null
        for (step in 1 until sources.size) {
            val index = (currentIndex + step).mod(sources.size)
            if (index in tried || index == currentIndex) continue
            if (seekable(sources[index]) != false) return index
        }
        return null
    }

    /**
     * Did the playhead honour the seek? It must have landed at (or be
     * playing past) the target, without running implausibly far ahead
     * of where playback since the seek could have carried it.
     */
    fun adjudicate(posMs: Long, targetMs: Long, expectedMs: Long): Boolean =
        posMs >= targetMs - SEEK_TOLERANCE_MS && posMs <= expectedMs + SEEK_TOLERANCE_MS

    /**
     * Recovery after a failed seek check: -1 when the playhead is fine,
     * else the next seekable source to resume the target on (or -1 when
     * there is none — the caller then just records the verdict).
     */
    fun recoveryIndex(
        posMs: Long,
        targetMs: Long,
        sources: List<Stream>,
        currentIndex: Int,
        tried: Set<Int>
    ): Int {
        if (posMs >= targetMs - SEEK_TOLERANCE_MS) return -1
        return nextSeekableIndex(sources, currentIndex, tried) ?: -1
    }

    private fun hostOf(url: String?): String? =
        url?.let { runCatching { java.net.URI(it).host?.lowercase() }.getOrNull() }
            ?.removePrefix("www.")?.takeIf { it.isNotBlank() }

    companion object {
        const val MAX_ENTRIES = 256
        const val SEEK_TOLERANCE_MS = 5_000L
        const val SHORT_FF_MAX_MS = 60_000L
    }
}
