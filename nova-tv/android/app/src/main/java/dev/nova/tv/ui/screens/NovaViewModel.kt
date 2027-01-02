package dev.nova.tv.ui.screens

import dev.nova.tv.data.repo.DiagTrace

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.nova.tv.NovaApplication
import dev.nova.tv.assistant.AgentEnvelope
import dev.nova.tv.assistant.AgentId
import dev.nova.tv.assistant.MrNovaActionOutcome
import dev.nova.tv.assistant.MrNovaActionPlanner
import dev.nova.tv.assistant.MrNovaActionType
import dev.nova.tv.assistant.MrNovaChatEntry
import dev.nova.tv.assistant.MrNovaConfig
import dev.nova.tv.assistant.MrNovaConnectionState
import dev.nova.tv.assistant.MrNovaPlannedAction
import dev.nova.tv.assistant.MrNovaRedactor
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.NovaAddon
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.data.model.Video
import dev.nova.tv.data.repo.DirectSource
import dev.nova.tv.data.repo.WatchProgress
import dev.nova.tv.download.DownloadJob
import dev.nova.tv.data.remote.DnsProvider
import dev.nova.tv.data.remote.NovaDns
import dev.nova.tv.finder.CatalogueIdentity
import dev.nova.tv.finder.ServerDepth
import dev.nova.tv.finder.mergedWith
import dev.nova.tv.finder.DualAudio
import dev.nova.tv.finder.AssistantBrain
import dev.nova.tv.finder.AssistantContext
import dev.nova.tv.finder.AssistantMemory
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.finder.FinderNarrator
import dev.nova.tv.finder.pool.PoolState
import dev.nova.tv.player.preload.PreloadMode
import dev.nova.tv.player.PlayFirstConfig
import dev.nova.tv.player.PlayFirstMetrics
import dev.nova.tv.finder.FinderReport
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.SourceSnapshot
import dev.nova.tv.finder.TitleRequest
import dev.nova.tv.finder.engines.AiFallbackPlayback
import dev.nova.tv.finder.website.ResolvedMedia
import dev.nova.tv.finder.website.ServerEntry
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.WebsiteInput
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.player.ChromeController
import dev.nova.tv.player.HoldReason
import dev.nova.tv.player.PlayerUiState
import dev.nova.tv.player.SubtitleStyle
import dev.nova.tv.ui.nav.BackAction
import dev.nova.tv.ui.nav.NavSnapshot
import dev.nova.tv.ui.nav.resolveBack
import dev.nova.tv.data.repo.CrashLog
import dev.nova.tv.data.repo.CrashReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.net.URL
import java.util.Calendar

/** Rail destinations, in rail order. */
enum class Route(val label: String) {
    HOME("Home"),
    MOVIES("Movies"),
    SERIES("Series"),
    DUAL_AUDIO("Dual Audio"),
    SEARCH("Search"),
    MY_LIST("My List"),
    DOWNLOADS("Downloads"),
    SOURCES("Sources"),
    SETTINGS("Settings")
}

enum class ShelfStyle { POSTER, LANDSCAPE }

/** One endless row. [skip] is how many the catalogue has already given. */
data class Shelf(
    val key: String,
    val title: String,
    val type: String = "movie",
    val catalog: String = "top",
    val genre: String? = null,
    val items: List<MetaPreview> = emptyList(),
    val style: ShelfStyle = ShelfStyle.POSTER,
    val loading: Boolean = false,
    val exhausted: Boolean = false,
    /** Progress for landscape cards, by title id. */
    val progress: Map<String, Float> = emptyMap(),
    /** Dual Audio rows keep only international titles, so they page by [cursor], not item count. */
    val international: Boolean = false,
    val cursor: Int = 0,
    /** Explicit addon base URL for non-Cinemeta catalog addons (Kitsu, IMDb Catalogs, Streaming Catalogs). */
    val addonBaseUrl: String? = null
)

/** Movies / Series screens: one genre at a time, endless grid. */
data class BrowseState(
    val genre: String? = null,
    val items: List<MetaPreview> = emptyList(),
    val loading: Boolean = false,
    val exhausted: Boolean = false
)

/** The opened title. Sources stream in while the viewer looks at it. */
data class DetailState(
    val meta: MetaPreview,
    val full: MetaPreview? = null,
    val season: Int = 1,
    val episode: Int = 1,
    val sources: SourceSnapshot = SourceSnapshot(),
    val resolving: Boolean = true,
    val inList: Boolean = false,
    val resume: WatchProgress? = null,
    val showSources: Boolean = false,
    /** Details Title-finder sweep running (see runTitleFinder). */
    val titleFinding: Boolean = false,
    /** Latest live line of the Title-finder run, shown on the Details button. */
    val findStatus: String = "",
    /** Identity fingerprint last resolved against (§51 diagnostics). */
    val resolvedIdentityFingerprint: String = "",
    /** Opened from the Dual Audio row: the source sheet starts at that lane. */
    val fromDualAudio: Boolean = false,
    /** Supabase AI zero-source fallback state (probes 126+ reserve servers). */
    val aiFallbackLoading: Boolean = false,
    val aiFallbackSuggestions: List<dev.nova.tv.finder.engines.SupabaseSourcesClient.FallbackServer> = emptyList(),
    val aiFallbackMessage: String = ""
) {
    /** Preview + full merged field-by-field (§51) — never replaced. */
    val title: MetaPreview get() = meta.mergedWith(full ?: meta)
    val isSeries: Boolean get() = meta.isSeries
    val streamId: String get() = FinderRules.catalogueId(meta.id, isSeries, season, episode)
    val currentVideo: Video? get() = title.videos.firstOrNull { it.season == season && it.episode == episode }
}

/** Which panel is open over the player. */
enum class PlayerPanel(val label: String) { SOURCES("Sources"), AUDIO("Audio"), SUBTITLES("Subtitles"), QUALITY("Quality") }

/** Everything one playback needs: the whole ranked list, not one stream. */
data class PlaybackRequest(
    val title: String,
    val meta: MetaPreview,
    val season: Int,
    val episode: Int,
    val streams: List<Stream>,
    val startIndex: Int,
    val startPositionMs: Long = 0L,
    val bandwidthEstimate: Long = 0L,
    val subtitles: List<SubtitleRef> = emptyList(),
    /** Bumped on every Play press so the same list can be restarted. */
    val token: Long = System.nanoTime()
)

/** The up-next card at the end of an episode. */
data class UpNext(val season: Int, val episode: Int, val label: String, val thumbnail: String?)

data class NovaState(
    val route: Route = Route.HOME,
    val homeLoading: Boolean = true,
    val shelves: List<Shelf> = emptyList(),
    val hero: List<MetaPreview> = emptyList(),
    val homeError: String? = null,
    val browse: Map<Route, BrowseState> = emptyMap(),
    val genres: Map<String, List<String>> = emptyMap(),
    val query: String = "",
    val results: List<MetaPreview> = emptyList(),
    val searching: Boolean = false,
    val myList: List<MetaPreview> = emptyList(),
    val detail: DetailState? = null,
    val playback: PlaybackRequest? = null,
    val playerPanel: PlayerPanel? = null,
    val upNext: UpNext? = null,
    val restoreFocusId: String? = null,
    val addons: List<NovaAddon> = emptyList(),
    val websites: List<SavedWebsite> = emptyList(),
    val websiteTestReports: Map<String, dev.nova.tv.finder.engines.UniversalWebsiteEngine.WebsiteTestReport> = emptyMap(),
    val testingWebsites: Set<String> = emptySet(),
    /** FMHY-directory built-in sites currently offered (minus removed). */
    val builtinWebsites: List<SavedWebsite> = emptyList(),
    /** Hardcoded native servers currently offered (minus removed/dead). */
    val nativeProviders: List<NativeProvider> = emptyList(),
    /** Native servers temporarily paused by health checks / 404 strikes. */
    val deadNativeCount: Int = 0,
    /** User-added HTTPS direct-server manifest repos (no addons/torrents). */
    val directRegistries: List<dev.nova.tv.finder.engines.SourceRegistryEngine.RegistryRecord> = emptyList(),
    /** Total indexed entries across all direct-server repos in the pool. */
    val poolSize: Int = 0,
    /** Honest live/completed parallel probe summary across the ENTIRE pool. */
    val poolProbeReport: dev.nova.tv.finder.engines.PoolSweepCoordinator.PoolProbeReport =
        dev.nova.tv.finder.engines.PoolSweepCoordinator.PoolProbeReport(),
    /** m3u8s imported per title by the Title finder (removable in Sources). */
    val directSources: List<DirectSource> = emptyList(),
    /** Hardcoded embed servers currently offered (minus removed/dead). */
    val embedServers: List<ServerEntry> = emptyList(),
    val finders: Set<FinderKind> = FinderKind.entries.toSet(),
    val finderReports: Map<FinderKind, FinderReport> = emptyMap(),
    val finderRunning: Set<FinderKind> = emptySet(),
    /** Live extraction activity lines (see FinderNarrator), oldest first. */
    val finderLog: List<String> = emptyList(),
    /** Captured crashes (newest first), shown in Sources -> Diagnostics. */
    val crashes: List<CrashReport> = emptyList(),

    /** DiagTrace ring snapshot, shown in Sources -> Diagnostics. */
    val traceLines: List<String> = emptyList(),
    /** A crash happened since the user last acknowledged it: show the banner. */
    val crashBanner: Boolean = false,
    /** Sources should auto-expand Diagnostics (set by banner/Settings jumps). */
    val focusDiagnostics: Boolean = false,
    /** Latest assistant line, shown as a popup card while fresh. */
    val assistantLine: String? = null,
    val assistantSheetOpen: Boolean = false,
    val assistantHistory: List<Pair<String, String>> = emptyList(),
    val mrNovaEntries: List<MrNovaChatEntry> = emptyList(),
    val mrNovaBusy: Boolean = false,
    val mrNovaRefreshing: Boolean = false,
    val mrNovaOnline: Boolean = false,
    val mrNovaConnectionState: MrNovaConnectionState = MrNovaConnectionState.CHECKING,
    val mrNovaModeLabel: String = "Checking providers...",
    val mrNovaQuotaLabel: String = "",
    val mrNovaDeviceShortId: String = "",
    val mrNovaShowAllAgents: Boolean = false,
    val mrNovaLastUndoLabel: String? = null,
    val toast: String? = null,
    val addingWebsite: Boolean = false,
    val websiteDraft: String = "",
    /** Paste-a-link extraction (Sources screen): full chain on a pasted URL. */
    val showPaste: Boolean = false,
    val pasteDraft: String = "",
    val pasting: Boolean = false,
    val pastedResults: List<ResolvedMedia> = emptyList(),
    val pasteError: String? = null,
    val reduceMotion: Boolean = false,
    val autoplayNext: Boolean = true,
    val preload: PreloadMode = PreloadMode.ON,
    val dns: DnsProvider = DnsProvider.AUTO,
    val preferEnglishAudio: Boolean = true,
    /** Play-first main path (on by default); legacy sweep available as fallback. */
    val playFirst: Boolean = true,
    /** The five research integrations from SOURCE_ENGINE_RESEARCH.md, as switches. */
    val researchOptions: Set<String> = dev.nova.tv.finder.ResearchOption.defaults,
    /** Installed-but-paused addon URLs. Paused, never deleted. */
    val pausedAddons: Set<String> = emptySet(),
    /** On-screen four-timestamp + request-count line for play-first A/B tests. */
    val playFirstMetrics: String = "",
    /**
     * Source mesh (its own producer: public-domain / open catalogues, no
     * credentials). On by default; off means the mesh is simply not started,
     * and no other lane changes behaviour.
     */
    val meshEnabled: Boolean = true,
    /**
     * Source fountain (its own gear: waves of cheap checks over the native fleet
     * and the dynamic pool). On by default; off means the gear is simply not
     * started and every other lane behaves exactly as before.
     */
    val fountainEnabled: Boolean = true,
    /**
     * English-only findings. On by default: the 14:41 trace showed `[Multi-Lang]`,
     * `VidRock RU`, `VOSTFR`, `LAT` and `Hindi` rows mixed into one list. A
     * title whose own name is not Latin-script keeps every row.
     */
    val englishOnly: Boolean = true,
    /** Caption size, box and tone; applied live by both player surfaces. */
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    /** Standard play target; best available unless the viewer chooses otherwise. */
    val preferredQuality: String = "auto",
    /** Playback ceiling applied by the player engine: auto, 1080p, or 4k. */
    val qualityCeiling: String = "auto",
    /** Player speed, persisted so the next title starts at the same rate. */
    val playbackRate: Float = 1f,
    /** Offline downloads, newest last. */
    val downloads: List<DownloadJob> = emptyList(),
    /** Pool servers that have answered for a title; the only ones listed. */
    val workingServers: List<String> = emptyList(),
    val dualShelves: List<Shelf> = emptyList(),
    val dualLoading: Boolean = false,
    val pool: PoolState = PoolState(),
    val poolBusy: Boolean = false
) {
    val opened: MetaPreview? get() = detail?.meta
}

class NovaViewModel : ViewModel() {

    private val app: NovaApplication = NovaApplication.instance
    private val settings = app.settings
    private val repository = app.repository
    private val library = app.library
    private val engine = app.engine

    private val _state = MutableStateFlow(NovaState())
    val state: StateFlow<NovaState> = _state.asStateFlow()

    /** video.js `computeVisible`, owned here so BACK can ask whether the controls show. */
    val chrome = ChromeController(viewModelScope)
    val chromeState: StateFlow<PlayerUiState> get() = chrome.state
    private var menuHold: (() -> Unit)? = null

    private var resolveJob: Job? = null
    /** Idle verifier (own producer): cancelled by the play tap, one per detail session. */
    private var preverifyJob: Job? = null
    private var preverifySession: Long = -1L
    private var preverifyRuns: Int = 0
    private var meshJob: kotlinx.coroutines.Job? = null
    private var fountainJob: kotlinx.coroutines.Job? = null
    private var fountain: dev.nova.tv.finder.fountain.SourceFountain? = null
    /** Per-title AI server ids already suggested this session (see triggerAiZeroSourceFallback). */
    private val aiSuggestedIds = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    private var fallbackJob: Job? = null
    private var backgroundFillJob: Job? = null
    /**
     * Recovery producer for a play-first playback whose queue ran dry *before*
     * the first frame (failure fill, then a legacy escalation). Distinct from
     * [backgroundFillJob], which only runs after the first frame.
     */
    private var failureFillJob: Job? = null
    private var failureFillToken: Long? = null
    private var legacyEscalationJob: Job? = null
    private var legacyEscalationToken: Long? = null
    /** Playback token that already reached a first frame (no recovery producer may run after it). */
    private var firstFrameToken: Long? = null
    /** True only while the play-first lane (not the legacy sweep) is active. */
    private var playFirstResolveActive: Boolean = false
    /** One legacy fallback per title visit, so play-first stays the main path. */
    private var legacyFallbackUsed: Boolean = false
    private var metaJob: Job? = null
    private var subtitlePreloadJob: Job? = null
    private val titleSessionId = java.util.concurrent.atomic.AtomicLong(0L)
    /** Subtitle preload cache (§53): filled on title open, consumed by play(). */
    private var preloadedSubtitles: List<dev.nova.tv.data.model.SubtitleRef> = emptyList()
    private var preloadedSubtitleId: String = ""
    private var autoPlayJob: Job? = null
    private var searchJob: Job? = null
    /** Playable streams behind catalogue-search website rows, by row id. */
    private val websiteSearchStreams = HashMap<String, Stream>()
    private var toastJob: Job? = null
    private var assistantJob: Job? = null
    private val shelfJobs = HashMap<String, Job>()
    private var shelfPlan: List<Shelf> = emptyList()
    private var dualPlan: List<Shelf> = emptyList()
    private val dualEmpty = HashSet<String>()

    // Declared ABOVE the init block on purpose: init launches
    // refreshCrashes() on Dispatchers.IO, which reads this delegate.
    // Below init, the delegate field is still null when that coroutine
    // wins the race - the startup getValue()-on-null crash.
    private val diagPrefs by lazy { app.getSharedPreferences("nova_diag", 0) }

    init {
        engine.activityListener = { line -> narrate(line) }
        app.serverPlaybackEngine.activityListener = { line -> narrate(line) }
        refreshCrashes()
        val saved = settings.settings.value
        _state.value = _state.value.copy(
            reduceMotion = saved.reduceMotion,
            autoplayNext = saved.autoplayNext,
            finders = saved.finders,
            preload = saved.preload,
            dns = saved.dns,
            preferEnglishAudio = saved.preferEnglishAudio,
            playFirst = saved.playFirst,
            researchOptions = saved.researchOptions,
            pausedAddons = saved.pausedAddonUrls,
            subtitleStyle = saved.subtitleStyle,
            preferredQuality = saved.preferredQuality,
            qualityCeiling = saved.qualityCeiling,
            playbackRate = saved.playbackRate,
            websites = library.userWebsites(), builtinWebsites = library.builtinWebsites(), nativeProviders = library.effectiveNativeProviders(), deadNativeCount = library.deadNativeIds().size, directSources = library.directSources.value, embedServers = library.effectiveServers(),
            myList = library.myList.value.map { it.toMeta() }
        )
        refresh()
        viewModelScope.launch {
            app.downloads.jobs.collect { jobs -> _state.update { it.copy(downloads = jobs) } }
        }
        viewModelScope.launch {
            PlayFirstMetrics.line.collect { line -> _state.update { it.copy(playFirstMetrics = line) } }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { supabaseSources.fetchCoreConfig() }
        }
    }

