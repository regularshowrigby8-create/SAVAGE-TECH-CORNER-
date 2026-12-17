package dev.nova.finder.server

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

class ServerFinder(private val ctx: Context) {

    private val funnel = Funnel("srv-" + System.currentTimeMillis())
    private val pool = ServerPool(ctx)
    private val gate = HostGate()
    private val harvester = Harvester(ctx, pool)
    private val typer = SiteTyper()
    private val transport = Transport(ctx)
    private val driver = WebDriver(ctx, transport)
    private val sniffer = StreamSniffer()
    private val registry = ExtractorRegistry().apply { attach(ctx) }
    private val probe = StreamProbe()
    private val proxy = ReplayProxy()
    private val proxyProbe = ProxyBackedProbe(proxy)
    private val history = HostHistory(File(ctx.filesDir, "finder-server"))
    private val sibling = SiblingSwap(history, gate)
    private val controller = ShortfallController(funnel, pool.capacity)

    data class RunReport(val added: Int, val probed: Int, val entered: Int, val auditOk: Boolean, val ms: Long)

    fun run(budgetMs: Long = 240_000, workers: Int = 4): RunReport {
        val started = System.currentTimeMillis()
        val deadline = started + budgetMs
        val stop = AtomicBoolean(false)
        val added = AtomicInteger(0)
        val probed = AtomicInteger(0)

        proxy.start()
        ColdSpare.install(ctx, pool)

        val hosts = harvester.collect(deadline)
        val work = hosts.take(pool.capacity - pool.size()).toMutableList()
        work.forEach { funnel.admit() }

        val exec = Executors.newFixedThreadPool(workers)
        work.forEach { host ->
            exec.execute {
                if (System.currentTimeMillis() > deadline) {
                    funnel.record("budget", "budget.exhausted"); return@execute
                }
                val before = added.get()
                try {
                    harvestOne(host, deadline, stop, added, probed)
                    history.record(host.substringAfterLast('.'), host, added.get() > before)
                } catch (t: Throwable) {
                    history.record(host.substringAfterLast('.'), host, false)
                    funnel.record("probe", "probe.rejected")
                }
            }
        }
        val poller = Executors.newSingleThreadScheduledExecutor()
        poller.scheduleWithFixedDelay({
            val rung = controller.onTick(pool.size(), System.currentTimeMillis() - started, budgetMs)
                ?: return@scheduleWithFixedDelay
            funnel.record("harvest", rung.action)
            runCatching {
                when (rung) {
                    ShortfallController.Rung.LAST_GOOD -> LastGood.restore(ctx, pool)
                    ShortfallController.Rung.COLD_SPARE -> ColdSpare.install(ctx, pool)
                    ShortfallController.Rung.SIBLING_SWAP -> work.take(4).forEach { h ->
                        val referer = "https://$h/"
                        sibling.candidates(referer).take(4).forEach { u ->
                            if (pool.contains(u)) return@forEach
                            val c = RawCandidate(u, RawCandidate.Kind.MP4, mapOf("Referer" to referer), u, h)
                            when (val v = probe.run(c)) {
                                is StreamProbe.Verdict.Hls -> pool.add(c, v, 0)
                                is StreamProbe.Verdict.Dash -> pool.add(c, v, 0)
                                else -> Unit
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }, 5, 5, TimeUnit.SECONDS)
        exec.shutdown()
        runCatching { exec.awaitTermination((deadline - System.currentTimeMillis()).coerceAtLeast(5_000), TimeUnit.MILLISECONDS) }
        stop.set(true)
        poller.shutdownNow()

        handoff()
        val ms = System.currentTimeMillis() - started
        val audit = funnel.estimateFunnel()
        pool.flush()
        return RunReport(added.get(), probed.get(), funnel.estimateFunnel().entered, audit.ok, ms)
    }

    private fun harvestOne(
        host: String,
        deadline: Long,
        stop: AtomicBoolean,
        added: AtomicInteger,
        probed: AtomicInteger,
    ) {
        val verdict = gate.score(host)
        if (!verdict.pass) { funnel.record("gate", "gate.rejected:${verdict.reason}"); return }
        funnel.arrive("gate")

        val entry = pool.hostRecord(host)
        val rung = transport.startingRung(entry)
        funnel.record("transport", "rung:$rung")

        val typed = typer.classify(host, transport)
        funnel.record("type", typed.label)
        if (typed.watchUrls.isEmpty()) { funnel.record("probe", "probe.rejected"); return }

        // Per-host unpacker first: no render, survives JS-less hosts. Falls through to the driver.
        registry.forHost(host)?.let { module ->
            val page = typed.watchUrls.first()
            val html = Http.get(page, maxBody = 400_000).body
            if (html != null && html.isNotBlank()) {
                funnel.record("unpack", "module:" + host.substringAfterLast('.'))
                var landed = 0
                for (c in registry.extractAny(host, page, html)) {
                    if (pool.contains(c.url)) { funnel.record("pool", "pool.dup"); continue }
                    probed.incrementAndGet()
                    when (val v = probe.run(c)) {
                        is StreamProbe.Verdict.Hls -> {
                            if (!proxyProbe.run(c)) { funnel.record("probe", "probe.rewrite"); continue }
                            if (pool.add(c, v, rung)) { proxy.ticket(c); added.incrementAndGet(); landed++; funnel.record("pool", "pool.add") }
                            else funnel.record("pool", "pool.dup")
                        }
                        is StreamProbe.Verdict.Dash ->
                            if (pool.add(c, v, rung)) { added.incrementAndGet(); landed++; funnel.record("pool", "pool.add") }
                            else funnel.record("pool", "pool.dup")
                        is StreamProbe.Verdict.Html -> funnel.record("probe", "probe.html")
                        StreamProbe.Verdict.Dead -> funnel.record("probe", "probe.dead")
                    }
                }
                if (landed > 0) return
            }
        }

        typed.watchUrls.take(2).forEachIndexed { idx, url ->
            if (stop.get() || System.currentTimeMillis() > deadline) return
            val captures = driver.walk(url, rung, deadline) { page ->
                sniffer.attach(page, url)
            }
            if (captures.isEmpty()) { funnel.record("driver", "page.blank"); return@forEachIndexed }
            funnel.record("driver", "page.loaded")

            captures.forEach { raw ->
                funnel.arrive("sniffer")
                val expanded = sniffer.unpack(raw)
                if (expanded.size > raw.size) funnel.record("unpack", "unpacked:script")

                expanded.forEach { c ->
                    if (pool.contains(c.url)) { funnel.record("pool", "pool.dup"); return@forEach }
                    probed.incrementAndGet()
                    when (val v = probe.run(c)) {
                        is StreamProbe.Verdict.Hls -> {
                            funnel.record("probe", "probe.hls")
                            if (pool.add(c, v, rung)) {
                                proxy.ticket(c)
                                added.incrementAndGet()
                                funnel.record("pool", "pool.add")
                            } else funnel.record("pool", "pool.dup")
                        }
                        is StreamProbe.Verdict.Dash -> {
                            funnel.record("probe", "probe.dash")
                            if (pool.add(c, v, rung)) { added.incrementAndGet(); funnel.record("pool", "pool.add") }
                            else funnel.record("pool", "pool.dup")
                        }
                        is StreamProbe.Verdict.Html -> funnel.record("probe", "probe.html")
                        StreamProbe.Verdict.Dead -> funnel.record("probe", "probe.dead")
                    }
                }
            }
            if (idx == 0) Thread.sleep(Random.nextLong(1_200, 2_500))
        }
    }

    private fun handoff() {
        runCatching {
            val dir = File(ctx.filesDir, "handoff").apply { mkdirs() }
            val lines = pool.top(200).joinToString("\n") { "${it.url}\t${it.page}" }
            File(dir, "streams.txt").writeText(lines)
        }
    }
}
