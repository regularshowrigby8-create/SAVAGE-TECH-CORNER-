package app.nova.plane.v3

import app.nova.plane.api.FamilyId
import app.nova.plane.api.SourceId

/**
 * Ladder solver ABI from `nova-engine-core.md` §11.
 *
 * A solver does not declare a challenged or higher-rung host dead; it emits
 * [Solved.Promote] naming the rung required next.
 */
data class SolveCtx(
    val budgetMs: Long = 4_500L,
    val profileId: Int = 0,
    val clockMs: () -> Long = { System.currentTimeMillis() }
)

data class LadderRow(
    val id: SourceId,
    val family: FamilyId,
    val obstacles: ObstacleSet = ObstacleSet.NONE,
    val minRung: Int = obstacles.minRung,
    val url: String
)

sealed interface Solved {
    data class Media(val url: String, val headers: Map<String, String> = emptyMap(), val height: Int = 0) : Solved
    data class Promote(val toRung: Int, val why: String) : Solved
    data class Failed(val reason: String, val elapsedMs: Long) : Solved
}

interface LadderSolver {
    val rung: Int
    suspend fun solve(row: LadderRow, ctx: SolveCtx): Solved
}

class Ladder(
    private val solvers: Array<LadderSolver>,
    private val credits: CreditLedger = CreditLedger()
) {
    suspend fun resolve(row: LadderRow, ctx: SolveCtx): Solved {
        var rung = maxOf(row.minRung, credits.floorFor(row.family)).coerceAtLeast(0)
        val t0 = ctx.clockMs()
        while (rung < solvers.size) {
            val elapsed = ctx.clockMs() - t0
            if (elapsed > ctx.budgetMs) return Solved.Failed("timeout", elapsed)
            val solver = solvers[rung]
            when (val r = solver.solve(row, ctx)) {
                is Solved.Media -> {
                    credits.credit(row.family, rung)
                    return r
                }
                is Solved.Failed -> {
                    credits.debit(row.family)
                    return r
                }
                is Solved.Promote -> {
                    rung = maxOf(rung + 1, r.toRung)
                }
            }
        }
        return Solved.Failed("needs_rung", ctx.clockMs() - t0)
    }
}
