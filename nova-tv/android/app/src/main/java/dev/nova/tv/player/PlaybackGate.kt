package dev.nova.tv.player

import dev.nova.tv.data.repo.DiagTrace

/**
 * "A viewer is watching right now" — one flag, shared by everything that is
 * allowed to spend bandwidth only when nobody is.
 *
 * The play-first design says discovery may keep going in the background, and
 * that is right: the queue fills itself in parallel. What it must never do is
 * *poll and write* during playback. The From trace shows AddonFinder syncing
 * its pool (`sync pool=28 eligible=28`) and running its own 30 s budget while
 * ExoPlayer was looking for a first frame, and the same `installed=0` sync
 * repeated during playback after a successful `installed=27` at boot.
 *
 * Guarded work is deferred, not dropped: callers re-run on their next natural
 * tick, which for every one of them is a few seconds after playback stops.
 */
object PlaybackGate {

    @Volatile private var active: Boolean = false
    @Volatile private var sinceMs: Long = 0L

    /** True while a player session exists (load .. release), not merely buffering. */
    val playing: Boolean get() = active

    /** When the current playback session started (0 when idle). */
    val since: Long get() = sinceMs

    /**
     * Work that must *stop*, not merely pause, when playback starts. A paused
     * producer that is already 8 s into a 30 s budget would otherwise keep
     * spending it through the first frame (the trace's discovery ran from
     * +8.0 s to +131.1 s, 93 s of it during playback).
     */
    private val stopHooks = java.util.concurrent.CopyOnWriteArrayList<Pair<String, () -> Unit>>()

    fun registerStopHook(tag: String, hook: () -> Unit) {
        stopHooks.removeAll { it.first == tag }
        stopHooks += tag to hook
    }

    fun enter() {
        active = true
        sinceMs = System.currentTimeMillis()
        for ((tag, hook) in stopHooks) {
            val stopped = runCatching { hook() }.isSuccess
            if (stopped) DiagTrace.log("PLAYBACK_GATE", "stopped $tag for playback")
        }
    }

    fun exit() {
        active = false
        sinceMs = 0L
    }

    /**
     * Runs [block] only when nothing is playing. Returns true when the work was
     * deferred, so the caller can log one line instead of silently doing
     * nothing.
     */
    fun whenIdle(tag: String, block: () -> Unit): Boolean {
        if (playing) {
            DiagTrace.log("PLAYBACK_GATE", "deferred $tag (playback active)")
            return true
        }
        block()
        return false
    }
}
