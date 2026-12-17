package dev.nova.finder.addon

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class AddonFinder(private val ctx: Context) {

    private val funnel = Funnel("add-" + System.currentTimeMillis())
    private val pool = AddonPool(ctx)
    private val gate = BaseGate()
    private val harvest = BaseHarvester(ctx, pool)
    private val client = ManifestClient()
    private val probe = AddonProbe()
    private val serverPool = ServerPoolBridge(ctx)
    private val frames_ = FrameProbe(ctx)
    private val blocked = CountryGate()

    data class RunReport(val addons: Int, val streamUrls: Int, val entered: Int, val auditOk: Boolean)

    fun run(budgetMs: Long = 180_000, workers: Int = 6): RunReport {
        val deadline = System.currentTimeMillis() + budgetMs
        ColdSpare.install(ctx, pool)

        val bases = harvest.collect(deadline)
        val work = bases.take(pool.capacity - pool.size()).toMutableList()
        work.forEach { funnel.admit() }

        val accepted = AtomicInteger(0)
        val streams = AtomicInteger(0)
        val exec = Executors.newFixedThreadPool(workers)

        work.forEach { base ->
            exec.execute {
                if (System.currentTimeMillis() > deadline) {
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
                if (score < 20) { y.record("probe", "manifest.bad"); return@execute }

                // catalogue first when the addon has one, known id otherwise
                val items = m.catalogs.firstOrNull()?.let { c ->
                    val t = c.type ?: m.types.first()
                    val cid = c.id ?: return@let null
                    client.catalog(base, t, cid, 0)
                } ?: 0

                val (probeType, probeMeta) = client.sampleId(m)
                    ?: run { y.record("probe", "manifest.bad"); return@execute }
                val probeId = client.videoId(base, probeType, probeMeta)
                val live = client.streams(base, probeType, probeId) ?: emptyList()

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
                if (added) { accepted.incrementAndGet(); funnel.record("pool", "pool.add") }
                else funnel.record("pool", "pool.dup")
            }
        }

        exec.shutdown()
        runCatching { exec.awaitTermination((deadline - System.currentTimeMillis()).coerceAtLeast(5_000), TimeUnit.MILLISECONDS) }

        pool.flush()
        handoff()
        val audit = funnel.estimateFunnel()
        return RunReport(accepted.get(), streams.get(), audit.entered, audit.ok)
    }

    private fun handoff() {
        runCatching {
            val dir = File(ctx.filesDir, "handoff").apply { mkdirs() }
            File(dir, "hosts.txt").writeText(pool.top(300).joinToString("\n") { it.base })
        }
    }
}
