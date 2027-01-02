package dev.nova.tv

import dev.nova.tv.player.engine.ServerPlaybackEngine
import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import dev.nova.tv.assistant.MrNovaDeviceAuth
import dev.nova.tv.assistant.MrNovaGatewayClient
import dev.nova.tv.assistant.MrNovaKeylessRouter
import dev.nova.tv.assistant.MrNovaOrchestrator
import dev.nova.tv.data.remote.AddonClient
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.NovaDns
import dev.nova.tv.data.repo.CatalogRepository
import dev.nova.tv.download.DownloadManager
import dev.nova.tv.data.repo.CrashLog
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.finder.AssistantMemory
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.data.repo.SettingsStore
import dev.nova.tv.finder.SourceEngine
import dev.nova.tv.finder.engines.DynamicServerPoolEngine
import dev.nova.tv.finder.engines.FmhyServerOrchestrator
import dev.nova.tv.finder.engines.ProviderHealthEngine
import dev.nova.tv.finder.engines.ServerPoolEngine
import dev.nova.tv.finder.engines.SourceEngineOrchestrator
import dev.nova.tv.finder.engines.SourceRegistryEngine
import dev.nova.tv.finder.engines.TitleStreamCacheEngine
import dev.nova.tv.finder.streamflix.extractors.ExtractorRegistry
import dev.nova.tv.finder.SourceFinder
import dev.nova.tv.finder.StremioFinder
import dev.nova.tv.finder.servers.ServerFinder
import dev.nova.tv.finder.website.NativeServerHealth
import dev.nova.tv.player.StreamProbe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Manual dependency graph.
 *
 * Deliberately not Hilt: the graph is small enough that a single object is easier
 * to read, and an Android TV app has enough startup cost without codegen.
 */
class NovaApplication : Application(), ImageLoaderFactory {

    /** Survives every screen; cancelled only when the process dies. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val http: HttpClient by lazy { HttpClient() }
    val addonClient: AddonClient by lazy { AddonClient(http) }

    /**
     * Cross-launch addon health. One shared instance so the boot probe and the
     * Settings restore row read exactly the same strikes.
     */
    val addonHealth: dev.nova.tv.data.repo.AddonHealthLedger by lazy {
        dev.nova.tv.data.repo.AddonHealthLedger.create(this)
    }

    /**
     * Completely isolated non-torrent Addon Lane (`dev.nova.addon` + restored
     * purple-version `dev.nova.finder.addon`). Zero shared wiring or player
     * with `engine`, `serverPlaybackEngine`, or `sourceOrchestrator`.
     */
    /** The addon lane store; see [dev.nova.addon.AddonManagerStore.shared]. */
    val addonManagerStore: dev.nova.addon.AddonManagerStore by lazy {
        dev.nova.addon.AddonManagerStore.shared(this)
    }
    val addonLaneEngine: dev.nova.addon.AddonLaneEngine by lazy {
        dev.nova.addon.AddonLaneEngine(addonManagerStore, this)
    }
    /** Engine 2 — Continuous mirror-first server scraper (runs until user clicks Stop). */
    val serverHarvester: dev.nova.tv.finder.engines.ServerContinuousHarvester by lazy {
        dev.nova.tv.finder.engines.ServerContinuousHarvester(
            pool = sourceOrchestrator.dynamicPool,
            baseClient = http.okHttp,
            onInstall = { record ->
                library.installDiscoveredNativeProvider(
                    LibraryStore.CustomNativeRecord(
                        id = record.id,
                        name = record.name,
                        homeUrl = record.homeUrl,
                        movieTemplate = record.movieTemplate,
                        tvTemplate = record.tvTemplate,
                        family = record.family,
                        tier = record.tier
                    )
                )
            },
            knownHosts = { library.customNativeRecords().map { it.homeUrl } }
        )
    }

