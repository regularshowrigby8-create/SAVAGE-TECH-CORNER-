package dev.nova.finder.addon

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Per-run outcome ledger for the addon lane. */
class Funnel(val runId: String) {
    private val entered = AtomicInteger(0)
    private val arrivals = ConcurrentHashMap<String, AtomicInteger>()
    private val outcomes = ConcurrentHashMap<String, ConcurrentHashMap<String, AtomicInteger>>()

    fun admit() = entered.incrementAndGet()
    fun arrive(stage: String) = arrivals.getOrPut(stage) { AtomicInteger() }.incrementAndGet()
    fun record(stage: String, outcome: String) {
        arrive(stage)
        outcomes.getOrPut(stage) { ConcurrentHashMap() }
            .getOrPut(outcome) { AtomicInteger() }.incrementAndGet()
    }

    data class Audit(val entered: Int, val sum: Int, val ok: Boolean, val survival: List<Double>, val missing: Int)

    fun estimateFunnel(): Audit {
        val inCount = entered.get()
        // Count every terminal outcome once, including gate reasons and
        // isolated worker failures added by newer probes. A missing outcome is
        // a real accounting bug; an `ok` flag must not hide it.
        val termSum = outcomes.values.sumOf { values ->
            values.entries.sumOf { (outcome, count) ->
                if (isTerminal(outcome)) count.get() else 0
            }
        }
        val missing = inCount - termSum
        val survival = STAGES.map { stage ->
            val hit = arrivals[stage]?.get() ?: 0
            if (inCount == 0) 0.0 else (hit.toDouble() / inCount).coerceAtMost(1.0)
        }
        return Audit(inCount, termSum, missing == 0 && termSum == inCount, survival, missing)
    }

    /** Flat tally of every recorded outcome, for the persisted funnel log. */
    fun tally(): Map<String, Int> = outcomes.entries.flatMap { (stage, values) ->
        values.entries.map { (outcome, count) -> "$stage.$outcome" to count.get() }
    }.toMap()

    fun toJson(): JSONObject = JSONObject().apply {
        put("runId", runId); put("entered", entered.get())
        put("stages", JSONObject().apply {
            outcomes.forEach { (stage, values) ->
                put(stage, JSONObject().apply { values.forEach { (outcome, count) -> put(outcome, count.get()) } })
            }
        })
        val audit = estimateFunnel()
        put("audit", JSONObject().apply {
            put("sum", audit.sum); put("missing", audit.missing); put("ok", audit.ok)
            put("survival", JSONArray(audit.survival))
        })
        if (!audit.ok) put("unaccounted", audit.missing)
    }

    private fun isTerminal(outcome: String): Boolean =
        outcome in TERMINAL || outcome.startsWith("gate.rejected:") || outcome.startsWith("worker.exception:")

    private companion object {
        val STAGES = listOf("harvest", "gate", "probe", "pool")

        /**
         * `manifest.needsConfig` is terminal: a configurable addon whose
         * `/configure` served an HTML page stops at the probe stage by design,
         * is admitted as a stub, and is not extracted from until the viewer
         * configures it. Counting it as a leak hid real accounting.
         */
        val TERMINAL = setOf(
            "manifest.bad", "manifest.needsConfig", "stream.dead", "pool.add", "pool.add_streams",
            "pool.add_meta", "pool.add_needs_config", "pool.dup", "budget.exhausted"
        )
    }
}
