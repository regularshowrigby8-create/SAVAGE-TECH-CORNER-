package dev.nova.tv.finder.servers

import android.content.Context
import dev.nova.tv.player.HostHealth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ServerFinder(ctx: Context) {

    private val dir = File(ctx.filesDir, "finder").apply { mkdirs() }
    private val verifier = Verifier(blocklist = Blocklist.load(dir))
    private val pool = Pool(File(dir, "pool.json"))
    private val discovery = Discovery(File(dir, "sources.json"))

    private val expansion = Semaphore(32)
    private val fresh = Semaphore(24)
    private val roundId = UUID.randomUUID().toString().take(8)
    private val booted = AtomicBoolean(false)
    private val bootAttempts = AtomicInteger(0)

    data class Report(
        val roundId: String,
        val entered: Int,
        val depth: Int,
        val alive: Int,
        val tally: Map<Outcome, Int>,
        val sources: Map<String, String>,
        val ms: Long
    )

    /** Cold start with no seed domains: listicles, subreddits and awesome-lists only. */
    suspend fun bootstrap() {
        if (booted.get() || bootAttempts.getAndIncrement() >= 4) return
        val seeded = coroutineScope {
            val legs = listOf(
                async { FreshSearch.listicles() to Source.LISTICLE },
                async { FreshSearch.reddit() to Source.REDDIT },
                async { FreshSearch.github(token()) to Source.GITHUB }
            )
            legs.awaitAll().flatMap { (urls, src) -> urls.map { it to src } }
        }
        seeded.forEach { (url, src) -> discovery.offer(url, src) }
        if (seeded.isNotEmpty()) booted.set(true)
    }

    suspend fun runRound(budgetMs: Long = 240_000, cap: Int = 10_000): Report {
        bootstrap()
        val started = now()
        Admission.reset()
        val log = RoundLog(File(dir, "rounds/$roundId.log"), roundId)
        var entered = 0

        try {
            coroutineScope {
                loop@ for (i in 0 until cap) {
                    if (now() - started > budgetMs) break@loop
                    if (pool.full()) break@loop
                    var next = discovery.poll()
                    if (next == null) {
                        refill()
                        next = discovery.poll()
                    }
                    val c = next ?: break@loop
                    entered++

                    launch(Dispatchers.IO) {
                        val gate = if (c.source.expansion) expansion else fresh
                        gate.withPermit {
                            try {
                                withTimeoutOrNull(14_000) { handle(c, log) }
                            } catch (e: CancellationException) {
                                throw e
                            }
                        }
                    }
                    // Keep the strike loop from outrunning the workers.
                    while (gateFree() == 0) kotlinx.coroutines.yield()
                }
            }
        } finally {
            log.audit()
            log.close()
            pool.save()
        }

        return Report(roundId, entered, discovery.depth(), pool.size, log.snapshot(), discovery.report(), now() - started)
    }

    /** Verified streaming sites in the pool, best score first. */
    fun verifiedSites(): List<SiteRecord> =
        pool.all().filterIsInstance<SiteRecord>().sortedByDescending { it.score }

    private fun gateFree() = expansion.availablePermits + fresh.availablePermits

    private suspend fun handle(c: Candidate, log: RoundLog) {
        val key = Admission.key(c.url) ?: return
        log.enter(key, c.source).use { ticket ->
            if (!ticket.isNewHost || !pool.needsRecheck(key)) {
                return ticket.resolve(Outcome.DUPLICATE_HOST)
            }
            Admission.classify(c.url)?.let { return ticket.resolve(it) }
            Admission.claim(c.url)?.let { return ticket.resolve(it) }

            when (val v = verifier.verify(c)) {
                is Verdict.Reject -> {
                    discovery.record(c.source, false)
                    ticket.resolve(v.outcome, v.detail)
                }
                is Verdict.Move -> {
                    discovery.record(c.source, false)
                    ticket.resolve(Outcome.MOVE, v.to)
                    discovery.offer(v.to, Source.SITELINKS, c.parent)   // a move is the best signal there is
                }
                is Verdict.PassSite -> {
                    discovery.record(c.source, true)
                    HostHealth.noteSuccess(c.url)
                    pool.putSite(v.record)
                    ticket.resolve(Outcome.ACCEPT_SITE, "cat=${v.record.catalogue}")
                    expandSite(v.record.host)
                }
                is Verdict.PassAddon -> {
                    discovery.record(c.source, true)
                    HostHealth.noteSuccess(c.url)
                    pool.putAddon(v.record)
                    ticket.resolve(Outcome.ACCEPT_ADDON, "streams=${v.record.streams}")
                    Net.get(v.record.manifestUrl, 120_000)?.body?.let { body ->
                        Similarity.addonGraph(body, v.record.host)
                            .forEach { discovery.offer(it, Source.ADDON_GRAPH, v.record.host) }
                    }
                }
            }
        }
    }

    /** Expansion only ever fires from an accepted page. */
    private suspend fun expandSite(host: String) {
        val base = reachableBase(host) ?: return
        val page = Net.get(base, 300_000)?.body ?: return
        val scheme = if (base.startsWith("http://")) "http" else "https"
        Similarity.siteLinks(page, host).forEach { discovery.offer("$scheme://$it/", Source.SITELINKS, host) }
        Similarity.similar(host).forEach { (h, votes) ->
            discovery.offer("$scheme://$h/", Source.SIMILAR, host, agreement = votes)
        }
    }

    private suspend fun refill() {
        val alive = pool.all().mapNotNull { (it as? SiteRecord)?.host ?: (it as? AddonRecord)?.host }
        val stems = FreshSearch.stems(alive)
        if (stems.isEmpty()) return
        FreshSearch.sweep(stems).forEach { discovery.offer("https://$it/", Source.STEM_TLD) }
        FreshSearch.cdxyRecent(stems).forEach { discovery.offer("https://$it/", Source.CDX_RECENT) }
    }

    private fun token(): String? =
        System.getenv("GH_TOKEN") ?: File(dir, "gh_token").takeIf { it.exists() }?.readText()?.trim()
}

object Blocklist {
    fun load(dir: File): Set<String> = File(dir, "blocklist.txt")
        .takeIf { it.exists() }
        ?.readLines()?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }?.toSet()
        ?: emptySet()
}
