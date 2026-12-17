package dev.nova.finder.addon

/** Addon lane candidate: no origin (the base *is* the origin) and no rawHtml. */
data class RawCandidate(
    val url: String,
    val kind: Kind,
    val replay: Map<String, String>,
    val page: String,
) {
    enum class Kind { HLS, DASH, MP4, WEBM }
}

/** Write-then-rename so a kill mid-write cannot leave a half pool behind. */
internal fun atomicWrite(file: java.io.File, text: String) {
    file.parentFile?.mkdirs()
    val tmp = java.io.File(file.parentFile, file.name + ".tmp")
    tmp.writeText(text)
    if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
}

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Per-run outcome ledger. Every admitted candidate must reach exactly one
 * terminal outcome, and the terminal sum must equal `entered`.
 */
class Funnel(val runId: String) {

    private val entered = AtomicInteger(0)
    private val arrivals = ConcurrentHashMap<String, AtomicInteger>()
    private val outcomes = ConcurrentHashMap<String, ConcurrentHashMap<String, AtomicInteger>>()

    fun admit() = entered.incrementAndGet()

    fun arrive(stage: String) =
        arrivals.getOrPut(stage) { AtomicInteger() }.incrementAndGet()

    fun record(stage: String, outcome: String) {
        arrive(stage)
        outcomes.getOrPut(stage) { ConcurrentHashMap() }
            .getOrPut(outcome) { AtomicInteger() }
            .incrementAndGet()
    }

    data class Audit(val entered: Int, val sum: Int, val ok: Boolean, val survival: List<Double>, val missing: Int)

    /** Fails the run audit if any candidate is unaccounted for. */
    fun estimateFunnel(): Audit {
        val inCount = entered.get()
        val byStage = outcomes.mapValues { (_, m) -> m.mapValues { it.value.get() } }
        val termSum = TERMINAL.sumOf { terminalCount(it) }
        val missing = inCount - termSum
        val surv = STAGES.map { s ->
            val hit = arrivals[s]?.get() ?: 0
            if (inCount == 0) 0.0 else (hit.toDouble() / inCount).coerceAtMost(1.0)
        }
        return Audit(inCount, termSum, missing == 0 && termSum == inCount, surv, missing)
    }

    private fun terminalCount(key: String): Int =
        outcomes.values.sumOf { m -> m[key]?.get() ?: 0 }

    fun toJson(): JSONObject = JSONObject().apply {
        put("runId", runId)
        put("entered", entered.get())
        put("stages", JSONObject().apply {
            outcomes.forEach { (stage, m) ->
                put(stage, JSONObject().apply { m.forEach { (o, c) -> put(o, c.get()) } })
            }
        })
        val a = estimateFunnel()
        put("audit", JSONObject().apply {
            put("sum", a.sum)
            put("missing", a.missing)
            put("ok", a.ok)
            put("survival", JSONArray(a.survival))
        })
        if (!a.ok) put("unaccounted", a.missing)
    }

    internal companion object {
        val STAGES = listOf("harvest", "gate", "type", "transport", "driver", "sniffer", "unpack", "probe", "pool")
        val TERMINAL = setOf(
            "gate.rejected:junk", "gate.rejected:asset", "gate.rejected:tld", "gate.rejected:shape",
            "page.blank", "page.blocked", "page.timeout",
            "probe.html", "probe.dead", "probe.rejected",
            "pool.add", "pool.dup", "budget.exhausted",
        )
    }
}
