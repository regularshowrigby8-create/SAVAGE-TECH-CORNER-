package dev.nova.finder.addon

import android.content.Context
import dev.nova.addon.StremioAddonDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Validator half of the three-engine addon pipeline:
 *  - [StremioAddonDirectory] is the discovery engine (structured directory data,
 *    hosted instances, no code-search noise).
 *  - [BaseHarvester] is a bounded top-up source that streams candidates as each
 *    leg returns (harvest capped at ~25% of the run budget).
 *  - [AddonFinder] fetches manifests, keeps configurable stubs instead of
 *    rejecting them, and sample-probes only the top-ranked candidates.
 *  - [dev.nova.addon.AddonContinuousHarvester] stays off except idle top-up.
 */
class AddonFinder(
    private val ctx: Context,
    private val logger: (String) -> Unit = {},
    private val onFlush: (() -> Unit)? = null,
    private val directory: StremioAddonDirectory? = StremioAddonDirectory()
) {

    private val funnel = Funnel("add-" + System.currentTimeMillis())
    private val pool = AddonPool(ctx)
    private val gate = BaseGate()
    private val harvest = BaseHarvester(ctx, pool)
    private val client = ManifestClient()
    private val probe = AddonProbe()
    private val serverPool = ServerPoolBridge(ctx)
    private val frameProbe = FrameProbe(ctx)
    private val blocked = CountryGate()

    data class RunReport(
        val addons: Int, val streamUrls: Int, val entered: Int,
        val auditOk: Boolean, val poolSize: Int = 0,
        val needsConfig: Int = 0, val tally: Map<String, Int> = emptyMap()
    )

    fun run(
        budgetMs: Long = 240_000,
        workers: Int = DEFAULT_WORKERS,
        targetPool: Int = TARGET_POOL_SIZE,
        harvestFraction: Double = HARVEST_BUDGET_FRACTION,
        /**
         * Bases the app already has installed. They are known-good manifests,
         * so this run must not spend its budget re-fetching them: the trace's
         * seven manifests were fetched at +2.8 s and again at +15.1 s because
         * the finder's pool started empty while 22 addons were installed.
         */
        alreadyInstalled: Set<String> = emptySet()
    ): RunReport = runBlocking(Dispatchers.IO) {

        val goal = targetPool.coerceAtLeast(1)
        if (pool.capacity < goal) pool.capacity = goal
        val existing = pool.size()
        if (existing >= goal) {
            logger("pool already full size=$existing target=$goal")
            onFlush?.invoke()
            return@runBlocking RunReport(0, 0, 0, true, existing)
        }
        val started = System.currentTimeMillis()
        val deadline = started + budgetMs
        // Collect-then-probe was the core starvation flaw: harvest now gets at
        // most a quarter of the budget and streams into the probe queue live.
        val harvestBudget = (budgetMs * harvestFraction).toLong().coerceIn(2_000L, 25_000L)
        val harvestDeadline = started + harvestBudget
        val wanted = (goal - existing).coerceAtLeast(1)
        // Slack covers directory duplicates and stale pool re-entries without
        // shrinking the probe queue as the pool grows.
        val freshCap = (wanted * 3).coerceIn(12, 600)
        logger("start existing=$existing target=$goal budgetMs=$budgetMs harvestBudgetMs=$harvestBudget workers=$workers")
        ColdSpare.install(ctx, pool)

        val channel = Channel<String>(capacity = 256)
        val accepted = AtomicInteger(0)
        val streams = AtomicInteger(0)
        val configuredStubs = AtomicInteger(0)
        val sampleProbeBudget = AtomicInteger(MAX_SAMPLE_PROBES_PER_RUN)
        val flushLock = Any()

        // budgetMs is wall-clock, not per-item: the trace ran 8.0 s -> 52.4 s
        // against `budgetMs=30000` because in-flight HTTP probes each got their
        // own timeout on top of the deadline. The scope is bounded here, so the
        // run returns when it promised to and the funnel reports what it
        // actually finished.
        withTimeoutOrNull(budgetMs.coerceAtLeast(1_000L) + BUDGET_GRACE_MS) {
        coroutineScope {
            // Producer: structured directory first, streaming top-up second.
            // Both feed the same channel so workers start probing immediately.
            launch(Dispatchers.IO) {
                val dir = directory
                if (dir != null) {
                    val left = harvestDeadline - System.currentTimeMillis()
                    if (left > 0) {
                        withTimeoutOrNull(left) {
                            val result = dir.fetchCatalog(includeGithub = false)
                            logger("directory discovered=${result.addons.size} source=${result.sourceLabel}")
                            var sent = 0
                            for (addon in result.addons) {
                                if (sent >= freshCap || System.currentTimeMillis() >= harvestDeadline) break
                                val base = addon.manifestUrl
                                    .substringBefore('?')
                                    .removeSuffix("/manifest.json")
                                    .removeSuffix("/")
                                    .plus("/")
                                if (!base.startsWith("https://") || pool.contains(base)) continue
                                if (base in alreadyInstalled) {
                                    funnel.record("gate", "gate.skipped:installed")
                                    continue
                                }
                                if (!gate.check(base).pass) {
                                    funnel.admit()
                                    funnel.record("gate", "gate.rejected:directory")
                                    continue
                                }
                                val queued = runCatching { channel.send(base) }.isSuccess
                                if (!queued) break
                                funnel.admit()
                                sent++
                            }
                        }
                    }
                }
                val left = harvestDeadline - System.currentTimeMillis()
                if (left > 0) {
                    harvest.collectInto(
                        sink = channel,
                        deadline = harvestDeadline,
                        maxCandidates = freshCap,
                        skip = { base ->
                        pool.contains(base) ||
                            base in alreadyInstalled ||
                            (base.trimEnd('/') + "/") in alreadyInstalled
                    }
                    )
                }
                channel.close()
            }

            // Validation workers consume candidates as they arrive.
            repeat(workers.coerceIn(1, 64)) {
                launch(Dispatchers.IO) {
                    for (base in channel) {
                        if (System.currentTimeMillis() > deadline || pool.size() >= goal) {
                            funnel.record("budget", "budget.exhausted")
                            // Keep draining the channel so the producer never deadlocks.
                            continue
                        }
                        val y = funnel
                        val verdict = gate.check(base)
                        if (!verdict.pass) {
                            y.record("gate", "gate.rejected:${verdict.reason}")
                            continue
                        }
                        if (pool.contains(base)) {
                            y.record("pool", "pool.dup")
                            continue
                        }
                        try {
                            validateAndAdmit(base, deadline, y, accepted, streams,
                                configuredStubs, sampleProbeBudget, flushLock)
                        } catch (t: kotlinx.coroutines.CancellationException) {
                            throw t
                        } catch (t: Exception) {
                            funnel.record("probe", "worker.exception:${t.javaClass.simpleName}")
                            logger("addon probe isolated failure host=${runCatching { java.net.URL(base).host }.getOrDefault("unknown")} error=${t.javaClass.simpleName}")
                        }
                    }
                }
            }
        }
        }

        synchronized(flushLock) { pool.flush() }
        handoff()
        onFlush?.invoke()
        val audit = funnel.estimateFunnel()
        val tally = funnel.tally()
        val elapsed = System.currentTimeMillis() - started
        logger("done accepted=${accepted.get()} streams=${streams.get()} needsConfig=${configuredStubs.get()} " +
            "pool=${pool.size()}/$goal entered=${audit.entered} ok=${audit.ok} elapsedMs=$elapsed " +
            "overBudget=${elapsed > budgetMs} tally=$tally")
        return@runBlocking RunReport(accepted.get(), streams.get(), audit.entered, audit.ok, pool.size(),
            configuredStubs.get(), tally)
    }

    private fun validateAndAdmit(
        base: String,
        deadline: Long,
        y: Funnel,
        accepted: AtomicInteger,
        streams: AtomicInteger,
        configuredStubs: AtomicInteger,
        sampleProbeBudget: AtomicInteger,
        flushLock: Any
    ) {
        val stub = client.manifest(base) ?: run { y.record("probe", "manifest.bad"); return }
        if (Manifest.validate(stub) != null) { y.record("probe", "manifest.bad"); return }
        // A configurable addon's /configure is usually an HTML page. Keep the
        // stub with needsConfig=true and let the stream probe decide.
        val m = client.configured(base, stub)
        if (Manifest.validate(m) != null) { y.record("probe", "manifest.bad"); return }
        y.record("probe", "manifest.ok")
        if (m.needsConfig) y.record("probe", "manifest.needsConfig")

        val score = Manifest.score(m, configured = !m.needsConfig && m !== stub)
        if (score < 15) { y.record("probe", "manifest.bad"); return }

        // NOT fetched. The item count only fed the score, and it cost a full
        // catalogue download per addon: the trace's 555 KB `series/top` and
        // 628 KB `imdbRating` fetches at +15.9 s were this line, not
        // navigation. Manifest shape is enough to rank an addon; catalogues
        // belong to the catalogue loader, which has its own cache.
        val catalogCount = m.catalogs.size

        // Only top-ranked addons pay for sample-stream probing. The rest are
        // admitted from their manifest (or flagged needsConfig) immediately.
        val mayProbe = score >= 40 && sampleProbeBudget.getAndUpdate { (it - 1).coerceAtLeast(0) } > 0 &&
            m.resources.any { it.name.equals("stream", ignoreCase = true) }
        var liveUrls = 0
        var torrents = 0
        var frames = 0
        if (mayProbe) {
            val samples = client.sampleIds(m)
            val found = samples.firstNotNullOfOrNull { (type, meta) ->
                if (System.currentTimeMillis() > deadline) return@firstNotNullOfOrNull null
                val probeId = client.videoId(base, type, meta)
                val candidate = client.streams(base, type, probeId) ?: return@firstNotNullOfOrNull null
                if (hasPlayableSample(candidate)) candidate else null
            }.orEmpty()
            found.forEach { s ->
                when (s.source) {
                    ManifestClient.Source.URL -> {
                        val url = s.url ?: return@forEach
                        // Regional editions are skipped silently: a per-stream
                        // skip is not a per-candidate funnel outcome.
                        if (blocked.country(s.countries)) return@forEach
                        val c = RawCandidate(url, RawCandidate.Kind.HLS, s.headers, base)
                        val v = probe.run(c)
                        if (v is AddonProbe.Verdict.Ok) {
                            serverPool.put(c, v.kind, s.bingeGroup ?: m.name.orEmpty())
                            liveUrls++
                            streams.incrementAndGet()
                        }
                    }
                    ManifestClient.Source.FRAME -> {
                        val url = s.url ?: return@forEach
                        val c = frameProbe.open(url, s.headers) ?: return@forEach
                        serverPool.put(c, RawCandidate.Kind.HLS, m.name.orEmpty())
                        frames++
                        streams.incrementAndGet()
                    }
                    // External/YouTube cards are not playable URLs of our own.
                    ManifestClient.Source.TORRENT -> torrents++
                    else -> Unit
                }
            }
        }

        val entry = AddonPool.Entry(
            base, m.id.orEmpty(), m.name.orEmpty(), m.resourceNames, m.types,
            m.catalogs.size, catalogCount, liveUrls, score, torrents,
            needsConfig = m.needsConfig || stub.configurable == true
        )
        if (pool.add(entry)) {
            val total = accepted.incrementAndGet()
            val outcome = when {
                entry.needsConfig -> "pool.add_needs_config"
                liveUrls > 0 || frames > 0 -> "pool.add_streams"
                else -> "pool.add_meta"
            }
            funnel.record("pool", outcome)
            if (entry.needsConfig) configuredStubs.incrementAndGet()
            if (total == 1 || total % FLUSH_EVERY == 0) {
                synchronized(flushLock) { pool.flush() }
                runCatching { onFlush?.invoke() }
                logger("progress accepted=$total pool=${pool.size()} streams=${streams.get()} needsConfig=${configuredStubs.get()}")
            }
        } else funnel.record("pool", "pool.dup")
    }

    private fun handoff() {
        runCatching {
            val dir = File(ctx.filesDir, "handoff").apply { mkdirs() }
            File(dir, "hosts.txt").writeText(pool.top(500).joinToString("\n") { it.base })
            // Persist the funnel ledger so "check your funnel log" is possible
            // on-device and from diagnostics, not just in transient logcat.
            File(dir, "funnel-last.json").writeText(funnel.toJson().toString(2))
        }
    }

    companion object {
        /** Startup target for the expanded addon pool. */
        const val TARGET_POOL_SIZE = 10_000
        /** Quiet boot uses a smaller worker count so playback is never starved. */
        const val DEFAULT_WORKERS = 64
        const val QUIET_WORKERS = 12
        /** Harvest streams into the probe queue for at most 25% of the budget. */
        const val HARVEST_BUDGET_FRACTION = 0.25
        /** Manifest-ranking gate on expensive sample-stream probing. */
        const val MAX_SAMPLE_PROBES_PER_RUN = 48
        /**
         * Grace on top of [run]'s budget before the whole scope is cancelled:
         * enough for one in-flight manifest probe to unwind, never the 14 s the
         * trace spent past a 30 s budget.
         */
        const val BUDGET_GRACE_MS = 2_000L
        private const val FLUSH_EVERY = 250
    }
}
