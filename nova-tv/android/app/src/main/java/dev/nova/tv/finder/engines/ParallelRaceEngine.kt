package dev.nova.tv.finder.engines

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Engine 4 — Bounded Parallel Race Engine
 *
 * Inspired by `NivinCNC/CNCVerse-Bridge` (fire all providers concurrently,
 * return fast wave immediately, hard-cap slow upstreams) and
 * `Viren070/AIOStreams` (grouped fallback: only hit slow Tier-2 WebView
 * providers when fast Tier-1 HTTP APIs fall short of [minWorking]).
 */
class ParallelRaceEngine(
    private val tier1Concurrency: Int = 12,
    private val tier2Concurrency: Int = 6,
    private val tier1ItemTimeoutMs: Long = 10_000L,
    private val tier2ItemTimeoutMs: Long = 20_000L,
    private val waveHardCapMs: Long = 25_000L,
    private val wave2HardCapMs: Long = 180_000L
) {
    data class Task<T>(
        val id: String,
        val isTier1Direct: Boolean,
        val run: suspend () -> T?
    )

    data class Outcome<T>(
        val id: String,
        val value: T?,
        val latencyMs: Long,
        val timedOut: Boolean = false,
        val error: Throwable? = null
    )

    suspend fun <T> race(
        tasks: List<Task<T>>,
        minWorking: Int = 3,
        continuousMode: Boolean = false,
        onProgress: suspend (checked: Int, total: Int, found: Int) -> Unit = { _, _, _ -> },
        onResult: suspend (Outcome<T>) -> Unit = {}
    ): List<Outcome<T>> {
        if (tasks.isEmpty()) return emptyList()
        val tier1 = tasks.filter { it.isTier1Direct }
        val tier2 = tasks.filter { !it.isTier1Direct }
        val collected = ArrayList<Outcome<T>>(tasks.size)
        val total = tasks.size
        val checked = java.util.concurrent.atomic.AtomicInteger(0)
        val found = java.util.concurrent.atomic.AtomicInteger(0)

        val wrappedOnResult: suspend (Outcome<T>) -> Unit = { outcome ->
            val c = checked.incrementAndGet()
            val f = if (outcome.value != null) found.incrementAndGet() else found.get()
            onResult(outcome)
            onProgress(c, total, f)
        }

        val wave1 = runWave(tier1, tier1Concurrency, tier1ItemTimeoutMs, waveHardCapMs, wrappedOnResult)
        collected.addAll(wave1)
        val workingAfterWave1 = wave1.count { it.value != null }

        // In continuousMode, ALWAYS keep scanning Wave 2+ calmly in the
        // background using its own full cap (wave2HardCapMs) so slow WebView
        // providers never get cut off right after Wave 1 finishes.
        if ((continuousMode || workingAfterWave1 < minWorking) && tier2.isNotEmpty()) {
            val wave2 = runWave(tier2, tier2Concurrency, tier2ItemTimeoutMs, wave2HardCapMs, wrappedOnResult)
            collected.addAll(wave2)
        }
        return collected
    }

    private suspend fun <T> runWave(
        tasks: List<Task<T>>,
        concurrency: Int,
        itemTimeoutMs: Long,
        hardCapMs: Long,
        onResult: suspend (Outcome<T>) -> Unit
    ): List<Outcome<T>> {
        if (tasks.isEmpty()) return emptyList()
        val sem = Semaphore(concurrency.coerceAtLeast(1))
        val done = java.util.Collections.synchronizedList(ArrayList<Outcome<T>>(tasks.size))
        withTimeoutOrNull(hardCapMs) {
            coroutineScope {
                tasks.map { task ->
                    async {
                        sem.withPermit {
                            val startNs = System.nanoTime()
                            var err: Throwable? = null
                            var timedOut = false
                            val value = try {
                                val res = withTimeoutOrNull(itemTimeoutMs) {
                                    task.run()
                                }
                                if (res == null) {
                                    // Distinguish explicit null vs timeout via elapsed check.
                                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                                    if (elapsedMs >= itemTimeoutMs - 50L) timedOut = true
                                }
                                res
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                err = e
                                null
                            }
                            val ms = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                            val outcome = Outcome(task.id, value, ms, timedOut, err)
                            done.add(outcome)
                            onResult(outcome)
                            outcome
                        }
                    }
                }.awaitAll()
            }
        }
        // Always return every outcome that finished before hardCapMs (never
        // discard Wave 2 winners just because one tail provider timed out).
        return synchronized(done) { done.toList() }
    }
}
