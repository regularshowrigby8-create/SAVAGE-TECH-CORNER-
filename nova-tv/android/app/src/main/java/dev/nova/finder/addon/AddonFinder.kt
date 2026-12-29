package dev.nova.finder.addon

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AddonFinder(
    private val ctx: Context,
    private val logger: (String) -> Unit = {},
    private val onFlush: (() -> Unit)? = null
) {

    private val funnel = Funnel("add-" + System.currentTimeMillis())
    private val pool = AddonPool(ctx)
    private val gate = BaseGate()
    private val harvest = BaseHarvester(ctx, pool)
    private val client = ManifestClient()
    private val probe = AddonProbe()
    private val serverPool = ServerPoolBridge(ctx)
    private val frames_ = FrameProbe(ctx)
    private val blocked = CountryGate()

    data class RunReport(val addons: Int, val streamUrls: Int, val entered: Int, val auditOk: Boolean, val poolSize: Int = 0)

    fun run(
        budgetMs: Long = 240_000,
        workers: Int = DEFAULT_WORKERS,
        targetPool: Int = TARGET_POOL_SIZE
    ): RunReport {
        val goal = targetPool.coerceAtLeast(1)
        if (pool.capacity < goal) pool.capacity = goal
        val existing = pool.size()
        if (existing >= goal) {
            logger("pool already full size=$existing target=$goal")
            onFlush?.invoke()
            return RunReport(0, 0, 0, true, existing)
        }
        logger("start existing=$existing target=$goal budgetMs=$budgetMs workers=$workers")
        val deadline = System.currentTimeMillis() + budgetMs
        ColdSpare.install(ctx, pool)

        // Do not launch a large directory crawl for a nearly full pool. The
        // previous minimum of 500 candidates caused needless requests even
        // when only one or two slots remained.
        val bases = harvest.collect(deadline, maxCandidates = (goal - pool.size()).coerceAtLeast(0))
        val work = bases.take((goal - pool.size()).coerceAtLeast(0)).toMutableList()
        logger("harvested=${bases.size} queued=${work.size} poolAfterColdSpare=${pool.size()}")
        work.forEach { funnel.admit() }

        val accepted = AtomicInteger(0)
        val streams = AtomicInteger(0)
        val exec = Executors.newFixedThreadPool(workers.coerceIn(1, 32))
        val flushLock = Any()

        work.forEach { base ->
            exec.execute {
                // A malformed addon page or one broken upstream must not abort
                // this worker's remaining queued sources. Other reference
                // scrapers isolate failures per addon and still merge good rows.
                try {
                if (System.currentTimeMillis() > deadline || pool.size() >= goal) {
                    funnel.record("budget", "budget.exhausted"); return@execute
                }
                val y = funnel
                val verdict = gate.check(base)
                if (!verdict.pass) { y.record("gate", "gate.rejected:${verdict.reason}"); return@execute }
                if (pool.contains(base)) { y.record("pool", "pool.dup"); return@execute }

                val stub = client.manifest(base) ?: run { y.record("probe", "manifest.bad"); return@execute }
                if (Manifest.validate(stub) != null) { y.record("probe", "manifest.bad"); return@execute }
                val m = client.configured(base, stub) ?: run { y.record("probe", "manifest.bad"); return@execute }
                if (Manifest.validate(m) != null) { y.record("probe", "manifest.bad"); return@execute }
                y.record("probe", "manifest.ok")

                val score = Manifest.score(m, configured = m !== stub)
                if (score < 15) { y.record("probe", "manifest.bad"); return@execute }

                // catalogue first when the addon has one, known id otherwise
                val items = m.catalogs.firstOrNull()?.let { c ->
                    val t = c.type ?: m.types.first()
                    val cid = c.id ?: return@let null
                    client.catalog(base, t, cid, 0)
                } ?: 0

                val samples = if (m.resources.any { it.name.equals("stream", ignoreCase = true) }) {
                    client.sampleIds(m)
                } else {
                    // Catalog/meta-only addons are useful pool entries but have
                    // no stream endpoint to probe. Do not spend three requests
                    // on a known-unsupported endpoint.
                    emptyList()
                }
                if (samples.isEmpty()) {
                    // Still admit catalog/metadata addons to the pool if they pass validation.
                    val addedMeta = pool.add(
                        AddonPool.Entry(
                            base, m.id.orEmpty(), m.name.orEmpty(), m.resourceNames, m.types,
                            m.catalogs.size, items, 0, score, 0,
                            needsConfig = stub.configurable == true,
                        )
                    )
                    if (addedMeta) {
                        val total = accepted.incrementAndGet()
                        funnel.record("pool", "pool.add")
                        if (total % FLUSH_EVERY == 0) {
                            synchronized(flushLock) { pool.flush() }
                            runCatching { onFlush?.invoke() }
                            logger("progress accepted=$total pool=${pool.size()}/$goal streams=${streams.get()}")
                        }
                    } else {
                        funnel.record("pool", "pool.dup")
                    }
                    return@execute
                }
                // Try every declared sample type, not just the first movie id.
                // Series-only addons were previously probed with a movie id and
                // then discarded before their streams could be inspected.
                var live = emptyList<ManifestClient.Stream>()
                for ((type, meta) in samples) {
                    if (System.currentTimeMillis() > deadline) break
                    val probeId = client.videoId(base, type, meta)
                    val found = client.streams(base, type, probeId) ?: continue
                    // A non-empty response can contain only torrents, external
                    // links, or metadata. Keep trying the other declared media
                    // type instead of letting that response hide live streams.
                    if (hasPlayableSample(found)) {
                        live = found
                        break
                    }
                }

                var liveUrls = 0
                var torrents = 0
                var frames = 0
                var externals = 0
                live.forEach { s ->
                    when (s.source) {
                        ManifestClient.Source.URL -> {
                            val url = s.url ?: return@forEach
                            val c = RawCandidate(url, RawCandidate.Kind.HLS, s.headers, base)
                            if (blocked.country(s.countries)) { y.record("probe", "stream.country"); return@forEach }
                            val v = probe.run(c)
                            if (v is AddonProbe.Verdict.Ok) {
                                serverPool.put(c, v.kind, s.bingeGroup ?: m.name.orEmpty())
                                liveUrls++
                                streams.incrementAndGet()
                            }
                        }
                        ManifestClient.Source.FRAME -> {
                            val url = s.url ?: return@forEach
                            val c = frames_.open(url, s.headers) ?: return@forEach
                            serverPool.put(c, RawCandidate.Kind.HLS, m.name.orEmpty())
                            frames++
                            streams.incrementAndGet()
                        }
                        ManifestClient.Source.EXTERNAL -> externals++
                        ManifestClient.Source.TORRENT -> torrents++
                        ManifestClient.Source.YT -> Unit
                    }
                }

                val added = pool.add(
                    AddonPool.Entry(
                        base, m.id.orEmpty(), m.name.orEmpty(), m.resourceNames, m.types,
                        m.catalogs.size, items, liveUrls, score, torrents,
                        needsConfig = stub.configurable == true,
                    )
                )
                if (added) {
                    val total = accepted.incrementAndGet()
                    funnel.record("pool", "pool.add")
                    if (total % FLUSH_EVERY == 0) {
                        synchronized(flushLock) { pool.flush() }
                        runCatching { onFlush?.invoke() }
                        logger("progress accepted=$total pool=${pool.size()}/$goal streams=${streams.get()}")
                    }
                } else funnel.record("pool", "pool.dup")
                } catch (t: Exception) {
                    funnel.record("probe", "worker.exception:${t.javaClass.simpleName}")
                    logger("addon probe isolated failure host=${runCatching { java.net.URL(base).host }.getOrDefault("unknown")} error=${t.javaClass.simpleName}")
                }
            }
        }

        exec.shutdown()
        runCatching { exec.awaitTermination((deadline - System.currentTimeMillis()).coerceAtLeast(5_000), TimeUnit.MILLISECONDS) }

        synchronized(flushLock) { pool.flush() }
        handoff()
        onFlush?.invoke()
        val audit = funnel.estimateFunnel()
        logger("done accepted=${accepted.get()} streams=${streams.get()} pool=${pool.size()}/$goal entered=${audit.entered} ok=${audit.ok}")
        return RunReport(accepted.get(), streams.get(), audit.entered, audit.ok, pool.size())
    }

    private fun handoff() {
        runCatching {
            val dir = File(ctx.filesDir, "handoff").apply { mkdirs() }
            File(dir, "hosts.txt").writeText(pool.top(500).joinToString("\n") { it.base })
        }
    }

    companion object {
        /** Restored purple-version startup target: fill up to a 3,000-addon pool automatically. */
        const val TARGET_POOL_SIZE = 3_000
        /** Keep the boot and manual discovery lanes on the same parallel budget. */
        const val DEFAULT_WORKERS = 28
        // Low-yield runs must publish their first few add-ons immediately; waiting
        // for 25 accepted entries made a 21-entry run look like it found nothing.
        private const val FLUSH_EVERY = 5
    }
}