    val settings: SettingsStore by lazy { SettingsStore(getSharedPreferences("nova_settings", MODE_PRIVATE)) }
    /**
     * Source mesh (52-system contract). A producer of its own: it has its own
     * supervisor, its own per-session budget and its own results. Nothing else
     * in the app waits for it, and it waits for nothing.
     */
    val mesh: dev.nova.tv.finder.mesh.MeshSupervisor by lazy {
        dev.nova.tv.finder.mesh.MeshSupervisor(dev.nova.tv.finder.mesh.MeshRegistry.default())
    }

    val library: LibraryStore by lazy { LibraryStore(getSharedPreferences("nova_library", MODE_PRIVATE)) }
    val repository: CatalogRepository by lazy { CatalogRepository(addonClient, settings) }
    val zeroPlayFinder: SourceFinder by lazy { SourceFinder(http, addonClient) }
    val stremioFinder: StremioFinder by lazy { StremioFinder(http) }
    val probe: StreamProbe by lazy { StreamProbe(http.okHttp) }

    /** Dedicated Media3 HLS/M3U8 offline downloader with non-evicting cache. */
    val hlsDownloads: dev.nova.tv.download.HlsDownloadEngine by lazy {
        dev.nova.tv.download.HlsDownloadEngine(
            context = this,
            cacheDir = File(getExternalFilesDir(null) ?: filesDir, "Downloads"),
            httpClient = http.okHttp
        )
    }

    /**
     * Offline downloads. Files live in app-specific external storage, which
     * needs no runtime permission and is removed with the app.
     */
    val downloads: DownloadManager by lazy {
        DownloadManager(
            dir = File(getExternalFilesDir(null) ?: filesDir, "Downloads"),
            client = http.okHttp,
            scope = appScope,
            meteredProvider = { isNetworkMetered() },
            hlsEngine = hlsDownloads
        )
    }

    /** True on a metered connection (mobile data); downloads pause there. */
    private fun isNetworkMetered(): Boolean = runCatching {
        val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
            as android.net.ConnectivityManager
        cm.isActiveNetworkMetered
    }.getOrDefault(false)

    /**
     * §58: the Streamflix extractor registry is now the single source
     * resolution path (98 upstream extractors + Nova's §57 additions).
     * The WebView sniff hook generalises the old EmbedWebProtocols
     * stages (VidLink fetch-hook, VidSrc.ru /file2/ intercept, generic
     * media sniff for PStream/MovieSrc) into (mediaUrl, referer) pairs
     * for the registry's WebView-only extractors.
     */
    val embedWeb: dev.nova.tv.finder.website.EmbedWebProtocols by lazy {
        dev.nova.tv.finder.website.EmbedWebProtocols(this)
    }
    val extractorRegistry: ExtractorRegistry by lazy {
        ExtractorRegistry(
            http = http,
            webSniff = { url -> embedWeb.extract(url).map { it.url to it.referer } },
            webSniffRich = { url -> embedWeb.extract(url) }
        )
    }

    /** Sandboxed WebView JS runtime for user-added Nuvio direct-server manifests. */
    val jsPluginRuntime: dev.nova.tv.finder.engines.NuvioJsPluginRuntime by lazy {
        dev.nova.tv.finder.engines.NuvioJsPluginRuntime(
            context = this,
            http = http,
            scriptCache = dev.nova.tv.finder.engines.NuvioJsPluginRuntime.FileScriptCache(
                File(filesDir, "plugin_js_cache")
            )
        )
    }

    /** Unified 9-engine orchestrator: health circuit breakers, parallel race,
     *  deep HLS-segment validator, live CDN dedupe/ranker, JSON recipe pack,
     *  expiry-aware title stream cache, 15,000-entry server pool, HTTPS
     *  multi-registry loader, and sandboxed Nuvio JS plugin runner. */
    val sourceOrchestrator: SourceEngineOrchestrator by lazy {
        SourceEngineOrchestrator.create(
            http = http,
            healthStore = ProviderHealthEngine.FileHealthStore(File(filesDir, "provider_health.json")),
            cacheStore = TitleStreamCacheEngine.FileCacheStore(File(filesDir, "title_stream_cache.json")),
            poolStore = ServerPoolEngine.FilePoolEngineStore(File(filesDir, "server_pool_10k.json")),
            registryStore = SourceRegistryEngine.FileRegistryStore(File(filesDir, "source_registries.json")),
            dynamicStore = DynamicServerPoolEngine.FileDynamicStore(File(filesDir, "dynamic_server_pool.json")),
            jsRuntime = jsPluginRuntime
        )
    }

