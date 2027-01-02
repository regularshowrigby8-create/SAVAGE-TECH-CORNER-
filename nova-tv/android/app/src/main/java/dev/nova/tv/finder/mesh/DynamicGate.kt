package dev.nova.tv.finder.mesh

import dev.nova.tv.finder.servers.Net
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One session's gate: a permit count, a deadline, and a fetch helper that
 * respects both.
 *
 * This is the fix for the failure the trace showed in the other lanes — a
 * `CANCELLED after 25427ms` arriving long after the deadline because an OkHttp
 * `execute()` on an IO thread is not interruptible. Here the deadline gates
 * **dispatch**: once [expired] is true, nothing new is issued, and every fetch
 * carries its own `withTimeoutOrNull`, so a stuck socket costs one permit until
 * it times out instead of pinning the phase.
 */
class DynamicGate(
    permits: Int,
    private val deadlineAtMs: Long,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val semaphore = Semaphore(permits.coerceAtLeast(1))

    val permits: Int = permits.coerceAtLeast(1)

    val expired: Boolean get() = clock() >= deadlineAtMs

    fun remainingMs(): Long = (deadlineAtMs - clock()).coerceAtLeast(0L)

    /** Runs [block] while holding a permit, or returns null when the phase is over. */
    suspend fun <T> call(block: suspend () -> T): T? {
        if (expired) return null
        return semaphore.withPermit {
            if (expired) return@withPermit null
            withTimeoutOrNull(remainingMs().coerceAtLeast(1L)) {
                runCatching { block() }.getOrNull()
            }
        }
    }

    /**
     * GET with the session deadline applied, body capped. Returns null on any
     * failure — a system must never throw into the supervisor.
     */
    suspend fun fetch(url: String, cap: Int = 400_000, mobile: Boolean = false): String? =
        call {
            val f = Net.get(url, cap = cap, mobile = mobile) ?: return@call null
            if (f.status in 200..299) f.body else null
        }
}
