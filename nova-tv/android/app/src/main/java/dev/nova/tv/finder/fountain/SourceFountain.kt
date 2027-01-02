package dev.nova.tv.finder.fountain

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.finder.CatalogueIdentity
import dev.nova.tv.finder.TitleRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/**
 * One checkable offer from a spout.
 *
 * The offer owns its own check closure: a native provider knows how to resolve
 * itself, a pool entry knows how to probe itself. The fountain never learns what
 * kind of thing it is checking, which is why it can pour from any lane without
 * knowing any lane's internals.
 */
class FountainOffer(
    val providerId: String,
    val familyKey: String,
    val label: String,
    private val check: suspend () -> Stream?
) {
    suspend fun run(): Stream? = check()
}

/** Supplies offers in growing waves. Opened per title session. */
interface FountainSpout {
    val id: String
    suspend fun pour(wave: Int, size: Int, exclude: Set<String>): List<FountainOffer>
}

/** A batch handed to the caller: only what is new since the last batch. */
data class PouredBatch(
    val wave: Int,
    val streams: List<Stream>,
    val stats: FountainLedger.Stats,
    val families: Int,
    /** Reservoir target reached: "enough to play", not "the fountain stopped". */
    val enough: Boolean
)

/** Whole-session result, for DiagTrace and the detail metrics line. */
data class FountainResult(
    val streams: List<Stream>,
    val stats: FountainLedger.Stats,
    val waves: Int,
    val families: Int,
    val exhausted: Boolean,
    val elapsedMs: Long
)

/**
 * The fountain: waves of cheap checks pouring into one reservoir.
 *
 * This is a **gear, not the machine**. It owns its own spec, phase gate, ledger,
 * reservoir and publication cadence; it is started by the screen, cancelled by
 * the screen, and delivers batches to whoever asked. It never touches
 * `SourceEngine`'s state, never cancels another producer and cannot be starved
 * by one. If the play-first lane finds the answer first, the fountain simply
 * keeps pouring into a reservoir nobody has to read.
 */
