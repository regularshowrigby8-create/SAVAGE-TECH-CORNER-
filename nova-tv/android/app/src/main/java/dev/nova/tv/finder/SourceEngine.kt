package dev.nova.tv.finder

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.CatalogRepository
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.finder.servers.ServerFinder
import dev.nova.tv.finder.servers.ServerSeeds
import dev.nova.tv.finder.servers.Source
import dev.nova.tv.finder.servers.rejections
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.WebsiteFinder
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.finder.addons.AddonFinderHarvester
import dev.nova.tv.finder.pool.ServerPool
import dev.nova.tv.finder.pool.WebsitePool
import dev.nova.tv.finder.servers.ServerFinderHarvester
import dev.nova.tv.player.HostHealth
import dev.nova.tv.player.ProbeResult
import dev.nova.tv.player.StreamProbe
import dev.nova.tv.player.StreamRanker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The three finders the user can switch on and off.
 *
 *  - [ZEROPLAY] is the **website** finder: it finds ordinary streaming sites,
 *    the same kind "Add website" saves, and searches them by title. It does
 *    not look for addons.
 *  - [STREMIO] is the **addon** finder: Stremio manifests, asked for
 *    `/stream/...`.
 *  - [TITLE] asks every known source for the exact title and episode.
 *
 * The two server pools follow that split, so switching one finder off leaves
 * the other one serving playback.
 */
enum class FinderKind(val label: String) {
    ZEROPLAY("Website finder"),
    STREMIO("Addon finder"),
    TITLE("Title finder")
}

/** What the engine is asked: one film, or one episode. */
data class TitleRequest(
    val meta: MetaPreview,
    val season: Int = 0,
    val episode: Int = 0,
    val finders: Set<FinderKind> = FinderKind.entries.toSet(),
    val preferDualAudio: Boolean = false,
    /** Standard play target, from Settings; 720p by default. */
    val preferredQuality: String = StreamRanker.DEFAULT_QUALITY
) {
    val type: String get() = if (meta.isSeries) "series" else "movie"
    val streamId: String get() = FinderRules.catalogueId(meta.id, meta.isSeries, season, episode)
}

/** One progressive update. The list is always ranked and always playable. */
data class SourceSnapshot(
    val streams: List<Stream> = emptyList(),
    val probes: Map<String, ProbeResult> = emptyMap(),
    /** DNS resolution latency per stream URL, used for the ping column. */
    val pings: Map<String, Long> = emptyMap(),
    val running: Set<String> = emptySet(),
    val installed: List<String> = emptyList(),
    val done: Boolean = false,
    /** Why candidates were kept or dropped: one line on the Sources screen. */
    val tally: FilterTally = FilterTally(),
    /** Per-route outcome for this title: `A: ok · B: empty · C: skipped · D: empty`. */
    val routes: List<RouteStatus> = emptyList()
) {
    /** bits/s to seed the player with, from the top source's probe. */
    val bandwidthEstimate: Long get() = streams.firstOrNull()?.let { stream ->
        StreamRanker.bandwidthEstimate(probes[StreamProbe.identityKey(stream)])
    } ?: 0L

    /** "A: ok · B: empty · C: skipped · D: ok" for the UI. */
    val routeLine: String get() = RouteStatus.line(routes)
}

