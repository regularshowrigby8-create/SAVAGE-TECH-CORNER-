package app.nova.plane.v3

import app.nova.plane.api.FamilyId
import java.util.concurrent.ConcurrentHashMap

/**
 * Asymmetric per-family credit ledger from `nova-engine-core.md` §13.
 *
 * - **Credit is aggressive**: one success at rung N lowers the family floor to `min(cur, N - 1)`.
 * - **Debit is patient**: three consecutive failures raise the floor by 1 (capped at rung 5).
 */
class CreditLedger {
    private val floor = ConcurrentHashMap<String, Int>()
    private val strikes = ConcurrentHashMap<String, Int>()

    fun floorFor(family: FamilyId): Int = floor[family.v] ?: 0

    fun credit(family: FamilyId, succeededAtRung: Int) {
        strikes[family.v] = 0
        val cur = floor[family.v] ?: 0
        if (succeededAtRung > 0) {
            floor[family.v] = minOf(cur, succeededAtRung - 1)
        } else {
            floor[family.v] = 0
        }
    }

    fun debit(family: FamilyId) {
        val next = (strikes[family.v] ?: 0) + 1
        if (next >= 3) {
            strikes[family.v] = 0
            val cur = floor[family.v] ?: 0
            floor[family.v] = (cur + 1).coerceAtMost(5)
        } else {
            strikes[family.v] = next
        }
    }

    fun snapshot(): Map<String, Int> = HashMap(floor)
}
