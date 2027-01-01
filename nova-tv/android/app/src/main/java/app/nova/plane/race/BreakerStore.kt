package app.nova.plane.race

import app.nova.plane.api.FailureClass
import app.nova.plane.api.FamilyId
import java.util.concurrent.ConcurrentHashMap

/**
 * Family-level circuit breaker (§10.3 of nova-source-plane.md).
 *
 * Four failures inside 45 s open the family for 30 s; subsequent opens ramp
 * 2 m -> 10 m -> 30 m. [FailureClass.CHALLENGE] NEVER opens a breaker because
 * a challenged host is alive — it demotes to `Delivery.Iframe` instead.
 */
class BreakerStore(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val failThreshold: Int = 4,
    private val windowMs: Long = 45_000L
) {
    private data class FamilyState(
        val failureTimes: MutableList<Long> = mutableListOf(),
        var openCount: Int = 0,
        var openUntilMs: Long = 0L
    )

    private val states = ConcurrentHashMap<String, FamilyState>()

    fun isCooling(family: FamilyId): Boolean {
        val st = states[family.v] ?: return false
        synchronized(st) {
            return st.openUntilMs > clock()
        }
    }

    fun recordSuccess(family: FamilyId) {
        val st = states[family.v] ?: return
        synchronized(st) {
            st.failureTimes.clear()
            st.openCount = 0
            st.openUntilMs = 0L
        }
    }

    fun recordFailure(family: FamilyId, cls: FailureClass) {
        // Cloudflare / bot challenge is NOT a failure — never cool the family.
        if (cls == FailureClass.CHALLENGE) return
        val now = clock()
        val st = states.computeIfAbsent(family.v) { FamilyState() }
        synchronized(st) {
            st.failureTimes.removeAll { now - it > windowMs }
            st.failureTimes.add(now)
            if (st.failureTimes.size >= failThreshold) {
                st.openCount++
                val cooldown = cooldownFor(st.openCount)
                st.openUntilMs = now + cooldown
                st.failureTimes.clear()
            }
        }
    }

    fun openCount(family: FamilyId): Int =
        states[family.v]?.let { synchronized(it) { it.openCount } } ?: 0

    fun reset() = states.clear()

    private fun cooldownFor(openCount: Int): Long = when (openCount) {
        1 -> 30_000L
        2 -> 120_000L
        3 -> 600_000L
        else -> 1_800_000L
    }
}