/**
 * The multi-threaded source engine.
 *
 * Opening a title starts every source at once on a bounded IO pool and merges
 * results as they arrive, so the Play button is live after the first answer
 * rather than after the slowest one:
 *
 *   addon pool ────────┐  (installed addons + discovered manifests, /stream/…)
 *   website pool ──────┼─► merge ─► size cap / no torrents ─► probe ─► rank ─► UI
 *   user's websites ───┤  (searched like a pooled site, always on)
 *   title finder ──────┘  (verify every known addon candidate)
 *
 * Discovery is cached for [DISCOVERY_TTL_MS], so after the first title the
 * finders cost one `/stream` call per candidate, not a directory read.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SourceEngine(
    private val repo: CatalogRepository,
    private val stremio: StremioFinder,
    private val websites: WebsiteFinder,
    private val verifier: SourceFinder,
    private val library: LibraryStore,
    private val probe: StreamProbe,
    /** The 6000-slot addon pool; null in tests that do not need it. */
    val pool: ServerPool? = null,
    private val harvester: AddonFinderHarvester? = null,
    /** The 6000-slot website pool: real sites, not addon manifests. */
    val websitePool: WebsitePool? = null,
    private val spider: ServerFinderHarvester? = null,
    /**
     * The precision-governed lane. When present the engine seeds *its*
     * frontier and a website round is one precise pass; null keeps the
     * seed-driven harvest as the fallback.
     */
    private val discovery: ServerFinder? = null,
    /** DNS latency per host, injectable so the engine stays testable. */
    private val ping: suspend (String) -> Long = { host -> dev.nova.tv.data.remote.NovaDns.pingMs(host) },
    /**
     * Health-gated website seeds. Defaults to the embedded set minus the
     * embedded retirement list; NovaApplication passes the asset-backed one.
     */
    private val seedProvider: () -> List<String> = { ServerSeeds.liveSeeds() },
    /** Structured log sink, one line per title (Fix 10). Injectable for tests. */
    private val log: (String) -> Unit = { line -> android.util.Log.i(FinderLog.TAG, line) },
    /** Shared HTTP client for route C; a private one is created only when absent. */
    private val http: HttpClient? = null
) {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true }
    private var fallbackHttp: HttpClient? = null
    /** At most [PARALLELISM] network calls at once, across every finder. */
    private val io = Dispatchers.IO.limitedParallelism(PARALLELISM)
    private val background = CoroutineScope(SupervisorJob() + io)

    private val discoveryLock = Mutex()
    private val discovered = java.util.concurrent.ConcurrentHashMap<FinderKind, Pair<Long, FinderReport>>()

    /**
     * Finders the viewer currently has switched on.
     *
     * Discovery results are kept per finder even after a finder is switched
     * off (so flipping it back on is instant), but only the active ones may
     * contribute candidates to the shared pool. Without this filter a finder
     * that had been turned off kept feeding its hosts into the 6000 slots.
     */
    @Volatile
    private var activeKinds: Set<FinderKind> = FinderKind.entries.toSet()
    private val inflight = HashMap<FinderKind, Deferred<FinderReport>>()

    /** Start directory reads in the background at launch, so the first title is quick. */
    fun warmUp(kinds: Set<FinderKind>) {
        background.launch { kinds.filter { it != FinderKind.TITLE }.forEach { kind -> launch { discover(kind) } } }
        syncPoolFill(kinds)
    }

    private var addonFillJob: Job? = null
    private var siteFillJob: Job? = null
    /** Website discovery pages already consumed, across pool rounds. */
    private var webRound = 0

    /**
     * Keep both pools filling, each from its own finder.
     *
     * The pools are independent on purpose: the website pool holds ordinary
     * streaming sites ([ServerFinderHarvester], servers.py in Kotlin) and the
     * addon pool holds Stremio manifests ([AddonFinderHarvester], addons.py in
     * Kotlin). Switching a finder off fills nothing and
     * breaks nothing -- the other pool keeps serving playback, and the pool
     * that was switched off is simply not consulted.
     */
    fun syncPoolFill(kinds: Set<FinderKind>) {
        activeKinds = kinds
        addonFillJob?.cancel(); addonFillJob = null
        siteFillJob?.cancel(); siteFillJob = null
        val addonPool = pool
        if (addonPool != null && harvester != null && FinderKind.STREMIO in kinds) {
            addonFillJob = background.launch { fillAddonPool(addonPool) }
        }
        val sites = websitePool
        if (sites != null && spider != null && FinderKind.ZEROPLAY in kinds) {
            siteFillJob = background.launch { fillWebsitePool(sites) }
        }
    }

    private suspend fun fillAddonPool(pool: ServerPool) {
        var emptyRounds = 0
        // Keeps going until the 6000 slots are full. "The directories returned
        // nothing" is not the end of the search -- there are millions of
        // addons -- so an empty round backs off and tries different queries,
        // and after a long dry spell the retirement list is cleared so hosts
        // that came back are reachable again.
        while (currentCoroutineContext().isActive && pool.state.value.size < ServerPool.CAPACITY) {
            val before = pool.state.value.size
            finderAttempt { fillPool() }
            finderAttempt { pool.pruneDead() }
            val after = pool.state.value.size
            if (after > before) {
                emptyRounds = 0
            } else {
                emptyRounds++
                if (emptyRounds % POOL_STALE_ROUNDS == 0) runCatching { pool.clearRetired() }
            }
            val pause = if (after > before) POOL_FILL_PAUSE_MS
            else (POOL_RETRY_PAUSE_MS shl (emptyRounds.coerceAtMost(5) - 1).coerceAtLeast(0))
            delay(pause.coerceAtMost(POOL_MAX_PAUSE_MS))
        }
    }

    /**
     * Website discovery runs in verified rounds and ends when the public lists
     * have been consumed: unlike addons, there is a finite set of real
     * streaming sites, so re-probing the same hosts forever would be waste.
     */
    private suspend fun fillWebsitePool(sites: WebsitePool) {
        val precision = discovery
        if (precision != null) {
            // The engine owns the seed list; Discovery owns the frontier from
            // here on. Offering the seeds once is what removes the re-read of
            // the same pages every round.
            seedProvider().forEach { precision.discovery.offer(it, Source.SITELINKS) }
            var failures = 0
            while (currentCoroutineContext().isActive && sites.state.value.size < WebsitePool.CAPACITY) {
                val before = sites.state.value.size
                val report = finderAttempt {
                    withTimeoutOrNull(WEBSITE_ROUND_BUDGET_MS) {
                        precision.runRound(WEBSITE_ROUND_BUDGET_MS, WEBSITE_ROUND_CAP)
                    }
                }.getOrNull()
                if (report == null) {
                    failures++
                    if (failures >= WEBSITE_MAX_FAILURES) return
                    delay(POOL_RETRY_PAUSE_MS shl (failures - 1).coerceAtMost(4))
                    continue
                }
                failures = 0
                lastServerRejections = report.rejections()
                sites.add(
                    report.sites.map { SavedWebsite(it.siteUrl, it.host) },
                    from = "Website finder"
                )
                finderAttempt { sites.pruneDead() }
                if (report.sites.isEmpty() && sites.state.value.size == before) return
                if (sites.state.value.size > before) delay(POOL_FILL_PAUSE_MS)
            }
            return
        }
        var failures = 0
        while (currentCoroutineContext().isActive && sites.state.value.size < WebsitePool.CAPACITY) {
            val before = sites.state.value.size
            val harvest = finderAttempt {
                withTimeoutOrNull(WEBSITE_ROUND_BUDGET_MS) { spider?.harvest(webRound) }
            }.getOrNull()
            webRound++
            if (harvest == null) {
                failures++
                if (failures >= WEBSITE_MAX_FAILURES) return
                delay(POOL_RETRY_PAUSE_MS shl (failures - 1).coerceAtMost(4))
                continue
            }
            failures = 0
            sites.add(harvest.sites, from = "Website finder")
            finderAttempt { sites.pruneDead() }
            if (!harvest.more && sites.state.value.size == before) return
            if (sites.state.value.size > before) delay(POOL_FILL_PAUSE_MS)
        }
    }

    /** One website-discovery round, for the Sources screen's "Find sites" button. */
    suspend fun fillWebsitePoolOnce(): Int {
        val sites = websitePool ?: return 0
        val precision = discovery
        if (precision != null) {
            seedProvider().forEach { precision.discovery.offer(it, Source.SITELINKS) }
            val report = finderAttempt {
                precision.runRound(WEBSITE_ROUND_BUDGET_MS, WEBSITE_ROUND_CAP)
            }.getOrNull()
            lastServerRejections = report?.rejections() ?: lastServerRejections
            if (report == null) return 0
            return sites.add(
                report.sites.map { SavedWebsite(it.siteUrl, it.host) },
                from = "Website finder"
            )
        }
        val crawl = spider ?: return 0
        val harvest = finderAttempt { crawl.harvest(webRound) }.getOrNull() ?: return 0
        webRound++
        // Captured on both paths: an empty round is exactly when the reason
        // matters, and that is the case that used to report nothing at all.
        lastServerRejections = runCatching { crawl.rejectionReport() }.getOrNull() ?: lastServerRejections
        return sites.add(harvest.sites, from = "Website finder")
    }

    private val harvestLock = Mutex()

    /** Read the next slice of every directory into the pool (one round). */
    suspend fun fillPool(): Int {
        val pool = pool ?: return 0
        val harvester = harvester ?: return 0
        return addonRound {
            if (pool.state.value.size >= ServerPool.CAPACITY) return@addonRound 0
            val round = pool.cursor
            val found = finderAttempt { harvester.harvest(round) }.getOrElse {
                noteAddonFailure("harvest-failed")
                return@addonRound 0
            }
            pool.cursor = round + 1
            lastAddonRejections = harvester.rejectionReport()
            pool.add(found + cachedCandidates())
        }
    }

    /** The deadline includes waiting for ownership, not just the harvest body. */
    private suspend fun addonRound(block: suspend () -> Int): Int {
        val result = withTimeoutOrNull(ADDON_ROUND_BUDGET_MS) {
            harvestLock.withLock { block() }
        }
        if (result != null) return result
        noteAddonFailure("budget")
        return 0
    }

    @Synchronized
    private fun noteAddonFailure(reason: String) {
        val counts = lastAddonRejections.counts.toMutableMap()
        counts[reason] = (counts[reason] ?: 0) + 1
        lastAddonRejections = dev.nova.tv.finder.addons.AddonRejections(counts)
    }

    /**
     * Why the last addon round dropped what it dropped.
     *
     * Surfaced so a low yield is explained instead of looking like a bug: most
     * of what a directory lists is dead hosts (`no-manifest`) or torrent-only
     * addons (`torrent`), neither of which can play through an ordinary player.
     */
    @Volatile
    var lastAddonRejections: dev.nova.tv.finder.addons.AddonRejections =
        dev.nova.tv.finder.addons.AddonRejections()
        private set

    /**
     * Why the last website round found nothing.
     *
     * The addon pool explained its low yield; the website pool did not, so
     * "Website finder 0 sites" was indistinguishable from every other failure.
     * `unreachable` means the seeds themselves never answered, which on a phone
     * points at the network, not the crawler. `no-embeds` means a seed answered
     * and served a shell with no player hosts in it. `page-not-media` means
     * candidates were found but none was playable media. `catalogue<40` means a
     * playable host existed but the site was too thin to be worth keeping.
     */
    @Volatile
    var lastServerRejections: dev.nova.tv.finder.servers.ServerRejections =
        dev.nova.tv.finder.servers.ServerRejections()
        private set

    /**
     * Swap in new server options: harvest the next directory slice, then let
     * the pool retire the dead ones and rotate the new ones in. Returns how
     * many options are new.
     */
    suspend fun scramblePool(): Int {
        val pool = pool ?: return 0
        val harvester = harvester ?: return 0
        return addonRound {
            val round = pool.cursor
            val fresh = finderAttempt { harvester.harvest(round) }.getOrElse {
                noteAddonFailure("harvest-failed")
                return@addonRound 0
            }
            pool.cursor = round + 1
            lastAddonRejections = harvester.rejectionReport()
            pool.scramble(fresh + cachedCandidates())
        }
    }

    /** Back to the previous pool. */
    fun revertPool(): Boolean = pool?.revert() ?: false

    /** One finder's discovery, cached and shared between concurrent callers. */
    suspend fun discover(kind: FinderKind, force: Boolean = false): FinderReport {
        val job = discoveryLock.withLock {
            val cached = discovered[kind]
            if (!force && cached != null && System.currentTimeMillis() - cached.first < DISCOVERY_TTL_MS) return cached.second
            inflight[kind]?.takeIf { it.isActive } ?: background.async {
                val installed = repo.addons.value.map { it.baseUrl }.toSet()
                when (kind) {
                    // The website finder discovers sites, not manifests: one
                    // verified round of the server finder, merged into its own pool.
                    FinderKind.ZEROPLAY -> {
                        val harvest = spider?.let { runCatching { it.harvest(webRound++) }.getOrNull() }
                        websitePool?.add(harvest?.sites.orEmpty(), from = "Website finder")
                        FinderReport(emptyList(), harvest?.sources.orEmpty())
                    }
                    FinderKind.STREMIO -> stremio.find(exclude = installed)
                    FinderKind.TITLE -> FinderReport(emptyList(), emptyList())
                }
            }.also { inflight[kind] = it }
        }
        val report = job.await()
        discoveryLock.withLock { discovered[kind] = System.currentTimeMillis() to report; inflight.remove(kind) }
        pool?.add(report.candidates)
        return report
    }

    fun cachedCandidates(): List<FinderCandidate> =
        discovered
            .filterKeys { it in activeKinds }
            .values
            .flatMap { it.second.candidates }
            .distinctBy { it.baseUrl.lowercase() }

    fun report(kind: FinderKind): FinderReport? = discovered[kind]?.second

    /**
     * Title resolution has five explicit stages:
     * 1. `TitleRequestFactory` locks the clicked id/type/name and normalizes an episode.
     * 2. Fan out only to enabled addon, website, title, and user-saved source lanes.
     * 3. Ask each source for that exact type/id; discard unsafe or malformed URLs.
     * 4. Probe and rank responses as they arrive (transport health, not decoder proof).
     * 5. Emit progressive snapshots, then one final snapshot for the player/UI.
     *
     * Stages 2–4 overlap for responsiveness; this is a contract map, not a claim
     * that every remote source is reachable or every returned stream will decode.
     */
    fun resolve(request: TitleRequest): Flow<SourceSnapshot> = channelFlow {
        val startedAt = System.currentTimeMillis()
        val state = EngineState(request)
        val last = library.lastSource(request.meta.id)
        state.ctx = StreamRanker.Context(
            runtimeSeconds = request.meta.runtimeSeconds,
            preferredGroup = last?.bingeGroup,
            preferredSource = last?.sourceBase?.ifBlank { null },
            hostScore = HostHealth::score,
            preferDualAudio = request.preferDualAudio,
            preferredQuality = request.preferredQuality
        )

        // The backup-routes design: A (Stremio directories), B (GitHub + lists),
        // C (curated HTTP) and D (websites/servers) each run in their own launch
        // with their own budget and error isolation, so one dying does not cancel
        // the others. Nothing is chained behind "only if the main path failed".
        coroutineScope {
            // First snapshot rule: the UI gets an update as soon as anything is
            // playable (every route publishes on a hit) or 2.5 s in, whichever
            // comes first, so "Finding sources" is never an indefinite blank.
            launch {
                delay(FIRST_SNAPSHOT_MS)
                publish(state)
            }

            // Route C — curated keyless HTTP. Wave 0: it is the fastest path to
            // Play and does not depend on any directory. An empty allowlist is
            // reported as `skipped`, not as an error.
            if (FinderKind.TITLE in request.finders) {
                launch {
                    routeC(state)
                    publish(state)
                }
            }

            // Installed addons: the fast path for an addon the viewer already
            // has. They belong to the addon pool, so switching the addon finder
            // off leaves a website-only source list instead of quietly serving
            // addon streams anyway.
            if (FinderKind.STREMIO in request.finders) {
                launch {
                    state.track("addons") {
                        state.add(finderAttempt { repo.loadStreams(request.type, request.streamId) }.getOrDefault(emptyList()))
                        publish(state)
                        // Probe the first answers straight away; Play is ranked by health.
                        state.probe(probe, ping)
                    }
                    publish(state)
                }
            }

            // Route D1/D2 — website pool and the viewer's own sites. Saved sites
            // are never gated on Stremio or GitHub being up.
            if (FinderKind.ZEROPLAY in request.finders) {
                launch {
                    state.track(FinderKind.ZEROPLAY.label) { searchSites(state, websitePool) }
                    publish(state)
                }
            }
            for (site in library.websites.value) {
                launch {
                    state.track(site.name) {
                        if (!state.claim(site.url)) return@track
                        val found = websites.findStreams(site, state.websiteQuery()).filter { it.url != null }
                        if (found.isNotEmpty() && state.add(found)) {
                            state.tallyPlayable(found.size)
                            state.route(RouteId.D, RouteState.OK, playable = found.size)
                        } else {
                            state.touchRoute(RouteId.D, candidates = 1)
                        }
                        publish(state)
                    }
                }
            }

            // Route A — Stremio directories (the main path).
            if (FinderKind.STREMIO in request.finders) {
                launch {
                    state.track(FinderKind.STREMIO.label) {
                        val report = withTimeoutOrNull(ROUTE_A_SOFT_MS) { discover(FinderKind.STREMIO) }
                        if (report == null) {
                            state.route(RouteId.A, RouteState.ERROR, error = "timeout")
                        } else {
                            verifyInto(state, report.candidates, ROUTE_A_VERIFY, RouteId.A)
                        }
                    }
                    publish(state)
                }
            }

            // Route B — GitHub + the checked-in list seeds, through the source
            // finder's `web` lane. Independent of stremio-addons.net/api.strem.io.
            if (FinderKind.STREMIO in request.finders && FinderKind.TITLE in request.finders) {
                launch {
                    state.track(ROUTE_B_LABEL) {
                        val report = withTimeoutOrNull(ROUTE_B_SOFT_MS) { verifier.find(listOf("web"), FinderRules.MAX_PER_SOURCE, repo.addons.value.map { it.baseUrl }.toSet()) }
                        if (report == null) {
                            state.route(RouteId.B, RouteState.ERROR, error = "timeout")
                        } else {
                            val failed = report.sources.all { it.status == FinderSourceReport.Status.FAILED }
                            verifyInto(
                                state, report.candidates, ROUTE_B_VERIFY, RouteId.B,
                                failedError = if (failed) report.sources.firstOrNull()?.error.orEmpty() else ""
                            )
                        }
                    }
                    publish(state)
                }
            }

            // Route D3 — title finder: every candidate any finder has ever seen,
            // the addon pool, and the user's websites (handled above).
            if (FinderKind.TITLE in request.finders) {
                launch {
                    state.track(FinderKind.TITLE.label) {
                        verifyInto(state, cachedCandidates(), MAX_VERIFY, RouteId.A)
                        if (FinderKind.STREMIO in request.finders) {
                            pool?.let {
                                verifyInto(
                                    state, it.batch(POOL_BATCH) { base -> state.claim(base) },
                                    POOL_BATCH, RouteId.D
                                )
                            }
                        }
                    }
                    publish(state)
                }
            }
        }
        // Nothing anywhere: scramble the addon pool once and try the new servers.
        if (FinderKind.TITLE in request.finders && FinderKind.STREMIO in request.finders && pool != null && state.isEmpty()) {
            state.track(SCRAMBLE_LABEL) {
                publish(state)
                scramblePool()
                verifyInto(state, pool.batch(POOL_BATCH) { base -> state.claim(base) }, POOL_BATCH, RouteId.D)
            }
        }
        pool?.flush()
        // Everything has answered: probe whatever is now on top, then finish.
        state.probe(probe, ping)
        val final = state.snapshot(done = true)
        log(
            FinderLog.titleLine(
                titleId = request.meta.id,
                type = request.type,
                finders = request.finders.map { it.name },
                tally = final.tally,
                routes = final.routes,
                firstPlayableMs = state.firstPlayableMs(startedAt),
                elapsedMs = System.currentTimeMillis() - startedAt,
                installed = final.installed.size,
                streams = final.streams.size
            )
        )
        send(final)
    }.flowOn(io)

    /**
     * Route C: the curated allowlist, tried first. Each base is asked at
     * `{base}/stream/{type}/{id}.json` with the short per-request timeout; the
     * wave is bounded by [CuratedHttpSources.SOFT_BUDGET_MS] so an allowlist
     * entry that hangs never delays the first snapshot past 4 s. Rejections
     * from the same classify rule as every other route are counted, so a
     * curated base that starts serving torrents shows up in the tally.
     */
    private suspend fun ProducerScope<SourceSnapshot>.routeC(state: EngineState) {
        val bases = CuratedHttpSources.MANIFEST_BASES
        if (bases.isEmpty()) {
            state.route(RouteId.C, RouteState.SKIPPED, error = "no curated providers verified")
            return
        }
        val request = state.request
        state.route(RouteId.C, RouteState.RUNNING)
        // Each base is handled in its own coroutine; the outcome is returned,
        // not accumulated in a shared var, so nothing races between them.
        val outcomes = withTimeoutOrNull(CuratedHttpSources.SOFT_BUDGET_MS) {
            coroutineScope {
                bases.map { base ->
                    async { curatedBase(state, base, request.type, request.streamId) }
                }.awaitAll()
            }
        }.orEmpty()
        val playable = outcomes.sumOf { it.playable }
        val candidates = outcomes.sumOf { it.candidates }
        val firstError = outcomes.firstOrNull { it.error.isNotEmpty() }?.error.orEmpty()
        // Soft-budget expiry is not an error: whatever was collected counts.
        state.route(
            RouteId.C,
            when {
                playable > 0 -> RouteState.OK
                firstError.isNotEmpty() -> RouteState.ERROR
                else -> RouteState.EMPTY
            },
            playable = playable,
            candidates = candidates,
            error = if (playable == 0) firstError else ""
        )
    }

    /** One curated base: fetch, classify, merge, and report what it gave. */
    private suspend fun curatedBase(state: EngineState, base: String, type: String, id: String): CuratedOutcome {
        if (!state.claim(base)) return CuratedOutcome(0, 0, "")
        val fetched: Result<List<Stream>>? = withTimeoutOrNull(CuratedHttpSources.VERIFY_TIMEOUT_MS) {
            runCatching { curatedStreams(base, type, id) }
        }
        if (fetched == null) return CuratedOutcome(0, 1, "timeout")
        val streams = fetched.getOrElse { error ->
            return CuratedOutcome(0, 1, error.message ?: error.javaClass.simpleName)
        }
        if (streams.isEmpty()) return CuratedOutcome(0, 1, "empty")
        var rejected = 0
        val playable = streams.filter { stream ->
            val verdict = FinderRules.classifyStream(stream)
            if (verdict !is FinderRules.Verdict.Playable) {
                rejected += 1
                state.countRejection((verdict as? FinderRules.Verdict.Rejected)?.reason ?: "other")
            }
            verdict is FinderRules.Verdict.Playable
        }
        if (playable.isEmpty()) return CuratedOutcome(0, streams.size, "not-web-ready")
        if (!state.add(playable)) {
            state.countRejection("wrong-title")
            return CuratedOutcome(0, 1, "wrong-title")
        }
        state.tallyPlayable(playable.size)
        return CuratedOutcome(playable.size, rejected + 1, "")
    }

    private data class CuratedOutcome(val playable: Int = 0, val candidates: Int = 0, val error: String = "")

    /** Curated bases are plain Stremio manifests; ask them directly with the short timeout. */
    private suspend fun curatedStreams(base: String, type: String, id: String): List<Stream> {
        val url = CuratedHttpSources.streamUrl(base, type, id)
        if (url.isEmpty()) return emptyList()
        val client = http ?: HttpClient().also { fallbackHttp = it }
        val raw = client.get(url, attempts = 1, limitBytes = FinderRules.MAX_JSON_BYTES)
        val obj = json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject ?: return emptyList()
        val array = obj["streams"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        return array.mapNotNull { entry ->
            runCatching {
                json.decodeFromJsonElement(
                    Stream.serializer(),
                    entry as kotlinx.serialization.json.JsonObject
                ).copy(sourceName = base.substringAfter("://").substringBefore('/'), sourceBase = base)
            }.getOrNull()
        }
    }

    private suspend fun ProducerScope<SourceSnapshot>.publish(state: EngineState) {
        send(state.snapshot(done = false))
    }

    /**
     * Ask candidates for this exact id, [VERIFY_CONCURRENCY] at a time; every
     * hit is merged immediately and the best few are installed so the next
     * title does not need a finder at all.
     *
     * Order is [CandidateScorer]'s, not star count: configuration-required
     * sinks, a previously playable or curated source rises, and once
     * [CandidateScorer.TARGET_PLAYABLE] playable streams exist the remaining
     * queue is skipped instead of spending the whole budget.
     */
    private suspend fun ProducerScope<SourceSnapshot>.verifyInto(
        state: EngineState,
        candidates: List<FinderCandidate>,
        limit: Int = MAX_VERIFY,
        route: RouteId,
        failedError: String = ""
    ) {
        val request = state.request
        val lastPlayed = library.lastSource(request.meta.id)?.sourceBase.orEmpty()
        val todo = candidates
            .filter { it.acceptsImdbIds && FinderRules.manifestSupports(listOf("stream"), it.types, request.type) }
            .filterNot { repo.isInstalled(it.baseUrl) }
            .filter { state.claim(it.baseUrl) }
            .sortedByDescending { candidate ->
                candidate.verifyScore(
                    previouslyPlayable = lastPlayed.isNotEmpty() && candidate.baseUrl.startsWith(lastPlayed)
                )
            }
            .take(limit)
        if (todo.isEmpty()) {
            state.touchRoute(route, candidates = 0)
            if (failedError.isNotEmpty()) state.route(route, RouteState.ERROR, error = failedError)
            return
        }
        val gate = Semaphore(VERIFY_CONCURRENCY)
        val playableBefore = state.playableCount()
        // 12 s verify wall: a slow candidate cannot hold the whole route open.
        // Results already merged stay merged; the rest are simply not waited for.
        withTimeoutOrNull(VERIFY_WALL_MS) {
            coroutineScope {
            todo.map { candidate ->
                async {
                    gate.withPermit {
                        if (state.playableCount() - playableBefore >= CandidateScorer.TARGET_PLAYABLE) return@withPermit
                        val result = verifier.verifyDetailed(listOf(candidate), request.type, request.streamId).firstOrNull()
                            ?: return@withPermit
                        var titleMatch = false
                        if (result.playable.isNotEmpty()) {
                            titleMatch = state.add(result.playable)
                            // A stream that passed classification can still be the
                            // wrong film: count it as wrong-title, not playable.
                            if (!titleMatch) state.countRejection("wrong-title")
                            else state.tallyPlayable(result.playable.size)
                        } else {
                            state.countRejection(result.rejection)
                        }
                        pool?.noteResult(candidate.baseUrl, titleMatch)
                        if (titleMatch) {
                            state.route(route, RouteState.OK, playable = result.playable.size)
                            if (state.reserveInstall()) {
                                repo.add(candidate.baseUrl).onSuccess { state.noteInstalled(it.name) }
                            }
                            publish(state)
                        } else {
                            state.touchRoute(route, candidates = 1)
                        }
                    }
                }
            }.awaitAll()
            }
        }
        val produced = state.playableCount() - playableBefore
        if (failedError.isNotEmpty() && produced == 0) {
            state.route(route, RouteState.ERROR, error = failedError)
        } else {
            state.finishRoute(route, produced)
        }
    }

    /**
     * Search pooled websites for this title, in parallel. A site that answers
     * is marked as working; one that misses twice without ever answering is
     * retired, so the website pool improves as titles are opened.
     */
    private suspend fun ProducerScope<SourceSnapshot>.searchSites(state: EngineState, sites: WebsitePool?) {
        val pool = sites ?: return
        // First run: there may be no sites yet, so discover one round of them
        // instead of returning nothing while the background fill catches up.
        if (pool.entries().isEmpty()) {
            withTimeoutOrNull(WEBSITE_COLD_START_MS) { fillWebsitePoolOnce() }
        }
        val batch = pool.batch(WEBSITE_BATCH) { url -> !state.claim(url) }
        if (batch.isEmpty()) return
        val query = state.websiteQuery()
        val gate = Semaphore(WEBSITE_CONCURRENCY)
        coroutineScope {
            batch.map { site ->
                async {
                    gate.withPermit {
                        // A site that is merely slow gets no miss recorded; only
                        // an answer with no streams tells us the site is bad.
                        val streams = withTimeoutOrNull(WEBSITE_SITE_TIMEOUT_MS) {
                            websites.findStreams(site, query)
                        }
                        if (streams != null) {
                            val playable = streams.filter { it.url != null }
                            pool.noteResult(site.url, playable.isNotEmpty())
                            if (playable.isNotEmpty() && state.add(playable)) {
                                state.tallyPlayable(playable.size)
                                state.route(RouteId.D, RouteState.OK, playable = playable.size)
                                publish(state)
                            } else {
                                state.touchRoute(RouteId.D, candidates = 1)
                            }
                        }
                    }
                }
            }.awaitAll()
        }
    }

    /** Mutable per-request state; every access is under [lock]. */
    private class EngineState(val request: TitleRequest) {
        private val lock = Any()
        private val streams = LinkedHashMap<String, Stream>()
        private val probes = HashMap<String, ProbeResult>()
        private val running = LinkedHashSet<String>()
        private val claimed = HashSet<String>()
        private val installed = mutableListOf<String>()
        private var installs = 0
        @Volatile var ctx = StreamRanker.Context()
        /** URL -> DNS resolution latency, measured before probing. */
        private val pings = HashMap<String, Long>()
        /** Why candidates were kept or dropped, for the Sources line and the log. */
        private var tally = FilterTally()
        /** Per-route outcome, kept in RouteId order. */
        private var routes = RouteId.entries.associateWith { RouteStatus(it, RouteState.IDLE) }
        /** Epoch ms of the first title-matched playable stream, 0 until then. */
        private var firstPlayableAt = 0L
        /** Serialises the few unlocked reads route C does beside its own block. */
        val notesLock = Any()

        fun countRejection(reason: String) = synchronized(lock) {
            tally = tally.reject(reason)
        }

        fun tallyPlayable(count: Int) = synchronized(lock) {
            repeat(count.coerceAtLeast(0)) { tally = tally.playableHit() }
            if (firstPlayableAt == 0L) firstPlayableAt = System.currentTimeMillis()
        }

        /** First error reason seen on a route, recorded once under the state lock. */
        fun noteFirstError(record: () -> Unit) = synchronized(notesLock) { record() }

        fun route(route: RouteId, state: RouteState, playable: Int = 0, candidates: Int = 0, error: String = "") =
            synchronized(lock) {
                val previous = routes[route] ?: RouteStatus(route)
                routes = routes + (route to RouteStatus(
                    route = route,
                    state = when {
                        state == RouteState.RUNNING -> RouteState.RUNNING
                        playable > 0 -> RouteState.OK
                        previous.playable > 0 -> RouteState.OK
                        else -> state
                    },
                    playable = previous.playable + playable,
                    candidates = previous.candidates + candidates,
                    error = if (playable > 0) "" else error
                ))
            }

        /** Record examined candidates on a route without changing its state. */
        fun touchRoute(route: RouteId, candidates: Int) = synchronized(lock) {
            val previous = routes[route] ?: RouteStatus(route)
            routes = routes + (route to previous.copy(
                candidates = previous.candidates + candidates,
                state = if (previous.state == RouteState.IDLE) RouteState.RUNNING else previous.state
            ))
        }

        /** A route finished a verify pass: ok when it produced, else empty. */
        fun finishRoute(route: RouteId, produced: Int) = synchronized(lock) {
            val previous = routes[route] ?: RouteStatus(route)
            routes = routes + (route to previous.copy(
                state = if (previous.playable + produced > 0) RouteState.OK
                else if (previous.state == RouteState.ERROR) RouteState.ERROR else RouteState.EMPTY,
                playable = previous.playable + produced
            ))
        }

        fun playableCount(): Int = synchronized(lock) { streams.size }

        /** Milliseconds from [startedAt] to the first playable stream, or -1. */
        fun firstPlayableMs(startedAt: Long): Long = synchronized(lock) {
            if (firstPlayableAt == 0L) -1L else (firstPlayableAt - startedAt).coerceAtLeast(0L)
        }

        /** Add playable, title-matched streams and report whether this source was a real hit. */
        fun add(found: List<Stream>): Boolean = synchronized(lock) {
            var matched = false
            for (s in found) {
                val url = s.url?.trim() ?: continue
                if (url.isEmpty() || !s.isPlayable) continue
                // A source that answers with a different film is worse than no
                // source: it must not be marked working or auto-installed.
                if (!FinderRules.streamMatchesTitle(
                        s,
                        request.meta.name,
                        request.meta.year,
                        request.season,
                        request.episode
                    )
                ) continue
                matched = true
                streams.putIfAbsent(StreamProbe.identityKey(s), s)
            }
            matched
        }

        fun noteInstalled(name: String) = synchronized(lock) { installed += name }

        fun claim(base: String) = synchronized(lock) { claimed.add(base.trimEnd('/').lowercase()) }

        fun isClaimed(base: String) = synchronized(lock) { base.trimEnd('/').lowercase() in claimed }

        fun isEmpty() = synchronized(lock) { streams.isEmpty() }

        /** The title/episode query every website search uses. */
        fun websiteQuery() = WebsiteRules.Query(
            titles = listOfNotNull(request.meta.name),
            type = request.type,
            year = request.meta.year.orEmpty().take(4),
            season = request.season.coerceAtLeast(1),
            episode = request.episode.coerceAtLeast(1),
            imdb = request.meta.id.substringBefore(':')
        )

        fun reserveInstall() = synchronized(lock) { if (installs < MAX_AUTO_INSTALL) { installs++; true } else false }

        suspend fun track(name: String, block: suspend () -> Unit) {
            synchronized(lock) { running += name }
            try { block() } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            } finally { synchronized(lock) { running -= name } }
        }

        /** Probe the current top [StreamProbe.DEFAULT_LIMIT] that have not been probed yet. */
        suspend fun probe(probe: StreamProbe, ping: suspend (String) -> Long) {
            val todo = synchronized(lock) {
                StreamRanker.rank(streams.values.toList(), ctx.copy(probes = probes.toMap(), pings = pings.toMap()))
                    .filter { StreamProbe.identityKey(it) !in probes }.take(StreamProbe.DEFAULT_LIMIT)
            }
            if (todo.isEmpty()) return
            // Resolve the hosts of the candidates first: the ranker's ping
            // weight then orders the list before the first byte is measured.
            val urls = todo.mapNotNull { it.url }.distinct()
            val measured = coroutineScope {
                urls.map { url -> async { url to ping(HostHealth.host(url)) } }.awaitAll()
            }
            synchronized(lock) { measured.forEach { (url, ms) -> if (ms >= 0) pings[url] = ms } }
            val results = probe.probeAll(todo)
            synchronized(lock) {
                probes.putAll(results)
                todo.forEach { stream ->
                    val url = stream.url ?: return@forEach
                    val result = results[StreamProbe.identityKey(stream)] ?: return@forEach
                    if (result.dnsMs >= 0) pings[url] = result.dnsMs
                }
            }
        }

        /**
         * Content-Type over path, at the merge boundary (defence in depth):
         *  - a probed stream whose Content-Type is HTML, or whose body was HTML,
         *    never reaches the list whatever its extension claimed;
         *  - an extensionless CDN URL is not shown until a probe has confirmed
         *    media bytes, so a JSON/HTML error page cannot appear as "playable".
         */
        private fun passesMerge(stream: Stream, probes: Map<String, ProbeResult>): Boolean {
            val url = stream.url ?: return false
            val result = probes[StreamProbe.identityKey(stream)]
            if (result != null) {
                return StreamSignals.mergeRejection(url, true, result.ok, result.contentType) == null
            }
            return !StreamRules.isExtensionless(url)
        }

        fun snapshot(done: Boolean): SourceSnapshot = synchronized(lock) {
            val p = probes.toMap()
            val ranked = StreamRanker.rank(streams.values.toList(), ctx.copy(probes = p, pings = pings.toMap()))
                .filter { passesMerge(it, p) }
            // "Only ones that work": once anything has been probed, a stream
            // that failed its probe is not shown. Before the first probe there
            // is nothing to filter by, so the discoverable list stays live.
            val working = ranked.filter { p[StreamProbe.identityKey(it)]?.ok == true }
            SourceSnapshot(
                streams = (if (working.isNotEmpty()) working else ranked).take(MAX_SHOWN),
                probes = p,
                pings = pings.toMap(),
                running = running.toSet(),
                installed = installed.toList(),
                done = done,
                tally = tally,
                routes = RouteId.entries.map { routes[it] ?: RouteStatus(it, RouteState.SKIPPED) }
            )
        }
    }

    companion object {
        const val PARALLELISM = 32
        /** Empty rounds before the retirement list is cleared and retried. */
        private const val POOL_STALE_ROUNDS = 8
        private const val POOL_FILL_PAUSE_MS = 400L
        private const val POOL_RETRY_PAUSE_MS = 3_000L
        private const val POOL_MAX_PAUSE_MS = 60_000L
        private         const val VERIFY_CONCURRENCY = 24
        const val POOL_BATCH = 300
        /** Websites searched per title: enough to find one, cheap enough to open. */
        private const val WEBSITE_BATCH = 24
        private const val WEBSITE_CONCURRENCY = 10
        private const val WEBSITE_SITE_TIMEOUT_MS = 12_000L
        private const val WEBSITE_COLD_START_MS = 60_000L
        private const val WEBSITE_ROUND_BUDGET_MS = 120_000L
        private const val ADDON_ROUND_BUDGET_MS = 60_000L
        /** Candidates one precise round may admit; the pool is the real cap. */
        private const val WEBSITE_ROUND_CAP = 400
        private const val WEBSITE_MAX_FAILURES = 3
        const val SCRAMBLE_LABEL = "New servers"
        private const val MAX_VERIFY = 120
        /** First progressive snapshot is emitted by this deadline regardless. */
        const val FIRST_SNAPSHOT_MS = 2_500L
        /** Hard wall for one verify pass; merged hits stay merged. */
        const val VERIFY_WALL_MS = 12_000L
        /** The source sheet lists at most this many entries; the rest add noise. */
        private const val MAX_SHOWN = 24
        private const val MAX_AUTO_INSTALL = 3
        private const val DISCOVERY_TTL_MS = 30 * 60_000L
        /** Route B's display label while its crawl is running. */
        private const val ROUTE_B_LABEL = "GitHub + lists"
        /**
         * Backup-routes budgets (design table):
         *   A Stremio directories   20 s soft / 45 s hard
         *   B GitHub + lists        15 s soft / 30 s hard
         *   C curated HTTP           4 s soft /  6 s hard (CuratedHttpSources)
         *   D websites + servers    20 s soft / 40 s hard
         * Soft = when the route stops *admitting* new work; the hard ceiling is
         * what `withTimeoutOrNull` enforces on the crawl itself. Route A's
         * crawl already has its own 45 s budget inside StremioFinder.
         */
        private const val ROUTE_A_SOFT_MS = 20_000L
        private const val ROUTE_B_SOFT_MS = 15_000L
        const val ROUTE_A_VERIFY = 40
        const val ROUTE_B_VERIFY = 25
    }
}