    /**
     * Repo-backed FMHY server-catalog coordinator: instant bundled seed (zero
     * network), then conditional raw-GitHub refresh (ETag, 6h min interval,
     * exponential backoff) and death/404 self-healing on top of
     * [DynamicServerPoolEngine] quarantine + standby promotion.
     */
    val fmhyServerOrchestrator: FmhyServerOrchestrator by lazy {
        FmhyServerOrchestrator(this, http, sourceOrchestrator.dynamicPool).also { orch ->
            sourceOrchestrator.serverCatalogFeedback = orch
        }
    }

    /** Auto-generated per-device token store for Mr. Nova (zero manual key creation for 1,000+ users). */
    val mrNovaDeviceAuth: MrNovaDeviceAuth by lazy {
        MrNovaDeviceAuth(getSharedPreferences("mr_nova_device", MODE_PRIVATE))
    }

    /** Live Supabase Edge Function gateway client (free-only routes, zero secrets in APK). */
    val mrNovaGateway: MrNovaGatewayClient by lazy {
        MrNovaGatewayClient(
            baseClient = http.okHttp,
            logger = { msg -> dev.nova.tv.data.repo.DiagTrace.log("MR_NOVA", msg) }
        )
    }

    /** Zero-signup, per-device-IP free LLM router (Pollinations / LLM7 / OVH / Kilo). */
    val mrNovaKeylessRouter: MrNovaKeylessRouter by lazy {
        MrNovaKeylessRouter(
            baseClient = http.okHttp,
            logger = { msg -> dev.nova.tv.data.repo.DiagTrace.log("MR_NOVA", msg) }
        )
    }

    /** 7-agent deterministic Orchestrator powering Mr. Nova on both TV and Mobile. */
    val mrNovaOrchestrator: MrNovaOrchestrator by lazy {
        MrNovaOrchestrator(
            gateway = mrNovaGateway,
            deviceAuth = mrNovaDeviceAuth,
            platform = if (packageName.contains("mobile", ignoreCase = true)) "mobile" else "tv",
            appVersion = BuildConfig.VERSION_NAME,
            keylessRouter = mrNovaKeylessRouter
        )
    }

    /** One engine for the whole app so discovery and probes are cached across titles. */
    val engine: SourceEngine by lazy {
        SourceEngine(
            library, probe,
            siteFinder = ServerFinder(this),
            serverEngine = serverPlaybackEngine,
            http = http,
            orchestrator = sourceOrchestrator,
            pageHydrator = { url -> embedWeb.hydratePage(url) }
        )
    }

    /** Server playback engine (§50, §58 registry-backed): check-on-click
     *  resolution for the native servers, backed by the 5-engine orchestrator. */
    val serverPlaybackEngine: ServerPlaybackEngine by lazy {
        ServerPlaybackEngine(extractorRegistry, orchestrator = sourceOrchestrator)
    }

    /**
     * Artwork goes through the same guarded OkHttp client as addon calls, so a
     * poster URL from an addon cannot reach a private address either.
     */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient { http.imageHttp }
        .crossfade(true)
        .respectCacheHeaders(false)
        .build()

    /**
     * Local warm-up: the steps the launch animation waits for.
     *
     * All four are offline — the roster is already in preferences, the addon
     * roster is a bundled seed plus the installed list, the anchors are promoted
     * from the FMHY catalogue that ships in assets — so the animation's window is
     * never spent on a network round trip it cannot control.
     */
    private fun warmUpStep(step: String) {
        dev.nova.tv.ui.components.WarmUp.mark(step)
    }