    val supabaseSources: dev.nova.tv.finder.engines.SupabaseSourcesClient by lazy {
        dev.nova.tv.finder.engines.SupabaseSourcesClient(app.http.okHttp)
    }

    // -- navigation -----------------------------------------------------------

    fun navigate(route: Route) {
        val s = _state.value
        DiagTrace.log("NAV", "navigate ${s.route} -> $route (hadPlayback=${s.playback != null} hadDetail=${s.detail != null})")
        if (s.playback != null) stopPlayback()
        if (s.route == route && s.detail == null) return
        closeTitle()
        _state.update { it.copy(route = route, addingWebsite = false, showPaste = false) }
        when (route) {
            Route.MOVIES, Route.SERIES -> if (_state.value.browse[route]?.items.isNullOrEmpty()) loadBrowse(route, reset = true)
            Route.DUAL_AUDIO -> if (_state.value.dualShelves.isEmpty()) loadDualAudio()
            Route.MY_LIST -> _state.update { it.copy(myList = library.myList.value.map { t -> t.toMeta() }) }
            Route.SOURCES -> _state.update {
                val sz = app.sourceOrchestrator.pool.size
                it.copy(
                    addons = repository.addons.value,
                    websites = library.userWebsites(),
                    builtinWebsites = library.builtinWebsites(),
                    nativeProviders = library.effectiveNativeProviders(),
                    deadNativeCount = library.deadNativeIds().size,
                    directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                    poolSize = sz,
                    poolProbeReport = if (it.poolProbeReport.probed == 0 && !it.poolProbeReport.running)
                        it.poolProbeReport.copy(total = sz) else it.poolProbeReport,
                    directSources = library.directSources.value,
                    embedServers = library.effectiveServers()
                )
            }
            else -> Unit
        }
    }

    private fun snapshot(): NavSnapshot {
        val s = _state.value
        return NavSnapshot(
            atHome = s.route == Route.HOME,
            detailOpen = s.detail != null,
            playing = s.playback != null,
            panelOpen = s.playerPanel != null,
            chromeVisible = chrome.state.value.chromeVisible,
            queryNotEmpty = s.route == Route.SEARCH && s.query.isNotEmpty(),
            sheetOpen = s.detail?.showSources == true || s.addingWebsite || s.showPaste
        )
    }

    /** BACK: peel exactly one layer. Returns false only when the app should exit. */
    fun back(): Boolean {
        if (_state.value.assistantSheetOpen) {
            closeAssistant()
            return true
        }
        when (resolveBack(snapshot())) {
            BackAction.CLOSE_PLAYER_PANEL -> closePlayerPanel()
            BackAction.SHOW_PLAYER_CHROME -> chrome.onUserActive()
            BackAction.STOP_PLAYBACK -> stopPlayback()
            BackAction.CLOSE_SHEET -> closeSheet()
            BackAction.CLOSE_DETAIL -> closeTitle()
            BackAction.CLEAR_QUERY -> setQuery("")
            BackAction.GO_HOME -> navigate(Route.HOME)
            BackAction.EXIT -> return false
        }
        return true
    }

    private fun closeSheet() {
        _state.update { s ->
            s.copy(detail = s.detail?.copy(showSources = false), addingWebsite = false, showPaste = false)
        }
    }

    // -- home -------------------------------------------------------------------

    fun refresh() {
        _state.update { it.copy(homeLoading = true, homeError = null) }
        viewModelScope.launch {
            runCatching { repository.installDefaults() }
            // Addon health: probe, record a strike, and only *pause* an addon the
            // ledger is sure about. Nothing is ever deleted here.
            //
            // The old code removed every addon that missed one 6 s manifest fetch
            // on boot, so a cold radio deleted the viewer's addons every launch —
            // "they keep vanishing, almost like they are being rechecked". A miss
            // now means a strike; three strikes over six hours mean paused; and a
            // paused addon keeps its row and restores in one tap.
            viewModelScope.launch {
                val enabled = repository.addons.value.filter { it.enabled }
                // A launch where a manifest already missed the install deadline is
                // a network problem, not addon rot: never judge on a starved boot.
                val starved = repository.addons.value.any { addon ->
                    addon.manifest.description.contains("Waiting for this addon to answer")
                }
                if (starved || enabled.isEmpty()) return@launch
                val ledger = app.addonHealth
                val results = runCatching { repository.probeAddons() }.getOrDefault(emptyMap())
                val toPause = mutableSetOf<String>()
                for ((url, alive) in results) {
                    ledger.record(url, alive)
                    if (!alive && ledger.shouldPause(url)) toPause += url
                }
                if (toPause.isNotEmpty()) {
                    toPause.forEach { repository.pause(it) }
                    _state.update { it.copy(addons = repository.addons.value, pausedAddons = repository.pausedUrls()) }
                    toast(
                        if (toPause.size == 1) "1 addon paused (not answering) — Restore in Settings"
                        else "${toPause.size} addons paused (not answering) — Restore in Settings"
                    )
                    narrate(ledger.summary())
                }
            }
            shelfPlan = planShelves()
            val first = shelfPlan.take(INITIAL_SHELVES)
            val loaded = first.map { shelf -> async { shelf.copy(items = repository.loadPage(shelf.type, shelf.catalog, shelf.genre, addonBaseUrl = shelf.addonBaseUrl)) } }
                .awaitAll().filter { it.items.isNotEmpty() }
            // Cross-shelf dedupe: a title already on Continue Watching / My
            // List or an earlier shelf is not repeated further down.
            val seen = libraryShelves().flatMap { s -> s.items.map { it.id } }.toMutableSet()
            val deduped = loaded.map { shelf ->
                shelf.copy(items = shelf.items.filter { seen.add(it.id) })
            }.filter { it.items.isNotEmpty() }
            val because = becauseYouWatched(seen)
            val hero = deduped.firstOrNull()?.items.orEmpty().filter { !it.background.isNullOrBlank() }.take(HERO_COUNT)
            _state.update {
                it.copy(
                    homeLoading = false,
                    shelves = libraryShelves() + deduped + listOfNotNull(because),
                    hero = hero,
                    homeError = if (loaded.isEmpty()) "Couldn't reach the catalogue." else null,
                    addons = repository.addons.value,
                    genres = mapOf("movie" to repository.genres("movie"), "series" to repository.genres("series"))
                )
            }
            // The catalogue answered: the launch animation may hand over.
            dev.nova.tv.ui.components.WarmUp.catalogueLoaded()
        }
    }

    /**
     * The endless home: Popular / Featured / New for both types, then every
     * genre for both, interleaved. Only the first few load; the rest load as
     * the viewer scrolls down ([loadMoreShelves]).
     */
    private fun planShelves(): List<Shelf> {
        val year = Calendar.getInstance().get(Calendar.YEAR).toString()
        val base = listOf(
            Shelf("movie:top", "Popular Movies", "movie", "top"),
            Shelf("series:top", "Popular Series", "series", "top"),
            Shelf("movie:imdbRating", "Top Rated Movies", "movie", "imdbRating"),
            Shelf("series:imdbRating", "Top Rated Series", "series", "imdbRating"),
            Shelf("movie:year", "New Movies", "movie", "year", genre = year),
            Shelf("series:year", "New Series", "series", "year", genre = year)
        )
        val movieGenres = repository.genres("movie")
        val seriesGenres = repository.genres("series")
        val genreShelves = (0 until maxOf(movieGenres.size, seriesGenres.size)).flatMap { i ->
            listOfNotNull(
                movieGenres.getOrNull(i)?.let { Shelf("movie:top:$it", "$it Movies", "movie", "top", it) },
                seriesGenres.getOrNull(i)?.let { Shelf("series:top:$it", "$it Series", "series", "top", it) }
            )
        }
        val extraCatalogs = repository.extraCatalogShelves().map { ext ->
            Shelf(
                key = ext.key,
                title = ext.title,
                type = ext.type,
                catalog = ext.catalogId,
                addonBaseUrl = ext.addonBaseUrl
            )
        }
        return base + extraCatalogs + genreShelves
    }

    private fun libraryShelves(): List<Shelf> = buildList {
        val cw = library.continueWatching()
        if (cw.isNotEmpty()) add(
            Shelf(
                key = KEY_CONTINUE, title = "Continue Watching", items = cw.map { it.toMeta() },
                style = ShelfStyle.LANDSCAPE, exhausted = true, progress = cw.associate { it.id to it.fraction }
            )
        )
        val list = library.myList.value
        if (list.isNotEmpty()) add(Shelf(key = KEY_MY_LIST, title = "My List", items = list.map { it.toMeta() }, exhausted = true))
    }

    /**
     * "Because you watched": same-type top titles the viewer has not started,
     * seeded by their most recent Continue Watching entry. Null when there is
     * no watch history or nothing new to show.
     */
    private suspend fun becauseYouWatched(seen: MutableSet<String>): Shelf? {
        val recent = library.continueWatching().firstOrNull() ?: return null
        val items = repository.loadPage(recent.type, "top")
            .filter { seen.add(it.id) }
            .take(18)
        if (items.isEmpty()) return null
        return Shelf(
            key = "because", title = "Because you watched", type = recent.type,
            catalog = "top", items = items, exhausted = true
        )
    }

    /** Long-press removal from Continue Watching (both flavours' cards). */
    fun removeFromContinueWatching(id: String) {
        library.removeProgress(id)
        refreshLibraryShelves()
        toast("Removed from Continue Watching")
    }

    private fun refreshLibraryShelves() {
        _state.update { s ->
            s.copy(
                shelves = libraryShelves() + s.shelves.filterNot { it.key == KEY_CONTINUE || it.key == KEY_MY_LIST },
                myList = library.myList.value.map { it.toMeta() }
            )
        }
    }

    /** Focus reached the last loaded rows: add the next few. */
    fun loadMoreShelves() {
        val s = _state.value
        if (s.homeLoading || shelfJobs.containsKey(KEY_MORE)) return
        val loadedKeys = s.shelves.map { it.key }.toSet()
        val next = shelfPlan.filter { it.key !in loadedKeys }.take(MORE_SHELVES)
        if (next.isEmpty()) return
        shelfJobs[KEY_MORE] = viewModelScope.launch {
            val loaded = next.map { shelf -> async { shelf.copy(items = repository.loadPage(shelf.type, shelf.catalog, shelf.genre, addonBaseUrl = shelf.addonBaseUrl)) } }
                .awaitAll()
            // Empty genre rows are dropped from the plan, not shown.
            shelfPlan = shelfPlan.filterNot { p -> loaded.any { it.key == p.key && it.items.isEmpty() } }
            _state.update { st ->
                val seen = st.shelves.flatMap { s -> s.items.map { it.id } }.toMutableSet()
                val fresh = loaded.map { sh ->
                    sh.copy(items = sh.items.filter { seen.add(it.id) })
                }.filter { it.items.isNotEmpty() }
                st.copy(shelves = st.shelves + fresh)
            }
            shelfJobs.remove(KEY_MORE)
        }
    }

    /** Focus reached the end of a row: fetch its next page. */
    fun loadMoreInShelf(key: String) {
        val shelf = (_state.value.shelves + _state.value.dualShelves).firstOrNull { it.key == key } ?: return
        if (shelf.exhausted || shelf.loading || shelfJobs.containsKey(key)) return
        updateShelf(key) { it.copy(loading = true) }
        if (shelf.international) {
            shelfJobs[key] = viewModelScope.launch {
                val (found, cursor, end) = loadInternational(shelf, shelf.cursor, DUAL_MORE)
                updateShelf(key) { current ->
                    val fresh = found.filter { p -> current.items.none { it.id == p.id } }
                    current.copy(items = current.items + fresh, loading = false, exhausted = end || fresh.isEmpty(), cursor = cursor)
                }
                shelfJobs.remove(key)
            }
            return
        }
        shelfJobs[key] = viewModelScope.launch {
            val page = repository.loadPage(shelf.type, shelf.catalog, shelf.genre, skip = shelf.items.size, addonBaseUrl = shelf.addonBaseUrl)
            updateShelf(key) { current ->
                val fresh = page.filter { p -> current.items.none { it.id == p.id } }
                current.copy(items = current.items + fresh, loading = false, exhausted = fresh.isEmpty())
            }
            shelfJobs.remove(key)
        }
    }

    private fun updateShelf(key: String, change: (Shelf) -> Shelf) {
        _state.update { s ->
            s.copy(
                shelves = s.shelves.map { if (it.key == key) change(it) else it },
                dualShelves = s.dualShelves.map { if (it.key == key) change(it) else it }
            )
        }
    }

    // -- dual audio ---------------------------------------------------------------

    /**
     * Dual Audio: titles made outside the English-speaking world, where
     * releases often carry the original track plus an English dub. Rows are the
     * normal catalogues filtered by [DualAudio.isInternational]; the source
     * engine then ranks streams that carry English plus another language first.
     */
    fun loadDualAudio() {
        if (_state.value.dualLoading) return
        _state.update { it.copy(dualLoading = true) }
        viewModelScope.launch {
            if (repository.addons.value.isEmpty()) runCatching { repository.installDefaults() }
            dualPlan = buildList {
                add(Shelf("dual:movie:top", "World Cinema", "movie", "top", international = true))
                add(Shelf("dual:series:top", "International Series", "series", "top", international = true))
                add(Shelf("dual:movie:imdbRating", "Acclaimed Abroad", "movie", "imdbRating", international = true))
                add(Shelf("dual:series:imdbRating", "Top Rated International Series", "series", "imdbRating", international = true))
                DUAL_GENRES.forEach { g ->
                    add(Shelf("dual:series:top:$g", "$g · International", "series", "top", g, international = true))
                    add(Shelf("dual:movie:top:$g", "$g · World Cinema", "movie", "top", g, international = true))
                }
            }
            val loaded = loadDualShelves(dualPlan.take(INITIAL_SHELVES))
            _state.update { it.copy(dualShelves = loaded, dualLoading = false) }
        }
    }

    /** Focus reached the last Dual Audio rows: add the next few. */
    fun loadMoreDualShelves() {
        val s = _state.value
        if (s.dualLoading || shelfJobs.containsKey(KEY_MORE_DUAL)) return
        val shown = s.dualShelves.map { it.key }.toSet()
        val next = dualPlan.filter { it.key !in shown && it.key !in dualEmpty }.take(MORE_SHELVES)
        if (next.isEmpty()) return
        shelfJobs[KEY_MORE_DUAL] = viewModelScope.launch {
            val loaded = loadDualShelves(next)
            dualEmpty += next.map { it.key } - loaded.map { it.key }.toSet()
            _state.update { st -> st.copy(dualShelves = st.dualShelves + loaded) }
            shelfJobs.remove(KEY_MORE_DUAL)
        }
    }

    private suspend fun loadDualShelves(plan: List<Shelf>): List<Shelf> = coroutineScope {
        plan.map { shelf ->
            async {
                val (items, cursor, end) = loadInternational(shelf, 0, DUAL_FIRST)
                shelf.copy(items = items, cursor = cursor, exhausted = end)
            }
        }.awaitAll().filter { it.items.isNotEmpty() }
    }

    /** Page a catalogue from [start] until [want] international titles or [DUAL_PAGES] pages. */
    private suspend fun loadInternational(shelf: Shelf, start: Int, want: Int): Triple<List<MetaPreview>, Int, Boolean> {
        val out = LinkedHashMap<String, MetaPreview>()
        var cursor = start
        repeat(DUAL_PAGES) {
            val page = runCatching { repository.loadPage(shelf.type, shelf.catalog, shelf.genre, skip = cursor, addonBaseUrl = shelf.addonBaseUrl) }.getOrDefault(emptyList())
            if (page.isEmpty()) return Triple(out.values.toList(), cursor, true)
            cursor += page.size
            page.filter { DualAudio.isInternational(it) }.forEach { out.putIfAbsent(it.id, it) }
            if (out.size >= want) return Triple(out.values.toList(), cursor, false)
        }
        return Triple(out.values.toList(), cursor, false)
    }

    // -- movies / series --------------------------------------------------------

    fun selectGenre(route: Route, genre: String?) {
        val current = _state.value.browse[route]
        if (current != null && current.genre == genre && current.items.isNotEmpty()) return
        _state.update { it.copy(browse = it.browse + (route to BrowseState(genre = genre))) }
        loadBrowse(route, reset = true)
    }

    fun loadBrowse(route: Route, reset: Boolean = false) {
        val type = if (route == Route.SERIES) "series" else "movie"
        val current = _state.value.browse[route] ?: BrowseState()
        if (!reset && (current.loading || current.exhausted)) return
        val key = "browse:$route"
        if (reset) {
            shelfJobs.remove(key)?.cancel()
        } else if (shelfJobs.containsKey(key)) {
            return
        }
        val skip = if (reset) 0 else current.items.size
        _state.update { it.copy(browse = it.browse + (route to current.copy(loading = true, items = if (reset) emptyList() else current.items))) }
        shelfJobs[key] = viewModelScope.launch {
            if (repository.addons.value.isEmpty()) runCatching { repository.installDefaults() }
            val page = repository.loadPage(type, "top", current.genre, skip)
            _state.update { st ->
                val b = st.browse[route] ?: BrowseState()
                val fresh = page.filter { p -> b.items.none { it.id == p.id } }
                st.copy(
                    browse = st.browse + (route to b.copy(items = b.items + fresh, loading = false, exhausted = fresh.isEmpty())),
                    genres = st.genres + (type to repository.genres(type))
                )
            }
            shelfJobs.remove(key)
        }
    }

