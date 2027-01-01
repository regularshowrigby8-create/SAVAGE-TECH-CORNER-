package dev.nova.tv.finder.engines

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.DiagTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pool Probe Engine C — Full-Pool Parallel Sweep Coordinator.
 *
 * Sweeps **100%** of [ServerPoolEngine.snapshotAll] (every single entry — no
 * silent 60-entry wall!) in bounded waves through:
 *   1. [PoolFastReachEngine] (32-way fast reachability + bot-wall split)
 *   2. [PoolDeepProbeEngine] (12-way content-truth verification)
 *
 * Updates [ProviderHealthEngine] + [ServerPoolEngine] outcomes live and emits
 * honest, proven counts via [report].
 */
class PoolSweepCoordinator(
    private val pool: ServerPoolEngine,
    private val health: ProviderHealthEngine,
    private val fastEngine: PoolFastReachEngine,
    private val deepEngine: PoolDeepProbeEngine,
    private val waveSize: Int = DEFAULT_WAVE_SIZE
) {
    constructor(
        pool: ServerPoolEngine,
        health: ProviderHealthEngine,
        http: HttpClient,
        waveSize: Int = DEFAULT_WAVE_SIZE
    ) : this(
        pool = pool,
        health = health,
        fastEngine = PoolFastReachEngine(http),
        deepEngine = PoolDeepProbeEngine(http),
        waveSize = waveSize
    )

    data class PoolProbeReport(
        val running: Boolean = false,
        val total: Int = 0,
        val probed: Int = 0,
        val alive: Int = 0,
        val botWalled: Int = 0,
        val dead: Int = 0,
        val timeout: Int = 0,
        val invalid: Int = 0,
        val elapsedMs: Long = 0L,
        val completedAtMs: Long = 0L
    ) {
        val pending: Int get() = (total - probed).coerceAtLeast(0)
        val provenWorking: Int get() = alive + botWalled

        val summaryLine: String
            get() = when {
                total == 0 -> "Pool empty — sync registries to populate."
                running -> "Probing pool $probed/$total · $alive alive · $botWalled protected · $dead dead"
                probed == 0 -> "Pool: $total indexed · not yet probed"
                else -> "Probed $probed/$total · $alive alive · $botWalled protected · $dead dead · $timeout timeout (${elapsedMs / 1000}s)"
            }
    }

    private val _report = MutableStateFlow(PoolProbeReport(total = pool.size))
    val report: StateFlow<PoolProbeReport> = _report.asStateFlow()

    /**
     * Probes every single enabled entry in [pool] in parallel waves.
     * Never silently truncates at 60 — proves the entire pool!
     */
    suspend fun sweepAll(
        entriesOverride: List<ServerPoolEngine.Entry>? = null,
        onProgress: (PoolProbeReport) -> Unit = {}
    ): PoolProbeReport {
        val targets = (entriesOverride ?: pool.snapshotAll()).filter { it.enabled }
        val total = targets.size
        val startedMs = System.currentTimeMillis()
        if (total == 0) {
            val empty = PoolProbeReport(running = false, total = 0, completedAtMs = startedMs)
            _report.value = empty
            onProgress(empty)
            return empty
        }

        val probed = AtomicInteger(0)
        val alive = AtomicInteger(0)
        val botWalled = AtomicInteger(0)
        val dead = AtomicInteger(0)
        val timeout = AtomicInteger(0)
        val invalid = AtomicInteger(0)

        fun snapshot(running: Boolean, doneAt: Long = 0L) = PoolProbeReport(
            running = running,
            total = total,
            probed = probed.get(),
            alive = alive.get(),
            botWalled = botWalled.get(),
            dead = dead.get(),
            timeout = timeout.get(),
            invalid = invalid.get(),
            elapsedMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L),
            completedAtMs = doneAt
        )

        val initSnap = snapshot(running = true)
        _report.value = initSnap
        onProgress(initSnap)

        val waves = targets.chunked(waveSize.coerceAtLeast(16))
        try {
            for (wave in waves) {
                val fastResults = fastEngine.probeBatch(wave) { r ->
                    when (r.status) {
                        PoolFastReachEngine.Status.DEAD -> {
                            dead.incrementAndGet()
                            probed.incrementAndGet()
                            health.recordFailure(r.entry.id, ProviderHealthEngine.FailureType.HTTP_NOT_FOUND, r.detail)
                            pool.recordOutcome(r.entry.id, hit = false)
                        }
                        PoolFastReachEngine.Status.TIMEOUT -> {
                            timeout.incrementAndGet()
                            probed.incrementAndGet()
                            health.recordFailure(r.entry.id, ProviderHealthEngine.FailureType.TIMEOUT, r.detail)
                        }
                        PoolFastReachEngine.Status.INVALID_URL -> {
                            invalid.incrementAndGet()
                            probed.incrementAndGet()
                        }
                        PoolFastReachEngine.Status.REACHABLE,
                        PoolFastReachEngine.Status.BOT_PROTECTED -> Unit // verified in Engine B
                    }
                    if (probed.get() % 5 == 0 || probed.get() == total) {
                        val s = snapshot(running = true)
                        _report.value = s
                        onProgress(s)
                    }
                }

                val survivors = fastResults.filter {
                    it.status == PoolFastReachEngine.Status.REACHABLE ||
                        it.status == PoolFastReachEngine.Status.BOT_PROTECTED
                }

                deepEngine.verifyBatch(survivors) { dr ->
                    when (dr.verdict) {
                        PoolDeepProbeEngine.Verdict.VERIFIED_ALIVE -> {
                            alive.incrementAndGet()
                            health.recordSuccess(dr.entry.id, dr.latencyMs)
                            pool.recordOutcome(dr.entry.id, hit = true)
                        }
                        PoolDeepProbeEngine.Verdict.BOT_WALLED -> {
                            botWalled.incrementAndGet()
                            health.recordSuccess(dr.entry.id, dr.latencyMs.coerceAtLeast(400L))
                        }
                        PoolDeepProbeEngine.Verdict.PARKED_OR_FAKE -> {
                            dead.incrementAndGet()
                            health.recordFailure(dr.entry.id, ProviderHealthEngine.FailureType.INVALID_MEDIA, dr.reason)
                            pool.recordOutcome(dr.entry.id, hit = false)
                        }
                        PoolDeepProbeEngine.Verdict.DEAD -> {
                            dead.incrementAndGet()
                            health.recordFailure(dr.entry.id, ProviderHealthEngine.FailureType.HTTP_NOT_FOUND, dr.reason)
                            pool.recordOutcome(dr.entry.id, hit = false)
                        }
                        PoolDeepProbeEngine.Verdict.TIMEOUT -> {
                            timeout.incrementAndGet()
                            health.recordFailure(dr.entry.id, ProviderHealthEngine.FailureType.TIMEOUT, dr.reason)
                        }
                    }
                    probed.incrementAndGet()
                    if (probed.get() % 5 == 0 || probed.get() == total) {
                        val s = snapshot(running = true)
                        _report.value = s
                        onProgress(s)
                    }
                }
                // Always flush a progress snapshot at the end of every wave so the UI never looks stuck.
                val waveSnap = snapshot(running = true)
                _report.value = waveSnap
                onProgress(waveSnap)
            }
        } catch (ce: CancellationException) {
            val stopped = snapshot(running = false)
            _report.value = stopped
            health.flush()
            pool.flush()
            throw ce
        }

        health.flush()
        pool.flush()
        val finalReport = snapshot(running = false, doneAt = System.currentTimeMillis())
        _report.value = finalReport
        onProgress(finalReport)
        DiagTrace.log("POOL_SWEEP", finalReport.summaryLine)
        return finalReport
    }

    companion object {
        const val DEFAULT_WAVE_SIZE = 120
    }
}
