package dev.nova.tv.finder.servers

import android.content.Context
import dev.nova.tv.finder.translated.FinderBrowser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Precision-governed discovery. Cold start with no seed list: listicles,
 * subreddits and addon graphs are offered into [Discovery], every candidate
 * passes [Admission] (offline) and then [Verifier], and only a verdict writes
 * to [Pool]. A website and a Stremio addon are two natures and are judged by
 * two different tests; neither is decided by "did a manifest parse".
 *
 * Candidate verification is direct HTTP by default. The existing WebView
 * renderer is an optional, bounded fallback only for small, obvious JavaScript
 * mount shells; it is not a general crawler/browser and cannot solve challenges.
 *
 * The engine this replaces (`Servers.kt`: harvester, prober, catalogue,
 * extractor) is kept. It is what pulls embeds out of an accepted page and what
 * the Python twin in `servers.py` is checked against.
 */
class ServerFinder(ctx: Context, browser: FinderBrowser? = null) {

    private val dir = File(ctx.filesDir, "finder").apply { mkdirs() }
    private val verifier = Verifier(
        blocklist = Blocklist.load(dir),
        render = { url, referer -> browser?.renderText(url, referer) },
        fetch = { url, cap -> Net.get(url, cap) }
    )
    private val pool = Pool(File(dir, "pool.json"))
    /** Public: the engine seeds this frontier and reports from [Discovery]. */
    val discovery = Discovery(File(dir, "sources.json"))
    private val extractor = ServerExtractor()

    private val scheduler = RoundScheduler()
    private val roundLock = Mutex()
    private val bootstrapLock = Mutex()
    private var booted = false

    data class Report(
        val roundId: String,
        val entered: Int,
        val depth: Int,
        val alive: Int,
        val sites: List<SiteRecord>,
        val addons: List<DiscoveredAddon>,
        val tally: Map<Outcome, Int>,
        val sources: Map<String, String>,
        val ms: Long,
        val budgetExpired: Boolean = false
    )

    /** Cold start with no seed domains: listicles, subreddits and awesome-lists only. */
    suspend fun bootstrap() = bootstrapLock.withLock {
        if (booted) return@withLock
        coroutineScope {
            launch { FreshSearch.listicles().forEach { discovery.offer(it, Source.LISTICLE) } }
            launch { FreshSearch.reddit().forEach { discovery.offer(it, Source.REDDIT) } }
            launch { FreshSearch.github(token()).forEach { discovery.offer(it, Source.GITHUB) } }
        }
        booted = true
    }

    suspend fun runRound(budgetMs: Long = 240_000, cap: Int = 10_000): Report {
        require(budgetMs > 0) { "round budget must be positive" }
        require(cap >= 0) { "round cap must not be negative" }
        // The deadline includes waiting for the current owner and bootstrapping.
        // withLock always releases its own owner; there is no stale busy flag.
        return withTimeout(budgetMs) {
            roundLock.withLock {
                val started = System.nanoTime()
                val roundId = UUID.randomUUID().toString()
                val accepted = ConcurrentLinkedQueue<SiteRecord>()
                Admission.reset()
                val log = RoundLog(File(dir, "rounds/$roundId.log"), roundId)
                try {
                    bootstrap()
                    val elapsedMs = (System.nanoTime() - started) / 1_000_000
                    val result = scheduler.run(
                        budgetMs = (budgetMs - elapsedMs).coerceAtLeast(1),
                        cap = cap,
                        next = { discovery.poll() },
                        full = { pool.full() },
                        refill = { refill() }
                    ) { candidate -> handle(candidate, log, accepted) }
                    val tally = log.snapshot()
                    Report(
                        roundId = roundId,
                        entered = tally.values.sum(),
                        depth = discovery.depth(),
                        alive = pool.size,
                        sites = accepted.toList(),
                        addons = pool.all().filterIsInstance<DiscoveredAddon>(),
                        tally = tally,
                        sources = discovery.report(),
                        ms = (System.nanoTime() - started) / 1_000_000,
                        budgetExpired = result.budgetExpired
                    )
                } finally {
                    // An audit failure must not skip stream closure or saving.
                    try {
                        log.audit()
                    } finally {
                        try {
                            log.close()
                        } finally {
                            pool.save()
                        }
                    }
                }
            }
        }
    }

    private suspend fun handle(
        candidate: Candidate,
        log: RoundLog,
        accepted: ConcurrentLinkedQueue<SiteRecord>
    ) {
        val key = Admission.key(candidate.url) ?: return
        log.enter(key, candidate.source).use { ticket ->
            try {
                val completed = withTimeoutOrNull(CANDIDATE_TIMEOUT_MS) {
                    evaluate(candidate, ticket, accepted)
                    true
                } ?: false
                if (!completed) ticket.resolve(Outcome.BUDGET, "candidate-timeout")
            } catch (cancelled: CancellationException) {
                ticket.resolve(Outcome.BUDGET, "round-cancelled")
                throw cancelled
            }
        }
    }

