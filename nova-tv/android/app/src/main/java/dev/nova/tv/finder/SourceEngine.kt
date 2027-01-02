package dev.nova.tv.finder

import dev.nova.tv.data.repo.DiagTrace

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
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.SiteHost
import dev.nova.tv.finder.plugin.NativeStreamPlugin
import dev.nova.tv.finder.plugin.NativeHit
import dev.nova.tv.finder.plugin.PluginEngine
import dev.nova.tv.finder.plugin.PluginHit
import dev.nova.tv.finder.plugin.PluginOutcome
import dev.nova.tv.finder.plugin.PluginResult
import dev.nova.tv.finder.plugin.PluginRegistry
import dev.nova.tv.finder.plugin.PluginRequest
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.finder.pool.ServerHarvester
import dev.nova.tv.finder.engines.SourceEngineOrchestrator
import dev.nova.tv.player.engine.ServerPlaybackEngine
import dev.nova.tv.finder.pool.ServerPool
import dev.nova.tv.player.HostHealth
import dev.nova.tv.player.ProbeResult
import dev.nova.tv.player.StreamProbe
import dev.nova.tv.player.StreamRanker
import dev.nova.tv.finder.engines.StreamValidatorEngine
import dev.nova.tv.player.PlayFirstConfig
import dev.nova.tv.player.PlayFirstMetrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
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
    /** Standard play target, from Settings; best available by default. */
    val preferredQuality: String = "auto",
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
    val forceServerRetry: Boolean = false,
    /**
     * Play-first main lane (default off for legacy callers/tests): one lane,
     * max 6 health-ranked candidates, no pre-play probing or deep validation.
     */
    val playFirst: Boolean = false,
    /**
     * Drop candidates that announce a language other than English. On by
     * default; a title whose own name is not Latin-script turns it off
     * internally (see [LanguageFilter]), so a Hindi film is not filtered for
     * being Hindi.
     */
    val englishOnly: Boolean = true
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
    private val library: LibraryStore,
    private val probe: StreamProbe,
    /** Site-discovery crawler (finder/servers); null in tests. */
    private val siteFinder: ServerFinder? = null,
    /**
     * Shared check-on-click engine (§52, §58 registry-backed): the single
     * resolve path for native servers. Warm-up extraction and a user pick
     * of the same server join one in-flight resolve (deduped by embed URL
     * inside the engine) instead of racing two extractions. Null in tests.
     */
    private val serverEngine: ServerPlaybackEngine? = null,
    /** Raw HTTP for the saved-site search leg + paste-resolve (§58 Stage C). */
    private val http: dev.nova.tv.data.remote.HttpClient? = null,
    /** Unified 5-engine orchestrator (health ranking + parallel racing + validation + dedupe). */
    private val orchestrator: SourceEngineOrchestrator? = null,
    /** Generic WebView page-hydrator backup for lazy AJAX / empty-iframe watch pages (3.26.0). */
    private val pageHydrator: (suspend (String) -> dev.nova.tv.finder.website.HydratedPage)? = null
) {
    /** At most [PARALLELISM] network calls at once, across every finder. */
    private val io = Dispatchers.IO.limitedParallelism(PARALLELISM)
    private val background = CoroutineScope(SupervisorJob() + io)
    /** Providers attempted per title/episode key, so fill never mixes visits. */
    private val playFirstAttemptedProviders = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()
    /** Families that reached the queue for this title/episode key. */
    private val playFirstQueuedFamilies = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    /**
     * Families whose media actually failed to play for this title/episode.
     *
     * Session-scoped and family-keyed on purpose: the trace's failure fill
     * handed back the four URLs that had just failed, because exclusion was a
     * URL set and Vidzee's DCloud/V4/V6/Tik mirrors mint different URLs from
     * one provider. One family, one strike, whole family out — for the fill
     * only; the mirrors stay in the pool and the queue the viewer can pick
     * from.
     */
    private val playFirstFailedFamilies = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()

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
                extract = { url -> extractNativeUrl(url, provider) },
                toStream = { prov, hit ->
                    directStream(
                        DirectSource(
                            key, hit.url, prov.name, hit.referer,
                            headers = hit.headers, subtitles = hit.subtitles
                        ),
                        request
                    )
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
                                    s.requestHeaders["Referer"]?.takeIf { it.isNotBlank() },
                                    headers = s.requestHeaders,
                                    subtitles = s.videoSubtitles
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
        DiagTrace.log("NATIVE", "import sweep done tried=" + tried + " imported=" + imported.get() + " successes=" + successes.get())
        if (tried > 0) narrate(FinderNarrator.nativeSummary(imported.get(), successes.get(), tried))
        return imported.get()
    }

    /**
     * m3u8s behind one native-provider embed URL: embed-host extractors
     * first, then provider protocols, then the full website resolution
     * chain (static stages, then the WebView sniffer) under a timeout.
     */
    private suspend fun extractNativeUrl(url: String, provider: NativeProvider? = null): List<NativeHit> {
        // §58: the shared engine IS the resolve path — one Streamflix
        // registry dispatch behind it. Pass the provider name and group
        // so pass 4 fallback and diagnostics see the real server identity.
        val eng = serverEngine ?: run {
            DiagTrace.log("NATIVE", "extract " + DiagTrace.urlPreview(url) + " -> no serverEngine")
            return emptyList()
        }
        val entry = Stream(
            url = url,
            name = provider?.name,
            sourceName = provider?.name.orEmpty(),
            behaviorHints = provider?.let {
                StreamHints(bingeGroup = "website:native:${it.id}")
            }
        )
        val shaped = eng.resolve(entry)
        if (shaped?.url.isNullOrBlank()) {
            val err = eng.lastError(url) ?: "no media"
            DiagTrace.log("NATIVE", "extract " + DiagTrace.urlPreview(url) + " -> " + err)
            return emptyList()
        }
        DiagTrace.log("NATIVE", "extract " + DiagTrace.urlPreview(url) + " -> " + DiagTrace.urlPreview(shaped.url) + " subs=" + shaped.videoSubtitles.size)
        val resolved = shaped.url?.takeIf { it.isNotBlank() } ?: return emptyList()
        return listOf(
            NativeHit(
                url = resolved,
                referer = shaped.requestHeaders["Referer"]?.takeIf { it.isNotBlank() } ?: url,
                headers = shaped.requestHeaders,
                subtitles = shaped.videoSubtitles
            )
        )
    }

    /**
     * Paste-a-link resolution (§58 Stage C): the pasted URL itself first
     * (embed pages the registry understands), then the page's embeds and
     * direct media, parsed by [WebsiteRules] and cracked by the registry.
     * Never throws; empty when nothing playable is behind the link.
     */
    suspend fun resolvePastedUrl(rawUrl: String): List<NativeHit> {
        val url = WebsiteRules.guardUrl(dev.nova.tv.finder.website.WebsiteInput.normaliseInput(rawUrl))?.toString()
            ?: return emptyList()
        DiagTrace.log("PASTE", "resolve " + DiagTrace.urlPreview(url))
        val out = mutableListOf<NativeHit>()
        out += runCatching { extractNativeUrl(url) }.getOrDefault(emptyList())
        DiagTrace.log("PASTE", "direct extract -> " + out.size + " hit(s)")
        val client = http
        if (out.isEmpty() && client != null) {
            val reqHeaders = dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(url)
            val html = runCatching {
                dev.nova.tv.finder.website.HeaderPolicy.getWithBareHeaderFallback(client, url, reqHeaders)
            }.getOrNull()
            if (!html.isNullOrBlank() && !dev.nova.tv.finder.website.SniffMediaFilter.isParkedOrForSaleHtml(html)) {
                val watch = runCatching { WebsiteRules.parseWatch(html, url) }.getOrNull()
                DiagTrace.log("PASTE", "parseWatch embeds=" + (watch?.embeds?.size ?: -1) + " direct=" + (watch?.direct?.size ?: -1))
                if (watch != null) {
                    for (embed in watch.embeds.take(12)) {
                        out += runCatching { extractNativeUrl(embed) }.getOrDefault(emptyList())
                    }
                    for (direct in watch.direct.take(6)) {
                        out += NativeHit(
                            url = direct,
                            referer = url,
                            headers = dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(direct, referer = url),
                            mimeHint = dev.nova.tv.finder.website.HeaderPolicy.canonicalMimeHint(direct),
                            parentEmbedUrl = url
                        )
                    }
                }
                // Backup method (3.26.0–3.27.0): escalate deferred/lazy AJAX shells to generic WebView hydration,
                // carrying captured per-track headers, subtitles, parentEmbedUrl, and MIME hints forward.
                val hydrator = pageHydrator
                if ((out.isEmpty() || WebsiteRules.isLazyAjaxShell(html)) && hydrator != null) {
                    val hydrated = runCatching { hydrator.invoke(url) }.getOrNull()
                    if (hydrated != null) {
                        val pageSubs = hydrated.subtitles.map { sub ->
                            dev.nova.tv.data.model.SubtitleRef(id = sub.label.ifBlank { sub.lang }, url = sub.url, lang = sub.lang, label = sub.label)
                        }
                        for (embed in hydrated.embeds.take(12)) {
                            out += runCatching { extractNativeUrl(embed) }.getOrDefault(emptyList()).map { hit ->
                                hit.copy(
                                    subtitles = (hit.subtitles + pageSubs).distinctBy { it.url },
                                    parentEmbedUrl = hit.parentEmbedUrl.ifBlank { embed }
                                )
                            }
                        }
                        for (m in hydrated.media.take(6)) {
                            val ref = m.referer.ifBlank { url }
                            val mergedSubs = (m.subtitles.map { sub ->
                                dev.nova.tv.data.model.SubtitleRef(id = sub.label.ifBlank { sub.lang }, url = sub.url, lang = sub.lang, label = sub.label)
                            } + pageSubs).distinctBy { it.url }
                            out += NativeHit(
                                url = m.url,
                                referer = ref,
                                headers = m.headers.ifEmpty {
                                    dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(m.url, referer = ref)
                                },
                                subtitles = mergedSubs,
                                mimeHint = m.mimeHint.ifBlank { dev.nova.tv.finder.website.HeaderPolicy.canonicalMimeHint(m.url) },
                                parentEmbedUrl = m.parentEmbedUrl.ifBlank { url }
                            )
                        }
                    }
                }
            } else if (html.isNullOrBlank()) {
                val hydrator = pageHydrator
                val hydrated = if (hydrator != null) runCatching { hydrator.invoke(url) }.getOrNull() else null
                if (hydrated != null) {
                    val pageSubs = hydrated.subtitles.map { sub ->
                        dev.nova.tv.data.model.SubtitleRef(id = sub.label.ifBlank { sub.lang }, url = sub.url, lang = sub.lang, label = sub.label)
                    }
                    for (embed in hydrated.embeds.take(12)) {
                        out += runCatching { extractNativeUrl(embed) }.getOrDefault(emptyList()).map { hit ->
                            hit.copy(
                                subtitles = (hit.subtitles + pageSubs).distinctBy { it.url },
                                parentEmbedUrl = hit.parentEmbedUrl.ifBlank { embed }
                            )
                        }
                    }
                    for (m in hydrated.media.take(6)) {
                        val ref = m.referer.ifBlank { url }
                        val mergedSubs = (m.subtitles.map { sub ->
                            dev.nova.tv.data.model.SubtitleRef(id = sub.label.ifBlank { sub.lang }, url = sub.url, lang = sub.lang, label = sub.label)
                        } + pageSubs).distinctBy { it.url }
                        out += NativeHit(
                            url = m.url,
                            referer = ref,
                            headers = m.headers.ifEmpty {
                                dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(m.url, referer = ref)
                            },
                            subtitles = mergedSubs,
                            mimeHint = m.mimeHint.ifBlank { dev.nova.tv.finder.website.HeaderPolicy.canonicalMimeHint(m.url) },
                            parentEmbedUrl = m.parentEmbedUrl.ifBlank { url }
                        )
                    }
                }
            }
        }
        val deduped = out.distinctBy { it.url }
        DiagTrace.log("PASTE", "resolve done hits=" + deduped.size)
        return deduped
    }

    /** One searched site's outcome: registry hits behind its best title page. */
    private data class SitePageHits(val hits: List<NativeHit>, val pageUrl: String, val score: Int)

    /**
     * Search one saved site for [query] (§58 Stage C): its search templates
     * (stored, else the common shapes) -> best-scoring title page (>=
     * [minScore]) -> that page's embeds cracked by the registry, plus any
     * direct media found on the page. Series hub pages fall through to
     * their episode page. Never throws (cancellation propagates).
     */
    private suspend fun searchSiteForHits(
        site: SavedWebsite,
        query: WebsiteRules.Query,
        searchText: String,
        minScore: Int = 80
    ): SitePageHits? {
        val client = http ?: return null
        val ua = mapOf("User-Agent" to WebsiteRules.BROWSER_UA)
        val homeHtml = runCatching { client.get(site.url, headers = ua, attempts = 1) }.getOrNull().orEmpty()
        val discovered = if (homeHtml.isNotBlank()) {
            runCatching { WebsiteRules.searchTemplatesFromHtml(homeHtml, site.url) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        // Try up to 8 templates (prioritising WordPress /?s={q} & discovered forms)
        // and skip fake-200 homepage echoes so sites like wlext.is never stop early.
        val templates = (discovered + site.templates + WebsiteRules.commonSearchTemplates(site.url))
            .filter { it.isNotBlank() }
            .distinct()
            .take(8)
        var best: Pair<WebsiteRules.Candidate, Int>? = null
        for (template in templates) {
            val searchUrl = runCatching { WebsiteRules.buildSearchUrl(template, searchText) }.getOrNull() ?: continue
            val isAjax = template.contains("/livesearch", ignoreCase = true) ||
                template.contains("/ajax/", ignoreCase = true) ||
                template.contains("/api/", ignoreCase = true)
            val searchHeaders = dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(
                targetUrl = searchUrl,
                referer = dev.nova.tv.finder.website.HeaderPolicy.originRefererOf(site.url),
                ajax = isAjax
            )
            val html = runCatching {
                dev.nova.tv.finder.website.HeaderPolicy.getWithBareHeaderFallback(client, searchUrl, searchHeaders)
            }.getOrNull() ?: continue
            if (homeHtml.isNotBlank() && WebsiteRules.isFakeHomepageEcho(homeHtml, html)) {
                DiagTrace.log("SITE", "echo skipped ${site.name} tpl=${template.take(48)}")
                continue
            }
            val cands = runCatching { WebsiteRules.parseResultLinks(html, searchUrl) }.getOrDefault(emptyList())
            for (cand in cands) {
                val score = runCatching { WebsiteRules.titleScore(cand, query) }.getOrDefault(0)
                if (score >= minScore && (best == null || score > best.second)) best = cand to score
            }
            if (best != null) break
        }
        val (candidate, score) = best ?: return null
        var pageUrl = candidate.url
        var hits = hitsFromWatchPage(pageUrl)
        if (hits.isEmpty() && query.isSeries) {
            val hubHtml = runCatching { client.get(candidate.url, headers = ua) }.getOrNull()
            val epUrl = hubHtml?.let {
                runCatching { WebsiteRules.findEpisodeUrl(it, candidate.url, query.season, query.episode) }.getOrNull()
            } ?: runCatching {
                WebsiteRules.adjustEpisodeInUrl(candidate.url, query.season, query.episode)
            }.getOrNull()
            if (!epUrl.isNullOrBlank() && epUrl != candidate.url) {
                pageUrl = epUrl
                hits = hitsFromWatchPage(epUrl)
            }
        }
        return SitePageHits(hits, pageUrl, score)
    }


    /**
     * Registry hits behind one watch page: its embeds cracked by the
     * registry (cap 3) plus direct media found on the page (cap 2).
     * Shared by the site search and the binding fast-path (§58 Stage D).
     */
    private suspend fun hitsFromWatchPage(pageUrl: String): List<NativeHit> {
        val client = http ?: return emptyList()
        val reqHeaders = dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(pageUrl)
        val html = runCatching {
            dev.nova.tv.finder.website.HeaderPolicy.getWithBareHeaderFallback(client, pageUrl, reqHeaders)
        }.getOrNull().orEmpty()
        if (html.isNotBlank() && dev.nova.tv.finder.website.SniffMediaFilter.isParkedOrForSaleHtml(html)) {
            return emptyList()
        }
        val out = mutableListOf<NativeHit>()
        // Method 1 (fastest, primary): static HTML parseWatch + direct media.
        val watch = if (html.isNotBlank()) runCatching { WebsiteRules.parseWatch(html, pageUrl) }.getOrNull() else null
        if (watch != null) {
            for (embed in watch.embeds.take(4)) {
                out += runCatching { extractNativeUrl(embed) }.getOrDefault(emptyList()).map { hit ->
                    hit.copy(parentEmbedUrl = hit.parentEmbedUrl.ifBlank { embed })
                }
            }
            for (direct in watch.direct.take(2)) {
                out += NativeHit(
                    url = direct,
                    referer = pageUrl,
                    headers = dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(direct, referer = pageUrl),
                    mimeHint = dev.nova.tv.finder.website.HeaderPolicy.canonicalMimeHint(direct),
                    parentEmbedUrl = pageUrl
                )
            }
        }
        // Method 2 (backup, 3.26.0–3.27.0): escalate empty or lazy AJAX/click-to-load shells
        // to the generic WebView page-hydrator, preserving ALL captured headers, subtitles,
        // parentEmbedUrl, and MIME hints (never dropping them).
        val needsHydrate = out.isEmpty() || WebsiteRules.isLazyAjaxShell(html)
        val hydrator = pageHydrator
        if (needsHydrate && hydrator != null) {
            val hydrated = runCatching { hydrator.invoke(pageUrl) }.getOrNull()
            if (hydrated != null) {
                DiagTrace.log("HYDRATE", "page embeds=${hydrated.embeds.size} media=${hydrated.media.size} subs=${hydrated.subtitles.size}")
                val pageSubs = hydrated.subtitles.map { sub ->
                    dev.nova.tv.data.model.SubtitleRef(
                        id = sub.label.ifBlank { sub.lang },
                        url = sub.url,
                        lang = sub.lang,
                        label = sub.label
                    )
                }
                for (embed in hydrated.embeds.take(6)) {
                    out += runCatching { extractNativeUrl(embed) }.getOrDefault(emptyList()).map { hit ->
                        hit.copy(
                            subtitles = (hit.subtitles + pageSubs).distinctBy { it.url },
                            parentEmbedUrl = hit.parentEmbedUrl.ifBlank { embed }
                        )
                    }
                }
                for (m in hydrated.media.take(3)) {
                    val ref = m.referer.ifBlank { pageUrl }
                    val mergedSubs = (m.subtitles.map { sub ->
                        dev.nova.tv.data.model.SubtitleRef(
                            id = sub.label.ifBlank { sub.lang },
                            url = sub.url,
                            lang = sub.lang,
                            label = sub.label
                        )
                    } + pageSubs).distinctBy { it.url }
                    out += NativeHit(
                        url = m.url,
                        referer = ref,
                        headers = m.headers.ifEmpty {
                            dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(m.url, referer = ref)
                        },
                        subtitles = mergedSubs,
                        mimeHint = m.mimeHint.ifBlank { dev.nova.tv.finder.website.HeaderPolicy.canonicalMimeHint(m.url) },
                        parentEmbedUrl = m.parentEmbedUrl.ifBlank { pageUrl }
                    )
                }
            }
        }
        return out.distinctBy { it.url }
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
        // §58 Stage C: restored on the registry — the viewer's saved sites
        // are searched by their templates and the best page's embeds are
        // cracked like any native embed. Bounded fan-out; never throws.
        if (http == null) return emptyList()
        val sites = library.websites.value
            .filter { !library.isPluginDisabled(PluginRegistry.sitePluginId(it.url)) }
            .take(capSites)
        if (sites.isEmpty()) return emptyList()
        val query = WebsiteRules.Query(titles = listOf(text))
        val out = java.util.Collections.synchronizedList(mutableListOf<Stream>())
        coroutineScope {
            sites.chunked(SITE_CONCURRENCY).forEach { batch ->
                batch.map { site ->
                    async {
                        val found = try {
                            searchSiteForHits(site, query, text, minScore = 60)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        } ?: return@async
                        val label = site.name.ifBlank { SiteHost.hostKey(site.url) }
                        for (hit in found.hits) {
                            out += Stream(
                                url = hit.url,
                                name = label,
                                title = text,
                                behaviorHints = StreamHints(
                                    proxyHeaders = ProxyHeaders(
                                        request = hit.headers.ifEmpty {
                                            mapOf(
                                                "Referer" to hit.referer,
                                                "User-Agent" to WebsiteRules.BROWSER_UA
                                            )
                                        }
                                    ),
                                    bingeGroup = "website:site:" + SiteHost.hostKey(site.url)
                                ),
                                sourceName = label,
                                sourceBase = hit.referer,
                                videoSubtitles = hit.subtitles
                            )
                        }
                    }
                }.awaitAll()
            }
        }
        DiagTrace.log("SITE", "searchWebsites text=" + text + " sites=" + sites.size + " streams=" + out.size)
        return out.distinctBy { it.url }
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
                    request = d.headers.ifEmpty {
                        mapOf(
                            "Referer" to (d.referer ?: ""),
                            "User-Agent" to WebsiteRules.BROWSER_UA
                        )
                    }
                ),
                bingeGroup = "website:direct:${d.titleKey}"
            ),
            sourceName = d.label,
            sourceBase = d.referer.orEmpty(),
            videoSubtitles = d.subtitles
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
        val embed = dev.nova.tv.finder.website.HeaderPolicy.resolveProviderUrl(
            provider = provider,
            tmdbId = tmdb,
            title = identity.title,
            year = identity.year,
            imdbId = identity.imdbId.orEmpty(),
            isSeries = request.meta.isSeries,
            season = request.season,
            episode = request.episode
        )
        val title = request.meta.name +
            if (request.meta.isSeries) " S${request.season.coerceAtLeast(1)}E${request.episode.coerceAtLeast(1)}" else ""
        val requestHeaders = dev.nova.tv.finder.website.HeaderPolicy.buildBrowserHeaders(
            targetUrl = embed,
            referer = dev.nova.tv.finder.website.HeaderPolicy.originRefererOf(provider.homeUrl)
        )
        return Stream(
            url = embed,
            name = provider.name,
            title = title,
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(request = requestHeaders),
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
        if (orchestrator != null) {
            // Verified-only mode: seed ONLY fresh, already-validated streams
            // from the expiry-aware title cache (answers revisits in <5ms with
            // zero dead/static unchecked rows).
            orchestrator.titleCache.getValidStreams(identity.canonicalKey).forEach { cached ->
                if (!cached.url.isNullOrBlank()) {
                    out += cached.toSourceEntry(SourceEntryState.READY)
                }
            }
        } else if (request.autoImportNative && tmdb != null) {
            val deadIds = library.deadNativeIds()
            library.nativeSweepTargets()
                .filter { it.id !in deadIds }
                .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
                .forEach { provider ->
                    val entry = nativeServerEntry(provider, request, tmdb)
                    if (!entry.url.isNullOrBlank()) {
                        out += entry.toSourceEntry(SourceEntryState.LISTED)
                    }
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
        // Play-first invariant: never seed more than the candidate cap.
        return if (request.playFirst) PlayFirstConfig.capQueue(out) else out
    }

    /** First-frame snapshot for a freshly opened title (§52). */
    fun seedSnapshot(request: TitleRequest): SourceSnapshot {
        val entries = seedEntries(request)
        val seededStreams = entries.mapNotNull { it.stream }.let {
            if (request.playFirst) PlayFirstConfig.capQueue(it) else it
        }
        return SourceSnapshot(
            streams = seededStreams,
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
        val report = runCatching { finder.runRound(budgetMs) }.getOrNull() ?: return 0
        narrate("round ${report.roundId}: entered=${report.entered} alive=${report.alive} ms=${report.ms}")
        report.tally.filterValues { it > 0 }.forEach { (o, n) -> narrate("  $o=$n") }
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
        DiagTrace.log("DISCOVER", "saved=" + saved + " verified=" + verified.size)
        narrate(FinderNarrator.discoverSummary(saved, verified.size))
        return saved
    }


    fun resolve(request: TitleRequest): Flow<SourceSnapshot> = channelFlow {
        val state = EngineState(request)
        val identity = request.identity
        DiagTrace.log("RESOLVE", "start title=" + request.meta.name + " tmdb=" + identity.tmdbId + " S" + request.season + "E" + request.episode + " autoImportNative=" + request.autoImportNative + " refresh=" + request.refreshNative + " depth=" + request.serverDepth + " forceRetry=" + request.forceServerRetry + " finders=" + request.finders)
        val opBindings = java.util.concurrent.ConcurrentLinkedQueue<ServerBinding>()
        val opYields = java.util.concurrent.ConcurrentHashMap<String, SiteYield>()
        val opOutcomes = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        val opMatchedPages = java.util.concurrent.ConcurrentLinkedQueue<String>()
        // Plain captured counters (diagnostics is best-effort; @Volatile
        // is not a legal target for local variables in Kotlin).
        var opTriedSites = 0
        var opEligibleSites = 0
        val opTriedNative = java.util.concurrent.atomic.AtomicInteger(0)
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
                triedNativeCount = opTriedNative.get(),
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
        DiagTrace.log("RESOLVE", "seeded=" + seeded.size)
        val playFirst = request.playFirst
        val snapshotCap = if (playFirst) PlayFirstConfig.MAX_CANDIDATES else MAX_SHOWN
        if (playFirst) {
            state.addCapped(seeded.mapNotNull { it.stream }, PlayFirstConfig.MAX_CANDIDATES)
        } else {
            state.add(seeded.mapNotNull { it.stream })
        }
        send(state.snapshot(done = false, maxShown = snapshotCap))

        // Main path: the stripped play-first harness. One lane, capped
        // candidates, no probing, no validation, no harvesters, no parallel
        // systems. The entire legacy multi-engine sweep below is skipped.
        if (playFirst) {
            playFirstResolve(request, state, identity)
            return@channelFlow
        }

        coroutineScope {
            // Verified-only 6-engine pipeline:
            //   1. If titleCache already has >=2 non-expired verified streams
            //      and refreshNative is false, skip the race (<5ms instant hit!).
            //   2. Otherwise race eligible native providers in bounded parallel
            //      waves, deep-validate HLS playlists + first segment, dedupe
            //      shared CDNs LIVE, mark 404s absent for 1h, and publish ONLY
            //      real working streams into state (never static unchecked 26).
            val tmdbForRace = identity.tmdbId
            if (orchestrator != null && serverEngine != null && request.autoImportNative && tmdbForRace != null) {
                val cachedNow = if (request.refreshNative) {
                    orchestrator.titleCache.clearTitle(identity.canonicalKey)
                    emptyList()
                } else {
                    orchestrator.titleCache.getValidStreams(identity.canonicalKey)
                }
                if (cachedNow.size >= 2) {
                    DiagTrace.log("ENGINE", "instant cache hit count=${cachedNow.size} title=${identity.canonicalKey}")
                    narrate("Instant cache: ${cachedNow.size} verified server(s) ready — scanning more…")
                }
                // Always run the continuous background scanner so even cached
                // revisits keep discovering additional verified working servers
                // while you browse or watch (cancelled instantly on title switch).
                val cachedProviderIds = cachedNow
                    .mapNotNull { dev.nova.tv.finder.engines.SourceEngineOrchestrator.providerIdOf(it) }
                    .toSet()
                val deadIds = library.deadNativeIds()
                val eligibleProviders = library.nativeSweepTargets()
                    .filter { it.id !in deadIds }
                    .filter { it.id !in cachedProviderIds }
                    .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
                val orderedProviders = orchestrator.rankSeeded(
                    providers = eligibleProviders,
                    skipOpen = true,
                    titleKey = identity.canonicalKey
                )
                val builtInCandidates = orderedProviders
                    .map { nativeServerEntry(it, request, tmdbForRace) }
                    .filter { !it.url.isNullOrBlank() }
                val alreadyQueuedIds = buildSet {
                    addAll(cachedProviderIds)
                    builtInCandidates.mapNotNull { dev.nova.tv.finder.engines.SourceEngineOrchestrator.providerIdOf(it) }
                        .forEach { add(it) }
                }
                val poolExtras = orchestrator.poolCandidates(
                    tmdbId = tmdbForRace,
                    isSeries = request.meta.isSeries,
                    season = request.season,
                    episode = request.episode,
                    titleKey = identity.canonicalKey,
                    excludeIds = alreadyQueuedIds
                )
                // The built-in lane gets priority, while the combined title
                // candidate ceiling remains bounded at the requested 10,000.
                // Continuation, not restart: a family the play-first lane
                // already proved dead for this title is not re-bought by the
                // fallback sweep. The trace's fallback re-checked 78 native
                // entries of the same 46 targets and produced `streams=0`.
                val failedFamilies = playFirstFailedFamilies[identity.canonicalKey].orEmpty()
                val nativeCandidates = (builtInCandidates + poolExtras)
                    .filter { entry ->
                        failedFamilies.isEmpty() ||
                            SourceEngineOrchestrator.providerIdOf(entry)?.let { pid ->
                                failedFamilies.none { fam -> pid == fam || pid.startsWith(fam) }
                            } ?: true
                    }
                    .take(SourceEngineOrchestrator.MAX_POOL_BATCH_PER_TITLE)
                if (failedFamilies.isNotEmpty()) {
                    DiagTrace.log(
                        "RESOLVE",
                        "continuation excluding families=" + failedFamilies.joinToString(",") +
                            " kept=" + nativeCandidates.size
                    )
                }
                val poolTotal = orchestrator.pool.size
                if (nativeCandidates.isNotEmpty()) {
                    launch(io) {
                        try {
                            val jsJob = async {
                                orchestrator.runJsPlugins(
                                    tmdbId = tmdbForRace,
                                    isSeries = request.meta.isSeries,
                                    season = request.season,
                                    episode = request.episode,
                                    titleKey = identity.canonicalKey,
                                    excludeIds = alreadyQueuedIds,
                                    onValid = { ranked ->
                                        state.add(listOf(ranked.stream))
                                        send(state.snapshot(done = false))
                                    }
                                )
                            }
                            val winners = orchestrator.raceAndValidate(
                                entries = nativeCandidates,
                                titleKey = identity.canonicalKey,
                                minWorking = if (request.refreshNative) 14 else dev.nova.tv.finder.engines.SourceEngineOrchestrator.TARGET_MIN_WORKING,
                                continuousMode = true,
                                onProgress = { checked, total, found ->
                                    if (found <= 10 || checked == total || checked % 5 == 0) {
                                        val shown = cachedNow.size + found
                                        val poolNote = if (poolTotal > 0) " (pool $poolTotal)" else ""
                                        narrate("Verified $shown server(s) · scanning $checked/$total$poolNote…")
                                    }
                                },
                                resolveOne = { entry ->
                                    opTriedNative.incrementAndGet()
                                    val res = serverEngine.resolveRaw(entry)
                                    if (res == null) {
                                        val fail = serverEngine.lastFailure(entry.url)
                                        if (fail?.kind == ServerPlaybackEngine.FailureKind.TITLE_ABSENT) {
                                            dev.nova.tv.finder.engines.SourceEngineOrchestrator.providerIdOf(entry)?.let { pid ->
                                                orchestrator.titleCache.markAbsent(identity.canonicalKey, pid)
                                            }
                                        }
                                    }
                                    res
                                },
                                onValid = { ranked ->
                                    state.add(listOf(ranked.stream))
                                    send(state.snapshot(done = false))
                                }
                            )
                            val jsWinners = runCatching { jsJob.await() }.getOrDefault(emptyList())
                            val totalValid = cachedNow.size + winners.size + jsWinners.size
                            narrate("Verified $totalValid working server(s) for ${request.meta.name}" +
                                if (jsWinners.isNotEmpty()) " (+${jsWinners.size} via JS repos)" else "")
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Best-effort background scan never crashes the detail view.
                        }
                    }
                }
            }

            // System B (competing zero-probe SourcePlane): races head-to-head against
            // System A above — whichever emits a playable target first wins playback,
            // while the other keeps filling unique backups.
            val planeB = app.nova.plane.PlaneBoot.plane
            if (planeB != null && tmdbForRace != null && tmdbForRace > 0) {
                launch(io) {
                    val bStartedMs = System.currentTimeMillis()
                    var bFirstLogged = false
                    var bCount = 0
                    try {
                        val bag = app.nova.plane.api.IdBag(
                            tmdbId = tmdbForRace.toInt(),
                            type = if (request.meta.isSeries) app.nova.plane.api.MediaType.TV else app.nova.plane.api.MediaType.MOVIE,
                            imdb = identity.imdbId?.takeIf { it.startsWith("tt") },
                            title = request.meta.name,
                            year = identity.year.toIntOrNull()
                        )
                        val req = app.nova.plane.api.PlayRequest(
                            bag = bag,
                            season = if (request.meta.isSeries) request.season else null,
                            episode = if (request.meta.isSeries) request.episode else null,
                            maxCandidates = 180
                        )
                        planeB.resolve(req).collect { target ->
                            val directUrl = target.mediaUrl
                            if (target.delivery == app.nova.plane.api.Delivery.Direct && !directUrl.isNullOrBlank()) {
                                val stream = Stream(
                                    url = directUrl,
                                    name = target.label,
                                    title = "${target.label} · Fast",
                                    sourceName = target.label,
                                    sourceBase = target.pageUrl.orEmpty(),
                                    behaviorHints = StreamHints(
                                        proxyHeaders = if (target.headers.isNotEmpty()) ProxyHeaders(request = target.headers) else null,
                                        bingeGroup = "website:plane:${target.family.v}"
                                    )
                                )
                                bCount++
                                if (!bFirstLogged) {
                                    bFirstLogged = true
                                    DiagTrace.log("PLANE_B", "first direct winner in ${System.currentTimeMillis() - bStartedMs}ms src=${target.source.v} fam=${target.family.v}")
                                }
                                state.add(listOf(stream))
                                send(state.snapshot(done = false))
                            }
                        }
                        if (bCount > 0) {
                            DiagTrace.log("PLANE_B", "done direct=$bCount elapsedMs=${System.currentTimeMillis() - bStartedMs}")
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // System B is purely additive; System A continues unimpeded.
                    }
                }
            }

            // 0. Already-linked servers: directs persisted for exactly
            // this title/episode (catalogue TMDB id -> servers) publish
            // INSTANTLY, before any network producer answers. This is
            // the instant link on every revisit; fresh sweeps below
            // append newly extracted servers as they land.
            val linkedDirects = library.linkedDirectSources(identity)
            opLinkedDirects = linkedDirects.size
            DiagTrace.log("RESOLVE", "step0 linked directs=" + linkedDirects.size + " [" + linkedDirects.take(12).joinToString(", ") { it.label } + "]")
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
            // §58: the saved-websites PRIMARY leg is cut this run
            // (Streamflix wholesale — sites return in a later pass).
            // Servers come from already-linked directs (step 0), the
            // native fleet below, and addons merged by the caller.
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
                    if (tmdb != null && orchestrator == null) {
                        val entries = library.nativeSweepTargets()
                            .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
                            .map { nativeServerEntry(it, request, tmdb) }
                            .filter { !it.url.isNullOrBlank() }
                        if (entries.isNotEmpty()) {
                            state.track("Native servers") { state.add(entries) }
                            publish(state)
                            entries.forEach { DiagTrace.log("NATIVE", "listed " + it.name + " -> " + DiagTrace.urlPreview(it.url)) }
                            narrate("Native servers: ${entries.size} servers listed for ${request.meta.name} - checked when picked")
                        }
                    }
                    // Streamflix 1.7.251 contract: list servers immediately
                    // on open with zero speculative extracts; resolve the
                    // selected server on Play tap. Only an explicit sweep
                    // (request.refreshNative) extracts across the fleet.
                    if (request.refreshNative && orchestrator == null) {
                        withTimeoutOrNull(NATIVE_AUTO_IMPORT_BUDGET_MS) {
                            runCatching {
                                importNativeProviders(
                                    request,
                                    onlyProviderIds = null,
                                    onResult = { hit ->
                                        outcomeCount(hit.result.outcome.name.lowercase())
                                        opTriedNative.incrementAndGet()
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
                                            val providerObj = library.nativeSweepTargets().firstOrNull { it.id == pid }
                                            val embedUrl = if (tmdb != null && providerObj != null) {
                                                nativeServerEntry(providerObj, request, tmdb).url
                                            } else null
                                            val reason = serverEngine?.lastError(embedUrl)
                                                ?: hit.result.outcome.name.lowercase()
                                            state.noteOutcome(
                                                SourceEntry(
                                                    refId = "website:native:$pid",
                                                    kind = SourceEntryKind.NATIVE,
                                                    label = hit.plugin.name,
                                                    state = badState,
                                                    detail = reason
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
            // §58 Stage C: saved-site tier restored on the registry. Each
            // searchable site is searched once (fresh misses sit out their
            // TTL unless this is a sweep); a matched page's embeds are
            // cracked by the Streamflix registry and imported as directs —
            // primary tier, exactly like the native fleet above.
            if (request.autoImportNative && http != null) {
                launch {
                    val sites = library.searchableWebsites(identity.canonicalKey)
                        .distinctBy { it.url }
                        .filter { !library.isPluginDisabled(PluginRegistry.sitePluginId(it.url)) }
                    opEligibleSites = sites.size
                    val freshMisses = if (request.refreshNative) emptySet()
                        else library.freshMissServerKeys(identity)
                    val capped = when (request.serverDepth) {
                        ServerDepth.DEEP -> sites
                        ServerDepth.FAST -> sites.take(SITE_FAST_CAP)
                    }
                    val targets = capped.filter { PluginRegistry.sitePluginId(it.url) !in freshMisses }
                    if (targets.isNotEmpty()) {
                        val query = WebsiteRules.Query(
                            titles = listOf(request.meta.name),
                            type = if (request.meta.isSeries) "series" else "movie",
                            year = identity.year.take(4),
                            season = request.season.coerceAtLeast(1),
                            episode = request.episode.coerceAtLeast(1)
                        )
                        val key = identity.canonicalKey
                        // §58 Stage D: durable page bindings, checked first.
                        val positiveByKey = library.positiveBindings(identity)
                            .associateBy { it.serverKey }
                        withTimeoutOrNull(WEBSITE_LEG_BUDGET_MS) {
                            targets.chunked(SITE_CONCURRENCY).forEach { batch ->
                                coroutineScope {
                                    batch.map { site ->
                                        async {
                                            opTriedSites++
                                            val host = SiteHost.hostKey(site.url)
                                            val label = site.name.ifBlank { host }
                                            // §58 Stage D fast-path: a durable
                                            // binding re-checks its known page
                                            // (episode-adjusted for series)
                                            // instead of re-searching the site.
                                            var found: SitePageHits? = null
                                            var boundHit = false
                                            val bound = positiveByKey["site:$host"]
                                            val boundUrl = bound?.pageUrl?.takeIf { it.isNotBlank() }
                                            if (boundUrl != null) {
                                                val pages = linkedSetOf<String>()
                                                if (query.isSeries) {
                                                    runCatching {
                                                        WebsiteRules.adjustEpisodeInUrl(boundUrl, query.season, query.episode)
                                                    }.getOrNull()?.let { pages += it }
                                                }
                                                pages += boundUrl
                                                for (page in pages) {
                                                    val hits = try {
                                                        hitsFromWatchPage(page)
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        emptyList()
                                                    }
                                                    if (hits.isNotEmpty()) {
                                                        found = SitePageHits(hits, page, bound?.score ?: 0)
                                                        boundHit = true
                                                        break
                                                    }
                                                }
                                            }
                                            if (found == null) {
                                                found = try {
                                                    searchSiteForHits(site, query, request.meta.name)
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    null
                                                }
                                            }
                                            if (found == null) {
                                                recordYield(host, PluginOutcome.EMPTY, 0)
                                                durableBinding("site:$host", "miss", ttlMs = MISS_TTL_MS)
                                                outcomeCount("empty")
                                                DiagTrace.log("SITE", "miss host=" + host + " site=" + DiagTrace.urlPreview(site.url))
                                            } else {
                                                val pairs = found.hits
                                                    .map { hit ->
                                                        DirectSource(
                                                            key, hit.url, label, hit.referer,
                                                            headers = hit.headers, subtitles = hit.subtitles
                                                        )
                                                    }
                                                    .map { d -> d to directStream(d, request) }
                                                    .filter { it.second.url != null }
                                                if (pairs.isNotEmpty()) {
                                                    library.addDirectSources(key, pairs.map { it.first })
                                                    state.track("Saved sites") {
                                                        state.add(pairs.map { it.second })
                                                    }
                                                    opMatchedPages += found.pageUrl
                                                    recordYield(host, PluginOutcome.STREAMS, pairs.size)
                                                    durableBinding("site:$host", "bound", found.pageUrl, found.score)
                                                    outcomeCount(PluginOutcome.STREAMS.name.lowercase())
                                                    DiagTrace.log("SITE", "hit host=" + host + " via=" + (if (boundHit) "binding" else "search") + " page=" + DiagTrace.urlPreview(found.pageUrl) + " score=" + found.score + " streams=" + pairs.size)
                                                } else {
                                                    recordYield(host, PluginOutcome.MATCH_NO_MEDIA, 0)
                                                    durableBinding(
                                                        "site:$host", "page_no_media",
                                                        found.pageUrl, found.score, ttlMs = PAGE_NO_MEDIA_TTL_MS
                                                    )
                                                    outcomeCount(PluginOutcome.MATCH_NO_MEDIA.name.lowercase())
                                                    DiagTrace.log("SITE", "page-no-media host=" + host + " page=" + DiagTrace.urlPreview(found.pageUrl) + " score=" + found.score)
                                                }
                                            }
                                            publish(state)
                                        }
                                    }.awaitAll()
                                }
                            }
                        }
                        if (opTriedSites > 0) {
                            narrate("Saved sites: searched $opTriedSites of ${targets.size} targeted - streams appear above as they land")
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
        DiagTrace.log("RESOLVE", "done streams=" + state.streamCount() + " triedSites=" + opTriedSites + "/" + opEligibleSites + " triedNative=" + opTriedNative.get() + "/" + opEligibleNative + " linked=" + opLinkedDirects)
        runCatching { finishServerOperation() }
        state.probe(probe)
        send(state.snapshot(done = true))
    }.flowOn(io)

    /**
     * Play-first main lane, copied from the stripped harness:
     *  - one lane only (no plane B, no saved-site search, no JS plugins,
     *    no harvesters, no addon lane);
     *  - at most [PlayFirstConfig.MAX_CANDIDATES] candidates, best past health
     *    first, extracted at [PlayFirstConfig.CONCURRENCY];
     *  - no deep validation and no [StreamProbe.probeAll] before play —
     *    ExoPlayer is the test, and player errors fail over down the queue.
     * The viewer's play tap cancels this resolve outright.
     */
    private suspend fun ProducerScope<SourceSnapshot>.playFirstResolve(
        request: TitleRequest,
        state: EngineState,
        identity: CatalogueIdentity
    ) {
        val started = System.currentTimeMillis()
        val titleKey = identity.canonicalKey
        PlayFirstMetrics.onResolveStart(playFirst = true)
        PlayFirstMetrics.countHttp = true
        try {
            val cap = PlayFirstConfig.MAX_CANDIDATES

            // Zero-request local candidates: persisted title directs and cached
            // verified winners. addCapped dedupes by URL BEFORE slot counting,
            // so duplicates never shrink the provider list.
            val local = ArrayList<Stream>()
            library.linkedDirectSources(identity).forEach { d ->
                val s = directStream(d, request)
                if (s.url != null) local += s
            }
            state.addCapped(local, cap)
            val cached = orchestrator?.titleCache?.getValidStreams(titleKey).orEmpty()
                .filter { it.url != null }
            state.addCapped(cached, cap)
            if (state.streamCount() > 0) publishPlayFirst(state)

            // Health-ranked native providers refill in bounded waves until the
            // queue is full: a failed extraction does not shrink the lane.
            val tmdb = identity.tmdbId
            val resolver = serverEngine
            if (tmdb != null && resolver != null) {
                val dead = library.deadNativeIds()
                val eligible = library.nativeSweepTargets()
                    .filter { it.id !in dead }
                    .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
                val ranked = orchestrator?.rankSeeded(
                    providers = eligible,
                    skipOpen = true,
                    titleKey = titleKey
                ) ?: eligible.sortedByDescending { orchestrator?.health?.score(it.id) ?: 0 }
                val fastGate = Semaphore(PlayFirstConfig.FAST_WORKERS)
                val slowGate = Semaphore(PlayFirstConfig.SLOW_WORKERS)
                val attempted = java.util.concurrent.atomic.AtomicInteger(0)
                val attemptedIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
                // Two ordered queues, not one shared cursor. With a single
                // cursor the fast workers walked the whole ranked list in one
                // millisecond skipping EMBED_ONLY rows and exited: the trace's
                // first wave was WolfTV + VidNest + VidLink + VixSrc, while
                // VidRock and Vidzee — the two providers that answer in 451 ms
                // and 316 ms — never got a slot in twelve seconds. Fast
                // providers are now forced to the front of the wave.
                val failedFamiliesNow = playFirstFailedFamilies[titleKey].orEmpty()
                val alreadyTried = playFirstAttemptedProviders[titleKey].orEmpty()
                val isSlowProvider = { p: NativeProvider ->
                    p.delivery == dev.nova.tv.finder.website.SourceDelivery.EMBED_ONLY
                }
                val rankedFresh = ranked
                    .filter { it.id !in alreadyTried }
                    .filter { it.family !in failedFamiliesNow }
                val fastQueue = rankedFresh.filter { !isSlowProvider(it) }
                val slowQueue = rankedFresh.filter { isSlowProvider(it) }
                val fastCursor = java.util.concurrent.atomic.AtomicInteger(0)
                val slowCursor = java.util.concurrent.atomic.AtomicInteger(0)
                val foregroundSatisfied = java.util.concurrent.atomic.AtomicBoolean(false)
                DiagTrace.log(
                    "PLAYFIRST",
                    "wave1 fast=" + fastQueue.take(PlayFirstConfig.FAST_WORKERS).joinToString(",") { it.id } +
                        " slow=" + slowQueue.take(PlayFirstConfig.SLOW_WORKERS).joinToString(",") { it.id } +
                        " (fastPool=" + fastQueue.size + " slowPool=" + slowQueue.size +
                        " excludedTried=" + alreadyTried.size + " excludedFamilies=" + failedFamiliesNow.size + ")"
                )

                /**
                 * One worker pulls the next provider off the shared cursor and
                 * extracts it. Fast workers never take a WebView provider, so a
                 * slow resolver can only ever cost a slow slot — before this the
                 * lane awaited a whole wave of six, and one 12 s sniff held the
                 * queue for the entire wave.
                 */
                suspend fun drain(slowLane: Boolean) {
                    val queue = if (slowLane) slowQueue else fastQueue
                    val cursor = if (slowLane) slowCursor else fastCursor
                    while (true) {
                        val i = cursor.getAndIncrement()
                        if (i >= queue.size) return
                        if (attempted.get() >= PlayFirstConfig.MAX_LANE_ATTEMPTS) return
                        if (state.streamCount() >= cap) return
                        // Foreground is satisfied: stop taking new work, let the
                        // background fill grow the queue instead of holding the
                        // detail screen for the slowest sniff.
                        if (foregroundSatisfied.get()) return
                        val provider = queue[i]
                        val isSlow = slowLane
                        val budget = if (isSlow) PlayFirstConfig.SLOW_ATTEMPT_MS else PlayFirstConfig.FAST_ATTEMPT_MS
                        (if (isSlow) slowGate else fastGate).withPermit {
                            val entry = nativeServerEntry(provider, request, tmdb)
                            // Player-first: resolveRaw extracts only — no
                            // StreamValidatorEngine HLS/segment check, no
                            // StreamProbe. The player and the probe share one
                            // verdict instead.
                            val resolved = try {
                                withTimeoutOrNull(budget) { resolver.resolveRaw(entry) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                            attempted.incrementAndGet()
                            // Record knowledge as it is earned, not at the end:
                            // a play tap cancels this lane, and the fill must
                            // still know which providers were already tried.
                            attemptedIds.add(provider.id)
                            playFirstAttemptedProviders[titleKey] = attemptedIds.toSet()
                            playFirstQueuedFamilies
                                .getOrPut(titleKey) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
                                .add(provider.family)
                            if (resolved?.url != null && state.streamCount() < cap) {
                                state.addCapped(listOf(resolved), cap)
                                publishPlayFirst(state)
                                // Three diverse candidates is a playable queue.
                                // Waiting for the fourth is what kept the trace's
                                // detail screen spinning for 12 s after its third
                                // candidate landed at 3.1 s.
                                if (
                                    !foregroundSatisfied.get() &&
                                    state.streamCount() >= PlayFirstConfig.FOREGROUND_TARGET &&
                                    foregroundSatisfied.compareAndSet(false, true)
                                ) {
                                    DiagTrace.log(
                                        "PLAYFIRST",
                                        "foreground satisfied streams=" + state.streamCount() +
                                            " elapsedMs=" + (System.currentTimeMillis() - started) +
                                            " — remaining wave continues as bench"
                                    )
                                    send(state.snapshot(done = true, maxShown = cap))
                                }
                            }
                        }
                    }
                }

                coroutineScope {
                    (0 until PlayFirstConfig.FAST_WORKERS).map { async(io) { drain(slowLane = false) } } +
                        (0 until PlayFirstConfig.SLOW_WORKERS).map { async(io) { drain(slowLane = true) } }
                }.awaitAll()
                playFirstAttemptedProviders[titleKey] = attemptedIds.toSet()
            }
            DiagTrace.log(
                "PLAYFIRST",
                "resolve done streams=" + state.streamCount() +
                    " requests=" + PlayFirstMetrics.snapshot().requests +
                    " elapsedMs=" + (System.currentTimeMillis() - started) +
                    " title=" + titleKey
            )
            send(state.snapshot(done = true, maxShown = cap))
        } finally {
            PlayFirstMetrics.countHttp = false
        }
    }

    private suspend fun ProducerScope<SourceSnapshot>.publishPlayFirst(state: EngineState) {
        send(state.snapshot(done = false, maxShown = PlayFirstConfig.MAX_CANDIDATES))
        PlayFirstMetrics.onFirstCandidate(state.streamCount().coerceAtMost(PlayFirstConfig.MAX_CANDIDATES))
    }

    /**
     * Segment-level admission for recovery candidates.
     *
     * The first candidate is never gated — ExoPlayer is its test. A candidate
     * that only *said* playable, though, then cost 8 s of the 45 s budget in
     * the From trace, five times: every one of them was `verdict=Playable` from
     * its manifest alone. Recovery slots are worth one real read each, so a
     * candidate enters the failover queue only after [StreamValidatorEngine]
     * has seen bytes (playlist, first variant, first segment). A verdict of
     * Invalid drops it; an inconclusive one (our own timeout) keeps it, because
     * a slow answer is not a dead host and the queue being empty is worse.
     */
    private suspend fun benchVerify(streams: List<Stream>): List<Stream> {
        if (streams.isEmpty()) return streams
        val validator = orchestrator?.validator ?: return streams
        val verified = java.util.concurrent.atomic.AtomicInteger(0)
        val rejected = java.util.concurrent.atomic.AtomicInteger(0)
        val kept = coroutineScope {
            streams.map { stream ->
                async(io) {
                    val verdict = runCatching {
                        withTimeoutOrNull(FILL_VERIFY_MS) { validator.validate(stream) }
                    }.getOrNull()
                    when (verdict) {
                        is StreamValidatorEngine.Result.Valid -> {
                            verified.incrementAndGet()
                            stream
                        }
                        is StreamValidatorEngine.Result.Invalid -> {
                            rejected.incrementAndGet()
                            DiagTrace.log(
                                "PLAYFIRST",
                                "bench rejected url=" + DiagTrace.urlPreview(stream.url) + " reason=" + verdict.reason
                            )
                            null
                        }
                        // Our own timeout: the bench could not finish, so the
                        // candidate stays (unproven, not disproven).
                        else -> stream
                    }
                }
            }.awaitAll().filterNotNull()
        }
        DiagTrace.log(
            "PLAYFIRST",
            "bench verified=" + verified.get() + " rejected=" + rejected.get() + " kept=" + kept.size
        )
        return kept
    }

    /**
     * One idle verification verdict: the URL as the queue holds it, whether a
     * media segment actually came back, and why not when it didn't.
     */
    data class PreverifyVerdict(
        val url: String,
        val verified: Boolean,
        val reason: String = ""
    )

    /**
     * Idle verifier — its own producer, not a stage of the lane.
     *
     * The 14:41 trace left three candidates sitting on the detail screen for
     * 18 s and then discovered, after the tap, that one served a container
     * ExoPlayer could not parse, one answered 403 and one was fine. This reads
     * the top few candidates down to their first media segment *while the
     * viewer is still reading the title*, using exactly the headers the player
     * will use, with its own budget and its own coroutine.
     *
     * It is deliberately independent: it never blocks the lane, never mutates
     * the queue, and never waits for another system's answer. It returns
     * verdicts; the caller decides what to do with them. Cancelled by the play
     * tap like everything else.
     */
    suspend fun preverifyTopCandidates(
        identity: CatalogueIdentity,
        streams: List<Stream>,
        limit: Int = PlayFirstConfig.PREVERIFY_LIMIT
    ): List<PreverifyVerdict> {
        val validator = orchestrator?.validator ?: return emptyList()
        val candidates = streams
            .filter { it.isPlayable && !it.url.isNullOrBlank() }
            .distinctBy { it.url }
            .take(limit)
        if (candidates.isEmpty()) return emptyList()
        val started = System.currentTimeMillis()
        val verdicts = coroutineScope {
            candidates.map { stream ->
                async(io) {
                    val verdict = runCatching {
                        withTimeoutOrNull(PlayFirstConfig.PREVERIFY_BUDGET_MS) { validator.validate(stream) }
                    }.getOrNull()
                    when (verdict) {
                        is StreamValidatorEngine.Result.Valid -> PreverifyVerdict(stream.url.orEmpty(), true)
                        is StreamValidatorEngine.Result.Invalid -> {
                            // A proven-bad candidate is a failed family for the
                            // recovery fill; the queue itself is the caller's.
                            notePlaybackFailure(identity, stream.url)
                            PreverifyVerdict(stream.url.orEmpty(), false, verdict.reason)
                        }
                        else -> PreverifyVerdict(stream.url.orEmpty(), false, "inconclusive")
                    }
                }
            }.awaitAll()
        }
        DiagTrace.log(
            "PLAYFIRST",
            "idle preverify title=" + identity.canonicalKey +
                " checked=" + verdicts.size +
                " ok=" + verdicts.count { it.verified } +
                " dead=" + verdicts.count { !it.verified } +
                " elapsedMs=" + (System.currentTimeMillis() - started)
        )
        return verdicts
    }

    /**
     * Fountain nozzle: resolve exactly one native provider, the way play-first
     * does it, and report which kind of "nothing" came back.
     *
     * This is the only surface the fountain gear needs from the engine. It adds
     * no shared state, changes no behaviour of any existing lane, and can be
     * called from as many lanes as want it — the server engine already joins
     * identical in-flight embeds, so a duplicate check costs a join, not a
     * request.
     */
    suspend fun fountainNativeCheck(
        provider: dev.nova.tv.finder.website.NativeProvider,
        request: TitleRequest
    ): FountainNativeCheck {
        val eng = serverEngine ?: return FountainNativeCheck(null, absent = false, failed = true)
        val tmdb = request.identity.tmdbId
            ?: return FountainNativeCheck(null, absent = false, failed = true)
        val entry = runCatching { nativeServerEntry(provider, request, tmdb) }.getOrNull()
            ?: return FountainNativeCheck(null, absent = false, failed = true)
        val resolved = try {
            eng.resolveRaw(entry)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return FountainNativeCheck(null, absent = false, failed = true)
        }
        if (resolved?.url != null) return FountainNativeCheck(resolved, absent = false, failed = false)
        val failure = runCatching { eng.lastFailure(entry.url) }.getOrNull()
        val absent = failure?.kind == dev.nova.tv.player.engine.ServerPlaybackEngine.FailureKind.TITLE_ABSENT
        return FountainNativeCheck(null, absent = absent, failed = !absent)
    }

    /** What one nozzle check produced: a stream, a title-absence, or a failure. */
    data class FountainNativeCheck(
        val stream: Stream?,
        val absent: Boolean,
        val failed: Boolean
    )

    /**
     * The player said this source produced no frame. Learn the family behind
     * the URL so the recovery fill never spends a slot on it again this
     * session — the mirrors of one provider still share one backend, one
     * outage and one failure.
     */
    fun notePlaybackFailure(identity: CatalogueIdentity, url: String?) {
        val family = serverEngine?.providerFamilyOf(url)?.takeIf { it.isNotBlank() } ?: return
        val key = identity.canonicalKey
        val set = playFirstFailedFamilies.getOrPut(key) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
        if (set.add(family)) {
            DiagTrace.log("PLAYFIRST", "family failed key=$key family=$family url=" + DiagTrace.urlPreview(url))
        }
    }

    /**
     * Quiet, capped background fill: ONLY called after the first rendered
     * frame. [limit] is the exact number of free slots in the 6-candidate
     * queue, [titleKey] scopes the attempted-provider set to this episode,
     * and no probing or validation ever runs.
     */
    suspend fun playFirstFill(
        request: TitleRequest,
        excludeUrls: Set<String>,
        limit: Int,
        titleKey: String = request.identity.canonicalKey
    ): List<Stream> {
        val tmdb = request.identity.tmdbId ?: return emptyList()
        val resolver = serverEngine ?: return emptyList()
        if (limit <= 0) return emptyList()
        val attemptedBefore = playFirstAttemptedProviders[titleKey].orEmpty()
        val failedFamilies = playFirstFailedFamilies[titleKey].orEmpty()
        val queuedFamilies = playFirstQueuedFamilies[titleKey].orEmpty()
        val dead = library.deadNativeIds()
        val eligible = library.nativeSweepTargets()
            .filter { it.id !in dead }
            .filter { it.id !in attemptedBefore }
            // Family exclusion, not URL exclusion: what failed is the provider,
            // and its mirrors mint different URLs. Vidzee DCloud/Tik/V4/V6 are
            // one family, so the fill can no longer hand back the four links
            // that had just failed (the trace's `failure fill start exclude=5`
            // returned exactly those URLs).
            .filter { it.family !in failedFamilies }
            .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
        val ranked = orchestrator?.rankSeeded(
            providers = eligible,
            skipOpen = true,
            titleKey = titleKey
        ) ?: eligible.sortedByDescending { orchestrator?.health?.score(it.id) ?: 0 }
        // Mirrors stay in the pool -- scheduling is what gets deduped: a family
        // already represented in the queue is used only to fill slots the
        // unrepresented families could not use.
        val ordered = PlayFirstConfig.familyOrdered(ranked, { it.family }, queuedFamilies, failedFamilies)
        val pairs = ordered.map { it to nativeServerEntry(it, request, tmdb) }
            .filter { (_, entry) -> entry.url !in excludeUrls }
            .take(limit)
        if (pairs.isEmpty()) return emptyList()
        if (failedFamilies.isNotEmpty()) {
            DiagTrace.log(
                "PLAYFIRST",
                "fill excluding families=" + failedFamilies.joinToString(",") + " queuedFamilies=" + queuedFamilies.size
            )
        }
        PlayFirstMetrics.countHttp = true
        try {
            val semaphore = Semaphore(PlayFirstConfig.BACKGROUND_CONCURRENCY)
            val found = coroutineScope {
                pairs.map { (_, entry) ->
                    async(io) {
                        semaphore.withPermit {
                            try {
                                resolver.resolveRaw(entry)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                }.awaitAll()
            }
            playFirstAttemptedProviders[titleKey] = attemptedBefore + pairs.map { (provider, _) -> provider.id }
            val fresh = found.filterNotNull()
                .filter { it.url != null && it.url !in excludeUrls }
                .distinctBy { it.url }
                .let { benchVerify(it) }
                .take(limit)
            DiagTrace.log("PLAYFIRST", "background fill added=" + fresh.size + " title=" + titleKey)
            return fresh
        } finally {
            PlayFirstMetrics.countHttp = false
        }
    }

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

        /**
         * Language gate: a row that prints another language is refused here, so
         * every downstream consumer (sheet, player queue, failover, fountain
         * merge) sees one list with one language rule.
         */
        fun acceptsLanguage(stream: Stream): Boolean = LanguageFilter.accepts(
            name = stream.name,
            title = stream.title,
            description = stream.description,
            titleName = request.meta.name,
            englishOnly = request.englishOnly
        )

        private var languageDropped = 0

        /** Rows refused by the language gate this resolve (for the metrics line). */
        fun languageDroppedCount(): Int = synchronized(lock) { languageDropped }

        fun add(found: List<Stream>) = synchronized(lock) {
            for (s in found) {
                val url = s.url?.trim() ?: continue
                if (!s.isPlayable) continue
                // `.vfm` is an obfuscated wrapper, not HLS: three such rows reached
                // the player in the 21:15 trace and all failed with
                // "Input does not start with the #EXTM3U header".
                if (SourceDoctrine.isBannedContainer(url)) continue
                if (!acceptsLanguage(s)) {
                    languageDropped++
                    continue
                }
                streams.putIfAbsent(url + "|" + s.requestHeaders.hashCode(), s)
            }
        }

        /** Add up to [cap] playable streams total for the play-first lane. */
        fun addCapped(found: List<Stream>, cap: Int) = synchronized(lock) {
            for (s in found) {
                if (streams.size >= cap) break
                val url = s.url?.trim() ?: continue
                if (!s.isPlayable) continue
                // `.vfm` is an obfuscated wrapper, not HLS: three such rows reached
                // the player in the 21:15 trace and all failed with
                // "Input does not start with the #EXTM3U header".
                if (SourceDoctrine.isBannedContainer(url)) continue
                if (!acceptsLanguage(s)) {
                    languageDropped++
                    continue
                }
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
            streams.values.any { val u = it.url; !u.isNullOrBlank() && u !in probes && !it.isNativeServerEntry }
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

        fun snapshot(done: Boolean, maxShown: Int = MAX_SHOWN): SourceSnapshot = synchronized(lock) {
            val p = probes.toMap()
            val ranked = StreamRanker.rank(streams.values.toList(), ctx.copy(probes = p))
            // The race engine dedupes its own winners, but cached/Plane-B and
            // later arrivals can still repeat a signed CDN URL. Apply the same
            // canonical/family view at the final state boundary as well.
            val deduped = dev.nova.tv.finder.engines.StreamDedupeRankEngine.dedupeForDisplay(ranked)
            // PRIMARY tier first: the user's website servers outrank every
            // addon/finder stream, whatever the ranker alone would say.
            val tiered = serverFirstTier(deduped)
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
            val shown = shownStreams(tieredNow, working, p, maxShown)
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
        const val PARALLELISM = 192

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
            probes: Map<String, ProbeResult> = emptyMap(),
            cap: Int = MAX_SHOWN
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
            val limit = cap.coerceAtLeast(0)
            val shown = ordered.take(limit).toMutableList()
            // The fallback tail is a legacy-sweep feature only; play-first
            // keeps [cap] as a strict invariant at every boundary.
            if (cap == MAX_SHOWN && shown.size >= MAX_SHOWN) {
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
        private const val VERIFY_CONCURRENCY = 100
        const val POOL_BATCH = 150
        private const val NATIVE_PARALLEL = 100
        private const val NATIVE_PROVIDER_TIMEOUT_MS = 15_000L
        /** Linked directs older than this are re-verified on sweep. */
        private const val NATIVE_AUTO_IMPORT_BUDGET_MS = 45_000L
        private const val WEBSITE_SEARCH_CAP = 24
        private const val WEBSITE_SEARCH_BUDGET_MS = 12_000L
        private const val SITE_CONCURRENCY = 24
        /** FAST depth searches at most this many saved sites (DEEP walks all). */
        private const val SITE_FAST_CAP = 96
        /** Hard cap on the whole websites leg: late sites are dropped, partial results stay. */
        private const val WEBSITE_LEG_BUDGET_MS = 75_000L // §51: wave budget; site budget 35s, site plugin timeout 40s
        /** Web-search discovery allowance inside the leg budget. */
        private const val WEB_DISCOVERY_TIMEOUT_MS = 4_000L
        private const val NATIVE_EXTRACT_TIMEOUT_MS = 20_000L
        const val SCRAMBLE_LABEL = "New servers"
        private const val MAX_VERIFY = 180
        private const val RANKED_IMPORT_LIMIT = 10
        /** The source sheet lists at most this many entries (servers first). */
        private const val MAX_SHOWN = 250
        private const val MAX_PROBE_ROUNDS = 10
        /** Secondaries kept reachable behind a full server tier; see shownStreams. */
        private const val MAX_FALLBACK_TAIL = 40
        private const val MAX_AUTO_INSTALL = 3
        private const val DISCOVERY_TTL_MS = 30 * 60_000L
        private const val DISCOVERY_BUDGET_MS = 30_000L
        private const val MAX_DISCOVERED_SITES = 40
        // §51 binding/yield TTLs.
        private const val PAGE_NO_MEDIA_TTL_MS = 24 * 60 * 60_000L
        private const val MISS_TTL_MS = 7L * 24 * 60 * 60 * 1000
        private const val SHORT_TTL_MS = 6 * 60 * 60_000L
        // §52 native negative cache.
        private const val NATIVE_NEGATIVE_TTL_MS = 10 * 60_000L
        /** One segment-level read per recovery candidate; never the first one. */
        private const val FILL_VERIFY_MS = 6_000L
    }
}
