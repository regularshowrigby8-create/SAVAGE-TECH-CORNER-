package dev.nova.tv.finder

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.repo.CatalogRepository
import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.repo.DirectSource
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.finder.servers.ServerFinder
import dev.nova.tv.finder.website.HosterExtractors
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.ProviderExtractors
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.BuiltinSiteEngine
import dev.nova.tv.finder.website.WebsiteFinder
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.finder.pool.ServerHarvester
import dev.nova.tv.finder.pool.ServerPool
import dev.nova.tv.player.HostHealth
import dev.nova.tv.player.ProbeResult
import dev.nova.tv.player.StreamProbe
import dev.nova.tv.player.StreamRanker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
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

/** The three finders the user can switch on and off. */
enum class FinderKind(val label: String) {
    ZEROPLAY("ZeroPlay finder"),
    STREMIO("Stremio finder"),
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
    val preferredQuality: String = StreamRanker.DEFAULT_QUALITY,
    /**
     * Catalogue titles auto-import the native TMDB-id servers during
     * resolve, so server sources exist without a manual Title-finder run.
     * Off for internal probe resolves (finder tests on shelf titles).
     */
    val autoImportNative: Boolean = false,
    /**
     * Force a fresh native-provider sweep even when directs are already
     * imported for this title (the Sources sheet's "Sweep servers").
     */
    val refreshNative: Boolean = false
) {
    val type: String get() = if (meta.isSeries) "series" else "movie"
    val streamId: String get() = FinderRules.catalogueId(meta.id, meta.isSeries, season, episode)
}

/** One progressive update. The list is always ranked and always playable. */
data class SourceSnapshot(
    val streams: List<Stream> = emptyList(),
    val probes: Map<String, ProbeResult> = emptyMap(),
    val running: Set<String> = emptySet(),
    val installed: List<String> = emptyList(),
    val done: Boolean = false
) {
    /** bits/s to seed the player with, from the top source's probe. */
    val bandwidthEstimate: Long get() = StreamRanker.bandwidthEstimate(streams.firstOrNull()?.url?.let { probes[it] })
}