class SourceFountain(
    private val spouts: List<FountainSpout>,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Trickle interval once the target is reached; injectable for tests. */
    private val trickleEveryMs: Long = FountainConfig.TRICKLE_EVERY_MS
) {
    val gate = FountainGate(FountainConfig.DETAIL_CONCURRENCY)

    @Volatile
    var phase: FountainPhase = FountainPhase.DETAIL
        private set

    /** Phase changes are gate changes, never cancellations. */
    suspend fun setPhase(next: FountainPhase) {
        if (phase == next) return
        phase = next
        gate.setLimit(next.concurrency)
        DiagTrace.log("FOUNTAIN", "phase=" + next.name + " concurrency=" + next.concurrency)
    }

    private val lock = Any()
    private val reservoir = LinkedHashMap<String, Stream>()
    private val pending = ArrayList<Stream>()

    fun size(): Int = synchronized(lock) { reservoir.size }

    fun families(): Int = synchronized(lock) { reservoir.values.mapTo(HashSet()) { it.fountainFamily() }.size }

    fun snapshot(): List<Stream> = synchronized(lock) { reservoir.values.toList() }

    /**
     * Pours until the trickle ceiling, exhaustion, the check budget or
     * cancellation. [onBatch] is called on the caller's coroutine, coalesced:
     * one candidate publishes instantly, then at most one batch per 250 ms or
     * per 8 new streams — a thousand arrivals must not recompose a screen a
     * thousand times.
     */
    suspend fun pour(
        request: TitleRequest,
        identity: CatalogueIdentity,
        initial: List<Stream> = emptyList(),
        onBatch: suspend (PouredBatch) -> Unit
    ): FountainResult {
        val started = clock()
        val ledger = FountainLedger()
        var wave = 0
        var lastEmitMs = 0L
        var lastEmitCount = 0
        var enough = false

        if (initial.isNotEmpty()) {
            addAll(initial)
            DiagTrace.log("FOUNTAIN", "seed local=" + initial.size + " streams=" + size())
            lastEmitMs = clock()
            lastEmitCount = size()
            enough = targetReached()
            onBatch(PouredBatch(0, drainPending(), ledger.stats(), families(), enough))
        }

        while (coroutineContext.isActive && wave < FountainConfig.MAX_WAVES) {
            val checked = ledger.checkedCount
            if (checked >= FountainConfig.MAX_CHECKED) break
            val reached = targetReached()
            if (reached && size() >= FountainConfig.TRICKLE_TARGET_STREAMS) break
            if (reached) {
                enough = true
                // Trickle, do not stop: one wave per interval while the viewer
                // watches, so failover depth keeps growing after first frame.
                delay(trickleEveryMs)
            }

            val batchSize = FountainConfig.waveSize(wave)
            val exclude = ledger.triedIds()
            val offers = ArrayList<FountainOffer>()
            val seen = HashSet<String>()
            for (spout in spouts) {
                val poured = runCatching { spout.pour(wave, batchSize, exclude + seen) }.getOrDefault(emptyList())
                for (offer in poured) if (seen.add(offer.providerId)) offers += offer
            }
            if (offers.isEmpty()) {
                DiagTrace.log(
                    "FOUNTAIN",
                    "exhausted wave=$wave streams=" + size() + " families=" + families() + " " + ledger.stats().line
                )
                break
            }

            DiagTrace.log(
                "FOUNTAIN",
                "wave=" + wave + " offers=" + offers.size + " streams=" + size() +
                    " families=" + families() + " " + ledger.stats().line + " phase=" + phase.name
            )

            coroutineScope {
                for (offer in offers) {
                    launch(Dispatchers.IO) {
                        val produced = gate.withPermit {
                            try {
                                offer.run().also { stream ->
                                    if (stream != null) {
                                        ledger.recordFound()
                                        add(stream)
                                    } else {
                                        ledger.recordAbsent()
                                    }
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                ledger.recordFailed()
                                null
                            }
                        }
                        ledger.markChecked(offer.providerId)
                        if (produced != null || clock() - lastEmitMs >= FountainConfig.EMIT_COALESCE_MS ||
                            pendingCount() >= FountainConfig.EMIT_COALESCE_COUNT
                        ) {
                            val batch = drainPending()
                            if (batch.isNotEmpty()) {
                                lastEmitMs = clock()
                                lastEmitCount = size()
                                enough = targetReached()
                                onBatch(PouredBatch(wave, batch, ledger.stats(), families(), enough))
                            }
                        }
                    }
                }
            }

            wave++
        }

        val tail = drainPending()
        if (tail.isNotEmpty()) onBatch(PouredBatch(wave, tail, ledger.stats(), families(), targetReached()))
        val result = FountainResult(
            streams = snapshot(),
            stats = ledger.stats(),
            waves = wave,
            families = families(),
            exhausted = wave >= FountainConfig.MAX_WAVES || ledger.checkedCount >= FountainConfig.MAX_CHECKED,
            elapsedMs = clock() - started
        )
        DiagTrace.log(
            "FOUNTAIN",
            "session waves=" + wave + " streams=" + result.streams.size + " families=" + result.families +
                " " + result.stats.line + " elapsedMs=" + result.elapsedMs
        )
        return result
    }

    private fun targetReached(): Boolean =
        size() >= FountainConfig.TARGET_STREAMS || families() >= FountainConfig.TARGET_FAMILIES

    private fun add(stream: Stream) {
        val url = stream.url?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val key = url + "|" + (stream.behaviorHints?.proxyHeaders?.request?.hashCode() ?: 0)
        synchronized(lock) {
            if (reservoir.containsKey(key)) return
            if (reservoir.size >= FountainConfig.RESERVOIR_CAP) {
                DiagTrace.log("FOUNTAIN", "reservoir full at " + FountainConfig.RESERVOIR_CAP + ", dropping " + stream.name.orEmpty())
                return
            }
            reservoir[key] = stream
            pending += stream
        }
    }

    private fun addAll(streams: List<Stream>) = streams.forEach { add(it) }

    private fun pendingCount(): Int = synchronized(lock) { pending.size }

    private fun drainPending(): List<Stream> = synchronized(lock) {
        if (pending.isEmpty()) return emptyList()
        val out = pending.toList()
        pending.clear()
        out
    }
}