    // -- detail -------------------------------------------------------------------

    fun openTitle(title: MetaPreview) {
        val mySession = titleSessionId.incrementAndGet()
        resolveJob?.cancel()
        fallbackJob?.cancel()
        backgroundFillJob?.cancel()
        meshJob?.cancel()
        fountainJob?.cancel()
        autoPlayJob?.cancel()
        metaJob?.cancel()
        subtitlePreloadJob?.cancel()
        playFirstResolveActive = false
        legacyFallbackUsed = false
        preloadedSubtitles = emptyList()
        preloadedSubtitleId = ""
        PlayFirstMetrics.onDetailOpen(settings.settings.value.playFirst)
        // Catalogue-search hits from the user's own websites are playable
        // streams, not catalogue metas: play them directly.
        if (title.id.startsWith("website:")) {
            val stream = websiteSearchStreams[title.id]
            if (stream?.url != null) {
                _state.update {
                    it.copy(
                        playback = PlaybackRequest(
                            title = title.name,
                            meta = MetaPreview(id = "website", name = title.name),
                            season = 0, episode = 0,
                            streams = listOf(stream),
                            startIndex = 0,
                            startPositionMs = 0L
                        ),
                        playerPanel = null,
                        upNext = null
                    )
                }
                chrome.clear()
                chrome.onUserActive()
            }
            return
        }
        val resume = library.progress.value.firstOrNull { it.id == title.id }
        val season = if (title.isSeries) resume?.season?.takeIf { it > 0 } ?: 1 else 0
        val episode = if (title.isSeries) resume?.episode?.takeIf { it > 0 } ?: 1 else 0
        _state.update {
            it.copy(
                // Clear any previous title's playback immediately so switching
                // titles can never flash or carry over the old video/streams.
                playback = null,
                playerPanel = null,
                upNext = null,
                detail = DetailState(
                    meta = title, season = season, episode = episode,
                    // §52: seed server rows synchronously from local
                    // state (linked directs READY, natives LISTED,
                    // saved pages) — visible on the first frame, before
                    // any network producer answers.
                    sources = engine.seedSnapshot(
                        TitleRequest(
                            title, season, episode, autoImportNative = true,
                            playFirst = settings.settings.value.playFirst
                        )
                    ),
                    inList = library.inList(title.id),
                    fromDualAudio = it.route == Route.DUAL_AUDIO,
                    resume = resume?.takeIf { r -> !r.finished && r.season == season && r.episode == episode }
                ),
                restoreFocusId = title.id
            )
        }
        var movedToRealEpisode = false
        metaJob = viewModelScope.launch {
            val full = repository.loadMeta(title.type, title.id) ?: return@launch
            if (titleSessionId.get() != mySession) return@launch
            val merged = title.mergedWith(full)
            _state.update { s ->
                val d = s.detail ?: return@update s
                if (d.meta.id != title.id || titleSessionId.get() != mySession) return@update s
                // A series with a known list starts on its first real episode.
                val firstSeason = full.seasons.firstOrNull { it > 0 } ?: d.season
                val keep = full.videos.any { it.season == d.season && it.episode == d.episode }
                val season = if (keep) d.season else firstSeason
                val episode = if (keep) d.episode else (full.episodes(firstSeason).firstOrNull()?.episode ?: 1)
                // §51: re-resolve when the move changed episode OR when
                // fuller metadata improved the identity (TMDB id/year
                // appeared) — without it, a no-TMDB preview permanently
                // skipped the ID-addressed servers for the whole visit.
                val provisional = d.copy(full = full, season = season, episode = episode)
                val fpBefore = CatalogueIdentity.from(d.title, d.season, d.episode).fingerprint
                val fpAfter = CatalogueIdentity.from(
                    provisional.title, season, episode
                ).fingerprint
                movedToRealEpisode = season != d.season || episode != d.episode ||
                    fpBefore != fpAfter
                s.copy(detail = provisional.copy(resolvedIdentityFingerprint = fpAfter))
            }
            if (movedToRealEpisode && titleSessionId.get() == mySession) resolve()
        }
        // §53 preload (hybrid doc's PreloadEngine, Nova-adapted):
        // subtitles + artwork warm behind the first frame. Nothing here
        // blocks Play — play() falls back to loading subtitles itself,
        // and artwork preload is fire-and-forget through Coil.
        val preloadId = DetailState(meta = title, season = season, episode = episode).streamId
        subtitlePreloadJob = viewModelScope.launch {
            val subs = runCatching { repository.loadSubtitles(title.type, preloadId) }
                .getOrDefault(emptyList())
            if (subs.isNotEmpty() && titleSessionId.get() == mySession && _state.value.detail?.meta?.id == title.id) {
                preloadedSubtitles = subs
                preloadedSubtitleId = preloadId
            }
        }
        runCatching {
            val loader = coil.ImageLoader(app)
            listOf(title.poster, title.background).forEach { url ->
                if (!url.isNullOrBlank()) {
                    loader.enqueue(
                        coil.request.ImageRequest.Builder(app).data(url).build()
                    )
                }
            }
        }
        resolve()
    }

    /**
     * Play straight from a card: open the title, then start the best source
     * the moment one is ranked. Leaving the page cancels the wait.
     */
    fun openAndPlay(title: MetaPreview) {
        openTitle(title)
        autoPlayJob?.cancel()
        autoPlayJob = viewModelScope.launch {
            val playFirst = settings.settings.value.playFirst
            val waitMs = if (playFirst) PLAY_FIRST_AUTOPLAY_WAIT_MS else NEXT_WAIT_MS
            val ready = withTimeoutOrNull(waitMs) {
                state.first { s ->
                    val d = s.detail
                    d == null || d.meta.id != title.id || s.playback != null ||
                        (playFirst && d.sources.streams.isNotEmpty()) ||
                        (d.sources.streams.isNotEmpty() && (d.sources.probes.isNotEmpty() || d.sources.done)) || d.sources.done
                }
            }
            val s = _state.value
            val d = s.detail
            if (d == null || d.meta.id != title.id || s.playback != null) return@launch
            when {
                d.sources.streams.isNotEmpty() -> play(0)
                ready != null -> toast("No source found yet")
                else -> Unit // still searching: the page's Play button takes over
            }
        }
    }

    fun selectEpisode(season: Int, episode: Int) {
        val d = _state.value.detail ?: return
        if (!d.isSeries || (d.season == season && d.episode == episode)) return
        val resume = library.progressFor(d.meta.id, season, episode)?.takeIf { !it.finished }
        // New episode = fresh metrics via CAS and a fresh legacy-fallback
        // budget; never inherit episode 1's timestamps or exhausted fallback.
        resolveJob?.cancel()
        fallbackJob?.cancel()
        backgroundFillJob?.cancel()
        meshJob?.cancel()
        fountainJob?.cancel()
        failureFillJob?.cancel()
        failureFillToken = null
        legacyEscalationJob = null
        legacyEscalationToken = null
        firstFrameToken = null
        playFirstResolveActive = false
        legacyFallbackUsed = false
        PlayFirstMetrics.onDetailOpen(settings.settings.value.playFirst)
        _state.update { it.copy(detail = d.copy(season = season, episode = episode, resume = resume, sources = SourceSnapshot(), resolving = true)) }
        resolve()
    }

    fun selectSeason(season: Int) {
        val d = _state.value.detail ?: return
        val first = d.title.episodes(season).firstOrNull()?.episode ?: 1
        selectEpisode(season, first)
    }

    /**
     * Start (or restart) the source engine for whatever the detail shows.
     *
     * Main path is the play-first lane ([PlayFirstConfig]): one capped lane,
     * no pre-play probing, cancelled on play. The legacy multi-engine sweep
     * stays as an automatic fallback (no candidate in time) and as the explicit
     * path for deep sweeps / manual Title-finder runs.
     */
    private fun resolve(
        forceTitle: Boolean = false,
        refreshNative: Boolean = false,
        serverDepth: ServerDepth = ServerDepth.FAST,
        playFirstOverride: Boolean? = null
    ) {
        val d = _state.value.detail ?: return
        resolveJob?.cancel()
        fallbackJob?.cancel()
        backgroundFillJob?.cancel()
        meshJob?.cancel()
        fountainJob?.cancel()
        val st = _state.value
        val usePlayFirst = playFirstOverride ?: (
            st.playFirst && !forceTitle && !refreshNative && serverDepth != ServerDepth.DEEP
            )
        playFirstResolveActive = usePlayFirst
        PlayFirstMetrics.onResolveStart(usePlayFirst)
        val dual = st.preferEnglishAudio && (st.route == Route.DUAL_AUDIO || DualAudio.isInternational(d.title))
        val request = TitleRequest(
            d.title, d.season, d.episode, if (forceTitle) st.finders + FinderKind.TITLE else st.finders,
            preferDualAudio = dual, preferredQuality = st.preferredQuality,
            autoImportNative = true, refreshNative = refreshNative,
            serverDepth = serverDepth,
            forceServerRetry = refreshNative || serverDepth == ServerDepth.DEEP,
            playFirst = usePlayFirst,
            englishOnly = st.englishOnly
        )
        val id = d.streamId
        AssistantMemory.record("RESOLVE", "Source sweep started for ${d.title.name}.")
        DiagTrace.log("OPEN", "title=" + d.title.name + " tmdb=" + request.identity.tmdbId + " S" + d.season + "E" + d.episode + " streamId=" + d.streamId + " autoImportNative=" + request.autoImportNative + " refresh=" + request.refreshNative + " depth=" + request.serverDepth + " forceRetry=" + request.forceServerRetry + " finders=" + request.finders + " playFirst=" + usePlayFirst)
        _state.update { s ->
            s.copy(
                detail = s.detail?.copy(
                    sources = SourceSnapshot(),
                    resolving = true,
                    resolvedIdentityFingerprint = CatalogueIdentity.from(
                        d.title, d.season, d.episode
                    ).fingerprint
                )
            )
        }
        val mySession = titleSessionId.get()
        resolveJob = viewModelScope.launch {
            engine.resolve(request).collect { snap ->
                if (usePlayFirst && snap.streams.isNotEmpty()) {
                    fallbackJob?.cancel()
                    PlayFirstMetrics.onFirstCandidate(snap.streams.size.coerceAtMost(PlayFirstConfig.MAX_CANDIDATES))
                    // Idle time is free verification time: prove the top
                    // candidates down to a media segment while the viewer is
                    // still on the detail screen, instead of discovering a
                    // malformed container after the tap.
                    startIdlePreverify(id, mySession, request, snap.streams)
                }
                _state.update { s ->
                    val cur = s.detail ?: return@update s
                    if (titleSessionId.get() != mySession || cur.streamId != id) return@update s
                    s.copy(detail = cur.copy(sources = snap, resolving = !snap.done))
                }
                if (titleSessionId.get() == mySession && snap.installed.isNotEmpty()) {
                    DiagTrace.log("RESOLVE", "addon streams installed=" + snap.installed.size)
                    _state.update { it.copy(addons = repository.addons.value) }
                }
                if (titleSessionId.get() == mySession && snap.done && snap.streams.isEmpty()) {
                    val curDetail = _state.value.detail
                    if (usePlayFirst) {
                        triggerLegacyFallback(id, mySession)
                    } else if (curDetail != null && curDetail.streamId == id && !curDetail.aiFallbackLoading && curDetail.aiFallbackSuggestions.isEmpty()) {
                        triggerAiZeroSourceFallback(curDetail, request, mySession)
                    }
                }
            }
        }
        // Source mesh: its own producer, own budget, own result. It runs even
        // when play-first is off, and play-first never reads it — the only
        // thing that happens is that its finds appear as extra rows if the
        // viewer is still on the detail screen when they land.
        startMeshProducer(id, mySession, request)
        startFountain(id, mySession, request)
        if (usePlayFirst && !legacyFallbackUsed) {
            fallbackJob = viewModelScope.launch {
                delay(PlayFirstConfig.FALLBACK_AFTER_MS)
                val cur = _state.value
                if (titleSessionId.get() != mySession || cur.playback != null) return@launch
                val detail = cur.detail ?: return@launch
                if (detail.streamId != id || detail.sources.streams.isNotEmpty()) return@launch
                triggerLegacyFallback(id, mySession)
            }
        }
    }

    /**
     * Idle verifier launcher. Independent of every other producer: it does not
     * touch the lane, the fill or the player, it only reports what it saw, and
     * the play tap cancels it along with the rest of the speculation.
     */
    private fun startIdlePreverify(
        streamId: String,
        session: Long,
        request: TitleRequest,
        streams: List<dev.nova.tv.data.model.Stream>
    ) {
        if (!settings.settings.value.playFirst) return
        if (_state.value.playback != null) return
        // Once per candidate growth, at most twice per detail session: the
        // verifier is a producer, not a poller.
        if (preverifySession == session && preverifyRuns >= 2) return
        if (streams.isEmpty()) return
        if (_state.value.playback != null) return
        if (preverifyJob?.isActive == true) return
        preverifySession = session
        preverifyRuns += 1
        val identity = request.identity
        preverifyJob?.cancel()
        preverifyJob = viewModelScope.launch(Dispatchers.IO) {
            val verdicts = runCatching { engine.preverifyTopCandidates(identity, streams) }
                .getOrDefault(emptyList())
            if (verdicts.isEmpty()) return@launch
            if (titleSessionId.get() != session) return@launch
            if (_state.value.playback != null) return@launch
            withContext(Dispatchers.Main) { applyPreverifyVerdicts(streamId, verdicts) }
        }
    }

    /**
     * Runs the mesh for this title and appends whatever it found as additional
     * rows. It is deliberately the least privileged producer in the file: no
     * other job waits on it, it cannot clear or reorder a row, it stops the
     * moment playback starts, and a title session change cancels it outright.
     */
    private fun startMeshProducer(streamId: String, session: Long, request: dev.nova.tv.finder.TitleRequest) {
        meshJob?.cancel()
        if (!_state.value.meshEnabled) return
        meshJob = viewModelScope.launch {
            val started = System.currentTimeMillis()
            val reservoir = runCatching { app.mesh.run(request) }.getOrNull() ?: return@launch
            val candidates = reservoir.snapshot()
            if (candidates.isEmpty()) {
                DiagTrace.log("MESH", "no candidates title=" + request.meta.name + " explain=" + app.mesh.explain())
                return@launch
            }
            var appended = 0
            _state.update { s ->
                val cur = s.detail ?: return@update s
                if (titleSessionId.get() != session || cur.streamId != streamId) return@update s
                // Appending is safe during playback: rows go to the END of the
                // list, so no index the player holds moves. A mesh find while
                // the viewer watches is exactly what failover depth needs.
                val existing = cur.sources.streams.mapNotNull { it.url }.toSet()
                val seen = HashSet<String>()
                val titleName = cur.title.name
                val englishOnly = s.englishOnly
                val additions = candidates
                    .filter {
                        dev.nova.tv.finder.LanguageFilter.accepts(
                            name = it.label, title = it.qualityHint, description = null,
                            titleName = titleName, englishOnly = englishOnly
                        )
                    }
                    .filter { it.url !in existing && seen.add(dev.nova.tv.finder.mesh.Reservoir.canonical(it.url)) }
                    .take(MESH_MAX_ROWS)
                    .map { c ->
                        dev.nova.tv.data.model.Stream(
                            url = c.url,
                            name = c.label,
                            title = c.label + if (c.qualityHint.isBlank()) "" else " · " + c.qualityHint,
                            description = "mesh " + c.system.slug,
                            sourceName = "mesh:" + c.system.slug
                        )
                    }
                if (additions.isEmpty()) return@update s
                appended = additions.size
                s.copy(detail = cur.copy(sources = cur.sources.copy(streams = cur.sources.streams + additions)))
            }
            DiagTrace.log(
                "MESH",
                "merged rows=" + appended + " families=" + reservoir.familyCount() +
                    " elapsedMs=" + (System.currentTimeMillis() - started) +
                    " explain=" + app.mesh.explain()
            )
        }
    }