/**
 * The multi-threaded source engine.
 *
 * Opening a title starts every source at once on a bounded IO pool and merges
 * results as they arrive, so the Play button is live after the first answer
 * rather than after the slowest one:
 *
 *   installed addons ──┐
 *   ZeroPlay finder ───┤  (discover, then verify against this exact id)
 *   Stremio finder ────┼─► merge ─► size cap / no torrents ─► probe ─► rank ─► UI
 *   Title finder ──────┤  (verify every known candidate + the user's websites)
 *   websites ──────────┘
 *
 * Discovery is cached for [DISCOVERY_TTL_MS], so after the first title the
 * finders cost one `/stream` call per candidate, not a directory read.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SourceEngine(
    private val repo: CatalogRepository,
    private val zeroPlay: SourceFinder,
    private val stremio: StremioFinder,
    private val websites: WebsiteFinder,
    private val verifier: SourceFinder,
    private val library: LibraryStore,
    private val probe: StreamProbe,
    /** The 3000-slot server pool; null in tests that do not need it. */
    val pool: ServerPool? = null,
    private val harvester: ServerHarvester? = null,
    /** Site-discovery crawler (finder/servers); null in tests. */
    private val siteFinder: ServerFinder? = null,
    /** Embed-host extractors for the Title finder's direct-m3u8 import leg; null in tests. */
    private val hostExtractors: HosterExtractors? = null,
    /** Tier-2 provider protocols for native-server imports; null in tests. */
    private val providers: ProviderExtractors? = null
) {
    /** At most [PARALLELISM] network calls at once, across every finder. */
    private val io = Dispatchers.IO.limitedParallelism(PARALLELISM)
    private val background = CoroutineScope(SupervisorJob() + io)

    /** Dedicated built-in-site search engine (10 sites at a time). */
    private val builtinEngine = BuiltinSiteEngine(websites)

    /**
     * Optional live activity lines (see FinderNarrator), set by the UI layer
     * at startup. Extraction legs call [narrate]; a throwing listener can
     * never break a sweep.
     */
    @Volatile var activityListener: ((String) -> Unit)? = null

    private fun narrate(line: String) {
        runCatching { activityListener?.invoke(line) }
    }

    private val discoveryLock = Mutex()
    private val discovered = java.util.concurrent.ConcurrentHashMap<FinderKind, Pair<Long, FinderReport>>()
    private val inflight = HashMap<FinderKind, Deferred<FinderReport>>()

    /** Start directory reads in the background at launch, so the first title is quick. */
    fun warmUp(kinds: Set<FinderKind>) {
        background.launch { kinds.filter { it != FinderKind.TITLE }.forEach { kind -> launch { discover(kind) } } }
        syncPoolFill(kinds)
    }

    private var poolFillJob: Job? = null

    /** The finders currently switched on; the pool may only be fed by these. */
    @Volatile private var poolKinds: Set<FinderKind> = FinderKind.entries.toSet()

    /**
     * Keep filling the pool from whichever finders are switched on.
     *
     * The 3000 slots are one shared pool, so switching a finder off never
     * leaves a hole: the finders still on carry on harvesting until
     * [ServerPool.CAPACITY] is reached. [syncPoolFill] is called on launch and
     * again on every toggle, so a finder switched back on resumes the fill from
     * where it stopped. The loop ends when the pool is full, or when the
     * directories stop returning anything new for [POOL_EMPTY_ROUNDS] rounds.
     */
    fun syncPoolFill(kinds: Set<FinderKind>) {
        poolFillJob?.cancel()
        poolFillJob = null
        poolKinds = kinds
        val pool = pool ?: return
        if (harvester == null || kinds.isEmpty()) return
        poolFillJob = background.launch {
            var emptyRounds = 0
            while (isActive && pool.state.value.size < ServerPool.CAPACITY) {
                val before = pool.state.value.size
                try { fillPool(kinds) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
                val after = pool.state.value.size
                if (after > before) emptyRounds = 0 else emptyRounds++
                if (emptyRounds >= POOL_EMPTY_ROUNDS) break
                delay(if (after > before) POOL_FILL_PAUSE_MS else POOL_RETRY_PAUSE_MS)
            }
        }
    }

    private val harvestLock = Mutex()

    /**
     * Read the next slice of every directory into the pool (one round).
     *
     * Only the finders in [kinds] may feed the pool: a finder switched off
     * stops contributing, both its discovered candidates and the directory
     * harvest behind it. Title search is not a directory source, so a pool fed
     * only by it makes no background requests at all.
     */
    suspend fun fillPool(kinds: Set<FinderKind> = poolKinds): Int {
        val pool = pool ?: return 0
        val harvester = harvester ?: return 0
        return harvestLock.withLock {
            if (pool.state.value.size >= ServerPool.CAPACITY) return@withLock 0
            val found = if (kinds.any { it != FinderKind.TITLE }) {
                val round = pool.cursor
                val harvested = runCatching { harvester.harvest(round) }.getOrDefault(emptyList())
                pool.cursor = round + 1
                harvested
            } else {
                emptyList()
            }
            pool.add(found + cachedCandidates(kinds))
        }
    }

    /**
     * Swap in new server options: harvest the next directory slice, then let
     * the pool retire the dead ones and rotate the new ones in. Returns how
     * many options are new.
     */
    suspend fun scramblePool(): Int {
        val pool = pool ?: return 0
        val harvester = harvester ?: return 0
        return harvestLock.withLock {
            val round = pool.cursor
            val fresh = if (poolKinds.any { it != FinderKind.TITLE }) {
                val harvested = runCatching { harvester.harvest(round) }.getOrDefault(emptyList())
                pool.cursor = round + 1
                harvested
            } else {
                emptyList()
            }
            pool.scramble(fresh + cachedCandidates(poolKinds))
        }
    }

    /** Back to the previous pool. */
    fun revertPool(): Boolean = pool?.revert() ?: false

    /**
     * Native-provider import leg (Details Title finder): for each
     * hardcoded native server (VidFast, VidLink, VidSrc, ...), synthesize
     * its embed URL from the locked TMDB id, extract the m3u8s behind it,
     * and persist them as direct sources for exactly this
     * title/episode. Providers run in parallel (bounded): every
     * provider that answers is imported, handed out via [onImported]
     * in completion order. Returns how many were newly imported.
     */
    suspend fun importNativeProviders(
        request: TitleRequest,
        onImported: (suspend (List<DirectSource>) -> Unit)? = null,
        onRetracted: (suspend (List<DirectSource>) -> Unit)? = null
    ): Int {
        val tmdb = request.meta.moviedbId
            ?: request.meta.id.removePrefix("tmdb:").toLongOrNull()
        if (tmdb == null) {
            // Silent zero here is why a title can show no servers with
            // no explanation anywhere. Say it in Activity instead.
            narrate("No TMDB id on this catalogue entry, so the native servers cannot be linked to it yet - its servers come from your saved sites.")
            return 0
        }
        val key = library.directKey(request.meta, request.season, request.episode)
        narrate(FinderNarrator.nativeStart(request.meta.name))
        // Every non-removed provider is asked, alive ones first. The
        // health sweep's dead mark comes from homepage probes only -
        // homepages are the most bot-defended page a provider has, and
        // excluding on that signal alone is how a title ends up with a
        // single source while twenty working providers sit idle. A
        // "dead" provider that serves a real stream is revived below.
        val deadIds = library.deadNativeIds()
        val providers = library.nativeSweepTargets()
            .sortedBy { it.id in deadIds }
        if (providers.isEmpty()) return 0
        val imported = java.util.concurrent.atomic.AtomicInteger(0)
        val successes = java.util.concurrent.atomic.AtomicInteger(0)
        val tried = java.util.concurrent.atomic.AtomicInteger(0)
        val gate = Semaphore(NATIVE_PARALLEL)
        val landed = Channel<Pair<NativeProvider, List<Pair<String, String>>>>(Channel.UNLIMITED)
        coroutineScope {
            val jobs = providers.map { provider ->
                async {
                    gate.withPermit {
                        tried.incrementAndGet()
                        val url = if (request.meta.isSeries) {
                            provider.tvUrl(
                                tmdb,
                                request.season.coerceAtLeast(1),
                                request.episode.coerceAtLeast(1)
                            )
                        } else {
                            provider.movieUrl(tmdb)
                        }
                        // Per-provider deadline on EVERY path: before, only
                        // the website-chain fallback was timed, so one hung
                        // extractor held its gate slot until the whole
                        // import budget died - and with 22 providers behind
                        // an 8-wide gate, most never even started.
                        val found = withTimeoutOrNull(NATIVE_PROVIDER_TIMEOUT_MS) {
                            try {
                                extractNativeUrl(url)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                emptyList()
                            }
                        }.orEmpty()
                        landed.send(provider to found)
                    }
                }
            }
            // Consume in completion order: the first provider to answer
            // reaches the sheet immediately; slow ones trail behind
            // instead of blocking the fast ones (the old sequential
            // loop + 4-success cap is why titles showed few servers).
            // Verification runs per provider OUTSIDE this loop, so one
            // provider's check never delays the next provider's arrival.
            val emitters = mutableListOf<Job>()
            var received = 0
            while (received < providers.size) {
                val (provider, found) = landed.receive()
                received++
                if (found.isEmpty()) continue
                val directs = found.map { (streamUrl, referer) ->
                    DirectSource(key, streamUrl, provider.name, referer)
                }
                emitters += launch {
                    try {
                        // The provider minted this URL for this exact title:
                        // that IS the title check, so the source joins the
                        // sheet the moment extraction lands - no verdict
                        // stands between extraction and the viewer. The
                        // light media check now runs alongside: only its
                        // clearly-not-media verdict retracts the source (and
                        // keeps it out of the persisted cache). Slow-but-real
                        // links are playback's to judge, not the checker's.
                        // Emitting first makes servers appear at extraction
                        // speed instead of check speed.
                        successes.incrementAndGet()
                        narrate(FinderNarrator.nativeHit(provider.name, directs.size))
                        onImported?.invoke(directs)
                        val verdicts = coroutineScope {
                            directs.map { d ->
                                async { d to probe.lightCheck(directStream(d, request)) }
                            }.awaitAll()
                        }
                        val dead = verdicts
                            .filter { it.second == StreamProbe.LightVerdict.DEAD }
                            .map { it.first }
                        val live = directs - dead.toSet()
                        if (dead.isNotEmpty()) {
                            narrate(FinderNarrator.nativeDrop(provider.name))
                            onRetracted?.invoke(dead)
                        }
                        if (live.isNotEmpty()) {
                            imported.addAndGet(library.addDirectSources(key, live))
                            if (provider.id in deadIds) library.reviveNativeProvider(provider.id)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                    }
                }
            }
            jobs.forEach { it.await() }
            emitters.forEach { it.join() }
        }
        if (tried.get() > 0) narrate(FinderNarrator.nativeSummary(imported.get(), successes.get(), tried.get()))
        return imported.get()
    }

    /**
     * m3u8s behind one native-provider embed URL: embed-host extractors
     * first, then provider protocols, then the full website resolution
     * chain (static stages, then the WebView sniffer) under a timeout.
     */
    private suspend fun extractNativeUrl(url: String): List<Pair<String, String>> {
        hostExtractors?.takeIf { it.supports(url) }?.let { ex ->
            val found = runCatching { ex.extract(url) }.getOrDefault(emptyList())
                .map { it.url to it.referer }
            if (found.isNotEmpty()) return found
        }
        providers?.takeIf { it.supports(url) }?.let { pv ->
            val found = runCatching { pv.extract(url) }.getOrDefault(emptyList())
                .map { it.url to it.referer }
            if (found.isNotEmpty()) return found
        }
        return withTimeoutOrNull(NATIVE_EXTRACT_TIMEOUT_MS) {
            runCatching { websites.resolveMedia(url) }.getOrDefault(emptyList())
                .map { it.url to it.referer }
        }.orEmpty()
    }

    /**
     * Catalogue-search leg: playable matches from the user's OWN saved
     * websites for a free-text query. The catalogue itself is addon-fed
     * (websites expose no browsable catalogue), so server hits attach to
     * search as direct playable results. Bounded fan-out + overall budget;
     * never throws.
     */
    suspend fun searchWebsites(text: String, capSites: Int = WEBSITE_SEARCH_CAP): List<Stream> {
        val q = text.trim()
        if (q.isBlank()) return emptyList()
        val sites = library.searchableWebsites().take(capSites)
        if (sites.isEmpty()) return emptyList()
        val query = WebsiteRules.Query(titles = listOf(q))
        narrate(FinderNarrator.searchStart(q, sites.size))
        val hits = withTimeoutOrNull(WEBSITE_SEARCH_BUDGET_MS) {
            coroutineScope {
                sites.map { site ->
                    async { runCatching { websites.findStreams(site, query) }.getOrDefault(emptyList()) }
                }.awaitAll().flatten()
            }
        }.orEmpty().filter { it.isPlayable }
        narrate(FinderNarrator.searchSummary(sites.size, hits.size))
        return hits
    }

    /** An imported direct source as a primary-tier [Stream] (mirrors WebsiteFinder.toStream). */
    private fun directStream(d: DirectSource, request: TitleRequest): Stream {
        val title = request.meta.name +
            if (request.meta.isSeries) " S${request.season.coerceAtLeast(1)}E${request.episode.coerceAtLeast(1)}" else ""
        val s = Stream(
            url = d.url,
            name = d.label,
            title = title,
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(
                    request = mapOf(
                        "Referer" to (d.referer ?: ""),
                        "User-Agent" to WebsiteRules.BROWSER_UA
                    )
                ),
                bingeGroup = "website:direct:${d.titleKey}"
            ),
            sourceName = d.label,
            sourceBase = d.referer.orEmpty()
        )
        return if (FinderRules.classifyStream(s) is FinderRules.Verdict.Rejected) s.copy(url = null) else s
    }

    /**
     * One budgeted round of the site-discovery crawler ([siteFinder]): every
     * verified streaming site is saved as a user website, which makes it a
     * primary-tier server source from then on (see [serverFirstTier]), until
     * the viewer removes it in Sources. Returns how many sites were newly
     * saved (capped per round so the Sources list stays readable).
     */
    suspend fun discoverSites(budgetMs: Long = 180_000L): Int {
        val finder = siteFinder ?: return 0
        narrate(FinderNarrator.discoverStart())
        runCatching { finder.runRound(budgetMs) }.getOrNull() ?: return 0
        val existingHosts = library.websites.value.mapTo(HashSet()) { site ->
            site.url.removePrefix("https://").removePrefix("http://").substringBefore('/').removePrefix("www.").lowercase()
        }
        var saved = 0
        val verified = finder.verifiedSites()
        for (site in verified) {
            if (saved >= MAX_DISCOVERED_SITES) break
            val host = site.host.removePrefix("www.").lowercase()
            if (host in existingHosts) continue
            val url = "https://$host/"
            library.addWebsite(
                SavedWebsite(url, host, WebsiteRules.commonSearchTemplates(url).take(4))
            )
            existingHosts += host
            saved++
        }
        narrate(FinderNarrator.discoverSummary(saved, verified.size))
        return saved
    }

    /** One finder's discovery, cached and shared between concurrent callers. */
    suspend fun discover(kind: FinderKind, force: Boolean = false): FinderReport {
        val job = discoveryLock.withLock {
            val cached = discovered[kind]
            if (!force && cached != null && System.currentTimeMillis() - cached.first < DISCOVERY_TTL_MS) return cached.second
            inflight[kind]?.takeIf { it.isActive } ?: background.async {
                val installed = repo.addons.value.map { it.baseUrl }.toSet()
                when (kind) {
                    FinderKind.ZEROPLAY -> zeroPlay.find(exclude = installed)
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

    /**
     * Ranked direct import (finder Run buttons): install the best
     * stream-capable, non-torrent candidates right away, best stars first
     * (stremio-addons.net order). Candidates were already torrent/debrid
     * filtered at identification; the redundant check repeats here for
     * cached reports. Sequential adds keep CatalogRepository's list
     * read-modify-write race-free. Returns how many were installed.
     */
    suspend fun importRankedAddons(
        candidates: List<FinderCandidate>,
        limit: Int = RANKED_IMPORT_LIMIT
    ): Int {
        val todo = candidates
            .filter { it.acceptsImdbIds }
            .filter { c ->
                FinderRules.manifestSupports(listOf("stream"), c.types, "movie") ||
                    FinderRules.manifestSupports(listOf("stream"), c.types, "series")
            }
            .filter { !FinderRules.isRedundantSource(it.name, it.baseUrl) }
            .filterNot { repo.isInstalled(it.baseUrl) }
            .distinctBy { it.baseUrl.lowercase() }
            .sortedByDescending { it.stars }
            .take(limit)
        var installed = 0
        for (candidate in todo) {
            if (repo.add(candidate.baseUrl).isSuccess) installed++
        }
        return installed
    }

    fun cachedCandidates(kinds: Set<FinderKind> = FinderKind.entries.toSet()): List<FinderCandidate> =
        discovered.filterKeys { it in kinds }.values
            .flatMap { it.second.candidates }
            .distinctBy { it.baseUrl.lowercase() }

    fun report(kind: FinderKind): FinderReport? = discovered[kind]?.second

    fun resolve(request: TitleRequest): Flow<SourceSnapshot> = channelFlow {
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

        coroutineScope {
            // 0. Already-linked servers: directs persisted for exactly
            // this title/episode (catalogue TMDB id -> servers) publish
            // INSTANTLY, before any network producer answers. This is
            // the instant link on every revisit; fresh sweeps below
            // append newly extracted servers as they land.
            val linkedDirects = library.directSourcesFor(
                library.directKey(request.meta, request.season, request.episode)
            )
            if (linkedDirects.isNotEmpty()) {
                launch {
                    state.track("Linked servers") {
                        state.add(
                            linkedDirects
                                .map { directStream(it, request) }
                                .filter { it.url != null }
                        )
                    }
                    publish(state)
                }
            }

            // 1. Installed addons: the fast path.
            launch {
                state.track("addons") {
                    state.add(runCatching { repo.loadStreams(request.type, request.streamId) }.getOrDefault(emptyList()))
                    publish(state)
                    // Probe the first answers straight away; Play is ranked by health.
                    state.probe(probe)
                }
                publish(state)
            }

            // 2 + 3. ZeroPlay and Stremio finders: discover, then verify for this id.
            for (kind in listOf(FinderKind.ZEROPLAY, FinderKind.STREMIO).filter { it in request.finders }) {
                launch {
                    state.track(kind.label) {
                        val report = withTimeoutOrNull(DISCOVERY_BUDGET_MS) { discover(kind) }
                        if (report != null) verifyInto(state, report.candidates)
                    }
                    publish(state)
                }
            }

            // 4. Title finder: every candidate any finder has ever seen, against
            //    the exact title and episode, plus the user's websites.
            if (FinderKind.TITLE in request.finders) {
                launch {
                    state.track(FinderKind.TITLE.label) {
                        verifyInto(state, cachedCandidates())
                        pool?.let { verifyInto(state, it.batch(POOL_BATCH) { base -> state.isClaimed(base) }, POOL_BATCH) }
                    }
                    publish(state)
                }
            }
            // Website servers are PRIMARY: always searched on every title,
            // whatever finder toggles say. An m3u8 server outranks addons.
            val siteQuery = WebsiteRules.Query(
                titles = listOfNotNull(request.meta.name),
                type = request.type,
                year = request.meta.year.orEmpty().take(4),
                season = request.season.coerceAtLeast(1),
                episode = request.episode.coerceAtLeast(1),
                imdb = request.meta.id.substringBefore(':')
            )
            launch {
                state.track("Websites") {
                    builtinEngine.search(
                        library.searchableWebsites(library.directKey(request.meta, request.season, request.episode)),
                        siteQuery
                    ) { site, found ->
                        if (found.isNotEmpty()) library.reviveBuiltinSite(site.url)
                        state.add(found)
                        publish(state)
                    }
                }
            }
            // Native TMDB-id servers (VidFast, VidLink, ...): auto-imported
            // for catalogue titles too, so server sources exist without a
            // manual Title-finder run. Each provider's directs are emitted
            // the moment they land (onImported), so servers reach the sheet
            // in seconds (state.add dedupes by URL against step 0).
            // Budget-capped; titles
            // already imported skip the network entirely.
            if (request.autoImportNative) {
                launch {
                    val key = library.directKey(request.meta, request.season, request.episode)
                    val existing = library.directSourcesFor(key)
                    val staleLinks = existing.isEmpty() ||
                        existing.all { it.createdAt < System.currentTimeMillis() - LINK_REFRESH_MS }
                    if (request.refreshNative || staleLinks) {
                        withTimeoutOrNull(NATIVE_AUTO_IMPORT_BUDGET_MS) {
                            runCatching {
                                importNativeProviders(
                                    request,
                                    onImported = { directs ->
                                        state.track("Native servers") {
                                            state.add(
                                                directs.map { directStream(it, request) }
                                                    .filter { it.url != null }
                                            )
                                        }
                                        publish(state)
                                    },
                                    onRetracted = { directs ->
                                        state.retract(directs.mapNotNull { it.url }.toSet())
                                        publish(state)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
        // (Imported directs are emitted at step 0 inside the scope now -
        // instant on revisit - plus per-provider via onImported during
        // the native sweep. The old post-scope tier waited for the
        // slowest producer, which is why linked servers showed late.)
        // Nothing anywhere: scramble the pool once and try the new servers.
        if (FinderKind.TITLE in request.finders && pool != null && state.isEmpty()) {
            state.track(SCRAMBLE_LABEL) {
                publish(state)
                scramblePool()
                verifyInto(state, pool.batch(POOL_BATCH) { base -> state.isClaimed(base) }, POOL_BATCH)
            }
        }
        pool?.flush()
        // Everything has answered: probe whatever is now on top, then finish.
        state.probe(probe)
        send(state.snapshot(done = true))
    }.flowOn(io)

    private suspend fun ProducerScope<SourceSnapshot>.publish(state: EngineState) {
        send(state.snapshot(done = false))
        // Keep probing as late sources land: websites and native directs
        // are the slow producers, and streams arriving after the last
        // scheduled probe round would stay unprobed — and hidden by the
        // working-set filter — for the whole resolve (the "1 server,
        // 9 addons" symptom). Rounds are capped; probing never blocks
        // the producers.
        if (state.claimProbe()) {
            launch {
                try {
                    var rounds = 0
                    while (rounds < MAX_PROBE_ROUNDS) {
                        rounds++
                        val before = state.probedCount()
                        try { state.probe(probe) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
                        try { send(state.snapshot(done = false)) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
                        if (state.probedCount() == before || !state.hasUnprobed()) break
                    }
                } finally {
                    state.releaseProbe()
                }
            }
        }
    }

    /**
     * Ask candidates for this exact id, [VERIFY_CONCURRENCY] at a time; every
     * hit is merged immediately and the best few are installed so the next
     * title does not need a finder at all.
     */
    private suspend fun ProducerScope<SourceSnapshot>.verifyInto(
        state: EngineState,
        candidates: List<FinderCandidate>,
        limit: Int = MAX_VERIFY
    ) {
        val request = state.request
        val todo = candidates
            .filter { it.acceptsImdbIds && FinderRules.manifestSupports(listOf("stream"), it.types, request.type) }
            .filterNot { repo.isInstalled(it.baseUrl) }
            .filter { state.claim(it.baseUrl) }
            .sortedByDescending { it.stars }
            .take(limit)
        val gate = Semaphore(VERIFY_CONCURRENCY)
        coroutineScope {
            todo.map { candidate ->
                async {
                    gate.withPermit {
                        val hit = verifier.verify(listOf(candidate), request.type, request.streamId).firstOrNull()
                        this@SourceEngine.pool?.noteResult(candidate.baseUrl, hit != null)
                        if (hit != null) {
                            state.add(hit.streams.filter { it.isPlayable })
                            if (state.reserveInstall()) {
                                repo.add(candidate.baseUrl).onSuccess { state.noteInstalled(it.name) }
                            }
                            publish(state)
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
        /** URLs already shown this resolve: membership never shrinks mid-resolve. */
        private val everShown = HashSet<String>()
        private val running = LinkedHashSet<String>()
        private val claimed = HashSet<String>()
        private val installed = mutableListOf<String>()
        private var installs = 0
        @Volatile var ctx = StreamRanker.Context()

        fun add(found: List<Stream>) = synchronized(lock) {
            for (s in found) {
                val url = s.url?.trim() ?: continue
                if (!s.isPlayable) continue
                streams.putIfAbsent(url + "|" + s.requestHeaders.hashCode(), s)
            }
        }

        fun noteInstalled(name: String) = synchronized(lock) { installed += name }

        /** Pull sources back out (a just-emitted link the title check condemned). */
        fun retract(urls: Set<String>) = synchronized(lock) {
            if (urls.isEmpty()) return@synchronized
            streams.keys.removeAll { it.substringBefore('|') in urls }
            probes.keys.removeAll(urls)
        }

        fun claim(base: String) = synchronized(lock) { claimed.add(base.trimEnd('/').lowercase()) }

        fun isClaimed(base: String) = synchronized(lock) { base.trimEnd('/').lowercase() in claimed }

        fun isEmpty() = synchronized(lock) { streams.isEmpty() }

        fun reserveInstall() = synchronized(lock) { if (installs < MAX_AUTO_INSTALL) { installs++; true } else false }

        suspend fun track(name: String, block: suspend () -> Unit) {
            synchronized(lock) { running += name }
            try { block() } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            } finally { synchronized(lock) { running -= name } }
        }

        @Volatile private var probing = false

        /** One continuous-probing loop at a time per resolve. */
        fun claimProbe(): Boolean = synchronized(lock) {
            if (probing) false else { probing = true; true }
        }

        fun releaseProbe() {
            synchronized(lock) { probing = false }
        }

        fun probedCount(): Int = synchronized(lock) { probes.size }

        fun hasUnprobed(): Boolean = synchronized(lock) {
            streams.values.any { val u = it.url; !u.isNullOrBlank() && u !in probes }
        }

        /** Probe the current top [StreamProbe.DEFAULT_LIMIT] that have not been probed yet. */
        suspend fun probe(probe: StreamProbe) {
            val todo = synchronized(lock) {
                // Servers first: website streams are probed before
                // secondaries, so snapshot()'s working-set filter can
                // promote them as soon as one answers.
                serverFirstTier(StreamRanker.rank(streams.values.toList(), ctx.copy(probes = probes.toMap())))
                    .filter { val u = it.url; !u.isNullOrBlank() && u !in probes }.take(StreamProbe.DEFAULT_LIMIT)
            }
            if (todo.isEmpty()) return
            val results = probe.probeAll(todo)
            synchronized(lock) { probes.putAll(results) }
        }

        fun snapshot(done: Boolean): SourceSnapshot = synchronized(lock) {
            val p = probes.toMap()
            val ranked = StreamRanker.rank(streams.values.toList(), ctx.copy(probes = p))
            // PRIMARY tier first: the user's website servers outrank every
            // addon/finder stream, whatever the ranker alone would say.
            val tiered = serverFirstTier(ranked)
            // "Only ones that work": once anything has been probed, a stream
            // that failed its probe is not shown. Before the first probe there
            // is nothing to filter by, so the discoverable list stays live.
            // Tier order is preserved, so if every server failed its probe
            // but an addon passes, only secondaries remain — the fallback.
            val working = tiered.filter { val u = it.url; u != null && (p[u]?.ok == true || u in everShown) }
            val shown = shownStreams(tiered, working)
            // Latch shown membership: an addon vanishing merely because its
            // probe landed badly made the counts jump around mid-resolve.
            // Once listed, a source stays listed for this resolve; the
            // viewer's pick (and playback failover) sorts out the dead.
            everShown.addAll(shown.mapNotNull { it.url })
            SourceSnapshot(
                streams = shown,
                probes = p,
                running = running.toSet(),
                installed = installed.toList(),
                done = done
            )
        }
    }

    companion object {
        const val PARALLELISM = 12

        /**
         * PRIMARY/secondary source tiers: streams resolved from the user's
         * own websites are always presented ahead of addon/finder streams.
         * Secondaries surface only when no server stream exists — or none
         * survives probing (the working-set filter in EngineState.snapshot
         * then keeps just the working secondaries).
         */
        internal fun serverFirstTier(ranked: List<Stream>): List<Stream> =
            ranked.filter { it.isWebsiteServer } + ranked.filter { !it.isWebsiteServer }

        /**
         * What the source sheet (and therefore the player's failover queue)
         * shows: the working set capped at [MAX_SHOWN], or the tiered list
         * capped when nothing has probed working yet. A probe only fetches
         * the playlist head, so probe-ok is not player-ok (an encrypted
         * playlist answers the probe but dies in ExoPlayer); when a long
         * server tier fills the cap, the best secondaries are still kept
         * reachable behind it as [MAX_FALLBACK_TAIL] extra entries.
         */
        internal fun shownStreams(tiered: List<Stream>, working: List<Stream>): List<Stream> {
            if (working.isEmpty()) return tiered.take(MAX_SHOWN)
            val workingUrls = working.mapNotNull { it.url }.toSet()
            // Servers are ALWAYS an option: every server-tier stream is
            // listed whether or not its probe answered (the probe ranks;
            // the viewer picks). Working addons fill the remaining room;
            // probe-failed addons stay hidden — addons are the fallback
            // tier, and dead ones are just noise.
            val servers = tiered.filter { it.isWebsiteServer }
            val shown = (servers + working.filter { !it.isWebsiteServer }).take(MAX_SHOWN).toMutableList()
            if (shown.size >= MAX_SHOWN) {
                val known = shown.mapNotNull { it.url }.toSet()
                shown += tiered.filter {
                    val u = it.url
                    !it.isWebsiteServer && !u.isNullOrBlank() && u !in known && u in workingUrls
                }.take(MAX_FALLBACK_TAIL)
            }
            return shown
        }
        /** A fill round that adds nothing is not the end; four in a row is. */
        private const val POOL_EMPTY_ROUNDS = 4
        private const val POOL_FILL_PAUSE_MS = 750L
        private const val POOL_RETRY_PAUSE_MS = 4_000L
        private const val VERIFY_CONCURRENCY = 16
        const val POOL_BATCH = 150
        private const val NATIVE_PARALLEL = 22
        private const val NATIVE_PROVIDER_TIMEOUT_MS = 15_000L
        /** Linked directs older than this are re-verified on next resolve. */
        private const val LINK_REFRESH_MS = 7L * 24 * 60 * 60 * 1000
        private const val NATIVE_AUTO_IMPORT_BUDGET_MS = 60_000L
        private const val WEBSITE_SEARCH_CAP = 12
        private const val WEBSITE_SEARCH_BUDGET_MS = 12_000L
        private const val NATIVE_EXTRACT_TIMEOUT_MS = 20_000L
        const val SCRAMBLE_LABEL = "New servers"
        private const val MAX_VERIFY = 60
        private const val RANKED_IMPORT_LIMIT = 10
        /** The source sheet lists at most this many entries (servers first). */
        private const val MAX_SHOWN = 144
        private const val MAX_PROBE_ROUNDS = 3
        /** Secondaries kept reachable behind a full server tier; see shownStreams. */
        private const val MAX_FALLBACK_TAIL = 2
        private const val MAX_AUTO_INSTALL = 3
        private const val DISCOVERY_TTL_MS = 30 * 60_000L
        private const val DISCOVERY_BUDGET_MS = 30_000L
        private const val MAX_DISCOVERED_SITES = 40
    }
}
