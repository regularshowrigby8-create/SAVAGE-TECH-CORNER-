package dev.nova.finder.server

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Control loop over the funnel audit. Turns "we are short" into one concrete
 * action from a cost-ordered ladder. Never fires the same rung twice.
 */
class ShortfallController(
    private val funnel: Funnel,
    private val target: Int,
) {

    enum class Rung(val action: String, val costMs: Long) {
        LAST_GOOD("pool.restore", 300),
        RELAX_GATE("gate.relax", 0),
        COLD_SPARE("pool.spare", 100),
        ALT_ENGINE("harvest.alt", 4_000),
        SIBLING_SWAP("page.sibling", 6_000),
        GHOST_MODE("harvest.ghost", 9_000),
        ASK_USER("user.rescue", 0),
    }

    data class Shortfall(val pool: Int, val deficit: Int, val missing: Int, val deadStage: String?, val broken: Boolean)

    private val fired = ConcurrentHashMap.newKeySet<Rung>()
    private val decisions = CopyOnWriteArrayList<JSONObject>()

    /** Floor per stage, in order. Below these, the stage is the diagnosis. */
    private val floor = doubleArrayOf(0.05, 0.30, 0.15, 0.10, 0.10, 0.05, 0.01, 0.05, 0.0)

    fun onTick(pool: Int, elapsedMs: Long, budgetMs: Long): Rung? {
        val a = funnel.estimateFunnel()
        val s = shortfall(a, pool)
        if (!s.broken && s.deficit <= 0) return null
        val rung = choose(s, pool) ?: return null
        decisions += JSONObject().apply {
            put("at", System.currentTimeMillis())
            put("action", rung.action)
            put("pool", s.pool); put("deficit", s.deficit)
            put("missing", s.missing); put("deadStage", s.deadStage.orEmpty())
            put("elapsedMs", elapsedMs); put("budgetMs", budgetMs)
        }
        return rung
    }

    private fun shortfall(a: Funnel.Audit, pool: Int): Shortfall {
        var dead: String? = null
        for (i in 0 until a.survival.size - 1) {
            if (a.survival[i] < floor[i] && (a.survival.getOrNull(i + 1) ?: 0.0) > 0.02) {
                dead = Funnel.STAGES[i]; break
            }
        }
        return Shortfall(pool, target - pool, a.missing, dead, a.missing > 0 || pool == 0)
    }

    /** Cost-ordered; the first rung whose predicate holds and that has not fired wins. */
    private fun choose(s: Shortfall, pool: Int): Rung? {
        for (r in Rung.entries.sortedBy { it.costMs }) {
            if (r in fired) continue
            if (holds(r, s, pool)) { fired += r; return r }
        }
        return null
    }

    private fun holds(r: Rung, s: Shortfall, pool: Int): Boolean = when (r) {
        Rung.RELAX_GATE   -> s.missing > 0 || s.deadStage == "gate"
        Rung.SIBLING_SWAP -> s.deadStage == "probe" || s.deadStage == "unpack" || s.deadStage == "driver"
        Rung.ALT_ENGINE   -> s.deadStage == "harvest" || s.deficit >= target / 2
        Rung.GHOST_MODE   -> s.deadStage == "harvest" && s.deficit >= target / 4
        Rung.LAST_GOOD    -> pool == 0
        Rung.COLD_SPARE   -> pool < 5
        Rung.ASK_USER     -> pool < target / 4
    }

    fun toJson(): JSONArray = JSONArray().apply { decisions.forEach { put(it) } }
}