    private fun beginWarmUp() {
        appScope.launch(Dispatchers.IO) {
            runCatching {
                val roster = library.nativeSweepTargets()
                if (roster.isNotEmpty()) {
                    dev.nova.tv.ui.components.WarmUp.noteSources(roster.size)
                    warmUpStep(WARMUP_ROSTER)
                }
                val addons = runCatching { addonManagerStore.activeAddons() }.getOrDefault(emptyList())
                dev.nova.tv.ui.components.WarmUp.noteSources(roster.size + addons.size)
                warmUpStep(WARMUP_ADDONS)
                // Hardcoded primaries, registered before the animation ends:
                // Eclipsia publishes a plugin repository (52 real scrapers), not
                // an addon manifest, so it belongs in the registry lane and is
                // registered here, offline. The auto-scraper is already an addon
                // row from PrimaryAddons.pinned inside the store's bundle.
                val primary = runCatching {
                    dev.nova.addon.PrimaryAddons.registries.forEach { (url, label) ->
                        sourceOrchestrator.registries.addRegistry(url, label)
                    }
                    addonManagerStore.activeAddons().count {
                        dev.nova.addon.PrimaryAddons.isPinned(it.id, it.manifestUrl)
                    }
                }.getOrDefault(0)
                dev.nova.tv.data.repo.DiagTrace.log(
                    "PRIMARY",
                    "pinned addons=" + primary + " registries=" + dev.nova.addon.PrimaryAddons.registries.size
                )
                // Anchors may already be in the pool from the last run; promoting
                // again is idempotent and lets the animation finish even before
                // the FMHY seed job reaches its turn.
                val promoted = runCatching {
                    sourceOrchestrator.dynamicPool.promoteAnchorFamilies(
                        dev.nova.tv.finder.website.AnchorFleet.FAMILIES
                    )
                }.getOrDefault(0)
                if (promoted > 0) warmUpStep(WARMUP_ANCHORS)
                dev.nova.tv.data.repo.DiagTrace.log(
                    "WARMUP",
                    "begin roster=" + roster.size + " addons=" + addons.size + " anchorsPromoted=" + promoted
                )
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Install Conscrypt (BoringSSL TLS 1.3) at provider slot 1 before any
        // OkHttp client initializes (Flixclusive / Streamflix / Nuvio parity).
        runCatching {
            java.security.Security.insertProviderAt(org.conscrypt.Conscrypt.newProvider(), 1)
        }
        // Evict stale pooled sockets whenever DNS provider/cache resets (ARVIO pattern).
        dev.nova.tv.data.remote.NovaDns.onChange = { http.evictPools() }
        // Crash capture FIRST: every uncaught exception from here on is
        // persisted to filesDir/crashes and readable in Sources ->
        // Diagnostics on the next launch.
        CrashLog.install(filesDir)
        dev.nova.tv.data.repo.DiagTrace.install(filesDir)
        dev.nova.tv.data.repo.DiagTrace.log("BOOT", "app start pkg=" + packageName + " process=" + android.os.Process.myPid())
        CrashLog.contextSupplier = {
            AssistantMemory.snapshot().takeLast(20)
                .joinToString("\n") { "${it.tag}: ${it.message}" }
        }
        instance = this
        runCatching { beginWarmUp() }
        NovaDns.provider = settings.settings.value.dns
        // Play-first main path: do not start System B, background harvesters,
        // AddonFinder or registry syncs during detail/playback. Those are the
        // machinery that starved ExoPlayer on weak networks. The legacy branch
        // keeps all of them; toggling play-first off restores them on restart.
        val playFirstBoot = settings.settings.value.playFirst
        if (playFirstBoot) {
            dev.nova.tv.data.repo.DiagTrace.log(
                "PLAYFIRST",
                "boot main path: plane/harvesters/registry-sync disabled; deferred addon discovery enabled"
            )
            // Addons must still arrive on play-first. Quiet, deferred discovery
            // uses StremioAddonDirectory -> AddonFinder validator (25% harvest
            // budget, streaming into the probe queue, 12 workers) so source
            // counts grow without competing with the first frame.
            var lastFinderFlushMs = 0L
            val addonDiscoveryJob = appScope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(8_000L)
                runCatching {
                    val synced = addonManagerStore.syncFromFinderPool(this@NovaApplication)
                    DiagTrace.log("ADDON_FINDER", "play-first boot synced existing pool addons=$synced")
                    addonLaneEngine.prewarm(limit = 12)
                    val report = dev.nova.finder.addon.AddonFinder(
                        ctx = this@NovaApplication,
                        logger = { msg -> DiagTrace.log("ADDON_FINDER", msg) },
                        // Flush at most once every 3 s: the trace logged 20+
                        // identical `sync pool=25 ... installed=0` lines from
                        // per-batch flushes, each rewriting the pool file.
                        onFlush = {
                            val now = System.currentTimeMillis()
                            if (now - lastFinderFlushMs >= 3_000L) {
                                lastFinderFlushMs = now
                                runCatching { addonManagerStore.syncFromFinderPool(this@NovaApplication) }
                            }
                        },
                        directory = dev.nova.addon.StremioAddonDirectory()
                    ).run(
                        budgetMs = 30_000L,
                        workers = dev.nova.finder.addon.AddonFinder.QUIET_WORKERS,
                        targetPool = dev.nova.finder.addon.AddonFinder.TARGET_POOL_SIZE,
                        // Installed addons are already proven; re-validating
                        // them is what re-downloaded seven manifests 12 s after
                        // boot. The finder keeps its own pool file — this is a
                        // one-way hint, not a dependency on the addon store.
                        alreadyInstalled = addonManagerStore.activeAddons()
                            .map { it.base.trim().trimEnd('/') + "/" }
                            .toSet()
                    )
                    DiagTrace.log(
                        "ADDON_FINDER",
                        "play-first quiet discovery accepted=${report.addons} needsConfig=${report.needsConfig} " +
                            "entered=${report.entered} pool=${report.poolSize} tally=${report.tally}"
                    )
                }
                // Idle-time top-up only — never a boot-time code-search fan-out.
                runCatching { dev.nova.addon.AddonContinuousHarvester.shared(addonManagerStore).startIdleTopUp() }
            }
            // Playback stop rule: discovery pauses for the first frame, and a
            // run already in flight is cancelled rather than left to finish.
            dev.nova.tv.player.PlaybackGate.registerStopHook("addon-discovery") { addonDiscoveryJob.cancel() }
            // Idle-time enrichment only: one bounded ServerFinder round every
            // 12h, well after the first frame and never inside the detail or
            // playback lane. Verified sites install as normal catalog entries.
            appScope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(5 * 60_000L)
                val prefs = getSharedPreferences("server_idle_enrich", MODE_PRIVATE)
                val last = prefs.getLong("last_round", 0L)
                if (System.currentTimeMillis() - last < 12 * 60 * 60 * 1000L) return@launch
                prefs.edit().putLong("last_round", System.currentTimeMillis()).apply()
                runCatching {
                    val saved = engine.discoverSites(budgetMs = 25_000L)
                    DiagTrace.log("DISCOVER", "idle enrichment saved=$saved")
                }
            }
            // Servers must never wait for addons. Bundled FMHY catalog is a
            // local asset (zero network), so play-first can see the full roster
            // before the first frame; the repo refresh is conditional and
            // rate-limit safe downstream of it.
            appScope.launch(Dispatchers.IO) {
                runCatching {
                    val seeded = fmhyServerOrchestrator.seedBundled()
                    DiagTrace.log("FMHY_ORCHESTRATOR", "play-first boot seeded +$seeded ${fmhyServerOrchestrator.status()}")
                    // The ten anchor families are resident before the first
                    // title opens, not discovered on it.
                    sourceOrchestrator.dynamicPool.promoteAnchorFamilies(
                        dev.nova.tv.finder.website.AnchorFleet.FAMILIES
                    )
                    warmUpStep(WARMUP_FMHY)
                    warmUpStep(WARMUP_ANCHORS)
                }
                kotlinx.coroutines.delay(20_000L)
                // Primary sources sync themselves once the first frame is safe:
                // Eclipsia's 52 providers land in the pool through the plugin
                // lane, and the curated seed (option) adds known-live addon rows.
                runCatching {
                    val outcomes = dev.nova.addon.PrimaryAddons.registries.mapNotNull { (url, label) ->
                        sourceOrchestrator.registries.addRegistry(url, label)
                            ?.let { sourceOrchestrator.registries.syncOne(it.id) }
                    }
                    DiagTrace.log(
                        "PRIMARY",
                        "eclipsia sync " + outcomes.joinToString(", ") {
                            it.registryId + " parsed=" + it.parsedCount + " added=" + it.addedCount +
                                " err=" + it.error.ifBlank { "none" }
                        } + " pool=" + sourceOrchestrator.pool.size
                    )
                    if (dev.nova.tv.finder.ResearchFlags.isOn(dev.nova.tv.finder.ResearchOption.ADDON_LIST_SEED)) {
                        val installed = dev.nova.addon.PrimaryAddons.curated.count { url ->
                            runCatching {
                                addonManagerStore.installFromDirectory(
                                    dev.nova.addon.BundledAddon(
                                        id = url,
                                        name = url.removePrefix("https://").substringBefore('/'),
                                        manifestUrl = url,
                                        base = url.removeSuffix("/manifest.json"),
                                        source = "curated-seed"
                                    )
                                ).isSuccess
                            }.getOrDefault(false)
                        }
                        DiagTrace.log("PRIMARY", "curated addon seed installed=$installed")
                    }
                }
                runCatching {
                    val r = fmhyServerOrchestrator.refreshIfDue()
                    DiagTrace.log("FMHY_ORCHESTRATOR", "play-first boot refresh added=${r.added} notModified=${r.notModified} error=${r.error}")
                }
            }
        }
        if (!playFirstBoot) {
        // System B (nova-source-plane.md): zero-network-bytes cold boot mmap of
        // `assets/nova_plane.pack` (1,100+ compiled template slots). Runs alongside
        // System A (`sourceOrchestrator` / `SourceEngine`) as a competing fast lane.
        runCatching {
            val isTv = packageManager.hasSystemFeature("android.software.leanback")
            val plane = app.nova.plane.PlaneBoot.start(this, http.okHttp, isTv = isTv)
            DiagTrace.log(
                "PLANE",
                "boot readyMs=${app.nova.plane.api.BootTrace.planeReadyMs} rows=${app.nova.plane.api.BootTrace.packRowCount} families=${app.nova.plane.api.BootTrace.packFamilyCount} degraded=${app.nova.plane.api.BootTrace.degradedReason ?: "none"}"
            )
            if (plane.activeHosts().isEmpty()) {
                DiagTrace.log("PLANE", "empty pack — System A handles all traffic")
            }
        }
        // Immediately sync any previously discovered addons from the purple-version pool,
        // then automatically run AddonFinder in the background on startup to fill up to
        // the 10,000-addon pool without blocking the UI or playback.
        appScope.launch(Dispatchers.IO) {
            runCatching {
                val synced = addonManagerStore.syncFromFinderPool(this@NovaApplication)
                DiagTrace.log("ADDON_FINDER", "boot synced existing pool addons=$synced")
                addonLaneEngine.prewarm(limit = 16)
            }
            kotlinx.coroutines.delay(2_000L)
            runCatching {
                dev.nova.finder.addon.AddonFinder(
                    ctx = this@NovaApplication,
                    logger = { msg -> DiagTrace.log("ADDON_FINDER", msg) },
                    onFlush = { runCatching { addonManagerStore.syncFromFinderPool(this@NovaApplication) } }
                ).run(
                    budgetMs = 240_000L,
                    workers = dev.nova.finder.addon.AddonFinder.DEFAULT_WORKERS,
                    targetPool = dev.nova.finder.addon.AddonFinder.TARGET_POOL_SIZE
                )
            }
        }
        // Run the existing continuous server and addon engines alongside the
        // bounded AddonFinder. Each harvester installs safe discoveries in the
        // background; neither engine is replaced or duplicated here.
        appScope.launch(Dispatchers.IO) {
            runCatching { serverHarvester.start() }
            runCatching { dev.nova.addon.AddonContinuousHarvester.shared(addonManagerStore).start() }
        }
        // Every few days, probe the hardcoded native servers and auto-remove
        // the ones that stay dead (see NativeServerHealth).
        appScope.launch { runCatching { NativeServerHealth.sweepIfDue(http, library, this@NovaApplication) } }
        } // end legacy boot-time background machinery
        // Boot must be quiet on the play-first path: no pack/feed ingest,
        // gateway metadata refresh, registry sync, or automatic download
        // resume competing with the first frame.
        if (!playFirstBoot) {
            appScope.launch(Dispatchers.IO) {
                runCatching {
                    assets.open("nova_recipe_pack.json").bufferedReader().use { it.readText() }
                        .let { sourceOrchestrator.registries.ingestBundledPack(it, "bundled") }
                }
                runCatching {
                    assets.open("nova_verified_100.json").bufferedReader().use { it.readText() }
                        .let { raw ->
                            val added = sourceOrchestrator.dynamicPool.ingestFeedJson(raw)
                            DiagTrace.log("DYNAMIC_POOL", "loaded bundled verified_100 asset added=$added ${sourceOrchestrator.dynamicPool.statusSummary()}")
                        }
                }
                runCatching {
                    assets.open("nova_mega_servers.json").bufferedReader().use { it.readText() }
                        .let { raw ->
                            val added = sourceOrchestrator.dynamicPool.ingestFeedJson(raw)
                            DiagTrace.log("DYNAMIC_POOL", "loaded bundled mega_servers asset added=$added ${sourceOrchestrator.dynamicPool.statusSummary()}")
                        }
                }
                runCatching {
                    sourceOrchestrator.registries.syncAll(SourceRegistryEngine.DEFAULT_REFRESH_INTERVAL_MS)
                }
                // FMHY repo catalog: bundled seed first (offline-safe), then a
                // single conditional raw fetch guarded by ETag + backoff.
                runCatching {
                    val seeded = fmhyServerOrchestrator.seedBundled()
                    DiagTrace.log("FMHY_ORCHESTRATOR", "boot seeded +$seeded ${fmhyServerOrchestrator.status()}")
                    sourceOrchestrator.dynamicPool.promoteAnchorFamilies(
                        dev.nova.tv.finder.website.AnchorFleet.FAMILIES
                    )
                    warmUpStep(WARMUP_FMHY)
                    warmUpStep(WARMUP_ANCHORS)
                    val r = fmhyServerOrchestrator.refreshIfDue()
                    DiagTrace.log("FMHY_ORCHESTRATOR", "boot refresh added=${r.added} notModified=${r.notModified} error=${r.error}")
                }
            }
            // Dead/404 hosts are re-probed slowly on the legacy path; survivors
            // return to ACTIVE, the rest stay quarantined until the catalog
            // supplies replacements. Never runs inside the play-first lane.
            appScope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(60_000L)
                runCatching { fmhyServerOrchestrator.reprobeQuarantined(limit = 3) }
            }
            appScope.launch(Dispatchers.IO) {
                runCatching { mrNovaOrchestrator.refreshGatewayMetadata() }
            }
            // Mobile-data download pauses resume by themselves back on
            // unmetered Wi-Fi (and once at launch if already on it).
            runCatching {
                val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
                    as android.net.ConnectivityManager
                cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        if (!isNetworkMetered()) downloads.resumeMeteredPaused()
                    }
                })
            }
            if (!isNetworkMetered()) downloads.resumeMeteredPaused()
        }
    }

    companion object {
        // Warm-up step names, mirrored from WarmUp so the application can mark
        // them without importing the UI package at every call site.
        private const val WARMUP_ROSTER = "roster"
        private const val WARMUP_ADDONS = "addons"
        private const val WARMUP_ANCHORS = "anchors"
        private const val WARMUP_FMHY = "fmhy"
        lateinit var instance: NovaApplication
            private set
    }
}
