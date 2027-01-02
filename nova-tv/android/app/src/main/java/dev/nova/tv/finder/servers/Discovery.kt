package dev.nova.tv.finder.servers

import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.PriorityBlockingQueue

/**
 * Frontier plus a per-source precision ledger with **decaying** parking.
 *
 * A parked source is given a fresh [PARK_COOLDOWN_MS] trial window instead of
 * permanent death: listicles and stem guessing have ~5% expected precision,
 * so permanent parking killed them in round one. And [offer] checks [enabled]
 * BEFORE claiming the domain key, so a parked source never burns a domain.
 */
class Discovery(private val stateFile: File, private val clock: () -> Long = { System.currentTimeMillis() }) {

    private val front = PriorityBlockingQueue(64, compareByDescending<Candidate> { it.priority })
    private val tried = ConcurrentHashMap<String, Boolean>()

    private class Stat(var attempts: Int = 0, var accepted: Int = 0, var parkedAt: Long = 0L) {
        fun ratio() = if (attempts == 0) 0.0 else accepted.toDouble() / attempts
    }
    private val stats = ConcurrentHashMap<Source, Stat>()

    init { load() }

    fun offer(raw: String, source: Source, parent: String? = null, agreement: Int = 1): Boolean {
        // Check the source gate BEFORE burning the domain key.
        if (!enabled(source)) return false
        val key = Admission.key(raw) ?: return false
        if (tried.putIfAbsent(key, true) != null) return false
        return front.offer(Candidate(raw, source, parent, agreement))
    }

    fun poll(): Candidate? = front.poll()
    fun depth(): Int = front.size

    fun record(source: Source, ok: Boolean) {
        val s = stats.getOrPut(source) { Stat() }
        synchronized(s) {
            s.attempts++
            if (ok) s.accepted++
        }
        save()
    }

    /** Under 5% after 40 attempts is parked for [PARK_COOLDOWN_MS], then retried. */
    fun enabled(source: Source): Boolean {
        val s = stats[source] ?: return true
        return synchronized(s) {
            val now = clock()
            if (s.parkedAt > 0L && now - s.parkedAt >= PARK_COOLDOWN_MS) {
                // Decay the old ledger and give the source a fresh trial window.
                s.attempts = s.attempts / 4
                s.accepted = s.accepted / 4
                s.parkedAt = 0L
                saveLocked()
            }
            when {
                s.parkedAt > 0L -> false
                s.attempts >= 40 && s.ratio() < 0.05 -> {
                    s.parkedAt = now
                    false
                }
                s.attempts >= 10 && s.ratio() >= 0.25 -> true
                else -> s.attempts < 40 || s.ratio() >= 0.05
            }
        }
    }

    fun report(): Map<String, String> = Source.entries.associate { s ->
        val st = stats[s]
        val ratio = String.format(java.util.Locale.US, "%.2f", st?.ratio() ?: 0.0)
        val parked = if ((st?.parkedAt ?: 0L) > 0L) " PARKED(decay)" else ""
        s.name to ("n=" + (st?.attempts ?: 0) + " acc=" + (st?.accepted ?: 0) + " r=" + ratio + parked)
    }

    private fun save() {
        synchronized(stats) { saveLocked() }
    }

    private fun saveLocked() {
        runCatching {
            val o = JSONObject()
            stats.forEach { (s, st) ->
                o.put(s.name, JSONObject()
                    .put("a", st.attempts)
                    .put("c", st.accepted)
                    .put("p", st.parkedAt))
            }
            stateFile.parentFile?.mkdirs()
            stateFile.writeText(o.toString())
        }
    }

    private fun load() {
        if (!stateFile.exists()) return
        try {
            val o = JSONObject(stateFile.readText())
            o.keys().forEach { k ->
                val s = Source.entries.firstOrNull { it.name == k } ?: return@forEach
                val b = o.getJSONObject(k)
                stats[s] = Stat(b.optInt("a"), b.optInt("c"), b.optLong("p"))
            }
        } catch (_: Exception) { }
    }

    private companion object {
        const val PARK_COOLDOWN_MS = 6L * 60 * 60 * 1_000
    }
}
