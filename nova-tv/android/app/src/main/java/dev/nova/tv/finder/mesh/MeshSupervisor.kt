package dev.nova.tv.finder.mesh

import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.finder.TitleRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Runs the registered systems for one title and returns a [Reservoir].
 *
 * Budgets are per session and per system; **nothing waits on another system**.
 * A system that never answers costs its own share and no more, which is the
 * difference between this and the `awaitAll()` in the play-first lane that held
 * a finished 3.086 s answer until the slowest sniffer returned at 12.011 s.
 */
class MeshSupervisor(
    private val systems: List<SourceSystem>,
    private val clock: () -> Long = System::currentTimeMillis
) {
    /** Per-system history; survives sessions so a proven system gets more next time. */
    private class Arm {
        val checks = AtomicInteger(0)
        val emitted = AtomicInteger(0)
        val families = AtomicInteger(0)
        @Volatile var lastPermits: Int = 1
    }

    private val arms = ConcurrentHashMap<String, Arm>()
    private val sessions = AtomicInteger(0)

    /**
     * One session. [phaseMs] is the whole mesh's wall clock; [permits] is how
     * many systems may be in flight at once (the spec's 12 for a detail phase).
     */
    suspend fun run(
        request: TitleRequest,
        phaseMs: Long = PHASE_DETAIL_MS,
        permits: Int = PERMITS
    ): Reservoir {
        val started = clock()
        val reservoir = Reservoir()
        val gate = DynamicGate(permits = permits, deadlineAtMs = started + phaseMs, clock = clock)
        val stats = ConcurrentHashMap<String, MeshYield>()

        fun shareOf(system: SourceSystem): Int {
            // UCB-ish: base weight, explore bonus while the system is unmeasured,
            // exploitation bonus once it has produced distinct families.
            val arm = arms.getOrPut(system.id.slug) { Arm() }
            val total = arms.values.sumOf { it.checks.get() }.coerceAtLeast(1)
            val n = arm.checks.get().coerceAtLeast(1)
            val avgYield = arm.families.get().toDouble() / n
            val explore = if (arm.checks.get() == 0) 1.0 else sqrt(2.0 * ln(total + 1.0) / n)
            val score = system.weight * (avgYield + explore)
            return score.coerceIn(0.35, 6.0).toInt().coerceAtLeast(1)
        }

        val sink = object : MeshSink {
            override suspend fun emit(system: SystemId, candidates: List<MeshCandidate>) {
                if (candidates.isEmpty()) return
                val before = reservoir.familyCount()
                val added = reservoir.addAll(candidates)
                val introduced = (reservoir.familyCount() - before).coerceAtLeast(0)
                val arm = arms.getOrPut(system.slug) { Arm() }
                arm.emitted.addAndGet(added)
                arm.families.addAndGet(introduced)
                val y = stats[system.slug] ?: MeshYield(system)
                stats[system.slug] = y.copy(
                    emitted = y.emitted + added,
                    families = arm.families.get(),
                    elapsedMs = clock() - started
                )
            }

            override fun checked(system: SystemId, n: Int) {
                arms.getOrPut(system.slug) { Arm() }.checks.addAndGet(n)
                stats[system.slug] = (stats[system.slug] ?: MeshYield(system)).copy(
                    checks = arms.getValue(system.slug).checks.get(),
                    elapsedMs = clock() - started
                )
            }

            override fun families(): Int = reservoir.familyCount()
        }

        val eligible = systems.filter { system ->
            val ok = runCatching { system.supports(request) }.getOrDefault(false)
            val ready = ok && system.configured()
            if (!ready) {
                stats[system.id.slug] = MeshYield(
                    system = system.id,
                    reason = if (ok) "skipped=setup" else "skipped=unsupported"
                )
            }
            ready
        }

        sessions.incrementAndGet()
        DiagTrace.log(
            "MESH",
            "start systems=${eligible.size}/${systems.size} phaseMs=$phaseMs permits=$permits title=${request.meta.name}"
        )

        coroutineScope {
            for (system in eligible) {
                val share = shareOf(system)
                val delayMs = when (system.tier) {
                    Tier.INSTANT, Tier.PRIMARY -> 0L
                    Tier.RAMP -> RAMP_DELAY_MS
                    Tier.BACKGROUND -> BACKGROUND_DELAY_MS
                    Tier.PIPELINE -> 0L
                }
                // Ramp/browseable systems still start at t=0 when families are
                // scarce; the delay only holds while the reservoir is healthy.
                val effectiveDelay = if (system.tier == Tier.RAMP && reservoir.familyCount() < RAMP_FAMILY_TARGET) 0L else delayMs
                arms.getOrPut(system.id.slug) { Arm() }.lastPermits = share
                stats[system.id.slug] = (stats[system.id.slug] ?: MeshYield(system.id)).copy(sharePermits = share)
                launch(Dispatchers.IO) {
                    if (effectiveDelay > 0) kotlinx.coroutines.delay(effectiveDelay)
                    val systemStart = clock()
                    val completed = withTimeoutOrNull((phaseMs - effectiveDelay).coerceAtLeast(1L)) {
                        runCatching { system.run(request, gate, sink) }.isSuccess
                    } ?: false
                    val elapsed = clock() - systemStart
                    val y = stats[system.id.slug] ?: MeshYield(system.id)
                    stats[system.id.slug] = y.copy(
                        elapsedMs = elapsed,
                        sharePermits = share,
                        reason = when {
                            y.reason.isNotEmpty() -> y.reason
                            completed -> "done"
                            gate.expired -> "deadline"
                            else -> "timeout"
                        }
                    )
                    DiagTrace.log(
                        "MESH",
                        "sys=${system.id.slug} tier=${system.tier} share=$share checks=${y.checks} " +
                            "emitted=${y.emitted} families=${y.families} elapsedMs=$elapsed " +
                            "reason=${stats.getValue(system.id.slug).reason}"
                    )
                }
            }
        }

        lastYields = stats.values.sortedWith(compareByDescending<MeshYield> { it.families }.thenByDescending { it.emitted })
        DiagTrace.log(
            "MESH",
            "done families=${reservoir.familyCount()} candidates=${reservoir.size()} " +
                "elapsedMs=${clock() - started} systems=${eligible.size}"
        )
        return reservoir
    }

    /** Last session's per-system yields, for the Sources sheet and DiagTrace readers. */
    @Volatile
    var lastYields: List<MeshYield> = emptyList()
        private set

    fun systems(): List<SourceSystem> = systems

    /** Human-readable one-liner for the assistant ("why is this title empty?"). */
    fun explain(): String = lastYields.joinToString("; ") { y ->
        "${y.system} ${if (y.reason.isNotEmpty()) y.reason else "families=${y.families}"}"
    }

    companion object {
        const val PHASE_DETAIL_MS = 20_000L
        const val PERMITS = 12
        const val RAMP_DELAY_MS = 6_000L
        const val BACKGROUND_DELAY_MS = 9_000L
        /** Below this many distinct families the ramp systems start at t=0. */
        const val RAMP_FAMILY_TARGET = 6
    }
}
