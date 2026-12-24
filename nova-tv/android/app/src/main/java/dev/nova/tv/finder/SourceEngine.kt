package dev.nova.tv.finder

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.repo.CatalogRepository
import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.repo.DirectSource
import dev.nova.tv.data.repo.ServerBinding
import dev.nova.tv.data.repo.SiteYield
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.finder.servers.ServerFinder
import dev.nova.tv.finder.website.HosterExtractors
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.ProviderExtractors
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.plugin.DirectLinkPlugin
import dev.nova.tv.finder.plugin.NativeStreamPlugin
import dev.nova.tv.finder.plugin.PluginEngine
import dev.nova.tv.finder.plugin.PluginHit
import dev.nova.tv.finder.plugin.PluginOutcome
import dev.nova.tv.finder.plugin.PluginResult
import dev.nova.tv.finder.plugin.PluginRegistry
import dev.nova.tv.finder.plugin.PluginRequest
import dev.nova.tv.finder.plugin.SitePlugin
import dev.nova.tv.finder.website.BuiltInWebsites
import dev.nova.tv.finder.website.WebsiteFinder
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.finder.pool.ServerHarvester
import dev.nova.tv.player.engine.ServerPlaybackEngine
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
    val refreshNative: Boolean = false,
    /** Server sweep depth (§51): FAST stops after two site waves; DEEP walks them all. */
    val serverDepth: ServerDepth = ServerDepth.FAST,
    /** Bypass fresh-miss caches (sweep/title-finder). */
    val forceServerRetry: Boolean = false
) {
    val type: String get() = if (meta.isSeries) "series" else "movie"
    val streamId: String get() = FinderRules.catalogueId(meta.id, meta.isSeries, season, episode)
    /** The one canonical identity server code reads (§51). */
    val identity: CatalogueIdentity get() = CatalogueIdentity.from(meta, season, episode)
}

/** How far a resolve walks the searchable sites (§51 waves). */
enum class ServerDepth { FAST, DEEP }

/**
 * Why a resolve ended with what it did (§51) — carried in every
 * intermediate and final snapshot so no outcome is unexplained.
 */
data class ServerDiagnostics(
    val identityKey: String = "",
    val eligibleNativeCount: Int = 0,
    val triedNativeCount: Int = 0,
    val eligibleSiteCount: Int = 0,
    val triedSiteCount: Int = 0,
    val matchedPages: List<String> = emptyList(),
    val playableCount: Int = 0,
    val outcomes: Map<String, Int> = emptyMap(),
    val boundServerCount: Int = 0,
    val linkedDirectCount: Int = 0,
    val exactPageHits: Int = 0,
    /** Entry-state tallies (§52), filled from the snapshot's entries. */
    val listedCount: Int = 0,
    val readyCount: Int = 0,
    val unavailableCount: Int = 0,
    val failedCount: Int = 0,
    /** Directory fleet tallies (§53): natives / sites / embed hosts. */
    val directoryNativeCount: Int = 0,
    val directorySiteCount: Int = 0,
    val directoryEmbedCount: Int = 0
) {
    val line: String
        get() {
            val o = outcomes.entries.joinToString(", ") { "${it.key}=${it.value}" }
            return "identity=$identityKey native=$triedNativeCount/$eligibleNativeCount " +
                "sites=$triedSiteCount/$eligibleSiteCount playable=$playableCount " +
                "bound=$boundServerCount linked=$linkedDirectCount exact=$exactPageHits " +
                "entries=$listedCount ready=$readyCount unavail=$unavailableCount failed=$failedCount directory=$directoryNativeCount/$directorySiteCount/$directoryEmbedCount" +
                if (o.isNotBlank()) " outcomes=$o" else ""
        }
}

