package dev.nova.tv

import dev.nova.tv.player.engine.ServerPlaybackEngine
import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import dev.nova.tv.data.remote.AddonClient
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.NovaDns
import dev.nova.tv.data.repo.CatalogRepository
import dev.nova.tv.download.DownloadManager
import dev.nova.tv.data.repo.CrashLog
import dev.nova.tv.finder.AssistantMemory
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.data.repo.SettingsStore
import dev.nova.tv.finder.SourceEngine
import dev.nova.tv.finder.streamflix.extractors.ExtractorRegistry
import dev.nova.tv.finder.SourceFinder
import dev.nova.tv.finder.StremioFinder
import dev.nova.tv.finder.servers.ServerFinder
import dev.nova.tv.finder.website.ExtractorBundle
import dev.nova.tv.finder.website.HosterExtractors
import dev.nova.tv.finder.website.ServerHealth
import dev.nova.tv.finder.website.BuiltInHealth
import dev.nova.tv.finder.website.NativeServerHealth
import dev.nova.tv.finder.website.ProviderExtractors
import dev.nova.tv.finder.website.WebEmbedSniffer
import dev.nova.tv.finder.website.WebsiteFinder
import dev.nova.tv.player.StreamProbe
import dev.nova.tv.finder.website.RemoteExtractorBundle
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

    val settings: SettingsStore by lazy { SettingsStore(getSharedPreferences("nova_settings", MODE_PRIVATE)) }
    val library: LibraryStore by lazy { LibraryStore(getSharedPreferences("nova_library", MODE_PRIVATE)) }
    val repository: CatalogRepository by lazy { CatalogRepository(addonClient, settings) }
    val zeroPlayFinder: SourceFinder by lazy { SourceFinder(http, addonClient) }
    val stremioFinder: StremioFinder by lazy { StremioFinder(http) }
    /** Rotating extractor knowledge (keys + host aliases), refreshed on launch. */
    val extractorBundle: RemoteExtractorBundle by lazy { RemoteExtractorBundle(http) }

    /** Shared embed-host extractors (website chain + Title-finder import leg). */
    val hostExtractors: HosterExtractors by lazy {
        HosterExtractors(http) { extractorBundle.current?.hostKinds ?: emptyMap() }
    }

    /** Shared tier-2 provider protocols (website chain + native-server imports). */
    val providerExtractors: ProviderExtractors by lazy {
        ProviderExtractors(http) { extractorBundle.current ?: ExtractorBundle.builtIn() }
    }

    val websiteFinder: WebsiteFinder by lazy {
        // Last-resort stage of the extraction chain: hidden WebView sniffing
        // for JS-player sites (see WebEmbedSniffer). Static stages run first.
        WebsiteFinder(
            http,
            extractors = hostExtractors,
            webSniff = { url, collectAll ->
                WebEmbedSniffer.sniff(
                    applicationContext, url,
                    timeoutMs = if (collectAll) 20_000L else WebEmbedSniffer.DEFAULT_TIMEOUT_MS,
                    stopOnFirstMedia = !collectAll
                )
            },
            bundle = extractorBundle,
            providers = providerExtractors
        )
    }
    val probe: StreamProbe by lazy { StreamProbe(http.okHttp) }

    /**
     * Offline downloads. Files live in app-specific external storage, which
     * needs no runtime permission and is removed with the app.
     */
    val downloads: DownloadManager by lazy {
        DownloadManager(
            dir = File(getExternalFilesDir(null) ?: filesDir, "Downloads"),
            client = http.okHttp,
            scope = appScope,
            meteredProvider = { isNetworkMetered() }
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
        ExtractorRegistry(http, webSniff = { url ->
            embedWeb.extract(url).map { it.url to it.referer }
        })
    }

    /** One engine for the whole app so discovery and probes are cached across titles. */
    val engine: SourceEngine by lazy {
        SourceEngine(
            library, probe,
            siteFinder = ServerFinder(this), serverEngine = serverPlaybackEngine
        )
    }

    /** Server playback engine (§50, §58 registry-backed): check-on-click
     *  resolution for the native servers. */
    val serverPlaybackEngine: ServerPlaybackEngine by lazy {
        ServerPlaybackEngine(extractorRegistry)
    }

    /**
     * Artwork goes through the same guarded OkHttp client as addon calls, so a
     * poster URL from an addon cannot reach a private address either.
     */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient { http.okHttp }
        .crossfade(true)
        .respectCacheHeaders(false)
        .build()

    override fun onCreate() {
        super.onCreate()
        // Crash capture FIRST: every uncaught exception from here on is
        // persisted to filesDir/crashes and readable in Sources ->
        // Diagnostics on the next launch.
        CrashLog.install(filesDir)
        CrashLog.contextSupplier = {
            AssistantMemory.snapshot().takeLast(20)
                .joinToString("\n") { "${it.tag}: ${it.message}" }
        }
        instance = this
        NovaDns.provider = settings.settings.value.dns
        // Refresh the remote extractor bundle (rotating keys/host aliases);
        // failures keep the last good or built-in copy.
        appScope.launch { runCatching { extractorBundle.refresh() } }
        // Every few days, probe the hardcoded native servers and auto-remove
        // the ones that stay dead (see NativeServerHealth).
        appScope.launch { runCatching { NativeServerHealth.sweepIfDue(http, library) } }
        appScope.launch { runCatching { ServerHealth.sweepIfDue(http, library) } }
        appScope.launch { runCatching { BuiltInHealth.sweepIfDue(http, library) } }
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

    companion object {
        lateinit var instance: NovaApplication
            private set
    }
}
