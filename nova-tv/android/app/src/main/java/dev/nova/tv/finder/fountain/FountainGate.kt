package dev.nova.tv.finder.fountain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A semaphore whose limit can drop mid-flight.
 *
 * In-flight work is never cancelled; no new permit is handed out until in-use
 * falls under the new limit. That is exactly what lets a play tap throttle the
 * fountain to 8 while a check that is already running finishes and possibly
 * yields the source the viewer is waiting for.
 *
 * Hand-over is deliberate: a released permit goes straight to the head waiter
 * with `inUse` unchanged, so a cancelled waiter can pass a permit on instead of
 * leaking it. `withLimit` never over-issues because the loop only hands out
 * permits while `inUse < limit`.
 */
class FountainGate(initialLimit: Int) {
    private val mutex = Mutex()
    private var limit = initialLimit.coerceAtLeast(1)
    private var inUse = 0
    private val waiters = ArrayDeque<CompletableDeferred<Unit>>()

    val limitNow: Int get() = limit

    suspend fun <T> withPermit(block: suspend () -> T): T {
        acquire()
        try {
            return block()
        } finally {
            release()
        }
    }

    suspend fun setLimit(newLimit: Int) {
        mutex.withLock {
            limit = newLimit.coerceAtLeast(1)
            while (inUse < limit && waiters.isNotEmpty()) {
                val next = waiters.removeFirst()
                if (next.complete(Unit)) inUse++
            }
        }
    }

    private suspend fun acquire() {
        val waiter = mutex.withLock {
            if (inUse < limit && waiters.isEmpty()) {
                inUse++
                null
            } else {
                val d = CompletableDeferred<Unit>()
                waiters.addLast(d)
                d
            }
        }
        if (waiter != null) {
            try {
                waiter.await()
            } catch (e: CancellationException) {
                mutex.withLock {
                    // Still queued: we never held a permit. Already handed one:
                    // pass it on so the gate never leaks.
                    if (!waiters.remove(waiter)) releaseLocked()
                }
                throw e
            }
        }
    }

    private suspend fun release() = mutex.withLock { releaseLocked() }

    private fun releaseLocked() {
        while (waiters.isNotEmpty()) {
            val next = waiters.removeFirst()
            if (next.complete(Unit)) return // permit handed over, inUse unchanged
        }
        inUse = (inUse - 1).coerceAtLeast(0)
    }
}
