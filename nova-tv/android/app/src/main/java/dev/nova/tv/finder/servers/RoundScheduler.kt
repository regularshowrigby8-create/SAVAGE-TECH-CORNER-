package dev.nova.tv.finder.servers

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Bounded round execution. No unbounded set of coroutines waits on a semaphore:
 * at most eight fresh and ten expansion jobs exist, plus one pending candidate.
 * The timeout covers frontier access, refills, workers and their cancellation.
 */
class RoundScheduler {
    private val ownership = Mutex()

    data class Result(val scheduled: Int, val budgetExpired: Boolean)

    private data class Running(val task: Deferred<Unit>, val expansion: Boolean)

    suspend fun run(
        budgetMs: Long,
        cap: Int,
        next: suspend () -> Candidate?,
        full: () -> Boolean,
        refill: suspend () -> Unit = {},
        handle: suspend (Candidate) -> Unit
    ): Result {
        require(budgetMs > 0) { "round budget must be positive" }
        require(cap >= 0) { "round cap must not be negative" }
        var scheduled = 0
        val completed = withTimeoutOrNull(budgetMs) {
            // withLock releases only this invocation's ownership, including on
            // cancellation. Never unlock another coroutine to recover a timeout.
            ownership.withLock {
                coroutineScope {
                    val running = mutableListOf<Running>()
                    var refilled = false

                    suspend fun awaitCompletion() {
                        select<Unit> {
                            running.forEach { job -> job.task.onAwait { } }
                        }
                        val finished = running.filter { it.task.isCompleted }
                        finished.forEach { it.task.await() }
                        running.removeAll(finished.toSet())
                    }

                    while (scheduled < cap && !full()) {
                        val candidate = next()
                        if (candidate == null) {
                            if (running.isNotEmpty()) {
                                // Accepted workers may still expand the frontier.
                                awaitCompletion()
                                continue
                            }
                            if (!refilled) {
                                refilled = true
                                refill()
                                continue
                            }
                            break
                        }
                        refilled = false
                        val expansion = candidate.source.expansion
                        val limit = if (expansion) EXPANSION_LIMIT else FRESH_LIMIT
                        while (running.count { it.expansion == expansion } >= limit) {
                            awaitCompletion()
                        }
                        if (full()) break
                        scheduled++
                        val task = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                            handle(candidate)
                        }
                        running += Running(task, expansion)
                    }
                    running.forEach { it.task.await() }
                }
            }
            true
        } ?: false
        return Result(scheduled, budgetExpired = !completed)
    }

    companion object {
        const val FRESH_LIMIT = 8
        const val EXPANSION_LIMIT = 10
    }
}