    /**
     * The fountain gear (`nova-source-fountain.md`), started as its own job.
     *
     * It pours waves of cheap checks over the native fleet and the dynamic pool
     * and appends what it finds. It is not a replacement for the play-first
     * lane: play-first still publishes the instant bench, and if it wins the
     * race the fountain simply keeps pouring into rows nobody has to read. The
     * inverse is also true — the fountain never waits on play-first, never reads
     * its metrics, and cannot be cancelled by its deadline.
     *
     * The play tap drops the gate to [FountainPhase.BUFFERING] instead of
     * cancelling, which is the whole point: inflow continues while failover
     * depth starts to matter. Phase changes are the only coupling, and they are
     * one-way notifications from playback to this gear.
     */
    private fun startFountain(streamId: String, session: Long, request: dev.nova.tv.finder.TitleRequest) {
        fountainJob?.cancel()
        if (!_state.value.fountainEnabled) return
        val identity = request.identity
        val orch = app.sourceOrchestrator
        val spouts = listOf(
            dev.nova.tv.finder.fountain.NativeFountainSpout(app.library, orch, engine, request, identity),
            dev.nova.tv.finder.fountain.PoolFountainSpout(orch, engine, request, identity)
        )
        val gear = dev.nova.tv.finder.fountain.SourceFountain(spouts)
        fountain = gear
        val seed = _state.value.detail?.sources?.streams?.toList().orEmpty()
        fountainJob = viewModelScope.launch(Dispatchers.IO) {
            DiagTrace.log(
                "FOUNTAIN",
                "start title=" + request.meta.name + " seed=" + seed.size + " spouts=" + spouts.size
            )
            val result = runCatching {
                gear.pour(request, identity, initial = seed) { batch ->
                    if (titleSessionId.get() != session) return@pour
                    if (batch.streams.isEmpty()) return@pour
                    val curved = applyFountainBatch(streamId, batch)
                    if (curved > 0 && batch.enough) {
                        DiagTrace.log(
                            "FOUNTAIN",
                            "enough rows=" + curved + " families=" + batch.families +
                                " " + batch.stats.line
                        )
                    }
                }
            }.getOrNull() ?: return@launch
            DiagTrace.log(
                "FOUNTAIN",
                "done rows=" + result.streams.size + " families=" + result.families +
                    " waves=" + result.waves + " " + result.stats.line + " elapsedMs=" + result.elapsedMs
            )
        }
    }

    /** Appends a fountain batch as extra rows; never reorders, never removes. */
    private fun applyFountainBatch(
        streamId: String,
        batch: dev.nova.tv.finder.fountain.PouredBatch
    ): Int {
        var added = 0
        _state.update { s ->
            val cur = s.detail ?: return@update s
            if (cur.streamId != streamId) return@update s
            val existing = cur.sources.streams.mapNotNull { it.url }.toHashSet()
            val englishOnly = _state.value.englishOnly
            val titleName = cur.title.name
            val fresh = batch.streams.filter { it.url != null && existing.add(it.url) }
                .filter {
                    dev.nova.tv.finder.LanguageFilter.accepts(
                        name = it.name, title = it.title, description = it.description,
                        titleName = titleName, englishOnly = englishOnly
                    )
                }
            if (fresh.isEmpty()) return@update s
            added = fresh.size
            s.copy(detail = cur.copy(sources = cur.sources.copy(streams = cur.sources.streams + fresh)))
        }
        return added
    }

    /** Playback tells the gear which phase it is in; the gear decides what that means. */
    private fun setFountainPhase(phase: dev.nova.tv.finder.fountain.FountainPhase) {
        val gear = fountain ?: return
        viewModelScope.launch { runCatching { gear.setPhase(phase) } }
    }

    /**
     * Order the detail rows by what the idle verifier actually saw: proven
     * candidates first (stable), unproven middle, disproven last. Rows are never
     * dropped — the viewer may still pick one — and this only runs while there
     * is no playback, so no index the player holds can shift under it.
     */
    private fun applyPreverifyVerdicts(
        streamId: String,
        verdicts: List<dev.nova.tv.finder.SourceEngine.PreverifyVerdict>
    ) {
        val verified = verdicts.filter { it.verified }.map { it.url }.toSet()
        val dead = verdicts.filter { !it.verified && it.reason.isNotEmpty() && it.reason != "inconclusive" }
            .map { it.url }.toSet()
        if (verified.isEmpty() && dead.isEmpty()) return
        _state.update { s ->
            val cur = s.detail ?: return@update s
            if (cur.streamId != streamId) return@update s
            val rows = cur.sources.streams
            val head = rows.filter { it.url in verified }
            val middle = rows.filter { it.url !in verified && it.url !in dead }
            val tail = rows.filter { it.url in dead }
            if (head.size + middle.size + tail.size != rows.size) return@update s
            if (rows == head + middle + tail) return@update s
            DiagTrace.log(
                "PLAYFIRST",
                "idle preverify reorder verified=" + head.size + " unproven=" + middle.size + " dead=" + tail.size
            )
            s.copy(detail = cur.copy(sources = cur.sources.copy(streams = head + middle + tail)))
        }
    }

    /** Old multi-engine sweep, kept as the play-first fallback. */
    private fun triggerLegacyFallback(streamId: String, session: Long) {
        if (legacyFallbackUsed || titleSessionId.get() != session) return
        val cur = _state.value.detail
        if (cur == null || cur.streamId != streamId || cur.sources.streams.isNotEmpty()) return
        legacyFallbackUsed = true
        fallbackJob?.cancel()
        DiagTrace.log("PLAYFIRST", "fallback to legacy sweep title=" + streamId)
        // Launch so the current play-first collect can finish cleanly before
        // resolveJob is replaced by the legacy sweep.
        viewModelScope.launch { resolve(playFirstOverride = false) }
    }

    /**
     * Zero-source AI recovery: asks the Supabase `nova-sources` backend to check cached
     * title winners and probe the 126+ reserve pool in parallel, installs verified server(s)
     * into [DynamicServerPoolEngine], and prompts the user to play on the new source.
     */
    fun triggerAiZeroSourceFallback(
        d: DetailState? = _state.value.detail,
        request: TitleRequest? = null,
        sessionId: Long = titleSessionId.get()
    ) {
        val target = d ?: return
        val id = target.streamId
        val reqIdentity = request?.identity ?: CatalogueIdentity.from(target.title, target.season, target.episode)
        val tmdbId = reqIdentity.tmdbId ?: 0L
        val mediaType = when {
            target.title.genres.any { it.equals("Anime", ignoreCase = true) || it.equals("Animation", ignoreCase = true) } && target.isSeries -> "anime"
            target.isSeries -> "series"
            else -> "movie"
        }
        val triedIds = target.sources.entries.map { it.refId }.distinct()
        _state.update { s ->
            val cur = s.detail ?: return@update s
            if (cur.streamId != id) return@update s
            s.copy(detail = cur.copy(aiFallbackLoading = true, aiFallbackMessage = "No sources yet — AI is probing backup pool…"))
        }
        viewModelScope.launch(Dispatchers.IO) {
            val res = supabaseSources.probeZeroSourceFallback(
                dev.nova.tv.finder.engines.SupabaseSourcesClient.FallbackProbeRequest(
                    titleKey = id,
                    mediaType = mediaType,
                    tmdbId = tmdbId,
                    title = target.title.name,
                    originalTitle = target.title.name,
                    season = target.season,
                    episode = target.episode,
                    triedServerIds = triedIds
                )
            )
            // Session dedupe: the backend suggested VidSrc.me three times in
            // one run (once with a WCO search page that has no extractor at
            // all). One suggestion per title + server id per session, and only
            // for servers that actually produced a playable route.
            val seenSuggestionIds = aiSuggestedIds.getOrPut(id) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
            val suggestions = res.found
                .filter { srv -> seenSuggestionIds.add(srv.id) }
                .mapNotNull { srv ->
                    resolveAiSuggestion(srv, reqIdentity, mediaType)?.let { srv to it }
                }
            if (res.found.size > suggestions.size) {
                DiagTrace.log(
                    "SUPABASE_AI",
                    "dedupe found=${res.found.size} kept=${suggestions.size} sessionSeen=${seenSuggestionIds.size}"
                )
            }
            suggestions.forEach { (_, playback) ->
                playback.dynamicRecord?.let { app.sourceOrchestrator.dynamicPool.installActive(it) }
            }
            val fallbackMessage = when {
                suggestions.isNotEmpty() ->
                    "AI found ${suggestions.size} playable backup server(s). Tap to play."
                res.found.isNotEmpty() -> "No playable title routes in the AI backup results."
                else -> res.suggestion.ifBlank { "No extra backup servers responded for this title." }
            }
            _state.update { s ->
                val cur = s.detail ?: return@update s
                if (titleSessionId.get() != sessionId || cur.streamId != id) return@update s
                s.copy(
                    detail = cur.copy(
                        aiFallbackLoading = false,
                        aiFallbackSuggestions = suggestions.map { it.first },
                        aiFallbackMessage = fallbackMessage
                    )
                )
            }
            if (suggestions.isNotEmpty()) {
                narrate("AI found playable backup server: ${suggestions.first().first.name}")
                toast("Backup found: ${suggestions.first().first.name} — tap to play")
            }
        }
    }

    private fun resolveAiSuggestion(
        server: dev.nova.tv.finder.engines.SupabaseSourcesClient.FallbackServer,
        identity: CatalogueIdentity,
        mediaType: String
    ): AiFallbackPlayback.Resolved? = AiFallbackPlayback.resolve(
        server = server,
        identity = identity,
        mediaType = mediaType,
        audio = server.audio ?: "sub",
        extraProviders = app.sourceOrchestrator.dynamicPool.allRecords()
            .filterNot { app.sourceOrchestrator.dynamicPool.isRemoved(it.id) }
            .map { it.toNativeProvider() }
    )

    /** Resolves & plays a backup server surfaced by the Supabase AI zero-source fallback. */
    fun playAiSuggestion(server: dev.nova.tv.finder.engines.SupabaseSourcesClient.FallbackServer) {
        val d = _state.value.detail ?: return
        val identity = CatalogueIdentity.from(d.title, d.season, d.episode)
        val mediaType = when {
            d.title.genres.any { it.equals("Anime", ignoreCase = true) || it.equals("Animation", ignoreCase = true) } && d.isSeries -> "anime"
            d.isSeries -> "series"
            else -> "movie"
        }
        val playback = resolveAiSuggestion(server, identity, mediaType) ?: run {
            toast("${server.name} has no playable title route. Try another backup server.")
            return
        }
        playback.dynamicRecord?.let { app.sourceOrchestrator.dynamicPool.installActive(it) }
        val label = d.title.name + if (d.isSeries) "  ·  S${d.season} E${d.episode}" else ""
        val req = PlaybackRequest(
            title = label,
            meta = d.title,
            season = d.season,
            episode = d.episode,
            streams = listOf(playback.stream),
            startIndex = 0
        )
        DiagTrace.log("SUPABASE_AI", "play suggestion id=${server.id} url=${playback.targetUrl}")
        viewModelScope.launch {
            val (media, webFallback) = withContext(Dispatchers.IO) {
                val resolved = if (playback.stream.isNativeServerEntry) {
                    app.serverPlaybackEngine.resolve(playback.stream)
                } else {
                    playback.stream
                }
                val canUseWebFallback = resolved == null && playback.webFallback
                supabaseSources.reportOutcome(
                    serverId = server.id,
                    titleKey = d.streamId,
                    ok = resolved != null || canUseWebFallback,
                    latencyMs = server.latencyMs.toLong(),
                    streamUrl = resolved?.url ?: playback.targetUrl,
                    quality = server.quality,
                    audio = server.audio
                )
                resolved to canUseWebFallback
            }
            when {
                media != null -> _state.update { it.copy(playback = req.copy(streams = listOf(media))) }
                webFallback -> dev.nova.tv.player.embed.EmbedFallbackActivity.launch(
                    context = app,
                    embedUrl = playback.targetUrl,
                    title = label,
                    serverName = server.name
                )
                else -> toast("${server.name} did not provide playable media for this title.")
            }
        }
    }

    /** Re-check every callable server AND refresh/discover direct-server repos (no addons, no torrents). */
    fun sweepServers() {
        AssistantMemory.record("RESOLVE", "Manual server sweep + direct-server repo refresh requested.")
        refreshDirectRegistries()
        resolve(refreshNative = true, serverDepth = ServerDepth.DEEP)
    }

    /** Registers and syncs an HTTPS direct-server manifest (`manifest.json` / `repo.json` / `plugins.json`). */
    fun addDirectRegistry(rawUrl: String) {
        val url = rawUrl.trim()
        val added = app.sourceOrchestrator.registries.addRegistry(url)
        if (added == null) {
            toast("Use a public HTTPS direct-server manifest URL (no addons/torrents).")
            return
        }
        toast("Syncing ${added.label}…")
        viewModelScope.launch(Dispatchers.IO) {
            val res = app.sourceOrchestrator.registries.syncOne(added.id)
            _state.update {
                it.copy(
                    directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                    poolSize = app.sourceOrchestrator.pool.size
                )
            }
            if (res.ok) {
                narrate("Added ${added.label}: ${res.parsedCount} entries (+${res.addedCount} new, pool ${app.sourceOrchestrator.pool.size})")
                toast("Synced ${res.parsedCount} entries from ${added.label}")
            } else {
                toast("Sync failed: ${res.error.take(60)}")
            }
        }
    }

    fun removeDirectRegistry(id: String) {
        app.sourceOrchestrator.registries.removeRegistry(id)
        _state.update {
            it.copy(
                directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                poolSize = app.sourceOrchestrator.pool.size
            )
        }
    }

    private var poolSweepJob: Job? = null

    /** Discovers direct-server provider repos on GitHub and syncs all enabled repos. */
    fun refreshDirectRegistries() {
        viewModelScope.launch(Dispatchers.IO) {
            val summary = runCatching { app.sourceOrchestrator.registries.refreshAndDiscover() }.getOrNull()
            val sz = app.sourceOrchestrator.pool.size
            _state.update {
                it.copy(
                    directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                    poolSize = sz,
                    poolProbeReport = if (it.poolProbeReport.probed == 0 && !it.poolProbeReport.running)
                        it.poolProbeReport.copy(total = sz) else it.poolProbeReport
                )
            }
            if (summary != null) {
                val msg = "Synced ${summary.reposSynced} direct repos" +
                    (if (summary.reposDiscovered > 0) " (+${summary.reposDiscovered} new)" else "") +
                    " · +${summary.newlyAdded} servers (pool ${summary.poolTotal})"
                narrate(msg)
                toast(msg)
            }
        }
    }