/** One progressive update. The list is always ranked and always playable. */
data class SourceSnapshot(
    val streams: List<Stream> = emptyList(),
    val probes: Map<String, ProbeResult> = emptyMap(),
    val running: Set<String> = emptySet(),
    val installed: List<String> = emptyList(),
    val done: Boolean = false,
    /** Server-resolution diagnostics (§51), present in every snapshot. */
    val serverDiagnostics: ServerDiagnostics = ServerDiagnostics(),
    /**
     * Instant server refs (§52): every listed server row with its state,
     * including FAILED/UNAVAILABLE outcome rows that carry no stream.
     * Stream rows are 1:1 with [streams] (same order); outcome rows
     * append after. UI renders entries; legacy code reads [streams].
     */
    val entries: List<SourceEntry> = emptyList(),
    /** Monotonic per-snapshot revision so the UI can diff row upgrades. */
    val revision: Long = 0L
) {
    val readyCount: Int get() = entries.count { it.isReady }
    val listedCount: Int get() = entries.size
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
    private val websites: WebsiteFinder,
    private val library: LibraryStore,
    private val probe: StreamProbe,
    /** Site-discovery crawler (finder/servers); null in tests. */
    private val siteFinder: ServerFinder? = null,
    /** Embed-host extractors for native-server imports; null in tests. */
    private val hostExtractors: HosterExtractors? = null,
    /** Tier-2 provider protocols for native-server imports; null in tests. */
    private val providers: ProviderExtractors? = null,
    /**
     * Shared check-on-click engine (§52): the single resolve path for
     * native servers. Warm-up extraction and a user pick of the same
     * server join one in-flight resolve (deduped by embed URL inside
     * the engine) instead of racing two extraction chains. Null in tests.
     */
    private val serverEngine: ServerPlaybackEngine? = null
) {
    /** At most [PARALLELISM] network calls at once, across every finder. */
    private val io = Dispatchers.IO.limitedParallelism(PARALLELISM)
    private val background = CoroutineScope(SupervisorJob() + io)

    /** Plugin engine (§48): runs the whole installed plugin fleet —
     *  site projects, direct links and native servers — in parallel,
     *  emitting hits in completion order into the Details sources. */
    private val pluginEngine = PluginEngine()

    /**
     * Optional live activity lines (see FinderNarrator), set by the UI layer
     * at startup. Extraction legs call [narrate]; a throwing listener can
     * never break a sweep.
     */
    @Volatile var activityListener: ((String) -> Unit)? = null

    private fun narrate(line: String) {
        runCatching { activityListener?.invoke(line) }
    }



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
        onRetracted: (suspend (List<DirectSource>) -> Unit)? = null,
        /** Every provider answer including empties (§51 diagnostics). */
        onResult: (suspend (PluginHit) -> Unit)? = null,
        /** Restrict to these providers (§52 warm-up lane); null = the whole fleet. */
        onlyProviderIds: Set<String>? = null
    ): Int {
        val identity = request.identity
        val tmdb = identity.tmdbId
        if (tmdb == null) {
            // Silent zero here is why a title can show no servers with
            // no explanation anywhere. Say it in Activity instead.
            narrate("No TMDB id on this catalogue entry, so the native servers cannot be linked to it yet - its servers come from your saved sites.")
            return 0
        }
        val key = identity.canonicalKey
        narrate(FinderNarrator.nativeStart(request.meta.name))
        // Every non-removed provider is asked, alive ones first. The
        // health sweep's dead mark comes from homepage probes only -
        // homepages are the most bot-defended page a provider has, and
        // excluding on that signal alone is how a title ends up with a
        // single source while twenty working providers sit idle. A
        // "dead" provider that serves a real stream is revived below.
        val deadIds = library.deadNativeIds()
        val providers = library.nativeSweepTargets()
            .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
            .filter { onlyProviderIds == null || it.id in onlyProviderIds }
            .sortedBy { it.id in deadIds }
        if (providers.isEmpty()) return 0
        val imported = java.util.concurrent.atomic.AtomicInteger(0)
        val successes = java.util.concurrent.atomic.AtomicInteger(0)
        // Plugin engine (§48): each native server is a plugin whose
        // getStreams synthesizes its embed URL for this exact TMDB id
        // and extracts the media behind it (extractNativeUrl above).
        // The engine fans them all out in parallel and hands hits back
        // in completion order, so the first server to answer reaches
        // the sheet immediately — slow providers trail behind instead
        // of blocking fast ones.
        val providersById = providers.associateBy { PluginRegistry.nativePluginId(it.id) }
        val plugins = providers.map { provider ->
            NativeStreamPlugin(
                provider = provider,
                extract = { url -> extractNativeUrl(url) },
                toStream = { prov, streamUrl, referer ->
                    directStream(DirectSource(key, streamUrl, prov.name, referer), request)
                }
            )
        }
        val pluginRequest = PluginRequest(
            tmdbId = tmdb,
            title = request.meta.name,
            year = identity.year.take(4),
            isSeries = request.meta.isSeries,
            season = request.season.coerceAtLeast(1),
            episode = request.episode.coerceAtLeast(1),
            siteQuery = WebsiteRules.Query(titles = listOf(request.meta.name))
        )
        var tried = 0
        coroutineScope {
            val scope = this
            val emitters = mutableListOf<Job>()
            val summary = pluginEngine.run(
                plugins = plugins,
                request = pluginRequest,
                concurrency = PluginEngine.NATIVE_CONCURRENCY,
                onResult = onResult,
                onHit = { hit ->
                    val provider = providersById[hit.plugin.id]
                    if (provider != null) {
                        val directs = hit.streams.mapNotNull { s ->
                            s.url?.let { url ->
                                DirectSource(
                                    key, url, provider.name,
                                    s.requestHeaders["Referer"]?.takeIf { it.isNotBlank() }
                                )
                            }
                        }
                        if (directs.isNotEmpty()) {
                            // Emit first, verify alongside (the §46
                            // contract): extraction landing IS the title
                            // check for a TMDB-minted URL; only a
                            // clearly-not-media light-check verdict
                            // retracts, and verification runs outside
                            // the engine loop so it cannot delay the
                            // next provider's arrival.
                            emitters += scope.launch {
                                try {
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
                    }
                }
            )
            tried = summary.tried
            emitters.forEach { it.join() }
        }
        if (tried > 0) narrate(FinderNarrator.nativeSummary(imported.get(), successes.get(), tried))
        return imported.get()
    }

    /**
     * m3u8s behind one native-provider embed URL: embed-host extractors
     * first, then provider protocols, then the full website resolution
     * chain (static stages, then the WebView sniffer) under a timeout.
     */
    private suspend fun extractNativeUrl(url: String): List<Pair<String, String>> {
        // §52: with the shared engine wired, it IS the resolve path (the
        // union chain: MoonGetter, host extractors, provider protocols,
        // website chain) — warm-up and player picks dedupe inside it.
        serverEngine?.let { eng ->
            val shaped = eng.resolve(Stream(url = url))
            return shaped?.url?.let { resolved ->
                listOf(
                    resolved to (shaped.requestHeaders["Referer"]
                        ?.takeIf { it.isNotBlank() } ?: url)
                )
            }.orEmpty()
        }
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

    /** The installed plugin fleet (every active site + native server)
     *  as a CloudStream-style repo manifest, for export/debug (§48). */
    fun pluginManifestJson(): String = PluginRegistry.manifestJson(library.websites.value)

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
        val sites = library.searchableWebsites()
            .filter { !library.isPluginDisabled(PluginRegistry.sitePluginId(it.url)) }
            .take(capSites)
        if (sites.isEmpty()) return emptyList()
        val query = WebsiteRules.Query(titles = listOf(q))
        narrate(FinderNarrator.searchStart(q, sites.size))
        val collected = mutableListOf<Stream>()
        withTimeoutOrNull(WEBSITE_SEARCH_BUDGET_MS) {
            pluginEngine.run(
                plugins = PluginRegistry.sitePlugins(websites, sites),
                request = PluginRequest(
                    tmdbId = null, title = q, year = "", isSeries = false,
                    season = 1, episode = 1, siteQuery = query
                ),
                concurrency = PluginEngine.SEARCH_CONCURRENCY,
                onHit = { hit -> collected.addAll(hit.streams) }
            )
        }
        val hits = collected.filter { it.isPlayable }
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
    /**
     * One unchecked native-server entry (§50): all 22 servers are listed
     * for a catalogue title the moment the title opens, embed URL and all;
     * picking one runs the title check in the player (ServerPlaybackEngine)
     * instead of gating the whole sheet on 22 parallel extractions first.
     * Background extraction still upgrades entries as servers answer.
     */
    private fun nativeServerEntry(provider: NativeProvider, request: TitleRequest, tmdb: Long): Stream {
        val identity = request.identity
        val embed = if (request.meta.isSeries) {
            val s = request.season.coerceAtLeast(1)
            val e = request.episode.coerceAtLeast(1)
            provider.tvMetaUrl?.invoke(
                tmdb, s, e, identity.title, identity.year.take(4), identity.imdbId.orEmpty()
            ) ?: provider.tvUrl(tmdb, s, e)
        } else {
            provider.movieMetaUrl?.invoke(
                tmdb, identity.title, identity.year.take(4), identity.imdbId.orEmpty()
            ) ?: provider.movieUrl(tmdb)
        }
        val title = request.meta.name +
            if (request.meta.isSeries) " S${request.season.coerceAtLeast(1)}E${request.episode.coerceAtLeast(1)}" else ""
        return Stream(
            url = embed,
            name = provider.name,
            title = title,
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(
                    request = mapOf(
                        "Referer" to provider.homeUrl,
                        "User-Agent" to WebsiteRules.BROWSER_UA
                    )
                ),
                bingeGroup = "website:native:${provider.id}"
            ),
            sourceName = provider.name,
            sourceBase = provider.homeUrl
        )
    }

    /**
     * Instant seed (§52): every server row the title opens with, built
     * ONLY from already-loaded local state — persisted direct links
     * (READY), the native fleet (LISTED unchecked), positive site
     * bindings (LISTED saved title pages). No network, no probing.
     * Background work upgrades these same rows in place (stable ref
     * ids), so servers are visible on the first detail frame.
     */
    fun seedEntries(request: TitleRequest): List<SourceEntry> {
        val identity = request.identity
        val out = mutableListOf<SourceEntry>()
        library.linkedDirectSources(identity).forEach { d ->
            directStream(d, request).takeIf { it.url != null }
                ?.let { out += it.toSourceEntry(SourceEntryState.READY) }
        }
        val tmdb = identity.tmdbId
        if (request.autoImportNative && tmdb != null) {
            // §54: health-dead providers are not seeded as offers any
            // more (they were re-listed on every title forever). The
            // DEEP sweep / Title-finder still tries the whole fleet
            // and revives any that serves a stream again.
            val deadIds = library.deadNativeIds()
            library.nativeSweepTargets()
                .filter { it.id !in deadIds }
                .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
                .forEach { provider ->
                    out += nativeServerEntry(provider, request, tmdb)
                        .toSourceEntry(SourceEntryState.LISTED)
                }
        }
        library.positiveBindings(identity).forEach { b ->
            val page = b.pageUrl ?: return@forEach
            if (!b.serverKey.startsWith("site:")) return@forEach
            out += SourceEntry(
                refId = "sitepage:${b.serverKey}:${page.hashCode().toUInt().toString(16)}",
                kind = SourceEntryKind.SITE,
                label = b.serverKey.removePrefix("site:"),
                state = SourceEntryState.LISTED,
                pageUrl = page,
                detail = "Saved title page"
            )
        }
        return out
    }

    /** First-frame snapshot for a freshly opened title (§52). */
    fun seedSnapshot(request: TitleRequest): SourceSnapshot {
        val entries = seedEntries(request)
        return SourceSnapshot(
            streams = entries.mapNotNull { it.stream },
            entries = entries,
            revision = 1L,
            serverDiagnostics = ServerDiagnostics(
                identityKey = request.identity.canonicalKey,
                linkedDirectCount = entries.count { it.kind == SourceEntryKind.DIRECT },
                eligibleNativeCount = entries.count { it.kind == SourceEntryKind.NATIVE },
                listedCount = entries.size,
                readyCount = entries.count { it.isReady }
            )
        )
    }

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


    fun resolve(request: TitleRequest): Flow<SourceSnapshot> = channelFlow {
        val state = EngineState(request)
        val identity = request.identity
        val opBindings = java.util.concurrent.ConcurrentLinkedQueue<ServerBinding>()
        val opYields = java.util.concurrent.ConcurrentHashMap<String, SiteYield>()
        val opOutcomes = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        val opMatchedPages = java.util.concurrent.ConcurrentLinkedQueue<String>()
        // Plain captured counters (diagnostics is best-effort; @Volatile
        // is not a legal target for local variables in Kotlin).
        var opTriedSites = 0
        var opEligibleSites = 0
        var opTriedNative = 0
        var opEligibleNative = 0
        var opExactHits = 0
        var opBoundCount = 0
        var opLinkedDirects = 0
        fun outcomeCount(k: String) {
            opOutcomes.computeIfAbsent(k) { java.util.concurrent.atomic.AtomicInteger(0) }.incrementAndGet()
        }
        fun recordYield(host: String, outcome: PluginOutcome, playable: Int) {
            val y = SiteYield(
                hostKey = host,
                attempts = 1,
                matches = if (outcome == PluginOutcome.STREAMS ||
                    outcome == PluginOutcome.MATCH_NO_MEDIA
                ) 1 else 0,
                playable = playable,
                lastSuccessAt = if (playable > 0) System.currentTimeMillis() else 0
            )
            opYields.compute(host) { _, old ->
                if (old == null) y else old.copy(
                    attempts = old.attempts + y.attempts,
                    matches = old.matches + y.matches,
                    playable = old.playable + y.playable,
                    lastSuccessAt = maxOf(old.lastSuccessAt, y.lastSuccessAt)
                )
            }
        }
        fun durableBinding(
            serverKey: String,
            status: String,
            pageUrl: String? = null,
            score: Int = 0,
            ttlMs: Long = 0
        ) {
            val now = System.currentTimeMillis()
            opBindings += ServerBinding(
                identityKey = identity.canonicalKey,
                serverKey = serverKey,
                pageUrl = pageUrl,
                score = score,
                status = status,
                checkedAt = now,
                expiresAt = if (ttlMs > 0) now + ttlMs else 0
            )
        }
        fun finishServerOperation() {
            val b = opBindings.toList()
            if (b.isNotEmpty()) runCatching { library.recordServerBindings(b) }
            val y = opYields.values.toList()
            if (y.isNotEmpty()) runCatching { library.recordSiteOutcomes(y) }
        }
        state.diagnosticsProvider = {
            val dc = library.directoryCounts()
            ServerDiagnostics(
                identityKey = identity.canonicalKey,
                eligibleNativeCount = opEligibleNative,
                triedNativeCount = opTriedNative,
                eligibleSiteCount = opEligibleSites,
                triedSiteCount = opTriedSites,
                matchedPages = opMatchedPages.toList().distinct().take(20),
                playableCount = state.streamCount(),
                outcomes = opOutcomes.mapValues { it.value.get() },
                boundServerCount = opBoundCount,
                linkedDirectCount = opLinkedDirects,
                exactPageHits = opExactHits,
                directoryNativeCount = dc.first,
                directorySiteCount = dc.second,
                directoryEmbedCount = dc.third
            )
        }
        val last = library.lastSource(request.meta.id)
        state.ctx = StreamRanker.Context(
            runtimeSeconds = request.meta.runtimeSeconds,
            preferredGroup = last?.bingeGroup,
            preferredSource = last?.sourceBase?.ifBlank { null },
            hostScore = HostHealth::score,
            preferDualAudio = request.preferDualAudio,
            preferredQuality = request.preferredQuality
        )

        // §52 seed: local-state rows publish BEFORE any producer starts,
        // so the sheet is populated from the first emission. (The
        // ViewModel seeds the same snapshot synchronously on open.)
        val seeded = seedEntries(request)
        state.add(seeded.mapNotNull { it.stream })
        send(state.snapshot(done = false))

        coroutineScope {
            // 0. Already-linked servers: directs persisted for exactly
            // this title/episode (catalogue TMDB id -> servers) publish
            // INSTANTLY, before any network producer answers. This is
            // the instant link on every revisit; fresh sweeps below
            // append newly extracted servers as they land.
            val linkedDirects = library.linkedDirectSources(identity)
            opLinkedDirects = linkedDirects.size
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

            // Website servers are PRIMARY: always searched on every title,
            // whatever finder toggles say. An m3u8 server outranks addons.
            val siteQuery = WebsiteRules.Query(
                titles = identity.titleVariants.ifEmpty { listOf(request.meta.name) },
                type = identity.type,
                year = identity.year.take(4),
                season = identity.season.coerceAtLeast(1),
                episode = identity.episode.coerceAtLeast(1),
                imdb = identity.imdbId.orEmpty()
            )
            launch {
                state.track("Websites") {
                    withTimeoutOrNull(WEBSITE_LEG_BUDGET_MS) {
                        // §51 waves: user sites first, then proven sites; bound
                        // hosts and fresh misses already excluded. Plus the
                        // exact indexed pages matched against ALL active
                        // sites (not just the wave), so a hit on a tail site
                        // is used instead of discarded outside the slice.
                        val allActiveSites = library.websites.value
                            .filter { !library.isPluginDisabled(PluginRegistry.sitePluginId(it.url)) }
                        val boundSites = library.positiveBindings(identity)
                            .mapNotNull { b ->
                                val host = b.serverKey.removePrefix("site:")
                                allActiveSites.firstOrNull {
                                    BuiltInWebsites.hostKey(it.url) == host
                                }
                            }
                            .distinctBy { BuiltInWebsites.hostKey(it.url) }
                        opBoundCount = boundSites.size
                        val waves = library.serverSiteWaves(
                            identity = identity,
                            deep = request.serverDepth == ServerDepth.DEEP,
                            forceRetry = request.forceServerRetry ||
                                request.refreshNative
                        )
                        opEligibleSites = boundSites.size +
                            waves.sumOf { it.size }
                        narrate("Websites: searching ${opEligibleSites} sites for ${request.meta.name}")
                        // Browser-style discovery: one web search says which
                        // sites actually index this title - those jump the
                        // queue, and exact title-page hits skip site search
                        // entirely. Hardened: ANY failure here (blocked
                        // engine, odd result URL) degrades to the plain
                        // wave search, never aborts the leg.
                        val hits = runCatching {
                            withTimeoutOrNull(WEB_DISCOVERY_TIMEOUT_MS) { websites.searchWebForTitle(siteQuery) }
                        }.getOrNull().orEmpty()
                        if (hits.isNotEmpty()) narrate("Web search found ${hits.size} pages for ${request.meta.name}")
                        val byHost = runCatching {
                            allActiveSites.associateBy { BuiltInWebsites.hostKey(it.url) }
                        }.getOrDefault(emptyMap())
                        val exactHosts = mutableSetOf<String>()
                        fun exactDirectPlugins(
                            urls: List<String>
                        ): List<DirectLinkPlugin> = urls.mapNotNull { hit ->
                            val host = BuiltInWebsites.hostKey(hit)
                            val site = byHost[host] ?: return@mapNotNull null
                            val slug = WebsiteRules.candidateSlugTitle(hit)
                            val cand = WebsiteRules.Candidate(slug, slug, hit)
                            if (WebsiteRules.titleScore(cand, siteQuery) < 80) {
                                null
                            } else {
                                exactHosts += host
                                DirectLinkPlugin(websites, site, hit)
                            }
                        }
                        val exactPlugins = exactDirectPlugins(hits)
                        opExactHits = exactPlugins.size
                        val boundPlugins = boundSites.mapNotNull { site ->
                            val binding = library.positiveBindings(identity)
                                .firstOrNull {
                                    it.serverKey == "site:" +
                                        BuiltInWebsites.hostKey(site.url)
                                } ?: return@mapNotNull null
                            val page = binding.pageUrl ?: return@mapNotNull null
                            opMatchedPages += page
                            DirectLinkPlugin(websites, site, page)
                        }
                        boundPlugins.forEach {
                            exactHosts += BuiltInWebsites.hostKey(it.manifest.homeUrl)
                        }
                        val hitHosts = runCatching {
                            hits.map { BuiltInWebsites.hostKey(it) }.toSet()
                        }.getOrDefault(emptySet())
                        // Plugin engine (§48 + §51): bound pages and exact
                        // web hits run as direct-link plugins BEFORE site
                        // search; their hosts leave the waves for this
                        // resolve. Then the waves run in order — FAST: two
                        // waves of 24, stopping once 8 playable exist;
                        // DEEP: walk them all. Every result (also misses)
                        // is recorded via onResult.
                        val directPlugins = boundPlugins + exactPlugins
                        narrate("Plugin engine: ${PluginRegistry.installedCount(library.websites.value)} plugins installed; running ${directPlugins.size} exact/bound pages + ${waves.sumOf { it.size }} sites in waves for ${request.meta.name}")
                        val pluginRequest = PluginRequest(
                            tmdbId = identity.tmdbId,
                            title = request.meta.name,
                            year = identity.year.take(4),
                            isSeries = identity.isSeries,
                            season = identity.season.coerceAtLeast(1),
                            episode = identity.episode.coerceAtLeast(1),
                            siteQuery = siteQuery
                        )
                        fun recordSiteResult(hit: dev.nova.tv.finder.plugin.PluginHit) {
                            val result = hit.result
                            outcomeCount(result.outcome.name.lowercase())
                            val host = BuiltInWebsites.hostKey(hit.plugin.homeUrl)
                            val playable = if (result.outcome == PluginOutcome.STREAMS) {
                                hit.streams.size
                            } else {
                                0
                            }
                            recordYield(host, result.outcome, playable)
                            val serverKey = "site:$host"
                            // §52: outcome-only servers keep a visible row
                            // (the contract caveat) instead of vanishing.
                            val outcomeRowState = when (result.outcome) {
                                PluginOutcome.NO_MATCH, PluginOutcome.EMPTY ->
                                    SourceEntryState.UNAVAILABLE
                                PluginOutcome.TIMEOUT, PluginOutcome.FAILED ->
                                    SourceEntryState.FAILED
                                else -> null
                            }
                            if (outcomeRowState != null) {
                                state.noteOutcome(
                                    SourceEntry(
                                        refId = serverKey,
                                        kind = SourceEntryKind.SITE,
                                        label = hit.plugin.name,
                                        state = outcomeRowState,
                                        detail = result.outcome.name.lowercase()
                                    )
                                )
                            }
                            when (result.outcome) {
                                PluginOutcome.STREAMS -> {
                                    result.pageUrl?.let { page ->
                                        opMatchedPages += page
                                        durableBinding(
                                            serverKey, "bound", page,
                                            result.score, 0
                                        )
                                    }
                                    library.reviveBuiltinSite(hit.plugin.homeUrl)
                                }
                                PluginOutcome.MATCH_NO_MEDIA -> {
                                    result.pageUrl?.let { page ->
                                        opMatchedPages += page
                                        durableBinding(
                                            serverKey, "page_no_media", page,
                                            result.score, PAGE_NO_MEDIA_TTL_MS
                                        )
                                    }
                                }
                                PluginOutcome.NO_MATCH -> durableBinding(
                                    serverKey, "miss", ttlMs = MISS_TTL_MS
                                )
                                PluginOutcome.TIMEOUT -> durableBinding(
                                    serverKey, "timeout", ttlMs = SHORT_TTL_MS
                                )
                                PluginOutcome.FAILED -> durableBinding(
                                    serverKey, "failed", ttlMs = SHORT_TTL_MS
                                )
                                PluginOutcome.EMPTY -> durableBinding(
                                    serverKey, "miss", ttlMs = MISS_TTL_MS
                                )
                                PluginOutcome.NOT_ELIGIBLE -> Unit
                            }
                        }
                        try {
                            if (directPlugins.isNotEmpty()) {
                                opTriedSites += directPlugins.size
                                pluginEngine.run(
                                    plugins = directPlugins,
                                    request = pluginRequest,
                                    concurrency = PluginEngine.SITE_CONCURRENCY,
                                    onHit = { hit ->
                                        if (hit.streams.isNotEmpty()) {
                                            state.add(hit.streams)
                                            publish(state)
                                        }
                                    },
                                    onResult = { hit -> recordSiteResult(hit) }
                                )
                            }
                            publish(state)
                            val playableServerStreams = { state.streamCount() }
                            for ((index, wave) in waves.withIndex()) {
                                if (index > 0 &&
                                    request.serverDepth == ServerDepth.FAST &&
                                    playableServerStreams() >= 8
                                ) {
                                    narrate("Websites: fast resolve satisfied with ${playableServerStreams()} playable server streams - later waves skipped")
                                    break
                                }
                                val sitePlugins = wave
                                    .filter {
                                        BuiltInWebsites.hostKey(it.url) !in exactHosts
                                    }
                                    .map { SitePlugin(websites, it) }
                                if (sitePlugins.isEmpty()) continue
                                opTriedSites += sitePlugins.size
                                narrate("Websites: wave ${index + 1}/${waves.size} - ${sitePlugins.size} sites")
                                pluginEngine.run(
                                    plugins = sitePlugins,
                                    request = pluginRequest,
                                    concurrency = PluginEngine.SITE_CONCURRENCY,
                                    onHit = { hit ->
                                        if (hit.streams.isNotEmpty()) {
                                            state.add(hit.streams)
                                            publish(state)
                                        }
                                    },
                                    onResult = { hit -> recordSiteResult(hit) }
                                )
                                publish(state)
                                if (request.serverDepth == ServerDepth.FAST &&
                                    index >= 1
                                ) break
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            android.util.Log.w("NovaFinder", "websites plugin run failed", e)
                        }
                        narrate("Websites: ${state.streamCount()} servers linked for ${request.meta.name}")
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
                    // §50 presence: every active native server is listed
                    // immediately (unchecked); background extraction below
                    // upgrades the ones that answer, and picking an
                    // unchecked one checks it on the spot in the player.
                    val tmdb = identity.tmdbId
                    opEligibleNative = if (tmdb != null) {
                        library.nativeSweepTargets().count {
                            !library.isPluginDisabled(
                                PluginRegistry.nativePluginId(it.id)
                            )
                        }
                    } else {
                        outcomeCount(PluginOutcome.NOT_ELIGIBLE.name.lowercase())
                        0
                    }
                    if (tmdb != null) {
                        val entries = library.nativeSweepTargets()
                            .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
                            .map { nativeServerEntry(it, request, tmdb) }
                        if (entries.isNotEmpty()) {
                            state.track("Native servers") { state.add(entries) }
                            publish(state)
                            narrate("Native servers: ${entries.size} servers listed for ${request.meta.name} - checked when picked")
                        }
                    }
                    val key = identity.canonicalKey
                    val existing = library.linkedDirectSources(identity)
                    val staleLinks = existing.isEmpty() ||
                        existing.all { it.createdAt < System.currentTimeMillis() - LINK_REFRESH_MS }
                    if (request.refreshNative || staleLinks) {
                        // §52 warm-up lane: on a plain open only the top
                        // WARM_UP_COUNT unchecked natives resolve in the
                        // background (fresh failures sit out their 10-min
                        // negative cache); the rest resolve on pick. A
                        // sweep (refreshNative) checks the whole fleet.
                        val warmProviders = if (request.refreshNative) {
                            emptyList()
                        } else {
                            val freshFailed = library.freshMissServerKeys(identity)
                            val dead = library.deadNativeIds()
                            library.nativeSweepTargets()
                                .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
                                .filter { "native:" + it.id !in freshFailed }
                                .sortedBy { it.id in dead }
                                .take(WARM_UP_COUNT)
                        }
                        val warmIds = if (request.refreshNative) {
                            null
                        } else {
                            warmProviders.map { it.id }.toSet()
                        }
                        withTimeoutOrNull(NATIVE_AUTO_IMPORT_BUDGET_MS) {
                            runCatching {
                                warmProviders.forEach {
                                    state.markNativeResolving(it.name, true)
                                }
                                importNativeProviders(
                                    request,
                                    onlyProviderIds = warmIds,
                                    onResult = { hit ->
                                        outcomeCount(hit.result.outcome.name.lowercase())
                                        opTriedNative++
                                        state.markNativeResolving(hit.plugin.name, false)
                                        val pid = hit.plugin.id.removePrefix("native:")
                                        // §52 contract caveat: a server that
                                        // cannot resolve this title FAILS
                                        // visibly (row + reason), never silently.
                                        val badState = when (hit.result.outcome) {
                                            PluginOutcome.EMPTY ->
                                                SourceEntryState.UNAVAILABLE
                                            PluginOutcome.TIMEOUT,
                                            PluginOutcome.FAILED ->
                                                SourceEntryState.FAILED
                                            else -> null
                                        }
                                        if (badState != null) {
                                            state.noteOutcome(
                                                SourceEntry(
                                                    refId = "website:native:$pid",
                                                    kind = SourceEntryKind.NATIVE,
                                                    label = hit.plugin.name,
                                                    state = badState,
                                                    detail = hit.result.outcome.name.lowercase()
                                                )
                                            )
                                            durableBinding(
                                                "native:$pid", "failed",
                                                ttlMs = NATIVE_NEGATIVE_TTL_MS
                                            )
                                        }
                                        publish(state)
                                    },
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
        // Everything has answered: probe whatever is now on top, then finish.
        runCatching { finishServerOperation() }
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

    /** Mutable per-request state; every access is under [lock]. */
    private class EngineState(val request: TitleRequest) {
        private val lock = Any()
        private val streams = LinkedHashMap<String, Stream>()
        private val probes = HashMap<String, ProbeResult>()
        /** URLs already shown this resolve: membership never shrinks mid-resolve. */
        private val everShown = HashSet<String>()
        private val running = LinkedHashSet<String>()
        private val claimed = HashSet<String>()
        /** Outcome rows (no stream) from servers that answered (§52). */
        private val outcomeEntries = LinkedHashMap<String, SourceEntry>()
        /** Native server names with a resolve currently in flight (§52). */
        private val resolvingNativeNames = HashSet<String>()
        private var revisionCounter = 0L
        private val installed = mutableListOf<String>()
        private var installs = 0
        @Volatile var ctx = StreamRanker.Context()
        @Volatile var diagnosticsProvider: () -> ServerDiagnostics = { ServerDiagnostics() }

        fun add(found: List<Stream>) = synchronized(lock) {
            for (s in found) {
                val url = s.url?.trim() ?: continue
                if (!s.isPlayable) continue
                streams.putIfAbsent(url + "|" + s.requestHeaders.hashCode(), s)
            }
        }

        fun noteInstalled(name: String) = synchronized(lock) { installed += name }

        /** Record a server's verdict row (§52): same ref id upgrades in place. */
        fun noteOutcome(entry: SourceEntry) = synchronized(lock) {
            outcomeEntries[entry.refId] = entry
        }

        fun markNativeResolving(name: String, resolving: Boolean) = synchronized(lock) {
            if (resolving) resolvingNativeNames += name else resolvingNativeNames -= name
        }

        /** Pull sources back out (a just-emitted link the title check condemned). */
        fun retract(urls: Set<String>) = synchronized(lock) {
            if (urls.isEmpty()) return@synchronized
            streams.keys.removeAll { it.substringBefore('|') in urls }
            probes.keys.removeAll(urls)
        }

        fun claim(base: String) = synchronized(lock) { claimed.add(base.trimEnd('/').lowercase()) }

        fun isClaimed(base: String) = synchronized(lock) { base.trimEnd('/').lowercase() in claimed }

        fun isEmpty() = synchronized(lock) { streams.isEmpty() }

        fun streamCount(): Int = synchronized(lock) { streams.size }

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
                    .filter { val u = it.url; !u.isNullOrBlank() && u !in probes && !it.isNativeServerEntry }.take(StreamProbe.DEFAULT_LIMIT)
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
            // §50: an unchecked server entry steps aside once a resolved
            // direct for the same server exists (extraction landed, or a
            // persisted link) - one row per server, never both.
            val resolvedNativeNames = tiered
                .filter { it.behaviorHints?.bingeGroup?.startsWith("website:direct:") == true }
                .map { it.sourceName }
                .toSet()
            val tieredNow = tiered.filter { !(it.isNativeServerEntry && it.sourceName in resolvedNativeNames) }
            // "Only ones that work": once anything has been probed, a stream
            // that failed its probe is not shown. Before the first probe there
            // is nothing to filter by, so the discoverable list stays live.
            // Tier order is preserved, so if every server failed its probe
            // but an addon passes, only secondaries remain — the fallback.
            val working = tieredNow.filter { val u = it.url; u != null && (p[u]?.ok == true || u in everShown) }
            val shown = shownStreams(tieredNow, working, p)
            // Latch shown membership: an addon vanishing merely because its
            // probe landed badly made the counts jump around mid-resolve.
            // Once listed, a source stays listed for this resolve; the
            // viewer's pick (and playback failover) sorts out the dead.
            everShown.addAll(shown.mapNotNull { it.url })
            // §52 entries: stream rows 1:1 with `shown` (state from the
            // probe map / in-flight set), then outcome-only rows for
            // servers that answered without media. Probe failure is a
            // state, never a disappearance (probe demotion).
            val shownRefIds = HashSet<String>()
            val streamEntries = shown.map { s ->
                val e = s.toSourceEntry(SourceEntryState.READY)
                shownRefIds += e.refId
                val u = s.url
                val oc = outcomeEntries[e.refId]
                when {
                    s.isNativeServerEntry && s.sourceName in resolvingNativeNames ->
                        e.copy(state = SourceEntryState.RESOLVING)
                    // §52: a checked-and-empty native keeps its row but
                    // flips to the verdict state (tapping re-checks it).
                    s.isNativeServerEntry && oc != null ->
                        e.copy(state = oc.state, detail = oc.detail)
                    s.isNativeServerEntry -> e.copy(state = SourceEntryState.LISTED)
                    u != null && p[u]?.ok == false && e.kind != SourceEntryKind.PAGE ->
                        e.copy(state = SourceEntryState.FAILED, detail = "link dead")
                    else -> e
                }
            }
            val allEntries = streamEntries +
                outcomeEntries.values.filter { it.refId !in shownRefIds }
            val baseDiagnostics = runCatching { diagnosticsProvider() }
                .getOrDefault(ServerDiagnostics())
            SourceSnapshot(
                streams = shown,
                probes = p,
                running = running.toSet(),
                installed = installed.toList(),
                done = done,
                serverDiagnostics = baseDiagnostics.copy(
                    listedCount = allEntries.size,
                    readyCount = allEntries.count { it.isReady },
                    unavailableCount = allEntries.count {
                        it.state == SourceEntryState.UNAVAILABLE
                    },
                    failedCount = allEntries.count {
                        it.state == SourceEntryState.FAILED
                    }
                ),
                entries = allEntries,
                revision = ++revisionCounter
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
        internal fun shownStreams(
            tiered: List<Stream>,
            working: List<Stream>,
            probes: Map<String, ProbeResult> = emptyMap()
        ): List<Stream> {
            val workingUrls = working.mapNotNull { it.url }.toSet()
            // §52 probe demotion: probing ranks, it never hides. Servers
            // always lead; addons follow in working -> unprobed -> failed
            // order inside the same cap, so a dead addon stays listed
            // (state FAILED on its entry) instead of vanishing, and an
            // unprobed one is never punished for the probe's slowness.
            val servers = tiered.filter { it.isWebsiteServer }
            val addons = tiered.filter { !it.isWebsiteServer }
            val workingAddons = addons.filter { it.url != null && it.url in workingUrls }
            val unprobedAddons = addons.filter {
                it.url !in workingUrls && (it.url == null || it.url !in probes)
            }
            val failedAddons = addons.filter {
                it.url !in workingUrls && it.url != null && it.url in probes
            }
            val ordered = servers + workingAddons + unprobedAddons + failedAddons
            val shown = ordered.take(MAX_SHOWN).toMutableList()
            if (shown.size >= MAX_SHOWN) {
                val known = shown.mapNotNull { it.url }.toSet()
                // Keep the best remaining secondaries reachable behind
                // a full server tier: working addons first. (The tail
                // is for fallback diversity, never more servers.)
                shown += (workingAddons + unprobedAddons + failedAddons)
                    .filter {
                        val u = it.url
                        !u.isNullOrBlank() && u !in known
                    }
                    .take(MAX_FALLBACK_TAIL)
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
        private const val NATIVE_AUTO_IMPORT_BUDGET_MS = 45_000L
        private const val WEBSITE_SEARCH_CAP = 12
        private const val WEBSITE_SEARCH_BUDGET_MS = 12_000L
        /** Hard cap on the whole websites leg: late sites are dropped, partial results stay. */
        private const val WEBSITE_LEG_BUDGET_MS = 45_000L // §51: wave budget; site budget 35s, site plugin timeout 40s
        /** Web-search discovery allowance inside the leg budget. */
        private const val WEB_DISCOVERY_TIMEOUT_MS = 4_000L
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
        // §51 binding/yield TTLs.
        private const val PAGE_NO_MEDIA_TTL_MS = 24 * 60 * 60_000L
        private const val MISS_TTL_MS = 7L * 24 * 60 * 60 * 1000
        private const val SHORT_TTL_MS = 6 * 60 * 60_000L
        // §52 warm-up lane + native negative cache.
        private const val WARM_UP_COUNT = 3
        private const val NATIVE_NEGATIVE_TTL_MS = 10 * 60_000L
    }
}
