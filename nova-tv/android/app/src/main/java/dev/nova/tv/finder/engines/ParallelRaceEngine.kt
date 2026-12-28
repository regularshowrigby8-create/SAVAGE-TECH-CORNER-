package dev.nova.tv.finder.engines

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Engine 4 — Bounded Parallel Race Engine
 *
 * Supports two modes sharing the exact same per-task validation & quality path:
 *
 *  - **`parallelAll = true`** (production 100-server instant burst): fires ALL
 *    Tier-1 and Tier-2 sources simultaneously on [Dispatchers.IO] behind a
 *    [globalConcurrency] gate (default 100) and a [perHostConcurrency] gate
 *    (default 4) so one host is never hammered. Tier-1 direct winners launch
 *    first at T = 0ms and publish live via [onResult] in <1–2s while all
 *    remaining servers probe right beside them in the same instant.
 *
 *  - **`parallelAll = false`** (legacy sequential Wave 1 → conditional Wave 2):
 *    kept for callers/tests that explicitly want grouped fallback.
 */
class ParallelRaceEngine(
    private val tier1Concurrency: Int = 100,
    private val tier2Concurrency: Int = 100,
    private val tier1ItemTimeoutMs: Long = 12_000L,
    private val tier2ItemTimeoutMs: Long = 20_000L,
    private val waveHardCapMs: Long = 25_000L,
    private val wave2HardCapMs: Long = 60_000L,
    private val globalConcurrency: Int = DEFAULT_GLOBAL_CONCURRENCY,
    private val perHostConcurrency: Int = DEFAULT_PER_HOST_CONCURRENCY,
    private val parallelAll: Boolean = false
) {
    data class Task<T>(
        val id: String,
        val isTier1Direct: Boolean,
        val hostKey: String = "",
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
        graceMs: Long = 0L,
        onProgress: suspend (checked: Int, total: Int, found: Int) -> Unit = { _, _, _ -> },
        onResult: suspend (Outcome<T>) -> Unit = {}
    ): List<Outcome<T>> {
        if (tasks.isEmpty()) return emptyList()
        val total = tasks.size
        val checked = java.util.concurrent.atomic.AtomicInteger(0)
        val found = java.util.concurrent.atomic.AtomicInteger(0)

        val wrappedOnResult: suspend (Outcome<T>) -> Unit = { outcome ->
            val c = checked.incrementAndGet()
            val f = if (outcome.value != null) found.incrementAndGet() else found.get()
            onResult(outcome)
            onProgress(c, total, f)
        }

        if (parallelAll) {
            // Launch Tier-1 fast direct winners FIRST at T=0ms, with ALL Tier-2
            // sources launching simultaneously beside them — zero wave barrier!
            val ordered = tasks.sortedByDescending { it.isTier1Direct }
            val burstCap = maxOf(waveHardCapMs, wave2HardCapMs)
            return runBurst(
                tasks = ordered,
                concurrency = globalConcurrency,
                perHostCap = perHostConcurrency,
                hardCapMs = burstCap,
                graceMs = if (continuousMode) 0L else graceMs,
                onResult = wrappedOnResult
            )
        }

        val collected = ArrayList<Outcome<T>>(tasks.size)
        val tier1 = tasks.filter { it.isTier1Direct }
        val tier2 = tasks.filter { !it.isTier1Direct }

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

    /**
     * Fires every task in [tasks] simultaneously with independent per-tier item
     * timeouts, a global semaphore of [concurrency] (up to 100+), and per-host
     * throttling of [perHostCap] so all distinct servers probe at the same instant.
     */
    private suspend fun <T> runBurst(
        tasks: List<Task<T>>,
        concurrency: Int,
        perHostCap: Int,
        hardCapMs: Long,
        graceMs: Long = 0L,
        onResult: suspend (Outcome<T>) -> Unit
    ): List<Outcome<T>> {
        if (tasks.isEmpty()) return emptyList()
        val burstConcurrency = concurrency.coerceAtLeast(1)
        val hostLimit = perHostCap.coerceAtLeast(1)
        val globalGate = Semaphore(burstConcurrency)
        val hostGates = ConcurrentHashMap<String, Semaphore>()
        val ioDispatcher = Dispatchers.IO.limitedParallelism(burstConcurrency.coerceAtLeast(16))
        val done = java.util.Collections.synchronizedList(ArrayList<Outcome<T>>(tasks.size))
        val lastWinnerNs = java.util.concurrent.atomic.AtomicLong(0L)
        withTimeoutOrNull(hardCapMs) {
            coroutineScope {
                val jobs = tasks.map { task ->
                    val itemTimeoutMs = if (task.isTier1Direct) tier1ItemTimeoutMs else tier2ItemTimeoutMs
                    val hostKey = task.hostKey.trim().lowercase()
                    async(ioDispatcher) {
                        val hostGate = if (hostKey.isNotEmpty()) {
                            hostGates.computeIfAbsent(hostKey) { Semaphore(hostLimit) }
                        } else null
                        val wrapped: suspend (Outcome<T>) -> Unit = { out ->
                            if (out.value != null && graceMs > 0L) {
                                lastWinnerNs.set(System.nanoTime())
                            }
                            onResult(out)
                        }
                        if (hostGate != null) {
                            hostGate.withPermit {
                                globalGate.withPermit {
                                    executeTask(task, itemTimeoutMs, done, wrapped)
                                }
                            }
                        } else {
                            globalGate.withPermit {
                                executeTask(task, itemTimeoutMs, done, wrapped)
                            }
                        }
                    }
                }
                if (graceMs > 0L) {
                    // movynuvio collectResults() parity: stop stalling on dead
                    // upstreams once graceMs has elapsed after the newest winner.
                    val watcher = launch {
                        while (true) {
                            delay(150L)
                            val last = lastWinnerNs.get()
                            if (last > 0L && (System.nanoTime() - last) >= graceMs * 1_000_000L) {
                                jobs.forEach { it.cancel() }
                                break
                            }
                        }
                    }
                    try {
                        jobs.forEach { runCatching { it.await() } }
                    } finally {
                        watcher.cancel()
                    }
                } else {
                    jobs.awaitAll()
                }
            }
        }
        return synchronized(done) { done.toList() }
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
                            executeTask(task, itemTimeoutMs, done, onResult)
                        }
                    }
                }.awaitAll()
            }
        }
        // Always return every outcome that finished before hardCapMs (never
        // discard Wave 2 winners just because one tail provider timed out).
        return synchronized(done) { done.toList() }
    }

    private suspend fun <T> executeTask(
        task: Task<T>,
        itemTimeoutMs: Long,
        done: MutableList<Outcome<T>>,
        onResult: suspend (Outcome<T>) -> Unit
    ): Outcome<T> {
        val startNs = System.nanoTime()
        var err: Throwable? = null
        var timedOut = false
        val value = try {
            val res = withTimeoutOrNull(itemTimeoutMs) {
                task.run()
            }
            if (res == null) {
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                if (elapsedMs >= itemTimeoutMs - 50L) {
                    timedOut = true
                    dev.nova.tv.data.repo.DiagTrace.log("RACE", "timeout id=${task.id} after ${elapsedMs}ms (limit=${itemTimeoutMs}ms)")
                }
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
        return outcome
    }

    companion object {
        const val DEFAULT_GLOBAL_CONCURRENCY = 100
        const val DEFAULT_PER_HOST_CONCURRENCY = 4
    }
}