    /**
     * Sweeps 100% of the direct server pool (all 800+ entries, zero 60-cap)
     * in parallel across PoolFastReachEngine (32x) -> PoolDeepProbeEngine (12x)
     * -> PoolSweepCoordinator, updating ProviderHealthEngine + ServerPoolEngine
     * and publishing honest proven counts.
     */
    fun probeEntirePool() {
        val sweeper = app.sourceOrchestrator.poolSweeper ?: return
        if (poolSweepJob?.isActive == true) return
        val total = app.sourceOrchestrator.pool.size
        if (total == 0) {
            toast("Pool is empty — refresh direct repos first.")
            return
        }
        toast("Probing all $total pool entries in parallel…")
        narrate("Starting full parallel pool sweep across $total entries.")
        poolSweepJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val report = sweeper.sweepAll { progress ->
                    _state.update { it.copy(poolSize = app.sourceOrchestrator.pool.size, poolProbeReport = progress) }
                }
                _state.update { it.copy(poolSize = app.sourceOrchestrator.pool.size, poolProbeReport = report) }
                narrate(report.summaryLine)
                toast(report.summaryLine)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                narrate("Pool sweep stopped.")
                throw ce
            } catch (e: Exception) {
                val msg = "Pool probe failed: ${e.message?.take(80) ?: e.javaClass.simpleName}"
                narrate(msg)
                toast(msg)
            }
        }
    }

    fun cancelPoolProbe() {
        poolSweepJob?.cancel()
        poolSweepJob = null
    }

    fun toggleSourcesSheet() {
        _state.update { s -> s.copy(detail = s.detail?.let { it.copy(showSources = !it.showSources) }) }
    }

    fun toggleMyList() {
        val d = _state.value.detail ?: return
        val now = library.toggleList(d.title)
        _state.update { it.copy(detail = d.copy(inList = now)) }
        refreshLibraryShelves()
        toast(if (now) "Added to My List" else "Removed from My List")
    }

    /** One live activity line into the Sources Activity log (see FinderNarrator). */
    // -- assistant Q&A ---------------------------------------------------------
    // The assistant reads everything the app does (AssistantMemory) plus the
    // live board, and answers locally. Switching engines behind these three
    // functions later is a drop-in: the UI only sees state.

    private fun assistantContext(): AssistantContext {
        val s = _state.value
        val d = s.detail
        val sources = d?.sources?.streams.orEmpty()
        return AssistantContext(
            events = AssistantMemory.snapshot(),
            titleName = d?.title?.name.orEmpty(),
            titleOverview = d?.title?.description.orEmpty(),
            titleYear = d?.title?.releaseInfo.orEmpty(),
            isSeries = d?.isSeries ?: false,
            serverCount = sources.count { it.isWebsiteServer },
            addonCount = sources.count { !it.isWebsiteServer },
            resolving = d?.resolving ?: false,
            websitesSaved = s.websites.size + s.builtinWebsites.size,
            lastCrash = s.crashes.firstOrNull()?.let { crash ->
                "${crash.summary} at ${CrashLog.timeLabel(crash.atMs)}"
            }.orEmpty(),
            embedServersOffered = s.embedServers.size,
            nativeProvidersOffered = s.nativeProviders.size
        )
    }

    /** Reload persisted crash reports (startup + when Sources opens). */
    fun refreshCrashes() {
        viewModelScope.launch(Dispatchers.IO) {
            val reports = CrashLog.reports()
            val seenAt = diagPrefs.getLong("crash_seen_at", 0L)
            val unseen = reports.firstOrNull()?.let { it.atMs > seenAt } == true
            _state.update { it.copy(crashes = reports, crashBanner = unseen) }
            _state.update { it.copy(traceLines = DiagTrace.lines()) }
        }
    }

    /** Acknowledge the crash banner until the NEXT crash happens. */
    fun dismissCrashBanner() {
        val newest = _state.value.crashes.firstOrNull()?.atMs ?: return
        diagPrefs.edit().putLong("crash_seen_at", newest).apply()
        _state.update { it.copy(crashBanner = false) }
    }

    /** Open Sources with the Diagnostics section expanded. */
    fun showDiagnostics() {
        _state.update { it.copy(focusDiagnostics = true) }
        navigate(Route.SOURCES)
    }

    fun openDiagnosticsFromBanner() {
        dismissCrashBanner()
        showDiagnostics()
    }

    /** Reload the diag trace snapshot for the Diagnostics section. */
    fun refreshTrace() {
        _state.update { it.copy(traceLines = DiagTrace.lines()) }
    }

    fun consumeDiagnosticsFocus() {
        _state.update { it.copy(focusDiagnostics = false) }
    }

    private var lastMrNovaUndo: Pair<String, () -> Unit>? = null

    private fun refreshMrNovaMeta() {
        val health = app.mrNovaOrchestrator.latestHealth
        val quota = app.mrNovaOrchestrator.latestQuota
        val conn = app.mrNovaOrchestrator.connectionState
        val isOnline = conn == MrNovaConnectionState.LIVE_SUPABASE || conn == MrNovaConnectionState.KEYLESS_ONLINE
        val mode = when (conn) {
            MrNovaConnectionState.CHECKING -> "Checking providers..."
            MrNovaConnectionState.LIVE_SUPABASE -> {
                val p = health.configuredProviders.joinToString(" + ").ifBlank { "Supabase" }
                "Supabase Live · $p"
            }
            MrNovaConnectionState.KEYLESS_ONLINE -> {
                val p = health.configuredProviders.joinToString(" + ")
                if (p.isNotBlank() && health.mode.startsWith("live_keyless")) "Keyless Live · $p"
                else "Keyless ready · Kilo 550B + OVH 397B"
            }
            MrNovaConnectionState.LOCAL_ONLY -> "Local fallback (no keys / busy)"
            MrNovaConnectionState.OFFLINE -> "Offline · local mode"
        }
        val quotaLabel = quota?.let { "${it.remaining}/${it.dailyLimit}" }.orEmpty()
        _state.update {
            it.copy(
                mrNovaOnline = isOnline,
                mrNovaConnectionState = conn,
                mrNovaModeLabel = mode,
                mrNovaQuotaLabel = quotaLabel,
                mrNovaDeviceShortId = app.mrNovaDeviceAuth.shortId()
            )
        }
    }

    /** Manually refreshes Supabase keys/prompts, clears keyless cooldowns, and probes live reachability. */
    fun refreshAssistantStatus() {
        if (_state.value.mrNovaRefreshing) return
        _state.update {
            it.copy(
                mrNovaRefreshing = true,
                mrNovaConnectionState = MrNovaConnectionState.CHECKING,
                mrNovaModeLabel = "Checking Supabase & models..."
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val conn = runCatching {
                app.mrNovaOrchestrator.refreshGatewayMetadata(clearKeylessCooldowns = true)
            }.getOrDefault(MrNovaConnectionState.OFFLINE)
            _state.update { it.copy(mrNovaRefreshing = false) }
            refreshMrNovaMeta()
            val msg = when (conn) {
                MrNovaConnectionState.LIVE_SUPABASE ->
                    "Supabase Live: ${app.mrNovaOrchestrator.latestHealth.configuredProviders.joinToString(" + ")}"
                MrNovaConnectionState.KEYLESS_ONLINE ->
                    "Keyless AI online (Kilo 550B / OVH 397B ready)"
                MrNovaConnectionState.LOCAL_ONLY ->
                    "Supabase online (no upstream keys added yet)"
                else -> "Offline — using local 7-agent fallback"
            }
            toast(msg)
        }
    }

    fun toggleMrNovaAgentFeed() {
        _state.update { it.copy(mrNovaShowAllAgents = !it.mrNovaShowAllAgents) }
    }

    fun undoLastMrNovaAction() {
        val pending = lastMrNovaUndo ?: return
        lastMrNovaUndo = null
        runCatching { pending.second.invoke() }
        _state.update { it.copy(mrNovaLastUndoLabel = null) }
        AssistantMemory.record("ACTIVITY", "Mr. Nova undid: ${pending.first}")
        toast("Undone: ${pending.first}")
    }

    private fun buildLiveAppSnapshot(): String {
        val s = _state.value
        val d = s.detail
        val p = s.playback
        val cfg = settings.settings.value
        val livePool = app.sourceOrchestrator.pool.size
        val repos = app.sourceOrchestrator.registries.listRegistries()
        val nativeActive = library.effectiveNativeProviders()
        val deadNative = library.deadNativeIds()
        val embeds = library.effectiveServers()
        val userSites = library.userWebsites()
        val builtinSites = library.builtinWebsites()
        val sources = d?.sources?.streams.orEmpty()
        val hostStatus = app.mrNovaOrchestrator.keylessHostStatus()
        return buildString {
            append("screen=").append(s.route.name)
            append(" | open_title=").append(d?.title?.name?.ifBlank { "none" } ?: "none")
            if (p != null) {
                append(" | currently_playing=").append(p.title)
                append(" active_playback_streams=").append(p.streams.size)
                append(" index=").append(p.startIndex + 1)
                append(" subtitles=").append(p.subtitles.size)
            } else {
                append(" | currently_playing=none (idle screen — servers are ready; opening any title resolves streams from native servers + pool + websites)")
            }
            append(" | resolving=").append(d?.resolving ?: false)
            append('\n')
            append("servers_native_active=").append(nativeActive.size)
            append(" (dead_paused=").append(deadNative.size).append("): ")
            append(nativeActive.take(16).joinToString(", ") { it.name })
            if (nativeActive.size > 16) append(", +").append(nativeActive.size - 16).append(" more")
            if (deadNative.isNotEmpty()) {
                append(" | paused_ids=").append(deadNative.take(8).joinToString(","))
            }
            append('\n')
            append("server_pool_entries=").append(livePool)
            append(" | direct_repos=").append(repos.size)
            if (repos.isNotEmpty()) {
                append(" [").append(repos.take(8).joinToString(", ") { it.label }).append(']')
            }
            append(" | embed_servers=").append(embeds.size)
            append(" | direct_sources=").append(library.directSources.value.size)
            append('\n')
            append("websites_user=").append(userSites.size)
            if (userSites.isNotEmpty()) {
                append(" [").append(userSites.take(6).joinToString(", ") { it.name.ifBlank { it.url } }).append(']')
            }
            append(" | websites_builtin=").append(builtinSites.size)
            append(" | title_streams_found=").append(sources.count { it.isWebsiteServer })
            append('\n')
            append("settings: dns=").append(cfg.dns.name)
            append(" quality=").append(cfg.preferredQuality)
            append(" ceiling=").append(cfg.qualityCeiling)
            append(" autoplay=").append(cfg.autoplayNext)
            append(" preload=").append(cfg.preload.name)
            append(" english_audio=").append(cfg.preferEnglishAudio)
            append(" reduce_motion=").append(cfg.reduceMotion)
            append(" | crashes_recorded=").append(s.crashes.size)
            if (hostStatus.isNotBlank()) {
                append("\nllm_hosts: ").append(hostStatus)
            }
        }
    }

    fun openAssistant() {
        // Sync live counts BEFORE building greeting/welcome so Mr. Nova never reports stale zeros.
        val livePool = app.sourceOrchestrator.pool.size
        val liveRepos = app.sourceOrchestrator.registries.listRegistries()
        val liveNative = library.effectiveNativeProviders()
        val liveDeadNative = library.deadNativeIds().size
        val liveEmbeds = library.effectiveServers()
        val liveUserSites = library.userWebsites()
        val liveBuiltinSites = library.builtinWebsites()
        _state.update {
            it.copy(
                poolSize = livePool,
                directRegistries = liveRepos,
                nativeProviders = liveNative,
                deadNativeCount = liveDeadNative,
                embedServers = liveEmbeds,
                websites = liveUserSites,
                builtinWebsites = liveBuiltinSites
            )
        }
        val ctx = assistantContext()
        val greeting = "I'm Mr. Nova — connected live to the app map (${liveNative.size} native servers, $livePool pool entries, ${liveRepos.size} repos, ${liveUserSites.size + liveBuiltinSites.size} websites). " +
            "Ask me anything about servers, playback, DNS, crashes, or importing a direct repo/website.\n\n" +
            AssistantBrain.greeting(ctx)
        AssistantMemory.record("ASK", "You opened Mr. Nova (${ctx.titleName.ifBlank { "no title open" }}).")
        refreshMrNovaMeta()
        val welcomeEntry = MrNovaChatEntry(
            id = "welcome-${System.currentTimeMillis()}",
            speaker = "Mr. Nova",
            text = greeting,
            isUser = false,
            modeLabel = _state.value.mrNovaModeLabel,
            agentEnvelopes = listOf(
                AgentEnvelope(
                    round = 1,
                    fromAgent = AgentId.ORACLE.wireId,
                    toAgent = "orchestrator",
                    kind = "status",
                    modelUsed = "local-deterministic",
                    confidence = 0.95,
                    body = "Live App Map loaded (${liveNative.size} native, ${liveEmbeds.size} embeds, ${liveUserSites.size + liveBuiltinSites.size} websites, screen=${_state.value.route.name})."
                ),
                AgentEnvelope(
                    round = 1,
                    fromAgent = AgentId.SENTINEL.wireId,
                    toAgent = "orchestrator",
                    kind = "observation",
                    modelUsed = "local-deterministic",
                    confidence = 0.9,
                    body = "Monitoring ${ctx.events.size} events · native=${liveNative.size} · pool=$livePool · repos=${liveRepos.size}."
                ),
                AgentEnvelope(
                    round = 2,
                    fromAgent = AgentId.MECHANIC.wireId,
                    toAgent = "orchestrator",
                    kind = "status",
                    modelUsed = "local-deterministic",
                    confidence = 0.92,
                    body = "All-in-one repair hooks active: import/refresh repos, reset circuits, flush cache, switch DNS, rescan, crash analyzer, source patch queue."
                ),
                AgentEnvelope(
                    round = 3,
                    fromAgent = AgentId.COORDINATOR.wireId,
                    toAgent = "user",
                    kind = "synthesis",
                    modelUsed = "local-deterministic",
                    confidence = 0.95,
                    body = "Ready. Toggle 'All 7 agents' above to watch every agent speak through the Orchestrator."
                )
            )
        )
        _state.update {
            it.copy(
                assistantSheetOpen = true,
                mrNovaRefreshing = true,
                mrNovaConnectionState = MrNovaConnectionState.CHECKING,
                assistantHistory = listOf("Mr. Nova" to greeting),
                mrNovaEntries = if (it.mrNovaEntries.isEmpty()) listOf(welcomeEntry) else it.mrNovaEntries
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.mrNovaOrchestrator.refreshGatewayMetadata(clearKeylessCooldowns = false) }
            _state.update { it.copy(mrNovaRefreshing = false) }
            refreshMrNovaMeta()
        }
    }

    fun closeAssistant() {
        _state.update { it.copy(assistantSheetOpen = false) }
    }

    private suspend fun executeMrNovaActions(
        rawQuery: String,
        plans: List<MrNovaPlannedAction>
    ): List<MrNovaActionOutcome> {
        val outcomes = mutableListOf<MrNovaActionOutcome>()
        for (plan in plans) {
            when (plan.type) {
                MrNovaActionType.IMPORT_DIRECT_REPO -> {
                    val url = plan.targetUrl.orEmpty()
                    if (MrNovaRedactor.containsAddonOrTorrent(url)) {
                        outcomes += MrNovaActionOutcome(plan, false, "Blocked: addons/torrents are not allowed.")
                        continue
                    }
                    val added = app.sourceOrchestrator.registries.addRegistry(url)
                    if (added == null) {
                        outcomes += MrNovaActionOutcome(plan, false, "Rejected URL (must be a public HTTPS direct-server manifest).")
                    } else {
                        val res = runCatching { app.sourceOrchestrator.registries.syncOne(added.id) }.getOrNull()
                        _state.update {
                            it.copy(
                                directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                                poolSize = app.sourceOrchestrator.pool.size
                            )
                        }
                        if (res?.ok == true) {
                            lastMrNovaUndo = "Remove ${added.label}" to { removeDirectRegistry(added.id) }
                            _state.update { it.copy(mrNovaLastUndoLabel = "Undo import") }
                            outcomes += MrNovaActionOutcome(
                                plan,
                                true,
                                "Imported & synced ${added.label}: ${res.parsedCount} entries (+${res.addedCount} new, pool=${app.sourceOrchestrator.pool.size}).",
                                undoLabel = "Undo import"
                            )
                        } else {
                            outcomes += MrNovaActionOutcome(
                                plan,
                                false,
                                "Added ${added.label} but sync failed: ${res?.error?.take(90) ?: "network error"}."
                            )
                        }
                    }
                }

                MrNovaActionType.IMPORT_WEBSITE -> {
                    val raw = plan.targetUrl.orEmpty()
                    val normalized = WebsiteInput.normaliseInput(raw)
                    if (MrNovaRedactor.containsAddonOrTorrent(normalized)) {
                        outcomes += MrNovaActionOutcome(plan, false, "Blocked: addons/torrents are not allowed.")
                        continue
                    }
                    if (!dev.nova.tv.finder.engines.SourceRegistryEngine.isAllowedRegistryUrl(normalized)) {
                        outcomes += MrNovaActionOutcome(plan, false, "Rejected URL (must be a public HTTPS website).")
                        continue
                    }
                    val label = hostOfLabel(normalized).ifBlank { normalized }
                    val templates = WebsiteRules.commonSearchTemplates(normalized).take(4)
                    val site = SavedWebsite(url = normalized, name = label, templates = templates)
                    library.addWebsite(site)
                    lastMrNovaUndo = "Remove $label" to { removeWebsite(normalized) }
                    _state.update {
                        it.copy(
                            websites = library.userWebsites(),
                            mrNovaLastUndoLabel = "Undo add"
                        )
                    }
                    outcomes += MrNovaActionOutcome(
                        plan,
                        true,
                        "Added $label to Sources -> Added by you -> Websites (${templates.size} search templates). Compatibility depends on whether the site serves a playable HTTP/HLS/DASH stream.",
                        undoLabel = "Undo add"
                    )
                }

                MrNovaActionType.REFRESH_DIRECT_REPOS -> {
                    val summary = runCatching { app.sourceOrchestrator.registries.refreshAndDiscover() }.getOrNull()
                    _state.update {
                        it.copy(
                            directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                            poolSize = app.sourceOrchestrator.pool.size
                        )
                    }
                    if (summary != null) {
                        outcomes += MrNovaActionOutcome(
                            plan,
                            true,
                            "Synced ${summary.reposSynced} direct repos (+${summary.reposDiscovered} discovered, +${summary.newlyAdded} servers, pool=${summary.poolTotal})."
                        )
                    } else {
                        outcomes += MrNovaActionOutcome(plan, false, "Direct repo discovery failed (check network/GitHub access).")
                    }
                }

                MrNovaActionType.RESET_CIRCUITS -> {
                    runCatching { app.sourceOrchestrator.health.reset() }
                    outcomes += MrNovaActionOutcome(plan, true, "Reset all provider circuit breakers.")
                }

                MrNovaActionType.CLEAR_STREAM_CACHE -> {
                    runCatching { app.sourceOrchestrator.titleCache.clear() }
                    outcomes += MrNovaActionOutcome(plan, true, "Cleared expired stream & negative 404 caches.")
                }

                MrNovaActionType.SWITCH_DNS -> {
                    val prev = _state.value.dns
                    val target = DnsProvider.entries.firstOrNull {
                        it.name.equals(plan.targetDns, ignoreCase = true)
                    } ?: DnsProvider.CLOUDFLARE
                    NovaDns.provider = target
                    NovaDns.clearCache()
                    settings.setDns(target)
                    _state.update { it.copy(dns = target) }
                    if (prev != target) {
                        lastMrNovaUndo = "Restore DNS ${prev.label}" to {
                            NovaDns.provider = prev
                            NovaDns.clearCache()
                            settings.setDns(prev)
                            _state.update { s -> s.copy(dns = prev) }
                        }
                        _state.update { it.copy(mrNovaLastUndoLabel = "Restore DNS ${prev.label}") }
                    }
                    outcomes += MrNovaActionOutcome(
                        plan,
                        true,
                        "Switched DNS ${prev.label} -> ${target.label} and flushed DNS cache.",
                        undoLabel = if (prev != target) "Restore DNS ${prev.label}" else null
                    )
                }

                MrNovaActionType.RESCAN_SOURCES -> {
                    if (_state.value.detail != null) {
                        viewModelScope.launch { resolve(refreshNative = true, serverDepth = ServerDepth.DEEP) }
                        outcomes += MrNovaActionOutcome(plan, true, "Triggered deep direct-server rescan for '${_state.value.detail?.title?.name}'.")
                    } else {
                        outcomes += MrNovaActionOutcome(plan, true, "No title open right now — open any movie/episode to trigger live rescan.")
                    }
                }

                MrNovaActionType.FULL_SELF_REPAIR -> {
                    val prevDns = _state.value.dns
                    runCatching { app.sourceOrchestrator.health.reset() }
                    runCatching { app.sourceOrchestrator.titleCache.clear() }
                    NovaDns.clearCache()
                    val dnsTarget = DnsProvider.entries.firstOrNull {
                        it.name.equals(plan.targetDns, ignoreCase = true)
                    } ?: DnsProvider.AUTO
                    val switchedDns = if (prevDns == DnsProvider.SYSTEM || plan.targetDns == "CLOUDFLARE" || plan.targetDns == "GOOGLE") {
                        NovaDns.provider = dnsTarget
                        settings.setDns(dnsTarget)
                        _state.update { it.copy(dns = dnsTarget) }
                        lastMrNovaUndo = "Restore DNS ${prevDns.label}" to {
                            NovaDns.provider = prevDns
                            NovaDns.clearCache()
                            settings.setDns(prevDns)
                            _state.update { s -> s.copy(dns = prevDns) }
                        }
                        _state.update { it.copy(mrNovaLastUndoLabel = "Restore DNS ${prevDns.label}") }
                        "DNS ${prevDns.label} -> ${dnsTarget.label}"
                    } else {
                        "DNS cache flushed (${prevDns.label})"
                    }
                    val sync = runCatching { app.sourceOrchestrator.registries.refreshAndDiscover() }.getOrNull()
                    _state.update {
                        it.copy(
                            directRegistries = app.sourceOrchestrator.registries.listRegistries(),
                            poolSize = app.sourceOrchestrator.pool.size
                        )
                    }
                    val rescanNote = if (_state.value.detail != null) {
                        viewModelScope.launch { resolve(refreshNative = true, serverDepth = ServerDepth.DEEP) }
                        "Rescanning '${_state.value.detail?.title?.name}'."
                    } else {
                        "Pool ready (${app.sourceOrchestrator.pool.size} entries)."
                    }
                    val repoNote = sync?.let { "${it.reposSynced} repos synced (+${it.newlyAdded} servers)." } ?: "Repo refresh skipped/offline."
                    outcomes += MrNovaActionOutcome(
                        plan,
                        true,
                        "All-in-one repair done: circuits reset, stale stream cache cleared, $switchedDns, $repoNote $rescanNote"
                    )
                }

                MrNovaActionType.ANALYZE_CRASHES -> {
                    val crashes = CrashLog.reports()
                    val trace = DiagTrace.lines()
                    _state.update { it.copy(crashes = crashes, traceLines = trace) }
                    val latest = crashes.firstOrNull()
                    val detail = if (latest == null) {
                        "No persisted crashes found. Live trace has ${trace.size} lines."
                    } else {
                        val hint = when {
                            latest.summary.contains("was already used", true) -> "Duplicate Compose LazyColumn key signature."
                            latest.summary.contains("UnknownHost", true) -> "DNS resolution failure — ask me to switch DNS to Cloudflare."
                            latest.summary.contains("OutOfMemory", true) -> "Memory pressure — reduce concurrent tasks/cache."
                            else -> "Check Sources -> Diagnostics for full stack trace."
                        }
                        "Latest crash (${CrashLog.timeLabel(latest.atMs)}): ${latest.summary.take(120)}. Hint: $hint"
                    }
                    outcomes += MrNovaActionOutcome(plan, true, detail)
                }

                MrNovaActionType.OPEN_DIAGNOSTICS -> {
                    viewModelScope.launch { openDiagnosticsFromBanner() }
                    outcomes += MrNovaActionOutcome(plan, true, "Opened Sources -> Diagnostics.")
                }

                MrNovaActionType.QUEUE_SOURCE_PATCH -> {
                    val propId = runCatching {
                        app.mrNovaOrchestrator.queueSourcePatchProposal(
                            title = rawQuery.take(140),
                            rationale = "User requested code-level fix via Mr. Nova. Latest crash: ${_state.value.crashes.firstOrNull()?.summary ?: "none"}."
                        )
                    }.getOrNull()
                    val msg = if (propId != null) {
                        "Queued Source Patch proposal ($propId) in Supabase assistant_proposals for CI verification (Android APKs cannot hot-compile Kotlin on-device)."
                    } else {
                        "Could not reach Supabase to queue proposal right now — check connection and retry."
                    }
                    outcomes += MrNovaActionOutcome(plan, propId != null, msg)
                }
            }
        }
        return outcomes
    }

    fun askAssistant(question: String) {
        val q = question.trim()
        if (q.isBlank()) return
        AssistantMemory.record("ASK", "You asked Mr. Nova: $q")
        val userEntry = MrNovaChatEntry(
            id = "u-${System.currentTimeMillis()}",
            speaker = "You",
            text = q,
            isUser = true
        )
        _state.update {
            it.copy(
                mrNovaBusy = true,
                assistantHistory = (it.assistantHistory + ("You" to q)).takeLast(MrNovaConfig.MAX_HISTORY_TURNS),
                mrNovaEntries = (it.mrNovaEntries + userEntry).takeLast(MrNovaConfig.MAX_HISTORY_TURNS)
            )
        }
        val livePool = app.sourceOrchestrator.pool.size
        val liveRepos = app.sourceOrchestrator.registries.listRegistries()
        val liveNative = library.effectiveNativeProviders()
        val liveDeadNative = library.deadNativeIds().size
        val liveEmbeds = library.effectiveServers()
        val liveUserSites = library.userWebsites()
        val liveBuiltinSites = library.builtinWebsites()
        _state.update {
            it.copy(
                poolSize = livePool,
                directRegistries = liveRepos,
                nativeProviders = liveNative,
                deadNativeCount = liveDeadNative,
                embedServers = liveEmbeds,
                websites = liveUserSites,
                builtinWebsites = liveBuiltinSites
            )
        }
        val ctx = assistantContext()
        val traceTail = DiagTrace.lines().takeLast(12)
        val liveSnapshot = buildLiveAppSnapshot()

        viewModelScope.launch(Dispatchers.IO) {
            val planned = MrNovaActionPlanner.plan(q)
            val outcomes = if (planned.isNotEmpty()) executeMrNovaActions(q, planned) else emptyList()

            val actionReportText = outcomes.joinToString("\n") {
                "${if (it.ok) "OK" else "FAIL"} ${it.action.type.label}: ${it.summary}"
            }

            // Re-read snapshot after any executed action so Mr. Nova sees live state changes immediately!
            val freshPool = app.sourceOrchestrator.pool.size
            val freshRepos = app.sourceOrchestrator.registries.listRegistries().size
            val freshSnapshot = if (outcomes.isNotEmpty()) buildLiveAppSnapshot() else liveSnapshot

            val result = app.mrNovaOrchestrator.ask(
                rawQuery = q,
                context = ctx,
                poolSize = freshPool,
                directRepoCount = freshRepos,
                traceTail = traceTail,
                actionReport = actionReportText,
                liveAppSnapshot = freshSnapshot
            )

            // Feed real executed Mechanic outcomes straight into the Orchestrator mailbox thread!
            val actionEnvelopes = outcomes.map { o ->
                val env = AgentEnvelope(
                    round = 2,
                    fromAgent = AgentId.MECHANIC.wireId,
                    toAgent = "orchestrator",
                    kind = if (o.ok) "approval" else "warning",
                    modelUsed = "local-mechanic-executor",
                    confidence = if (o.ok) 0.98 else 0.7,
                    body = "[${o.action.type.label}] ${o.summary}",
                    evidenceRefs = listOf("action:${o.action.type.id}")
                )
                app.mrNovaOrchestrator.appendActionEnvelope(env)
                env
            }

            val allEnvelopes = (result.messages + actionEnvelopes).sortedBy { it.round }
            val actionSummaryBlock = if (outcomes.isNotEmpty()) {
                outcomes.joinToString("\n") { (if (it.ok) "✓ " else "✗ ") + it.summary }
            } else ""

            val unifiedText = buildString {
                if (actionSummaryBlock.isNotBlank()) {
                    append(actionSummaryBlock)
                    if (result.finalSummary.isNotBlank()) append("\n\n")
                }
                append(result.finalSummary)
            }.trim()

            val modeLabel = when {
                result.blocked -> "Policy veto"
                result.mode.startsWith("live_keyless") && result.configuredProviders.isNotEmpty() -> {
                    val m = app.mrNovaOrchestrator.lastModelUsed.substringAfterLast('/')
                    if (m.isNotBlank()) "Keyless Live · ${result.configuredProviders.joinToString(" + ")} ($m)"
                    else "Keyless Live · ${result.configuredProviders.joinToString(" + ")}"
                }
                result.configuredProviders.isNotEmpty() && result.mode != "deterministic_fallback" ->
                    "Supabase Live · ${result.configuredProviders.joinToString(" + ")}"
                outcomes.isNotEmpty() -> "Mechanic executed · ${if (result.mode == "local_deterministic") "local" else "Supabase"}"
                else -> "Local fallback (providers busy)"
            }

            val replyEntry = MrNovaChatEntry(
                id = "a-${System.currentTimeMillis()}",
                speaker = "Mr. Nova",
                text = unifiedText,
                isUser = false,
                modeLabel = modeLabel,
                agentEnvelopes = allEnvelopes,
                blocked = result.blocked
            )

            _state.update {
                it.copy(
                    mrNovaBusy = false,
                    assistantHistory = (it.assistantHistory + ("Mr. Nova" to unifiedText)).takeLast(MrNovaConfig.MAX_HISTORY_TURNS),
                    mrNovaEntries = (it.mrNovaEntries + replyEntry).takeLast(MrNovaConfig.MAX_HISTORY_TURNS)
                )
            }
            refreshMrNovaMeta()
        }
    }

    private fun narrate(line: String) {
        AssistantMemory.record("ACTIVITY", line)
        // Keep activity lines in Sources -> Activity only; never pop up over video playback.
        _state.update { it.copy(finderLog = (it.finderLog + line).takeLast(40), assistantLine = null) }
        assistantJob?.cancel()
    }

    fun closeTitle() {
        titleSessionId.incrementAndGet()
        resolveJob?.cancel()
        fallbackJob?.cancel()
        backgroundFillJob?.cancel()
        meshJob?.cancel()
        fountainJob?.cancel()
        autoPlayJob?.cancel()
        metaJob?.cancel()
        subtitlePreloadJob?.cancel()
        playFirstResolveActive = false
        PlayFirstMetrics.clear()
        preloadedSubtitles = emptyList()
        preloadedSubtitleId = ""
        _state.update { it.copy(detail = null, playback = null, playerPanel = null, upNext = null) }
    }

    // -- playback -------------------------------------------------------------------

    /** Play the best source (or [index]); the player keeps the rest as failover. */
    /** Web-intact sources open in the in-app WebView player; true when handled. */
    fun openWebPlayerIfWeb(stream: Stream): Boolean {
        if (stream.behaviorHints?.bingeGroup?.startsWith("webpage:") != true) return false
        val url = stream.url?.takeIf { it.isNotBlank() } ?: return false
        DiagTrace.log("PLAYFIRST", "web player path — resolve cancelled on tap")
        val intent = android.content.Intent(app, dev.nova.tv.ui.player.WebPlayerActivity::class.java).apply {
            putExtra("url", url)
            putExtra("referer", stream.requestHeaders["Referer"])
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching { app.startActivity(intent) }.isSuccess
        return launched
    }

    fun play(index: Int = 0, fromStart: Boolean = false) {
        val s = _state.value
        val d = s.detail ?: return
        // Cap invariant: the player never receives more than MAX_CANDIDATES
        // in play-first mode, regardless of what was seeded or cached.
        val streams = if (s.playFirst) {
            PlayFirstConfig.capQueue(d.sources.streams)
        } else d.sources.streams
        if (streams.isEmpty()) return
        PlayFirstMetrics.onPlayTap()
        // Prototype rule: nothing keeps scanning during playback — including
        // the WebView path, which previously returned before cancellation.
        if (playFirstResolveActive) {
            resolveJob?.cancel()
            fallbackJob?.cancel()
            playFirstResolveActive = false
            DiagTrace.log("PLAYFIRST", "resolve cancelled on play tap")
        }
        // Cancelling the coroutine was only half the rule: the per-server
        // extractions run in their own IO scope, so they kept connecting
        // through the WebView for their full budget while the viewer watched a
        // spinner (trace: 18.9 s / 29.9 s sniff connects during playback, and
        // two more sniffs that failed at 12.07 s after the tap). Playback owns
        // the socket now; every speculation dies here.
        // The idle verifier is speculation too: it stops at the tap.
        preverifyJob?.cancel()
        preverifySession = -1L
        preverifyRuns = 0
        // The fountain and the mesh are the producers the tap does NOT kill:
        // they keep pouring so failover depth grows while the viewer watches.
        // The fountain drops to
        // the buffering phase and keeps pouring, because failover depth is
        // exactly what the next ten seconds will need.
        setFountainPhase(dev.nova.tv.finder.fountain.FountainPhase.BUFFERING)
        val killed = runCatching { app.serverPlaybackEngine.cancelInflight("play tap") }.getOrDefault(0)
        if (killed > 0) DiagTrace.log("PLAYFIRST", "play tap cancelled $killed in-flight resolutions")
        // A new Play press is a new token: no recovery producer from the old
        // playback may keep extracting or merge into this one.
        failureFillJob?.cancel()
        failureFillToken = null
        backgroundFillJob?.cancel()
        legacyEscalationJob?.cancel()
        legacyEscalationJob = null
        legacyEscalationToken = null
        // Intact web pages play in the in-app WebView, never ExoPlayer.
        streams.getOrNull(index)?.let { if (openWebPlayerIfWeb(it)) return }
        val label = if (d.isSeries) "${d.title.name}  ·  S${d.season} E${d.episode}" else d.title.name
        AssistantMemory.record("PLAY", "Playing $label from source ${index + 1} of ${streams.size}.")
        streams.getOrNull(index)?.let { picked ->
            DiagTrace.log("PLAY", "pick index=" + index + " of " + streams.size + " name=" + (picked.name ?: "-") + " nativeEntry=" + picked.isNativeServerEntry + " url=" + DiagTrace.urlPreview(picked.url) + " group=" + picked.behaviorHints?.bingeGroup)
        }
        val resumeAt = if (fromStart) 0L else d.resume?.positionMs ?: 0L
        _state.update {
            it.copy(
                playback = PlaybackRequest(
                    title = label, meta = d.title, season = d.season, episode = d.episode,
                    streams = streams, startIndex = index.coerceIn(0, streams.lastIndex),
                    startPositionMs = resumeAt, bandwidthEstimate = d.sources.bandwidthEstimate
                ),
                playerPanel = null, upNext = null,
                detail = d.copy(showSources = false)
            )
        }
        chrome.clear()
        chrome.onUserActive()
        val type = if (d.isSeries) "series" else "movie"
        // Subtitles after playback starts (WuPlay SDK rule): they never delay Play.
        viewModelScope.launch {
            val addonSubs = if (preloadedSubtitleId == d.streamId && preloadedSubtitles.isNotEmpty()) {
                preloadedSubtitles
            } else {
                runCatching { repository.loadSubtitles(type, d.streamId) }.getOrDefault(emptyList())
            }
            // §58: subtitles the resolving extractor carried with the
            // picked stream (Streamflix Video) join the ranked addon list.
            val extractorSubs = streams[index.coerceIn(0, streams.lastIndex)].videoSubtitles
            val subs = dev.nova.tv.finder.rankSubtitles(addonSubs + extractorSubs)
            if (subs.isNotEmpty()) {
                _state.update { st -> st.playback?.let { pb -> st.copy(playback = pb.copy(subtitles = subs)) } ?: st }
            }
        }
    }

    /**
     * Called by [NovaPlayerHost] on the first rendered frame. Quiet, capped
     * background fill only: appends extra failover candidates to the detail
     * snapshot (which the player picks up via appendSources) without ever
     * restarting resolve, probing, or interrupting playback.
     *
     * The first frame also ends the recovery window: whatever the failure
     * producer was doing, playback works now and play-first bandwidth rules
     * apply again.
     */
    /**
     * A source the player abandoned (error, timeout, or a probe verdict that
     * said the host serves nothing). Family-keyed so the failure fill stops
     * buying the same provider's other mirrors.
     */
    fun noteSourceFailure(stream: dev.nova.tv.data.model.Stream) {
        val playback = _state.value.playback ?: return
        if (!settings.settings.value.playFirst) return
        val identity = playbackRequest(playback).identity
        engine.notePlaybackFailure(identity, stream.url)
    }

    fun startPlayFirstBackgroundFill(playback: PlaybackRequest) {
        // A frame is up: the fountain may spend its playing share again. This
        // is phase news for the fountain gear, not part of play-first — it is
        // told before the play-first gate, so the fountain is not tied to
        // whether that lane is enabled.
        setFountainPhase(dev.nova.tv.finder.fountain.FountainPhase.PLAYING)
        if (!settings.settings.value.playFirst) return
        firstFrameToken = playback.token
        failureFillJob?.cancel()
        if (playback.streams.size >= PlayFirstConfig.MAX_CANDIDATES) return
        backgroundFillJob?.cancel()
        val session = titleSessionId.get()
        backgroundFillJob = viewModelScope.launch {
            // Let ExoPlayer finish its opening buffer before spending any
            // bandwidth on extra candidates.
            delay(2_000L)
            if (titleSessionId.get() != session || _state.value.playback?.token != playback.token) return@launch
            val existing = _state.value.detail?.takeIf {
                it.meta.id == playback.meta.id && it.season == playback.season && it.episode == playback.episode
            }?.sources?.streams ?: playback.streams
            val slots = PlayFirstConfig.MAX_CANDIDATES - existing.size
            if (slots <= 0) return@launch
            val exclude = existing.mapNotNull { it.url }.toSet()
            val request = playbackRequest(playback)
            val fresh = engine.playFirstFill(
                request,
                excludeUrls = exclude,
                limit = slots.coerceAtMost(PlayFirstConfig.MAX_BACKGROUND_FILL),
                // Same key the lane used for its attempted-provider set, so the
                // fill continues down the health ranking instead of re-extracting
                // providers the lane already spent.
                titleKey = request.identity.canonicalKey
            )
            if (fresh.isEmpty() || titleSessionId.get() != session) return@launch
            mergePlayFirstFill(playback, fresh)
        }
    }

    /**
     * Failure-triggered fill — the seam that was missing on the From title.
     *
     * Candidates existed, so the zero-stream fallback stayed shut; no first
     * frame, so the first-frame fill never ran; the queue was full of dead
     * rows, so late arrivals could not land. This is the third trigger: the
     * player says "every queued source failed", and the same producer that
     * feeds the first-frame fill runs *before* the first frame, excludes what
     * was already tried, and escalates to the legacy sweep only when it comes
     * back empty.
     */
    fun startPlayFirstFailureFill(playback: PlaybackRequest) {
        val s = _state.value
        if (!s.playFirst) return
        if (s.playback?.token != playback.token) return
        if (firstFrameToken == playback.token) return
        if (failureFillToken == playback.token) return
        val d = s.detail ?: return
        if (d.meta.id != playback.meta.id || d.season != playback.season || d.episode != playback.episode) return
        failureFillToken = playback.token
        backgroundFillJob?.cancel()
        val session = titleSessionId.get()
        val exclude = (d.sources.streams + playback.streams).mapNotNull { it.url }.toHashSet()
        DiagTrace.log(
            "PLAYFIRST",
            "failure fill start token=" + playback.token + " exclude=" + exclude.size
        )
        val request = playbackRequest(playback)
        failureFillJob = viewModelScope.launch {
            val fresh = try {
                engine.playFirstFill(
                    request,
                    excludeUrls = exclude,
                    limit = PlayFirstConfig.MAX_BACKGROUND_FILL,
                    titleKey = request.identity.canonicalKey
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            if (titleSessionId.get() != session) return@launch
            if (_state.value.playback?.token != playback.token) return@launch
            if (firstFrameToken == playback.token) return@launch
            if (fresh.isNotEmpty()) {
                DiagTrace.log("PLAYFIRST", "failure fill fresh=" + fresh.size + " token=" + playback.token)
                mergePlayFirstFill(playback, fresh)
            } else {
                DiagTrace.log("PLAYFIRST", "failure fill empty, escalating legacy token=" + playback.token)
                triggerLegacyFallbackFromPlayback(playback, session)
            }
        }
    }

    /** The request the recovery producers fill for; same shape as the lane's. */
    private fun playbackRequest(playback: PlaybackRequest): TitleRequest = TitleRequest(
        playback.meta, playback.season, playback.episode,
        preferDualAudio = settings.settings.value.preferEnglishAudio,
        preferredQuality = settings.settings.value.preferredQuality,
        autoImportNative = true
    )

    /**
     * Merge recovered sources into the detail snapshot, deduped and capped.
     * Shared by the first-frame fill and the failure fill so the two producers
     * cannot drift apart; the player picks this up through `appendSources`.
     */
    private fun mergePlayFirstFill(playback: PlaybackRequest, fresh: List<Stream>) {
        _state.update { s ->
            val d = s.detail
            if (d == null || d.meta.id != playback.meta.id || d.season != playback.season || d.episode != playback.episode) {
                s
            } else {
                val merged = PlayFirstConfig.appendCapped(
                    d.sources.streams, fresh, { it.url }, PlayFirstConfig.MAX_CANDIDATES
                )
                s.copy(detail = d.copy(sources = d.sources.copy(streams = merged)))
            }
        }
    }

    /**
     * Player queue exhausted → the failure fill runs; a full queue of dead rows
     * is reclaimed by the player so the winners can land.
     */
    fun onPlayFirstQueueExhausted(playback: PlaybackRequest) {
        startPlayFirstFailureFill(playback)
    }

    /**
     * Legacy escalation for a playback that is already open, bypassing exactly
     * one guard: `streams.isNotEmpty()`. That guard is the bug — it is why a
     * viewer with three dead play-first candidates never reached the producers
     * that had the working ones. Everything else stays: one shot per title
     * visit, title session, stream id, playback token, no first frame yet.
     *
     * `resolve()` is called directly (not launched) so `resolveJob` exists when
     * the host joins the recovery.
     */
    private fun triggerLegacyFallbackFromPlayback(playback: PlaybackRequest, session: Long) {
        if (legacyFallbackUsed || titleSessionId.get() != session) return
        if (_state.value.playback?.token != playback.token) return
        if (firstFrameToken == playback.token) return
        val cur = _state.value.detail ?: return
        if (cur.meta.id != playback.meta.id || cur.season != playback.season || cur.episode != playback.episode) return
        legacyFallbackUsed = true
        fallbackJob?.cancel()
        DiagTrace.log("PLAYFIRST", "legacy escalation from playback token=" + playback.token)
        resolve(playFirstOverride = false)
        legacyEscalationJob = resolveJob
        legacyEscalationToken = playback.token
    }

    /**
     * Host join surface: suspend until the recovery producer for [token] has
     * finished (fill, then a legacy escalation if the fill started one).
     * Sequential joins are correct because the escalation only starts in the
     * fill's tail, so when the first join returns the second is already set or
     * never will be.
     */
    suspend fun awaitPlayFirstRecovery(token: Long) {
        if (failureFillToken == token) failureFillJob?.join()
        if (legacyEscalationToken == token) legacyEscalationJob?.join()
    }

    /**
     * Routes isolated `dev.nova.addon` stream selections directly into the real
     * Arvio-based [NovaPlayer] (with [FragmentPreloader], [BufferingOverlay],
     * [StreamProbe], gestures, PiP, Speed, SubtitleStyle, and in-player
     * `Servers | Addons` switching).
     */
    fun playAddonStreams(
        titleLabel: String,
        addonStreams: List<dev.nova.addon.AddonStream>,
        startIndex: Int = 0,
        startPositionMs: Long = 0L
    ): Boolean {
        if (addonStreams.isEmpty()) return false
        val s = _state.value
        val d = s.detail
        val convertedAddons = addonStreams.map { a ->
            Stream(
                name = listOfNotNull(a.addonName.ifBlank { null }, a.qualityHint.ifBlank { null })
                    .joinToString(" ").ifBlank { a.addonName },
                title = a.title,
                url = a.url,
                behaviorHints = dev.nova.tv.data.model.StreamHints(
                    proxyHeaders = if (a.headers.isNotEmpty()) {
                        dev.nova.tv.data.model.ProxyHeaders(request = a.headers)
                    } else null,
                    bingeGroup = "addon:${a.addonId.ifBlank { a.addonName.lowercase() }}"
                ),
                sourceName = a.addonName.ifBlank { "Addon" },
                sourceBase = a.addonId,
                videoSubtitles = a.subtitles.mapIndexed { idx, sub ->
                    SubtitleRef(
                        id = "addon:${a.addonId}:$idx",
                        url = sub.url,
                        lang = sub.lang,
                        label = sub.label
                    )
                }
            )
        }
        // Keep current server streams inside the SAME queue so switching
        // Servers <-> Addons inside NovaPlayer is instant with zero reload!
        val serverStreams = d?.sources?.streams?.filter { it.isWebsiteServer }.orEmpty()
        val combined = serverStreams + convertedAddons
        val targetIndex = (serverStreams.size + startIndex.coerceIn(0, convertedAddons.lastIndex))
            .coerceIn(0, combined.lastIndex)
        val meta = d?.title ?: MetaPreview(id = s.playback?.meta?.id.orEmpty(), name = titleLabel)
        val season = d?.season ?: s.playback?.season ?: 1
        val episode = d?.episode ?: s.playback?.episode ?: 1
        val label = titleLabel.ifBlank {
            if (d?.isSeries == true) "${meta.name}  ·  S$season E$episode" else meta.name
        }
        val resumeAt = when {
            startPositionMs > 0L -> startPositionMs
            else -> d?.resume?.positionMs ?: 0L
        }
        val pickedSubs = convertedAddons.getOrNull(startIndex.coerceIn(0, convertedAddons.lastIndex))
            ?.videoSubtitles.orEmpty()
        val existingSubs = s.playback?.subtitles.orEmpty()
        val mergedSubs = dev.nova.tv.finder.rankSubtitles(existingSubs + pickedSubs)
        _state.update {
            it.copy(
                playback = PlaybackRequest(
                    title = label,
                    meta = meta,
                    season = season,
                    episode = episode,
                    streams = combined,
                    startIndex = targetIndex,
                    startPositionMs = resumeAt,
                    bandwidthEstimate = d?.sources?.bandwidthEstimate ?: 0L,
                    subtitles = mergedSubs
                ),
                playerPanel = null,
                upNext = null,
                detail = d?.copy(showSources = false)
            )
        }
        chrome.clear()
        chrome.onUserActive()
        // Fetch external addon subtitles asynchronously without delaying playback.
        val streamId = d?.streamId.orEmpty()
        if (streamId.isNotBlank()) {
            val type = if (d?.isSeries == true) "series" else "movie"
            viewModelScope.launch {
                val addonSubs = if (preloadedSubtitleId == streamId && preloadedSubtitles.isNotEmpty()) {
                    preloadedSubtitles
                } else {
                    runCatching { repository.loadSubtitles(type, streamId) }.getOrDefault(emptyList())
                }
                val allSubs = dev.nova.tv.finder.rankSubtitles(addonSubs + pickedSubs)
                if (allSubs.isNotEmpty()) {
                    _state.update { st -> st.playback?.let { pb -> st.copy(playback = pb.copy(subtitles = allSubs)) } ?: st }
                }
            }
        }
        return true
    }

    /** The player reports where it is; saved for Continue Watching and resume. */
    fun saveProgress(pb: PlaybackRequest, positionMs: Long, durationMs: Long, stream: Stream?) {
        if (durationMs <= 0) return
        library.saveProgress(
            WatchProgress(
                id = pb.meta.id, type = pb.meta.type, name = pb.meta.name,
                poster = pb.meta.poster, background = pb.meta.background,
                season = pb.season, episode = pb.episode,
                positionMs = positionMs, durationMs = durationMs
            )
        )
        if (stream != null) library.saveLastSource(pb.meta.id, stream.behaviorHints?.bingeGroup, stream.sourceBase)
        // The final save arrives after the player closed: refresh what shows it.
        if (_state.value.playback?.token != pb.token) afterPlayback()
    }

    private fun afterPlayback() {
        refreshLibraryShelves()
        val d = _state.value.detail ?: return
        val resume = library.progressFor(d.meta.id, d.season, d.episode)?.takeIf { !it.finished }
        _state.update { it.copy(detail = d.copy(resume = resume)) }
    }

    fun retrySources() = resolve()

    /**
     * Details Title finder: lock in this title (name + TMDB id + episode)
     * and sweep every finder index for it \u2014 installed addons, the harvested
     * pool (verified per title; hits get installed), and the user's
     * websites searched by the locked name \u2014 plus a direct-m3u8 import
     * synthesized from the TMDB id (VidFast), persisted as a direct source
     * for exactly this title/episode. Also kicks the site-discovery
     * crawler in the background (previously the Sources Title-run's
     * second job). Imported m3u8s resolve as primary-tier sources.
     */
    fun runTitleFinder() {
        val d0 = _state.value.detail ?: return
        if (d0.titleFinding) return
        val startLine = FinderNarrator.titleFinderStart(d0.title.name)
        narrate(startLine)
        _state.update { it.copy(detail = it.detail?.copy(titleFinding = true, findStatus = startLine)) }
        viewModelScope.launch {
            val request = TitleRequest(
                meta = d0.title, season = d0.season, episode = d0.episode,
                finders = _state.value.finders + FinderKind.TITLE
            )
            launch {
                runCatching { engine.discoverSites() }.onSuccess { n ->
                    val sitesLine = FinderNarrator.titleFinderSitesLine(n)
                    _state.update { s ->
                        s.copy(
                            detail = s.detail?.copy(findStatus = sitesLine),
                            websites = library.userWebsites(), builtinWebsites = library.builtinWebsites(), nativeProviders = library.effectiveNativeProviders(), directSources = library.directSources.value, embedServers = library.effectiveServers()
                        )
                    }
                }
            }
            val imported = runCatching { engine.importNativeProviders(request) }.getOrDefault(0)
            _state.update { it.copy(detail = it.detail?.copy(findStatus = "Native servers checked — now assembling every source…")) }
            val before = _state.value.detail?.sources?.streams?.size ?: 0
            resolve(forceTitle = true, serverDepth = ServerDepth.DEEP, refreshNative = true)
            resolveJob?.join()
            val after = _state.value.detail?.sources?.streams?.size ?: 0
            val summary = FinderNarrator.titleFinderSummary(d0.title.name, imported, after)
            narrate(summary)
            _state.update { it.copy(detail = it.detail?.copy(titleFinding = false, findStatus = summary)) }
            toast(
                when {
                    imported > 0 && after > before -> "Imported $imported direct source(s) \u00b7 ${after} sources now"
                    imported > 0 -> "Imported $imported direct source(s) for this title"
                    after > before -> "Found ${after - before} more source(s)"
                    after > 0 -> "Sources up to date ($after)"
                    else -> "No new sources found for this title"
                }
            )
        }
    }

    /** The next episode after the one playing, from the meta episode list. */
    fun nextEpisode(): UpNext? {
        val pb = _state.value.playback ?: return null
        if (!pb.meta.isSeries) return null
        val ordered = pb.meta.videos.filter { it.season > 0 }.sortedWith(compareBy({ it.season }, { it.episode }))
        val i = ordered.indexOfFirst { it.season == pb.season && it.episode == pb.episode }
        // Not in the list (partial metadata): there is no known next episode.
        // getOrNull(i + 1) on -1 used to offer the first episode as "next".
        if (i < 0) return null
        val next = ordered.getOrNull(i + 1) ?: return null
        return UpNext(next.season, next.episode, "S${next.season} E${next.episode}  ·  ${next.label}", next.thumbnail)
    }

    fun onPlaybackEnded() {
        if (!_state.value.autoplayNext) return
        _state.update { it.copy(upNext = nextEpisode()) }
    }

    fun cancelUpNext() = _state.update { it.copy(upNext = null) }

    /**
     * Autoplay next (ARVIO NextEpisodeOverlay / WuPlay bingeGroup): resolve
     * the next episode with the last source preferred, then play as soon as
     * anything is ready.
     */
    fun playNext() {
        val next = _state.value.upNext ?: nextEpisode() ?: return
        val pb = _state.value.playback ?: return
        _state.update { it.copy(upNext = null, playback = null, playerPanel = null) }
        if (_state.value.detail?.meta?.id != pb.meta.id) {
            _state.update { it.copy(detail = DetailState(meta = pb.meta, full = pb.meta, inList = library.inList(pb.meta.id))) }
        }
        selectEpisode(next.season, next.episode)
        viewModelScope.launch {
            val ready = withTimeoutOrNull(NEXT_WAIT_MS) {
                state.first { s -> s.detail?.let { it.sources.streams.isNotEmpty() && (it.sources.probes.isNotEmpty() || it.sources.done) } == true }
            }
            if (ready != null) play(0, fromStart = true) else toast("No source for the next episode yet")
        }
    }

    fun stopPlayback() {
        DiagTrace.log("PLAY", "stopPlayback()")
        menuHold?.invoke()
        menuHold = null
        chrome.clear()
        _state.update { it.copy(playback = null, playerPanel = null, upNext = null) }
        afterPlayback()
    }

    fun openPlayerPanel(panel: PlayerPanel) {
        menuHold?.invoke()
        menuHold = chrome.hold(HoldReason.MENU)
        _state.update { it.copy(playerPanel = panel) }
    }

    fun closePlayerPanel() {
        menuHold?.invoke()
        menuHold = null
        _state.update { it.copy(playerPanel = null) }
    }

    // -- search ---------------------------------------------------------------------

    fun setQuery(query: String) {
        val trimmed = query.trim()
        searchJob?.cancel()
        if (trimmed.length < 2) {
            _state.update {
                it.copy(
                    query = query,
                    results = if (query.isBlank()) emptyList() else it.results,
                    searching = false
                )
            }
            return
        }
        // Mark searching immediately so "No results" doesn't flash during debounce (§0.1 #8).
        _state.update { it.copy(query = query, searching = true) }
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            val found = runCatching { repository.search(query) }.getOrDefault(emptyList())
                .filter { it.name.isNotBlank() }
                .sortedByDescending { if (it.name.equals(query.trim(), true)) 100.0 else it.rating }
            if (_state.value.query == query) _state.update { it.copy(results = found, searching = false) }
            // Server leg: playable hits from the user's own websites join the
            // catalogue results (website: row ids; openTitle plays them
            // directly). Slower than addon search, so they land second.
            val hits = runCatching { engine.searchWebsites(query) }.getOrDefault(emptyList())
            if (hits.isNotEmpty() && _state.value.query == query) {
                websiteSearchStreams.clear()
                val rows = hits.mapIndexed { i, stream ->
                    val id = "website:$i"
                    websiteSearchStreams[id] = stream
                    MetaPreview(
                        id = id,
                        type = "movie",
                        name = stream.sourceName.ifBlank { query.trim() },
                        description = "Server match"
                    )
                }
                if (_state.value.query == query) {
                    _state.update { it.copy(results = (found + rows).distinctBy { row -> row.id }) }
                }
            }
        }
    }

    fun appendQuery(character: Char) = setQuery(_state.value.query + character)
    fun backspaceQuery() = setQuery(_state.value.query.dropLast(1))

    fun startAddWebsite() = _state.update { it.copy(addingWebsite = true, websiteDraft = "") }
    fun cancelAddWebsite() = _state.update { it.copy(addingWebsite = false) }
    fun typeWebsite(c: Char) = _state.update { it.copy(websiteDraft = (it.websiteDraft + c).take(120)) }
    fun backspaceWebsite() = _state.update { it.copy(websiteDraft = it.websiteDraft.dropLast(1)) }
    /** Phones type with the system keyboard, so the whole field arrives at once. */
    fun setWebsiteDraft(text: String) = _state.update { it.copy(websiteDraft = text.trim().take(120)) }

    fun saveWebsite() {
        val draft = _state.value.websiteDraft.trim()
        if (draft.length < 4) return
        _state.update { it.copy(addingWebsite = false) }
        viewModelScope.launch {
            val target = WebsiteInput.normaliseInput(draft)
            val templates = WebsiteRules.commonSearchTemplates(target).take(8)
            val site = SavedWebsite(url = target, name = hostOfLabel(target).ifBlank { target }, templates = templates)
            library.addWebsite(site)
            _state.update { it.copy(websites = library.userWebsites(), builtinWebsites = library.builtinWebsites(), nativeProviders = library.effectiveNativeProviders(), directSources = library.directSources.value, embedServers = library.effectiveServers()) }
            toast("Added ${site.name} — testing…")
            testWebsite(site.url)
        }
    }

    /**
     * Runs Engine 9 ([dev.nova.tv.finder.engines.UniversalWebsiteEngine]) against
     * a user-added website and stores its 6-stage PASS / PARTIAL / FAIL report.
     */
    fun testWebsite(url: String) {
        val site = library.userWebsites().firstOrNull { it.url == url }
            ?: SavedWebsite(
                url = url,
                name = hostOfLabel(url).ifBlank { url },
                templates = WebsiteRules.commonSearchTemplates(url).take(8)
            )
        _state.update { it.copy(testingWebsites = it.testingWebsites + site.url) }
        viewModelScope.launch {
            val report = runCatching {
                dev.nova.tv.finder.engines.UniversalWebsiteEngine.testWebsite(site = site, http = app.http)
            }.getOrNull()
            if (report != null) {
                if (report.winningSearchTemplate.isNotBlank() && !report.winningSearchTemplate.contains("{tmdb}")) {
                    val upgraded = site.copy(
                        templates = (listOf(report.winningSearchTemplate) + site.templates).distinct().take(8)
                    )
                    library.addWebsite(upgraded)
                }
                DiagTrace.log(
                    "WEBSITE_TEST",
                    "${report.host} verdict=${report.verdict} platform=${report.platform} stuck=${report.stuckStage} summary=${report.summary}"
                )
                toast("${report.host}: ${report.verdict.name} — ${report.summary}")
            }
            _state.update { st ->
                st.copy(
                    websites = library.userWebsites(),
                    testingWebsites = st.testingWebsites - site.url,
                    websiteTestReports = if (report != null) {
                        st.websiteTestReports + (site.url to report)
                    } else {
                        st.websiteTestReports
                    }
                )
            }
        }
    }

    fun removeWebsite(url: String) {
        AssistantMemory.record("REMOVE", "You removed the website $url.")
        library.removeWebsite(url)
        _state.update { it.copy(websites = library.userWebsites(), builtinWebsites = library.builtinWebsites(), nativeProviders = library.effectiveNativeProviders(), directSources = library.directSources.value, embedServers = library.effectiveServers()) }
    }

    fun removeBuiltinWebsite(url: String) {
        AssistantMemory.record("REMOVE", "You removed the built-in site $url.")
        library.removeBuiltinWebsite(url)
        _state.update { it.copy(websites = library.userWebsites(), builtinWebsites = library.builtinWebsites(), nativeProviders = library.effectiveNativeProviders(), directSources = library.directSources.value, embedServers = library.effectiveServers()) }
    }

    fun removeNativeProvider(id: String) {
        AssistantMemory.record("REMOVE", "You removed the native server $id.")
        app.sourceOrchestrator.dynamicPool.remove(id)
        library.removeNativeProvider(id)
        _state.update { it.copy(nativeProviders = library.effectiveNativeProviders(), deadNativeCount = library.deadNativeIds().size) }
    }

    fun reviveAllDeadNative() {
        val revived = library.reviveAllDeadNative()
        _state.update { it.copy(nativeProviders = library.effectiveNativeProviders(), deadNativeCount = library.deadNativeIds().size) }
        if (revived > 0) {
            AssistantMemory.record("REVIVE", "Restored $revived paused native server(s).")
            narrate("Restored $revived paused native server(s).")
            toast("Restored $revived server(s)")
        }
    }

    fun removeDirectSource(key: String, url: String) {
        AssistantMemory.record("REMOVE", "You removed a direct source for $key.")
        library.removeDirectSource(key, url)
        _state.update { it.copy(directSources = library.directSources.value, embedServers = library.effectiveServers()) }
    }

    fun removeEmbedServer(domain: String) {
        AssistantMemory.record("REMOVE", "You removed the embed server $domain.")
        library.removeEmbedServer(domain)
        _state.update { it.copy(embedServers = library.effectiveServers()) }
    }


    // -- paste a link -------------------------------------------------------------
    // Runs the full extraction chain (static -> unpack/deobfuscate -> host
    // handshakes -> provider protocols -> hidden-WebView sniff) on one pasted
    // URL and lists every server it finds; tapping one plays it.

    fun startPaste() = _state.update {
        it.copy(showPaste = true, pasteDraft = "", pasting = false, pastedResults = emptyList(), pasteError = null)
    }

    fun cancelPaste() = _state.update { it.copy(showPaste = false) }
    fun typePaste(c: Char) = _state.update { it.copy(pasteDraft = (it.pasteDraft + c).take(600)) }
    fun backspacePaste() = _state.update { it.copy(pasteDraft = it.pasteDraft.dropLast(1)) }
    /** Phones paste/type with the system keyboard, so the field arrives at once. */
    fun setPasteDraft(text: String) = _state.update { it.copy(pasteDraft = text.trim().take(600)) }

    fun submitPaste() {
        val draft = _state.value.pasteDraft.trim()
        if (draft.length < 8 || _state.value.pasting) return
        _state.update { it.copy(pasting = true, pasteError = null, pastedResults = emptyList()) }
        narrate(FinderNarrator.pasteStart())
        viewModelScope.launch {
            val target = WebsiteInput.normaliseInput(draft)
            val results = withTimeoutOrNull(90_000L) {
                runCatching { engine.resolvePastedUrl(target) }.getOrDefault(emptyList())
                    .map { ResolvedMedia(it.url, it.referer) }
            }.orEmpty()
            narrate(FinderNarrator.pasteSummary(results.size))
            if (results.isNotEmpty()) {
                _state.update {
                    it.copy(pasting = false, pastedResults = results, pasteError = null)
                }
                // A pasted link that yielded servers is kept (see savePastedSite).
                savePastedSite(target, allowBareFallback = true)
            } else {
                // No servers on the page itself — e.g. a site's home page,
                // which has catalogue links but no embeds to extract. Saving
                // the site profile still honours the paste: from now on its
                // servers are pulled per title, until the viewer removes the
                // site in Sources. Only a successfully profiled site counts;
                // an unreachable address keeps the error.
                val site = savePastedSite(target, allowBareFallback = false)
                if (site != null) {
                    _state.update {
                        it.copy(pasting = false, pastedResults = emptyList(), pasteError = null, showPaste = false)
                    }
                    toast("Saved ${site.name.ifBlank { hostOfLabel(target) }} — open any title and Nova will find its servers there")
                } else {
                    _state.update {
                        it.copy(
                            pasting = false,
                            pastedResults = emptyList(),
                            pasteError = "No servers found in that link. Try the watch page or the embed URL."
                        )
                    }
                }
            }
        }
    }

    /**
     * Profile [target]'s site and save it (host + search templates) like a
     * manually added website, so its servers stay available for every future
     * title — across relaunches — until the viewer removes it in Sources.
     * With [allowBareFallback] a bare host entry is saved even when profiling
     * fails (used only after extraction already proved the site answers);
     * without it, only a successfully profiled site is saved.
     */
    private suspend fun savePastedSite(target: String, allowBareFallback: Boolean): SavedWebsite? {
        val site = if (allowBareFallback && hostOfLabel(target).isNotBlank()) {
            SavedWebsite(url = target, name = hostOfLabel(target), templates = emptyList())
        } else {
            return null
        }
        library.addWebsite(site)
        _state.update { it.copy(websites = library.userWebsites(), builtinWebsites = library.builtinWebsites(), nativeProviders = library.effectiveNativeProviders(), directSources = library.directSources.value, embedServers = library.effectiveServers()) }
        return site
    }

    private fun hostOfLabel(url: String): String =
        runCatching { URL(url).host }.getOrDefault("").removePrefix("www.")

    /** Play a pasted-link result; the rest stay as failover sources. */
    fun playPasted(index: Int) {
        val results = _state.value.pastedResults
        if (results.isEmpty()) return
        val streams = results.map { media ->
            // Label by media host so each server is distinguishable in the
            // player's Sources panel (stream.label prefers sourceName).
            val mediaHost = runCatching { URL(media.url).host }.getOrDefault("server")
            Stream(
                url = media.url,
                name = mediaHost,
                behaviorHints = StreamHints(
                    proxyHeaders = ProxyHeaders(
                        request = mapOf(
                            "Referer" to media.referer,
                            "User-Agent" to WebsiteRules.BROWSER_UA
                        )
                    )
                ),
                sourceName = "Pasted link \u00b7 $mediaHost",
                sourceBase = media.referer
            )
        }
        val hostLabel = runCatching { URL(results.first().url).host }.getOrDefault("server")
        _state.update {
            it.copy(
                showPaste = false,
                playback = PlaybackRequest(
                    title = "Pasted link \u00b7 $hostLabel",
                    meta = MetaPreview(id = "paste", name = "Pasted link"),
                    season = 0,
                    episode = 0,
                    streams = streams,
                    startIndex = index.coerceIn(0, streams.lastIndex),
                    startPositionMs = 0L
                ),
                playerPanel = null,
                upNext = null
            )
        }
        chrome.clear()
        chrome.onUserActive()
    }

    // -- settings ---------------------------------------------------------------------

    fun setReduceMotion(enabled: Boolean) {
        settings.setReduceMotion(enabled)
        _state.update { it.copy(reduceMotion = enabled) }
    }

    /** Speed chosen in the player; both surfaces read and write the same setting. */
    fun setPlaybackRate(rate: Float) {
        settings.setPlaybackRate(rate)
        _state.update { it.copy(playbackRate = rate) }
    }

    // -- downloads ------------------------------------------------------------

    /** Queue the best-ranked source for the open title. */
    fun downloadBest() {
        val detail = _state.value.detail ?: return
        val stream = detail.sources.streams.firstOrNull()
        val url = stream?.url
        if (stream == null || url.isNullOrBlank()) {
            toast(if (detail.resolving) "Still finding sources" else "No source to download")
            return
        }
        val label = if (detail.isSeries) "${detail.title.name}  S${detail.season} E${detail.episode}" else detail.title.name
        val id = app.downloads.start(detail.title.name, label, url, stream.requestHeaders)
        toast(if (id == null) "Already downloading" else "Download started")
    }

    fun pauseDownload(id: String) = app.downloads.pause(id)

    fun resumeDownload(id: String) = app.downloads.resume(id)

    fun removeDownload(id: String) = app.downloads.remove(id)

    /** Cycle best-available and explicit resolution targets. */
    fun cycleQuality() {
        val options = listOf("auto", "1080p", "2160p", "720p")
        val next = options[(options.indexOf(_state.value.preferredQuality).coerceAtLeast(0) + 1) % options.size]
        settings.setPreferredQuality(next)
        _state.update { it.copy(preferredQuality = next) }
        toast(if (next == "auto") "Best available" else next)
    }

    fun cycleQualityCeiling() {
        val options = listOf("auto", "1080p", "4k")
        val next = options[(options.indexOf(_state.value.qualityCeiling).coerceAtLeast(0) + 1) % options.size]
        settings.setQualityCeiling(next)
        _state.update { it.copy(qualityCeiling = next) }
        toast(if (next == "auto") "Auto quality" else "Up to $next")
    }

    fun toggleAutoplay() {
        val next = !_state.value.autoplayNext
        settings.setAutoplayNext(next)
        _state.update { it.copy(autoplayNext = next) }
    }

    /** The player's Preload button and the Settings row both land here. */
    fun setPreload(mode: PreloadMode) {
        settings.setPreload(mode)
        _state.update { it.copy(preload = mode) }
    }

    fun cyclePreload() {
        val next = _state.value.preload.next()
        setPreload(next)
        toast(next.label)
    }

    /** The Subtitles panel's style rows land here, from either surface. */
    fun setSubtitleStyle(style: SubtitleStyle) {
        settings.setSubtitleStyle(style)
        _state.update { it.copy(subtitleStyle = style) }
    }

    fun cycleDns() {
        val all = DnsProvider.entries
        val next = all[(_state.value.dns.ordinal + 1) % all.size]
        NovaDns.provider = next
        NovaDns.clearCache()
        settings.setDns(next)
        _state.update { it.copy(dns = next) }
    }

    fun togglePreferEnglishAudio() {
        val next = !_state.value.preferEnglishAudio
        settings.setPreferEnglishAudio(next)
        _state.update { it.copy(preferEnglishAudio = next) }
    }

    /** Bring every paused addon back, with its strikes cleared. */
    fun restorePausedAddons() {
        val paused = _state.value.pausedAddons
        if (paused.isEmpty()) {
            toast("No paused addons")
            return
        }
        runCatching { app.addonHealth.forgetAll() }
        repository.resumePaused(paused)
        settings.resumeAllAddons()
        _state.update { it.copy(pausedAddons = emptySet(), addons = repository.addons.value) }
        toast(if (paused.size == 1) "1 addon restored" else "${paused.size} addons restored")
        narrate("restored " + paused.size + " paused addon(s)")
    }

    /**
     * One research integration on or off. Each switch is its own decision —
     * nothing here replaces a lane, so flipping one never leaves a title
     * without producers.
     */
    fun toggleResearchOption(option: dev.nova.tv.finder.ResearchOption) {
        val next = option.id !in _state.value.researchOptions
        settings.setResearchOption(option.id, next)
        _state.update { it.copy(researchOptions = settings.settings.value.researchOptions) }
        toast(option.label + if (next) " on" else " off")
        narrate(option.label + if (next) " -> on" else " -> off")
    }

    /** Switch between the play-first main lane and the legacy sweep fallback. */
    fun togglePlayFirst() {
        val next = !_state.value.playFirst
        settings.setPlayFirst(next)
        _state.update { it.copy(playFirst = next) }
        if (next) {
            app.serverHarvester.stop()
            dev.nova.addon.AddonContinuousHarvester.shared(app.addonManagerStore).stop()
            toast("Play-first: instant start")
        } else {
            toast("Legacy full sweep — restart for background boot engines")
        }
    }

    fun clearHistory() {
        library.progress.value.forEach { library.removeProgress(it.id) }
        refreshLibraryShelves()
        toast("Watch history cleared")
    }

    fun consumeFocusRestore() = _state.update { it.copy(restoreFocusId = null) }

    internal fun toast(message: String) {
        toastJob?.cancel()
        _state.update { it.copy(toast = message) }
        toastJob = viewModelScope.launch {
            delay(TOAST_MS)
            _state.update { it.copy(toast = null) }
        }
    }

    companion object {
        const val SEARCH_DEBOUNCE_MS = 400L
        /** Extra rows the mesh may append; it never reorders or removes rows. */
        const val MESH_MAX_ROWS = 8
        const val ASSISTANT_VISIBLE_MS = 6_500L
        const val TOAST_MS = 2_600L
        const val INITIAL_SHELVES = 6
        const val MORE_SHELVES = 4
        const val HERO_COUNT = 6
        const val NEXT_WAIT_MS = 20_000L
        const val PLAY_FIRST_AUTOPLAY_WAIT_MS = PlayFirstConfig.FALLBACK_AFTER_MS
        const val KEY_CONTINUE = "continue"
        const val KEY_MY_LIST = "mylist"
        const val KEY_MORE = "more-shelves"
        const val KEY_MORE_DUAL = "more-dual"
        const val DUAL_FIRST = 12
        const val DUAL_MORE = 10
        const val DUAL_PAGES = 6
        val DUAL_GENRES = listOf("Drama", "Action", "Crime", "Thriller", "Romance", "Comedy", "Animation", "Horror", "Mystery", "Fantasy")
    }
}
