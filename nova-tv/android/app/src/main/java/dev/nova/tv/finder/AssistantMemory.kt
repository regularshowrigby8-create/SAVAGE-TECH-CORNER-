package dev.nova.tv.finder

/** One recorded process/action event the assistant can read back. */
data class AssistantEvent(val atMs: Long, val tag: String, val message: String)

/**
 * The Nova Assistant's memory of everything the app has done: extraction
 * runs, resolves, playback switches/failures/stalls, user removals and
 * questions asked. Bounded ring buffer, process-wide. Written by the
 * source engine, the player and the ViewModel; read by AssistantBrain
 * (diagnostics) and shown as the recent-activity tail in the assistant
 * sheet. Tags: ACTIVITY (narrator lines), RESOLVE, PLAY, SWITCH, FAIL,
 * STALL, LOCK, REMOVE, ASK.
 */
object AssistantMemory {

    private const val MAX_EVENTS = 1000

    private val events = ArrayDeque<AssistantEvent>()

    @Synchronized
    fun record(tag: String, message: String) {
        events.addLast(AssistantEvent(System.currentTimeMillis(), tag, message))
        while (events.size > MAX_EVENTS) events.removeFirst()
    }

    @Synchronized
    fun snapshot(): List<AssistantEvent> = events.toList()

    @Synchronized
    fun last(tag: String): AssistantEvent? = events.lastOrNull { it.tag == tag }

    @Synchronized
    fun count(tag: String): Int = events.count { it.tag == tag }

    @Synchronized
    fun clear() {
        events.clear()
    }
}