    private suspend fun evaluate(
        c: Candidate,
        ticket: RoundLog.Ticket,
        accepted: ConcurrentLinkedQueue<SiteRecord>
    ) {
        if (!ticket.isNewHost) return ticket.resolve(Outcome.DUPLICATE_HOST)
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
                // A site is only worth a pool slot if its embeds can
                // actually be pulled. Without this the pool fills with
                // sites that were never opened for players.
                val servers = pull(v.record.pageUrl)
                if (servers.isEmpty()) {
                    discovery.record(c.source, false)
                    return ticket.resolve(Outcome.NO_EMBEDS, "post-extract")
                }
                discovery.record(c.source, true)
                val record = v.record.copy(score = v.record.score + servers.size)
                pool.putSite(record)
                accepted += record
                ticket.resolve(Outcome.ACCEPT_SITE, "cat=${record.catalogue} srv=${servers.size}")
                expandSite(record.host)
            }
            is Verdict.PassAddon -> {
                discovery.record(c.source, true)
                pool.putAddon(v.record)
                ticket.resolve(Outcome.ACCEPT_ADDON, "streams=${v.record.streams}")
                Net.get(v.record.manifestUrl, 120_000)?.body?.let { body ->
                    Similarity.addonGraph(body, v.record.host)
                        .forEach { discovery.offer(it, Source.ADDON_GRAPH, v.record.host) }
                }
            }
        }
    }

    /** Embeds on the accepted page, pulled with the engine's own extractor. */
    private suspend fun pull(url: String): List<ServerCandidate> {
        val page = Net.get(url, 500_000) ?: return emptyList()
        if (page.status !in 200..299) return emptyList()
        return extractor.extract(page.body, page.finalUrl).values.toList()
    }

    /** Expansion only ever fires from an accepted page. */
    private suspend fun expandSite(host: String) {
        val page = Net.get("https://$host/", 300_000)?.body ?: return
        Similarity.siteLinks(page, host).forEach { discovery.offer("https://$it/", Source.SITELINKS, host) }
        Similarity.similar(host).forEach { (h, votes) ->
            discovery.offer("https://$h/", Source.SIMILAR, host, agreement = votes)
        }
    }

    private suspend fun refill() {
        val alive = pool.all().mapNotNull { (it as? SiteRecord)?.host ?: (it as? DiscoveredAddon)?.host }
        val stems = FreshSearch.stems(alive)
        if (stems.isEmpty()) return
        FreshSearch.sweep(stems).forEach { discovery.offer("https://$it/", Source.STEM_TLD) }
        FreshSearch.cdxyRecent(stems).forEach { discovery.offer("https://$it/", Source.CDX_RECENT) }
    }

    private companion object {
        const val CANDIDATE_TIMEOUT_MS = 14_000L
    }

    private fun token(): String? =
        System.getenv("GH_TOKEN") ?: File(dir, "gh_token").takeIf { it.exists() }?.readText()?.trim()
}

/**
 * The round's Outcome tally expressed in the names `ServerRejections` already
 * has, so `SourceEngine.lastServerRejections` and the Sources screen keep
 * working while the counters come from the new verdicts.
 *
 * New rows are added rather than folded away: a `STATIC_ASSET`, `DUPLICATE_HOST`
 * or `MOVE` is exactly the kind of drop a "0 sites" report used to hide.
 */
fun ServerFinder.Report.rejections(): ServerRejections {
    val counts = LinkedHashMap<String, Int>()
    fun add(key: String, n: Int) {
        if (n > 0) counts[key] = (counts[key] ?: 0) + n
    }
    add("unreachable", (tally[Outcome.DEAD_DNS] ?: 0) + (tally[Outcome.DEAD_TCP] ?: 0) + (tally[Outcome.DEAD_HTTP] ?: 0))
    add("no-embeds", tally[Outcome.NO_EMBEDS] ?: 0)
    add("probe-failed", tally[Outcome.ENDPOINT_EMPTY] ?: 0)
    add("page-not-media", tally[Outcome.NOT_JSON] ?: 0)
    add("catalogue<40", tally[Outcome.THIN_CATALOGUE] ?: 0)
    add("blocked", tally[Outcome.BLOCKED] ?: 0)

    val folded = setOf(
        Outcome.DEAD_DNS, Outcome.DEAD_TCP, Outcome.DEAD_HTTP, Outcome.NO_EMBEDS,
        Outcome.ENDPOINT_EMPTY, Outcome.NOT_JSON, Outcome.THIN_CATALOGUE,
        Outcome.BLOCKED, Outcome.UNRECORDED, Outcome.ACCEPT_SITE, Outcome.ACCEPT_ADDON
    )
    for (o in Outcome.entries) {
        if (o in folded) continue
        add(o.name, tally[o] ?: 0)
    }
    return ServerRejections(counts)
}

object Blocklist {
    fun load(dir: File): Set<String> = File(dir, "blocklist.txt")
        .takeIf { it.exists() }
        ?.readLines()?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }?.toSet()
        ?: emptySet()
}
