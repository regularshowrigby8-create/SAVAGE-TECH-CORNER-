# Nova — full source code, both flavours (TV + Mobile)

Snapshot of `regularshowrigby8-create/SAVAGE-TECH-CORNER-` at commit `933631c` (2026-12-22). One file per code block; paths are relative to `nova-tv/android/`.

**Includes every modification applied in this session**, notably:

- **ServerEngine** player engine + NovaPlayer wiring, stall keep-or-change cards, seek ladder, 8s startup
- **Downloads hardening** (persisted range decision, stall retry, metered pause, finish-size verification)
- **Audio lanes** in both source sheets; **subtitle axes** (font/colour/border, 175%) in both panels
- **Quality**: video tracks published + selectable, Auto/1080p/4k ceiling, Quality panels + settings rows
- **Home**: cross-shelf dedupe, "Because you watched" shelf, long-press Continue Watching removal
- **Search**: TMDB direct search (key-gated); **Verifier** known-bad host skip; **dead-addon prune**
- **TV Downloads screen**; UI-wiring audit fixes (PasteLinkSheet, Server badges, TV Download button)
- **Audit-rerun fixes** (verified against repo): missing imports (pow, WebEmbedSniffer, VideoTrackItem, LaunchedEffect, height), HosterExtractors 12 Host entries + JSON helpers, StringArrayDeobfuscator mapNotNull, AddonClient resources as objects, unused tv.foundation/media3.ffmpeg deps dropped
- **Paste persistence**: a pasted link that yields servers saves the site (LibraryStore) until the user deletes it in Sources
- **CI compile fixes**: ProviderProtocols key type, safe-call in WebEmbedSniffer, tracked playback rate + setMaxVideoSize (Media3 1.9), material-icons-extended, public VM companion; Streamtape token URL; BingeBox ?s=&e= addressing; PackerUnpackerTest payload typo
- **Round-2 micro-fixes**: ServerEngine bounded LRU maps (256), ExoPlayerEngine idle poll relaxation, VM openTitle job cancels

**125 files · 21,222 lines · builds green in GitHub Actions (tests + TV/Mobile debug+release)**

## Contents

### 1 · Shared code — `src/main` (both flavours: engine, player, finder, data, download, main UI)

- [`app/src/main/java/dev/nova/tv/NovaApplication.kt`](#app-src-main-java-dev-nova-tv-novaapplication-kt)
- [`app/src/main/java/dev/nova/tv/data/model/Models.kt`](#app-src-main-java-dev-nova-tv-data-model-models-kt)
- [`app/src/main/java/dev/nova/tv/data/model/NovaAddon.kt`](#app-src-main-java-dev-nova-tv-data-model-novaaddon-kt)
- [`app/src/main/java/dev/nova/tv/data/remote/AddonClient.kt`](#app-src-main-java-dev-nova-tv-data-remote-addonclient-kt)
- [`app/src/main/java/dev/nova/tv/data/remote/HttpClient.kt`](#app-src-main-java-dev-nova-tv-data-remote-httpclient-kt)
- [`app/src/main/java/dev/nova/tv/data/remote/NovaDns.kt`](#app-src-main-java-dev-nova-tv-data-remote-novadns-kt)
- [`app/src/main/java/dev/nova/tv/data/repo/CatalogRepository.kt`](#app-src-main-java-dev-nova-tv-data-repo-catalogrepository-kt)
- [`app/src/main/java/dev/nova/tv/data/repo/LibraryStore.kt`](#app-src-main-java-dev-nova-tv-data-repo-librarystore-kt)
- [`app/src/main/java/dev/nova/tv/data/repo/SettingsStore.kt`](#app-src-main-java-dev-nova-tv-data-repo-settingsstore-kt)
- [`app/src/main/java/dev/nova/tv/download/DownloadManager.kt`](#app-src-main-java-dev-nova-tv-download-downloadmanager-kt)
- [`app/src/main/java/dev/nova/tv/finder/DualAudio.kt`](#app-src-main-java-dev-nova-tv-finder-dualaudio-kt)
- [`app/src/main/java/dev/nova/tv/finder/FinderRules.kt`](#app-src-main-java-dev-nova-tv-finder-finderrules-kt)
- [`app/src/main/java/dev/nova/tv/finder/SourceEngine.kt`](#app-src-main-java-dev-nova-tv-finder-sourceengine-kt)
- [`app/src/main/java/dev/nova/tv/finder/SourceFinder.kt`](#app-src-main-java-dev-nova-tv-finder-sourcefinder-kt)
- [`app/src/main/java/dev/nova/tv/finder/StremioFinder.kt`](#app-src-main-java-dev-nova-tv-finder-stremiofinder-kt)
- [`app/src/main/java/dev/nova/tv/finder/pool/ServerHarvester.kt`](#app-src-main-java-dev-nova-tv-finder-pool-serverharvester-kt)
- [`app/src/main/java/dev/nova/tv/finder/pool/ServerPool.kt`](#app-src-main-java-dev-nova-tv-finder-pool-serverpool-kt)
- [`app/src/main/java/dev/nova/tv/finder/servers/Admission.kt`](#app-src-main-java-dev-nova-tv-finder-servers-admission-kt)
- [`app/src/main/java/dev/nova/tv/finder/servers/Discovery.kt`](#app-src-main-java-dev-nova-tv-finder-servers-discovery-kt)
- [`app/src/main/java/dev/nova/tv/finder/servers/FreshSearch.kt`](#app-src-main-java-dev-nova-tv-finder-servers-freshsearch-kt)
- [`app/src/main/java/dev/nova/tv/finder/servers/Net.kt`](#app-src-main-java-dev-nova-tv-finder-servers-net-kt)
- [`app/src/main/java/dev/nova/tv/finder/servers/Pool.kt`](#app-src-main-java-dev-nova-tv-finder-servers-pool-kt)
- [`app/src/main/java/dev/nova/tv/finder/servers/RoundLog.kt`](#app-src-main-java-dev-nova-tv-finder-servers-roundlog-kt)
- [`app/src/main/java/dev/nova/tv/finder/servers/ServerFinder.kt`](#app-src-main-java-dev-nova-tv-finder-servers-serverfinder-kt)
- [`app/src/main/java/dev/nova/tv/finder/servers/Similarity.kt`](#app-src-main-java-dev-nova-tv-finder-servers-similarity-kt)
- [`app/src/main/java/dev/nova/tv/finder/servers/Types.kt`](#app-src-main-java-dev-nova-tv-finder-servers-types-kt)
- [`app/src/main/java/dev/nova/tv/finder/servers/Verifier.kt`](#app-src-main-java-dev-nova-tv-finder-servers-verifier-kt)
- [`app/src/main/java/dev/nova/tv/finder/website/HosterExtractors.kt`](#app-src-main-java-dev-nova-tv-finder-website-hosterextractors-kt)
- [`app/src/main/java/dev/nova/tv/finder/website/PackerUnpacker.kt`](#app-src-main-java-dev-nova-tv-finder-website-packerunpacker-kt)
- [`app/src/main/java/dev/nova/tv/finder/website/ProviderProtocols.kt`](#app-src-main-java-dev-nova-tv-finder-website-providerprotocols-kt)
- [`app/src/main/java/dev/nova/tv/finder/website/RemoteExtractorBundle.kt`](#app-src-main-java-dev-nova-tv-finder-website-remoteextractorbundle-kt)
- [`app/src/main/java/dev/nova/tv/finder/website/StringArrayDeobfuscator.kt`](#app-src-main-java-dev-nova-tv-finder-website-stringarraydeobfuscator-kt)
- [`app/src/main/java/dev/nova/tv/finder/website/WebEmbedSniffer.kt`](#app-src-main-java-dev-nova-tv-finder-website-webembedsniffer-kt)
- [`app/src/main/java/dev/nova/tv/finder/website/WebsiteFinder.kt`](#app-src-main-java-dev-nova-tv-finder-website-websitefinder-kt)
- [`app/src/main/java/dev/nova/tv/finder/website/WebsiteRules.kt`](#app-src-main-java-dev-nova-tv-finder-website-websiterules-kt)
- [`app/src/main/java/dev/nova/tv/player/BufferingMeter.kt`](#app-src-main-java-dev-nova-tv-player-bufferingmeter-kt)
- [`app/src/main/java/dev/nova/tv/player/ChromeController.kt`](#app-src-main-java-dev-nova-tv-player-chromecontroller-kt)
- [`app/src/main/java/dev/nova/tv/player/ImportedTimings.kt`](#app-src-main-java-dev-nova-tv-player-importedtimings-kt)
- [`app/src/main/java/dev/nova/tv/player/NovaPlayer.kt`](#app-src-main-java-dev-nova-tv-player-novaplayer-kt)
- [`app/src/main/java/dev/nova/tv/player/PlaybackRates.kt`](#app-src-main-java-dev-nova-tv-player-playbackrates-kt)
- [`app/src/main/java/dev/nova/tv/player/PlayerState.kt`](#app-src-main-java-dev-nova-tv-player-playerstate-kt)
- [`app/src/main/java/dev/nova/tv/player/StreamProbe.kt`](#app-src-main-java-dev-nova-tv-player-streamprobe-kt)
- [`app/src/main/java/dev/nova/tv/player/StreamRanker.kt`](#app-src-main-java-dev-nova-tv-player-streamranker-kt)
- [`app/src/main/java/dev/nova/tv/player/SubtitleStyle.kt`](#app-src-main-java-dev-nova-tv-player-subtitlestyle-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/PlayerEngine.kt`](#app-src-main-java-dev-nova-tv-player-engine-playerengine-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/PlayerEngineFactory.kt`](#app-src-main-java-dev-nova-tv-player-engine-playerenginefactory-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/PlayerEngineModels.kt`](#app-src-main-java-dev-nova-tv-player-engine-playerenginemodels-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/PlayerEngineType.kt`](#app-src-main-java-dev-nova-tv-player-engine-playerenginetype-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/ServerEngine.kt`](#app-src-main-java-dev-nova-tv-player-engine-serverengine-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/SourceFailoverPolicy.kt`](#app-src-main-java-dev-nova-tv-player-engine-sourcefailoverpolicy-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/exoplayer/AudioDecoderFallback.kt`](#app-src-main-java-dev-nova-tv-player-engine-exoplayer-audiodecoderfallback-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/exoplayer/ExoPlayerEngine.kt`](#app-src-main-java-dev-nova-tv-player-engine-exoplayer-exoplayerengine-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/exoplayer/NovaExoPlayerFactory.kt`](#app-src-main-java-dev-nova-tv-player-engine-exoplayer-novaexoplayerfactory-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/exoplayer/NovaRenderersFactory.kt`](#app-src-main-java-dev-nova-tv-player-engine-exoplayer-novarenderersfactory-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/exoplayer/PlaybackBufferProfile.kt`](#app-src-main-java-dev-nova-tv-player-engine-exoplayer-playbackbufferprofile-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/exoplayer/SurroundAudioRecovery.kt`](#app-src-main-java-dev-nova-tv-player-engine-exoplayer-surroundaudiorecovery-kt)
- [`app/src/main/java/dev/nova/tv/player/engine/exoplayer/VodLoadErrorHandlingPolicy.kt`](#app-src-main-java-dev-nova-tv-player-engine-exoplayer-vodloaderrorhandlingpolicy-kt)
- [`app/src/main/java/dev/nova/tv/player/preload/FragmentPlan.kt`](#app-src-main-java-dev-nova-tv-player-preload-fragmentplan-kt)
- [`app/src/main/java/dev/nova/tv/player/preload/FragmentPreloader.kt`](#app-src-main-java-dev-nova-tv-player-preload-fragmentpreloader-kt)
- [`app/src/main/java/dev/nova/tv/ui/components/NovaComponents.kt`](#app-src-main-java-dev-nova-tv-ui-components-novacomponents-kt)
- [`app/src/main/java/dev/nova/tv/ui/components/Shimmer.kt`](#app-src-main-java-dev-nova-tv-ui-components-shimmer-kt)
- [`app/src/main/java/dev/nova/tv/ui/focus/ArvioDpadFocus.kt`](#app-src-main-java-dev-nova-tv-ui-focus-arviodpadfocus-kt)
- [`app/src/main/java/dev/nova/tv/ui/focus/NovaDpad.kt`](#app-src-main-java-dev-nova-tv-ui-focus-novadpad-kt)
- [`app/src/main/java/dev/nova/tv/ui/focus/PivotScroll.kt`](#app-src-main-java-dev-nova-tv-ui-focus-pivotscroll-kt)
- [`app/src/main/java/dev/nova/tv/ui/nav/NovaNav.kt`](#app-src-main-java-dev-nova-tv-ui-nav-novanav-kt)
- [`app/src/main/java/dev/nova/tv/ui/player/BufferingOverlay.kt`](#app-src-main-java-dev-nova-tv-ui-player-bufferingoverlay-kt)
- [`app/src/main/java/dev/nova/tv/ui/player/PanelOption.kt`](#app-src-main-java-dev-nova-tv-ui-player-paneloption-kt)
- [`app/src/main/java/dev/nova/tv/ui/player/PlayerSurface.kt`](#app-src-main-java-dev-nova-tv-ui-player-playersurface-kt)
- [`app/src/main/java/dev/nova/tv/ui/screens/NovaApp.kt`](#app-src-main-java-dev-nova-tv-ui-screens-novaapp-kt)
- [`app/src/main/java/dev/nova/tv/ui/screens/NovaBrowse.kt`](#app-src-main-java-dev-nova-tv-ui-screens-novabrowse-kt)
- [`app/src/main/java/dev/nova/tv/ui/screens/NovaDetail.kt`](#app-src-main-java-dev-nova-tv-ui-screens-novadetail-kt)
- [`app/src/main/java/dev/nova/tv/ui/screens/NovaHome.kt`](#app-src-main-java-dev-nova-tv-ui-screens-novahome-kt)
- [`app/src/main/java/dev/nova/tv/ui/screens/NovaKeyboard.kt`](#app-src-main-java-dev-nova-tv-ui-screens-novakeyboard-kt)
- [`app/src/main/java/dev/nova/tv/ui/screens/NovaPlayerHost.kt`](#app-src-main-java-dev-nova-tv-ui-screens-novaplayerhost-kt)
- [`app/src/main/java/dev/nova/tv/ui/screens/NovaSources.kt`](#app-src-main-java-dev-nova-tv-ui-screens-novasources-kt)
- [`app/src/main/java/dev/nova/tv/ui/screens/NovaViewModel.kt`](#app-src-main-java-dev-nova-tv-ui-screens-novaviewmodel-kt)
- [`app/src/main/java/dev/nova/tv/ui/theme/NovaTheme.kt`](#app-src-main-java-dev-nova-tv-ui-theme-novatheme-kt)
- [`app/src/main/AndroidManifest.xml`](#app-src-main-androidmanifest-xml)
- [`app/src/main/res/values/colors.xml`](#app-src-main-res-values-colors-xml)
- [`app/src/main/res/values/strings.xml`](#app-src-main-res-values-strings-xml)
- [`app/src/main/res/values/themes.xml`](#app-src-main-res-values-themes-xml)
- [`app/src/main/res/values-v27/themes.xml`](#app-src-main-res-values-v27-themes-xml)
- [`app/src/main/res/xml/network_security_config.xml`](#app-src-main-res-xml-network-security-config-xml)

### 2 · TV flavour — `src/tv`

- [`app/src/tv/java/dev/nova/tv/ui/NovaActivity.kt`](#app-src-tv-java-dev-nova-tv-ui-novaactivity-kt)
- [`app/src/tv/AndroidManifest.xml`](#app-src-tv-androidmanifest-xml)

### 3 · Mobile flavour — `src/mobile`

- [`app/src/mobile/java/dev/nova/tv/mobile/MobileActivity.kt`](#app-src-mobile-java-dev-nova-tv-mobile-mobileactivity-kt)
- [`app/src/mobile/java/dev/nova/tv/mobile/MobileApp.kt`](#app-src-mobile-java-dev-nova-tv-mobile-mobileapp-kt)
- [`app/src/mobile/java/dev/nova/tv/mobile/MobileBrowse.kt`](#app-src-mobile-java-dev-nova-tv-mobile-mobilebrowse-kt)
- [`app/src/mobile/java/dev/nova/tv/mobile/MobileCards.kt`](#app-src-mobile-java-dev-nova-tv-mobile-mobilecards-kt)
- [`app/src/mobile/java/dev/nova/tv/mobile/MobileDetail.kt`](#app-src-mobile-java-dev-nova-tv-mobile-mobiledetail-kt)
- [`app/src/mobile/java/dev/nova/tv/mobile/MobileDownloads.kt`](#app-src-mobile-java-dev-nova-tv-mobile-mobiledownloads-kt)
- [`app/src/mobile/java/dev/nova/tv/mobile/MobileHome.kt`](#app-src-mobile-java-dev-nova-tv-mobile-mobilehome-kt)
- [`app/src/mobile/java/dev/nova/tv/mobile/MobilePlayer.kt`](#app-src-mobile-java-dev-nova-tv-mobile-mobileplayer-kt)
- [`app/src/mobile/java/dev/nova/tv/mobile/MobileSources.kt`](#app-src-mobile-java-dev-nova-tv-mobile-mobilesources-kt)
- [`app/src/mobile/java/dev/nova/tv/mobile/MobileTheme.kt`](#app-src-mobile-java-dev-nova-tv-mobile-mobiletheme-kt)
- [`app/src/mobile/AndroidManifest.xml`](#app-src-mobile-androidmanifest-xml)
- [`app/src/mobile/res/values/strings.xml`](#app-src-mobile-res-values-strings-xml)

### 4 · Gradle build files

- [`build.gradle.kts`](#build-gradle-kts)
- [`settings.gradle.kts`](#settings-gradle-kts)
- [`app/build.gradle.kts`](#app-build-gradle-kts)
- [`gradle.properties`](#gradle-properties)
- [`gradle/libs.versions.toml`](#gradle-libs-versions-toml)

### 5 · Unit tests — `src/test`

- [`app/src/test/java/dev/nova/tv/data/NovaDnsTest.kt`](#app-src-test-java-dev-nova-tv-data-novadnstest-kt)
- [`app/src/test/java/dev/nova/tv/data/UrlGuardTest.kt`](#app-src-test-java-dev-nova-tv-data-urlguardtest-kt)
- [`app/src/test/java/dev/nova/tv/download/DownloadResumeTest.kt`](#app-src-test-java-dev-nova-tv-download-downloadresumetest-kt)
- [`app/src/test/java/dev/nova/tv/finder/DualAudioTest.kt`](#app-src-test-java-dev-nova-tv-finder-dualaudiotest-kt)
- [`app/src/test/java/dev/nova/tv/finder/FinderRulesTest.kt`](#app-src-test-java-dev-nova-tv-finder-finderrulestest-kt)
- [`app/src/test/java/dev/nova/tv/finder/SizeRulesTest.kt`](#app-src-test-java-dev-nova-tv-finder-sizerulestest-kt)
- [`app/src/test/java/dev/nova/tv/finder/SourceEngineTierTest.kt`](#app-src-test-java-dev-nova-tv-finder-sourceenginetiertest-kt)
- [`app/src/test/java/dev/nova/tv/finder/StremioFinderTest.kt`](#app-src-test-java-dev-nova-tv-finder-stremiofindertest-kt)
- [`app/src/test/java/dev/nova/tv/finder/pool/ServerPoolTest.kt`](#app-src-test-java-dev-nova-tv-finder-pool-serverpooltest-kt)
- [`app/src/test/java/dev/nova/tv/finder/website/PackerUnpackerTest.kt`](#app-src-test-java-dev-nova-tv-finder-website-packerunpackertest-kt)
- [`app/src/test/java/dev/nova/tv/finder/website/Tier1ProtocolsTest.kt`](#app-src-test-java-dev-nova-tv-finder-website-tier1protocolstest-kt)
- [`app/src/test/java/dev/nova/tv/finder/website/WebsiteRulesTest.kt`](#app-src-test-java-dev-nova-tv-finder-website-websiterulestest-kt)
- [`app/src/test/java/dev/nova/tv/player/BufferingMeterTest.kt`](#app-src-test-java-dev-nova-tv-player-bufferingmetertest-kt)
- [`app/src/test/java/dev/nova/tv/player/PlaybackRatesTest.kt`](#app-src-test-java-dev-nova-tv-player-playbackratestest-kt)
- [`app/src/test/java/dev/nova/tv/player/PlayerStateTest.kt`](#app-src-test-java-dev-nova-tv-player-playerstatetest-kt)
- [`app/src/test/java/dev/nova/tv/player/SourceFailoverTest.kt`](#app-src-test-java-dev-nova-tv-player-sourcefailovertest-kt)
- [`app/src/test/java/dev/nova/tv/player/StallTrackerTest.kt`](#app-src-test-java-dev-nova-tv-player-stalltrackertest-kt)
- [`app/src/test/java/dev/nova/tv/player/StreamRankerTest.kt`](#app-src-test-java-dev-nova-tv-player-streamrankertest-kt)
- [`app/src/test/java/dev/nova/tv/player/SubtitleStyleTest.kt`](#app-src-test-java-dev-nova-tv-player-subtitlestyletest-kt)
- [`app/src/test/java/dev/nova/tv/player/engine/ServerEngineTest.kt`](#app-src-test-java-dev-nova-tv-player-engine-serverenginetest-kt)
- [`app/src/test/java/dev/nova/tv/player/preload/ContentRangeTest.kt`](#app-src-test-java-dev-nova-tv-player-preload-contentrangetest-kt)
- [`app/src/test/java/dev/nova/tv/player/preload/FragmentPlanTest.kt`](#app-src-test-java-dev-nova-tv-player-preload-fragmentplantest-kt)
- [`app/src/test/java/dev/nova/tv/ui/nav/NovaNavTest.kt`](#app-src-test-java-dev-nova-tv-ui-nav-novanavtest-kt)

## 1 · Shared code — `src/main` (both flavours: engine, player, finder, data, download, main UI)

### `app/src/main/java/dev/nova/tv/NovaApplication.kt`

```kotlin
package dev.nova.tv

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import dev.nova.tv.data.remote.AddonClient
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.NovaDns
import dev.nova.tv.finder.pool.PoolStore
import dev.nova.tv.finder.pool.ServerHarvester
import dev.nova.tv.finder.pool.ServerPool
import dev.nova.tv.data.repo.CatalogRepository
import dev.nova.tv.download.DownloadManager
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.data.repo.SettingsStore
import dev.nova.tv.finder.SourceEngine
import dev.nova.tv.finder.SourceFinder
import dev.nova.tv.finder.StremioFinder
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

    val websiteFinder: WebsiteFinder by lazy {
        // Last-resort stage of the extraction chain: hidden WebView sniffing
        // for JS-player sites (see WebEmbedSniffer). Static stages run first.
        WebsiteFinder(
            http,
            webSniff = { url, collectAll ->
                WebEmbedSniffer.sniff(
                    applicationContext, url,
                    timeoutMs = if (collectAll) 20_000L else WebEmbedSniffer.DEFAULT_TIMEOUT_MS,
                    stopOnFirstMedia = !collectAll
                )
            },
            bundle = extractorBundle
        )
    }
    val probe: StreamProbe by lazy { StreamProbe(http.okHttp) }

    /** Up to 3000 server options, saved between launches. */
    val serverPool: ServerPool by lazy {
        val file = java.io.File(filesDir, "server_pool.json")
        ServerPool(object : PoolStore {
            override fun read(): String? = if (file.exists()) file.readText() else null
            override fun write(text: String) {
                // Write then rename, so a crash mid-save never leaves half a pool.
                val tmp = java.io.File(filesDir, "server_pool.json.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(file)) { file.writeText(text); tmp.delete() }
            }
        })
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
            meteredProvider = { isNetworkMetered() }
        )
    }

    /** True on a metered connection (mobile data); downloads pause there. */
    private fun isNetworkMetered(): Boolean = runCatching {
        val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
            as android.net.ConnectivityManager
        cm.isActiveNetworkMetered
    }.getOrDefault(false)

    /** One engine for the whole app so discovery and probes are cached across titles. */
    val engine: SourceEngine by lazy {
        SourceEngine(
            repository, zeroPlayFinder, stremioFinder, websiteFinder, zeroPlayFinder, library, probe,
            pool = serverPool, harvester = ServerHarvester(http)
        )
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
        instance = this
        NovaDns.provider = settings.settings.value.dns
        // Refresh the remote extractor bundle (rotating keys/host aliases);
        // failures keep the last good or built-in copy.
        appScope.launch { runCatching { extractorBundle.refresh() } }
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
```

### `app/src/main/java/dev/nova/tv/data/model/Models.kt`

```kotlin
package dev.nova.tv.data.model

import dev.nova.tv.finder.FinderRules
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * The Stremio addon protocol is what Stremio, WuPlay, Nuvio and ARVIO all speak,
 * so it is the contract Nova is built against rather than any one vendor's API.
 * Every protocol field is optional, so every field here carries a default: a
 * malformed feed must not be able to crash the app.
 */

@Serializable
data class Manifest(
    val id: String = "",
    val name: String = "",
    val version: String = "",
    val description: String = "",
    val logo: String? = null,
    val catalogs: List<CatalogDef> = emptyList(),
    val resources: List<ResourceDef> = emptyList(),
    val types: List<String> = listOf("movie", "series"),
    @SerialName("idPrefixes") val idPrefixes: List<String>? = null,
    val behaviorHints: BehaviorHints? = null
)

@Serializable
data class BehaviorHints(
    val adult: Boolean = false,
    val p2p: Boolean = false,
    val configurable: Boolean = false
)

@Serializable
data class CatalogDef(
    val type: String = "movie",
    val id: String = "",
    val name: String = "",
    val extra: List<ExtraDef> = emptyList()
)

@Serializable
data class ExtraDef(
    val name: String = "",
    @SerialName("isRequired") val isRequired: Boolean = false,
    val options: List<String> = emptyList()
)

@Serializable
data class ResourceDef(
    val name: String = "",
    val types: List<String> = emptyList(),
    @SerialName("idPrefixes") val idPrefixes: List<String>? = null
)

@Serializable
data class MetaPreview(
    val id: String = "",
    val type: String = "movie",
    val name: String = "",
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val year: String? = null,
    val description: String = "",
    val genres: List<String> = emptyList(),
    @SerialName("imdbRating") val imdbRating: String? = null,
    @SerialName("moviedb_id") val moviedbId: Long? = null,
    @SerialName("trailerStreams") val trailerStreams: List<Trailer> = emptyList(),
    /** "139 min". Used to estimate a file's bitrate from its size. */
    val runtime: String? = null,
    val releaseInfo: String? = null,
    /** "Spain, Argentina": production countries, first is the main one (Dual Audio). */
    val country: String? = null,
    /** "Spanish, English": full metadata only; first is the original language. */
    val language: String? = null,
    /** Episodes, from the `meta` resource only (catalogue previews omit it). */
    val videos: List<Video> = emptyList()
) {
    val rating: Double get() = imdbRating?.toDoubleOrNull() ?: 0.0
    val isSeries: Boolean get() = type == "series" || type == "tv"

    /** Runtime in seconds, or 0 when the catalogue did not say. */
    val runtimeSeconds: Int
        get() = Regex("""(\d{1,4})\s*min""").find(runtime.orEmpty())?.groupValues?.get(1)?.toIntOrNull()?.times(60) ?: 0

    /** Seasons that have at least one episode, specials (season 0) last. */
    val seasons: List<Int>
        get() = videos.map { it.season }.distinct().sortedWith(compareBy({ it == 0 }, { it }))

    fun episodes(season: Int): List<Video> = videos.filter { it.season == season }.sortedBy { it.episode }

    /** One short line: "2008 · 49 min" -- the only metadata a browse card shows. */
    val shortInfo: String
        get() = listOfNotNull(
            (releaseInfo ?: year)?.takeIf { it.isNotBlank() },
            runtime?.takeIf { it.isNotBlank() }
        ).joinToString("  ·  ")
}

/** One episode of a series (`meta.videos[]`). */
@Serializable
data class Video(
    val id: String = "",
    val name: String? = null,
    val title: String? = null,
    val season: Int = 0,
    val episode: Int = 0,
    val number: Int? = null,
    val thumbnail: String? = null,
    val overview: String? = null,
    val released: String? = null
) {
    val label: String get() = (name ?: title)?.takeIf { it.isNotBlank() } ?: "Episode $episode"
}

@Serializable
data class MetaResponse(val meta: MetaPreview? = null)

@Serializable
data class Trailer(val ytId: String = "", val title: String = "")

@Serializable
data class CatalogResponse(
    val metas: List<MetaPreview> = emptyList()
)

@Serializable
data class Stream(
    val url: String? = null,
    val ytId: String? = null,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val nzbUrl: String? = null,
    val externalUrl: String? = null,
    val name: String? = null,
    val title: String? = null,
    val description: String? = null,
    val behaviorHints: StreamHints? = null,
    /** Which addon answered with this stream. Set by the repository, never parsed. */
    @Transient val sourceName: String = "",
    @Transient val sourceBase: String = ""
) {
    /**
     * True when Nova can decode this itself. The rule is the source finder's
     * (`FinderRules.classifyStream`), so the detail list, the finder and the
     * player cannot disagree about what is playable.
     *
     * The old rule only accepted URLs ending in .mp4/.m3u8/.mpd/.webm, which
     * dropped every extensionless CDN HLS link and every .mkv debrid file --
     * most real addon streams.
     */
    val isPlayable: Boolean
        get() = FinderRules.classifyStream(this) is FinderRules.Verdict.Playable

    /**
     * True for PRIMARY-tier streams: direct media resolved from one of the
     * user's own websites (see WebsiteFinder.toStream, which tags them with
     * a "website:<host>" bingeGroup). Addon/finder streams are secondary —
     * the source engine only falls back to them when no server stream for
     * the title exists or survives probing (SourceEngine.serverFirstTier).
     */
    val isWebsiteServer: Boolean
        get() = behaviorHints?.bingeGroup?.startsWith("website:") == true

    /** "1080p", "2160p", or "" when the addon did not say. */
    val quality: String
        get() = FinderRules.guessQuality(listOfNotNull(name, title, description).joinToString(" "))

    /**
     * File size in bytes, or 0 when unknown: the addon's `videoSize`, else the
     * "4.2 GB" most addons print in the title (ARVIO parseSizeToBytes).
     */
    val sizeBytes: Long
        get() = behaviorHints?.videoSize?.takeIf { it > 0 }
            ?: FinderRules.parseSizeBytes(listOfNotNull(title, name, description, behaviorHints?.filename).joinToString(" "))

    /** Request headers the addon asked for, e.g. Referer / User-Agent. */
    val requestHeaders: Map<String, String>
        get() = behaviorHints?.proxyHeaders?.request.orEmpty()

    /** A one-line label for the source picker: "Source · 1080p · 2.1 GB". */
    val label: String
        get() = listOfNotNull(
            sourceName.ifBlank { null } ?: name?.lineSequence()?.firstOrNull()?.take(32),
            quality.ifBlank { null },
            "Dual audio".takeIf { dev.nova.tv.finder.DualAudio.hasEnglishPlusOther(this) },
            FinderRules.formatSize(sizeBytes).ifBlank { null }
        ).distinct().joinToString("  ·  ").ifBlank { "Stream" }
}

@Serializable
data class StreamHints(
    val notWebReady: Boolean = false,
    val proxyHeaders: ProxyHeaders? = null,
    /** Bytes, when the addon knows (Stremio SDK `behaviorHints.videoSize`). */
    val videoSize: Long? = null,
    val filename: String? = null,
    /** Same group = same source family; autoplay-next prefers it (WuPlay / ARVIO). */
    val bingeGroup: String? = null
)

@Serializable
data class ProxyHeaders(val request: Map<String, String> = emptyMap())

/** One external subtitle file from a `subtitles` addon. */
@Serializable
data class SubtitleRef(
    val id: String = "",
    val url: String = "",
    val lang: String = ""
) {
    /** ISO 639-2 codes from OpenSubtitles ("eng") shown as-is, upper-cased. */
    val label: String get() = lang.ifBlank { "Subtitle" }.uppercase()
}

@Serializable
data class SubtitleResponse(val subtitles: List<SubtitleRef> = emptyList())
```

### `app/src/main/java/dev/nova/tv/data/model/NovaAddon.kt`

```kotlin
package dev.nova.tv.data.model

import java.net.URI

/** One installed addon: its manifest plus where it came from. */
data class NovaAddon(
    val baseUrl: String,
    val manifest: Manifest,
    val enabled: Boolean = true,
    val isBuiltIn: Boolean = false
) {
    val id: String get() = manifest.id.ifBlank { baseUrl }
    val name: String get() = manifest.name.ifBlank { hostLabel() }
    val catalogDefs: List<CatalogDef> get() = manifest.catalogs

    fun supportsCatalog(type: String): Boolean = catalogDefs.any { it.type == type }

    /** Streams are only useful if the addon actually declares the resource. */
    fun supportsStreams(): Boolean =
        manifest.resources.any { it.name.equals("stream", ignoreCase = true) }

    fun supportsMeta(): Boolean =
        manifest.resources.any { it.name.equals("meta", ignoreCase = true) }

    fun supportsSubtitles(): Boolean =
        manifest.resources.any { it.name.equals("subtitles", ignoreCase = true) }

    /**
     * Whether this addon can answer for an id. An addon that declares
     * `idPrefixes: ["kitsu"]` will only 404 on `tt...`, so it is not asked.
     */
    fun acceptsId(id: String): Boolean {
        val prefixes = manifest.idPrefixes.orEmpty() +
            manifest.resources.flatMap { it.idPrefixes.orEmpty() }
        return prefixes.isEmpty() || prefixes.any { id.startsWith(it, ignoreCase = true) }
    }

    private fun hostLabel(): String = runCatching {
        URI(baseUrl).host ?: baseUrl
    }.getOrDefault(baseUrl)

    companion object {
        /** Keyless public addon, so first launch has content with no setup. */
        const val CINEMETA_URL = "https://v3-cinemeta.strem.io"
    }
}
```

### `app/src/main/java/dev/nova/tv/data/remote/AddonClient.kt`

```kotlin
package dev.nova.tv.data.remote

import dev.nova.tv.data.model.CatalogDef
import dev.nova.tv.data.model.CatalogResponse
import dev.nova.tv.data.model.Manifest
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.NovaAddon
import dev.nova.tv.data.model.Stream
import dev.nova.tv.finder.FinderRules
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Reads the Stremio addon protocol: manifest.json, /catalog/{type}/{id}.json and
 * /stream/{type}/{id}.json.
 *
 * The protocol is lenient in practice — some addons return `resources` as objects
 * and some as bare strings, and `streams` may be absent entirely. Parsing here is
 * defensive so one odd addon cannot break the whole list.
 */
class AddonClient(private val http: HttpClient) {

    /** Plain-text GET for direct catalogue search (TMDB), with the same SSRF/traffic guards as addon traffic. */
    suspend fun fetchText(url: String): String = http.get(url)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    suspend fun loadManifest(baseUrl: String): Manifest {
        require(HttpClient.isAllowedUrl(normalise(baseUrl) + "/manifest.json")) { "That address is not allowed." }
        val raw = http.get(normalise(baseUrl) + "/manifest.json")
        val element = json.parseToJsonElement(raw)
        val obj = element.jsonObject
        // `resources` is either ["catalog","stream"] or [{"name":"stream"}].
        // Manifest.resources is List<ResourceDef>, so normalise every entry to
        // an object: keep object entries as-is, wrap bare strings as {"name": it}.
        val resources = (obj["resources"] as? JsonArray ?: JsonArray(emptyList()))
            .mapNotNull { entry ->
                when {
                    entry is JsonObject -> entry
                    entry is kotlinx.serialization.json.JsonPrimitive && entry.isString ->
                        JsonObject(mapOf("name" to entry))
                    else -> null
                }
            }
        val withResources = obj.toMutableMap().apply {
            put("resources", JsonArray(resources))
        }
        return json.decodeFromJsonElement(Manifest.serializer(), JsonObject(withResources))
    }

    suspend fun loadAddon(baseUrl: String): NovaAddon =
        NovaAddon(baseUrl = normalise(baseUrl), manifest = loadManifest(baseUrl))

    suspend fun fetchCatalog(addon: NovaAddon, catalog: CatalogDef, extra: Map<String, String> = emptyMap()): List<MetaPreview> {
        val suffix = if (extra.isEmpty()) "" else {
            "/" + extra.entries.joinToString("&") { "${it.key}=${encodeExtra(it.value)}" }
        }
        val url = normalise(addon.baseUrl) + "/catalog/${catalog.type}/${catalog.id}$suffix.json"
        readCatalog(url)?.let { return it }
        // Cinemeta moved its shelves to cinemeta-catalogs and now answers 307
        // from v3-cinemeta. OkHttp follows that, but a network that blocks the
        // new host (or the hop itself) would leave every shelf empty, so the
        // new path is also asked for directly.
        if (!isCinemeta(addon.baseUrl)) return emptyList()
        val direct = "$CINEMETA_CATALOGS/${catalog.id}/catalog/${catalog.type}/${catalog.id}$suffix.json"
        return readCatalog(direct) ?: emptyList()
    }

    /** The metas of one catalogue URL, or null when the request or parse failed. */
    private suspend fun readCatalog(url: String): List<MetaPreview>? = runCatching {
        json.decodeFromString(CatalogResponse.serializer(), http.get(url)).metas
    }.getOrNull()

    private fun isCinemeta(base: String): Boolean =
        runCatching { java.net.URI(normalise(base)).host }.getOrNull()
            ?.equals(CINEMETA_HOST, ignoreCase = true) == true

    /** `/meta/{type}/{id}.json`: full details, including the episode list. */
    suspend fun fetchMeta(addon: NovaAddon, type: String, id: String): MetaPreview? {
        val url = normalise(addon.baseUrl) + "/meta/$type/${FinderRules.streamSegment(id)}.json"
        val raw = runCatching { http.get(url, attempts = 2) }.getOrElse { return null }
        return runCatching { json.decodeFromString(dev.nova.tv.data.model.MetaResponse.serializer(), raw).meta }.getOrNull()
    }

    suspend fun fetchStreams(addon: NovaAddon, type: String, id: String): List<Stream> {
        // The id goes through streamSegment: `tt0903747:1:2` must keep its
        // colons, but anything else odd in an id is still encoded.
        val url = normalise(addon.baseUrl) + "/stream/$type/${FinderRules.streamSegment(id)}.json"
        val raw = runCatching { http.get(url, attempts = 2) }.getOrElse { return emptyList() }
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            val array = obj["streams"] as? JsonArray ?: return emptyList()
            array.mapNotNull { entry ->
                runCatching { json.decodeFromJsonElement(Stream.serializer(), entry.jsonObject) }.getOrNull()
                    ?.copy(sourceName = addon.name, sourceBase = addon.baseUrl)
            }
        }.getOrElse { emptyList() }
    }

    suspend fun fetchSubtitles(addon: NovaAddon, type: String, id: String): List<dev.nova.tv.data.model.SubtitleRef> {
        val url = normalise(addon.baseUrl) + "/subtitles/$type/${FinderRules.streamSegment(id)}.json"
        val raw = http.get(url, attempts = 1)
        return json.decodeFromString(dev.nova.tv.data.model.SubtitleResponse.serializer(), raw)
            .subtitles.filter { HttpClient.isAllowedUrl(it.url) }
            .take(40)
    }

    /**
     * Server-side search, for addons whose catalogue declares a `search`
     * extra. Before this, Search could only filter the first page of each
     * catalogue already in memory.
     */
    suspend fun searchCatalog(addon: NovaAddon, catalog: CatalogDef, query: String): List<MetaPreview> {
        return fetchCatalog(addon, catalog, mapOf("search" to query.trim()))
    }

    /** Extra values are path segments: "Sci-Fi" stays, "a b" becomes "a%20b". */
    private fun encodeExtra(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun normalise(base: String): String =
        base.trim().trimEnd('/').replace(Regex("""/manifest\.json$""", RegexOption.IGNORE_CASE), "")

    companion object {
        private const val CINEMETA_HOST = "v3-cinemeta.strem.io"
        private const val CINEMETA_CATALOGS = "https://cinemeta-catalogs.strem.io"

        /**
         * Rank streams: playable only, best quality first, and one entry per
         * request (same URL + headers) so two addons mirroring a file do not
         * show the same link twice.
         */
        fun rank(streams: List<Stream>): List<Stream> =
            streams.filter { it.isPlayable }
                .distinctBy { it.url.orEmpty().trim() to it.requestHeaders }
                .sortedWith(
                    compareByDescending<Stream> { FinderRules.qualityRank(it.quality) }
                        .thenByDescending { if (it.requestHeaders.isEmpty()) 1 else 0 }
                        .thenByDescending { if ((it.title ?: it.name).isNullOrBlank()) 0 else 1 }
                )
    }
}
```

### `app/src/main/java/dev/nova/tv/data/remote/HttpClient.kt`

```kotlin
package dev.nova.tv.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Small HTTP layer over OkHttp.
 *
 * Addon feeds are attacker-controlled input, so this class is the place the
 * safety rules live: scheme and host are checked before every request, bodies are
 * size-capped, and transient failures are retried with backoff.
 */
class HttpClient(
    private val userAgent: String = "NovaTV/1.0",
    private val maxBytes: Long = 8L * 1024 * 1024
) {
    /**
     * Shared with the player's data source so playback and addon calls reuse
     * one connection pool.
     *
     * Redirects used to be followed blindly, which made [isAllowedUrl] a
     * check on the first hop only: a public addon could 302 to
     * http://192.168.1.1/ and the response came back through the UI. The
     * network interceptor re-applies the guard on every hop.
     */
    val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        // ARVIO: a larger pool keeps video hosts' connections warm between
        // seeks and source switches; DNS is cached and IPv4-first (NovaDns).
        .connectionPool(okhttp3.ConnectionPool(24, 5, TimeUnit.MINUTES))
        .dns(NovaDns)
        .retryOnConnectionFailure(true)
        .addNetworkInterceptor { chain ->
            val url = chain.request().url.toString()
            if (!isAllowedUrl(url)) throw HttpFailure("refused unsafe redirect: $url")
            chain.proceed(chain.request())
        }
        .build()

    private val client get() = okHttp

    val agent: String get() = userAgent

    /** Thrown for anything the caller should surface to the user. */
    class HttpFailure(message: String, val status: Int? = null) : IOException(message)

    /**
     * GET a text body.
     *
     * [attempts] and [limitBytes] exist for the source finder, which probes
     * dozens of unknown hosts: one try each, and a manifest larger than
     * 160 kB is not a manifest.
     */
    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        attempts: Int = MAX_ATTEMPTS,
        limitBytes: Long = maxBytes
    ): String =
        withContext(Dispatchers.IO) {
            if (!isAllowedUrl(url)) throw HttpFailure("refused unsafe url: $url")
            var lastError: IOException? = null
            repeat(attempts.coerceIn(1, MAX_ATTEMPTS)) { attempt ->
                try {
                    return@withContext execute(url, headers, limitBytes)
                } catch (error: HttpFailure) {
                    // 4xx other than 429 is not worth retrying.
                    if (error.status != null && error.status in 400..499 && error.status != 429) throw error
                    lastError = error
                } catch (error: IOException) {
                    lastError = error
                }
                if (attempt < attempts - 1) delay(backoffMillis(attempt))
            }
            throw lastError ?: HttpFailure("request failed: $url")
        }

    private fun execute(url: String, headers: Map<String, String>, limitBytes: Long): String {
        val builder = Request.Builder().url(url).header("User-Agent", userAgent)
        headers.forEach { (key, value) -> builder.header(key, value) }
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw HttpFailure("HTTP ${response.code} for $url", response.code)
            val body = response.body ?: throw HttpFailure("empty body for $url")
            val declared = body.contentLength()
            if (declared > limitBytes) throw HttpFailure("response too large: $declared bytes")
            // Read at most limit+1 bytes, so a server that lies about (or
            // omits) Content-Length cannot make the app buffer gigabytes.
            val source = body.source()
            source.request(limitBytes + 1)
            if (source.buffer.size > limitBytes) throw HttpFailure("response too large after read")
            val text = source.buffer.readUtf8()
            return text
        }
    }

    private fun backoffMillis(attempt: Int): Long {
        val base = (400L shl attempt).coerceAtMost(8_000L)
        return (base * (0.6 + Random.nextDouble() * 0.8)).toLong()
    }

    companion object {
        private const val MAX_ATTEMPTS = 3

        /**
         * Only http/https, and never a loopback or private address. Without this
         * an addon could point the app at the user's own router or a metadata
         * service and read the response back through the UI.
         */
        fun isAllowedUrl(url: String): Boolean {
            val parsed = runCatching { java.net.URI(url) }.getOrNull() ?: return false
            val scheme = parsed.scheme?.lowercase() ?: return false
            if (scheme != "http" && scheme != "https") return false
            // A trailing dot is the same host ("localhost." resolves like
            // "localhost"), and a bare integer is still an IPv4 address
            // ("http://2130706433/" is 127.0.0.1), so neither may slip past.
            val host = parsed.host?.lowercase()?.removePrefix("[")?.removeSuffix("]")?.trimEnd('.') ?: return false
            if (host.isEmpty()) return false
            if (host.all { it.isDigit() }) return false
            if (host.startsWith("0x") && host.length > 2 && host.drop(2).all { it in '0'..'9' || it in 'a'..'f' }) return false
            if (host == "localhost" || host.endsWith(".localhost") ||
                host.endsWith(".local") || host.endsWith(".internal")
            ) return false
            if (host == "0.0.0.0") return false
            // IPv6 literals: loopback, unspecified, unique-local (fc00::/7),
            // link-local (fe80::/10) and IPv4-mapped private ranges.
            if (host.contains(':')) {
                if (host == "::1" || host == "::") return false
                if (host.startsWith("fc") || host.startsWith("fd")) return false
                if (host.startsWith("fe8") || host.startsWith("fe9") ||
                    host.startsWith("fea") || host.startsWith("feb")
                ) return false
                if (host.startsWith("::ffff:")) return isAllowedUrl("http://" + host.removePrefix("::ffff:") + "/")
            }
            val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
            val match = ipv4.find(host)
            if (match != null) {
                val octets = match.groupValues.drop(1).mapNotNull { it.toIntOrNull() }
                if (octets.size != 4) return false
                val (a, b) = octets
                if (a == 10 || a == 127) return false
                if (a == 192 && b == 168) return false
                if (a == 172 && b in 16..31) return false
                if (a == 169 && b == 254) return false
                if (a == 0) return false
                if (a == 100 && b in 64..127) return false // carrier-grade NAT
                if (octets.any { it > 255 }) return false
            }
            return true
        }
    }
}
```

### `app/src/main/java/dev/nova/tv/data/remote/NovaDns.kt`

```kotlin
// DNS-over-HTTPS resolvers are ARVIO's (network/OkHttpProvider.kt,
// https://github.com/ProdigyV21/ARVIO commit 31ce7d7, Apache License 2.0):
// Cloudflare / Google / AdGuard over HTTPS with pinned bootstrap addresses,
// falling back to the system resolver. Nova adds AUTO (system first, DoH when
// the ISP resolver fails or blocks a host), a TTL cache and IPv4-first order.
package dev.nova.tv.data.remote

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class DnsProvider(val label: String) {
    AUTO("Auto"),
    SYSTEM("System"),
    CLOUDFLARE("Cloudflare"),
    GOOGLE("Google"),
    ADGUARD("AdGuard")
}

/**
 * The resolver every Nova request uses, addon calls and video alike.
 *
 * Why it matters for buffering: a video host is looked up once per
 * connection, and segment hosts (HLS) rotate. A slow or poisoned ISP resolver
 * adds hundreds of milliseconds to every new connection, and some ISPs
 * return nothing for streaming hosts. AUTO keeps the fast path (system) and
 * only pays for DoH when the system answer is missing.
 */
object NovaDns : Dns {

    @Volatile var provider: DnsProvider = DnsProvider.AUTO

    private class Entry(val addresses: List<InetAddress>, val expiresAt: Long)
    private val cache = ConcurrentHashMap<String, Entry>()

    override fun lookup(hostname: String): List<InetAddress> {
        val key = hostname.lowercase()
        val now = System.currentTimeMillis()
        cache[key]?.takeIf { it.expiresAt > now }?.let { return it.addresses }
        // A public name that answers with a LAN or loopback address is a
        // rebinding attempt; isAllowedUrl can only judge the literal in the URL.
        // Refusing here is the connection-time check, because OkHttp resolves
        // immediately before it connects.
        val resolved = ipv4First(resolve(key)).filter(::isPublicAddress)
        if (resolved.isNotEmpty()) {
            if (cache.size > MAX_ENTRIES) cache.clear()
            cache[key] = Entry(resolved, now + TTL_MS)
        }
        return resolved
    }

    fun clearCache() = cache.clear()

    private fun resolve(host: String): List<InetAddress> {
        val choice = provider
        return when (choice) {
            DnsProvider.SYSTEM -> Dns.SYSTEM.lookup(host)
            DnsProvider.AUTO -> try {
                Dns.SYSTEM.lookup(host).ifEmpty { throw UnknownHostException(host) }
            } catch (system: UnknownHostException) {
                runCatching { cloudflare.lookup(host) }.getOrNull()?.takeIf { it.isNotEmpty() }
                    ?: runCatching { google.lookup(host) }.getOrNull()?.takeIf { it.isNotEmpty() }
                    ?: throw system
            }
            else -> try {
                doh(choice).lookup(host)
            } catch (selected: UnknownHostException) {
                // ARVIO: a DoH outage must not take the app offline.
                runCatching { Dns.SYSTEM.lookup(host) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: throw selected
            }
        }
    }

    /**
     * Many TV boxes advertise IPv6 that does not route. OkHttp tries addresses
     * in order, so a dead v6 address costs a full connect timeout first.
     */
    internal fun ipv4First(addresses: List<InetAddress>): List<InetAddress> =
        addresses.filterIsInstance<Inet4Address>() + addresses.filterNot { it is Inet4Address }

    /** False for loopback, link-local, private, CGNAT, multicast and IPv6 ULA. */
    internal fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) return false
        val raw = address.address
        // IPv6 unique-local fc00::/7 is not covered by isSiteLocalAddress.
        if (raw.size == 16 && (raw[0].toInt() and 0xfe) == 0xfc) return false
        if (raw.size == 4) {
            val first = raw[0].toInt() and 0xff
            val second = raw[1].toInt() and 0xff
            // 0.0.0.0/8 "this host" and 100.64.0.0/10 carrier-grade NAT.
            if (first == 0) return false
            if (first == 100 && second in 64..127) return false
        }
        return true
    }

    private fun doh(p: DnsProvider): Dns = when (p) {
        DnsProvider.GOOGLE -> google
        DnsProvider.ADGUARD -> adguard
        else -> cloudflare
    }

    private val cloudflare by lazy {
        build("https://cloudflare-dns.com/dns-query", "cloudflare-dns.com", listOf("1.1.1.1", "1.0.0.1"))
    }
    private val google by lazy {
        build("https://dns.google/dns-query", "dns.google", listOf("8.8.8.8", "8.8.4.4"))
    }
    private val adguard by lazy {
        build("https://dns.adguard-dns.com/dns-query", "dns.adguard-dns.com", listOf("94.140.14.14", "94.140.15.15"))
    }

    /** ARVIO buildDohDns: the DoH host itself resolves to fixed IPs, no chicken-and-egg. */
    private fun build(url: String, host: String, bootstrap: List<String>): Dns {
        val addresses = bootstrap.map { InetAddress.getByName(it) }
        val bootstrapDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                if (hostname.equals(host, ignoreCase = true)) addresses else Dns.SYSTEM.lookup(hostname)
        }
        val client = OkHttpClient.Builder()
            .dns(bootstrapDns)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
        return DnsOverHttps.Builder()
            .client(client)
            .url(url.toHttpUrl())
            .bootstrapDnsHosts(addresses)
            .post(true)
            // Private answers for public names are a DNS rebinding attempt.
            .resolvePrivateAddresses(false)
            .resolvePublicAddresses(true)
            .build()
    }

    private const val TTL_MS = 10 * 60_000L
    private const val MAX_ENTRIES = 512
}
```

### `app/src/main/java/dev/nova/tv/data/repo/CatalogRepository.kt`

```kotlin
package dev.nova.tv.data.repo

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.NovaAddon
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.data.remote.AddonClient
import dev.nova.tv.finder.FinderRules
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Owns the addon list and merges catalogues across all of them.
 *
 * Three deliberate choices:
 *  - one addon failing must not empty the shelf, so errors are collected per
 *    addon rather than thrown;
 *  - duplicates across addons are merged by id, keeping the better rating;
 *  - the user's addons are persisted. Previously [SettingsStore.saveAddons]
 *    was never called and nothing read `addonUrls`, so every addon the user
 *    added was gone on the next launch.
 */
class CatalogRepository(
    private val client: AddonClient,
    private val store: AddonUrlStore? = null
) {
    /** The persistence half of [SettingsStore], so tests can pass a fake. */
    interface AddonUrlStore {
        fun savedAddonUrls(): List<String>
        fun saveAddonUrls(urls: List<String>)
    }

    private val _addons = MutableStateFlow<List<NovaAddon>>(emptyList())
    val addons: StateFlow<List<NovaAddon>> = _addons.asStateFlow()

    private val _lastErrors = MutableStateFlow<List<String>>(emptyList())
    val lastErrors: StateFlow<List<String>> = _lastErrors.asStateFlow()

    suspend fun installDefaults() = coroutineScope {
        if (_addons.value.isNotEmpty()) return@coroutineScope
        val builtIns = FinderRules.DEFAULT_SOURCES
        val saved = store?.savedAddonUrls().orEmpty().filter { url -> builtIns.none { same(it, url) } }
        val loaded = (builtIns.map { it to true } + saved.map { it to false }).map { (url, builtIn) ->
            async {
                // One saved server that no longer answers must not hold the
                // shelf hostage: each manifest gets its own deadline.
                withTimeoutOrNull(INSTALL_TIMEOUT_MS) {
                    runCatching { client.loadAddon(url).copy(isBuiltIn = builtIn) }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull()
        _addons.value = loaded.distinctBy { it.baseUrl.lowercase() }
    }

    suspend fun add(baseUrl: String): Result<NovaAddon> = runCatching {
        val addon = client.loadAddon(baseUrl)
        require(addon.supportsStreams() || addon.catalogDefs.isNotEmpty() || addon.supportsSubtitles()) {
            "${addon.name} offers no catalogue, streams or subtitles."
        }
        _addons.value = (_addons.value.filterNot { same(it.baseUrl, addon.baseUrl) } + addon)
        persist()
        addon
    }

    fun remove(baseUrl: String) {
        _addons.value = _addons.value.filterNot { same(it.baseUrl, baseUrl) && !it.isBuiltIn }
        persist()
    }

    fun isInstalled(baseUrl: String): Boolean = _addons.value.any { same(it.baseUrl, baseUrl) }

    private fun persist() {
        store?.saveAddonUrls(_addons.value.filterNot { it.isBuiltIn }.map { it.baseUrl })
    }

    suspend fun loadRow(type: String): List<MetaPreview> = coroutineScope {
        val enabled = _addons.value.filter { it.enabled && it.supportsCatalog(type) }
        val errors = mutableListOf<String>()
        val results = enabled.map { addon ->
            async {
                val catalog = addon.catalogDefs.firstOrNull { it.type == type && it.extra.none { e -> e.isRequired } }
                    ?: return@async emptyList<MetaPreview>()
                runCatching<List<MetaPreview>> { client.fetchCatalog(addon, catalog) }
                    .onFailure { synchronized(errors) { errors += "${addon.name}: ${it.message}" } }
                    .getOrElse { emptyList() }
            }
        }.awaitAll()
        _lastErrors.value = errors
        merge(results.flatten())
    }

    /**
     * One page of one catalogue, for endless rows: Popular / Featured / New,
     * optionally narrowed to a genre, from the first addon that declares it
     * (Cinemeta for the built-in rows). `skip` is the number already shown.
     */
    suspend fun loadPage(type: String, catalogId: String, genre: String? = null, skip: Int = 0): List<MetaPreview> {
        val pair = _addons.value.filter { it.enabled }.firstNotNullOfOrNull { addon ->
            addon.catalogDefs.firstOrNull { it.type == type && it.id == catalogId }?.let { addon to it }
        } ?: return emptyList()
        val (addon, def) = pair
        if (genre == null && def.extra.any { it.isRequired && it.name == "genre" }) return emptyList()
        val extra = buildMap {
            if (genre != null) put("genre", genre)
            if (skip > 0) put("skip", skip.toString())
        }
        return withTimeoutOrNull(PAGE_TIMEOUT_MS) {
            runCatching { client.fetchCatalog(addon, def, extra) }.getOrDefault(emptyList())
        }.orEmpty().filter { it.id.isNotBlank() && it.name.isNotBlank() }
    }

    /** Genres the first matching catalogue offers ("Action", "Comedy", ...). */
    fun genres(type: String, catalogId: String = "top"): List<String> =
        _addons.value.firstNotNullOfOrNull { addon ->
            addon.catalogDefs.firstOrNull { it.type == type && it.id == catalogId }
                ?.extra?.firstOrNull { it.name == "genre" }?.options
        }.orEmpty()

    /** Full details with episodes, from the first addon that serves `meta` for this id. */
    suspend fun loadMeta(type: String, id: String): MetaPreview? {
        val addons = _addons.value.filter { it.enabled && it.supportsMeta() && it.acceptsId(id) }
        for (addon in addons) {
            val meta = withTimeoutOrNull(PAGE_TIMEOUT_MS) { client.fetchMeta(addon, type, id) }
            if (meta != null) return meta
        }
        return null
    }

    /** Ask every addon that declares a search catalogue. */
    suspend fun search(query: String): List<MetaPreview> = coroutineScope {
        if (query.isBlank()) return@coroutineScope emptyList()
        val calls = _addons.value.filter { it.enabled }.flatMap { addon ->
            addon.catalogDefs.filter { def -> def.extra.any { it.name == "search" } }
                .distinctBy { it.type }
                .map { addon to it }
        }
        val addonResults = calls.map { (addon, catalog) ->
            async {
                withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                    runCatching { client.searchCatalog(addon, catalog, query) }.getOrDefault(emptyList())
                }.orEmpty()
            }
        }.awaitAll().flatten()
        // Direct TMDB results fill gaps addon search misses; addon hits win
        // on id collisions because distinctBy keeps the first copy.
        val direct = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
            runCatching { searchDirect(query) }.getOrDefault(emptyList())
        }.orEmpty()
        (addonResults + direct).distinctBy { it.id }
    }

    /**
     * TMDB multi-search, used when no addon catalogue exposes search.
     * Dormant until [TMDB_API_KEY] is set (this build ships no key — paste a
     * free TMDB v3 key there to enable). Results use `tmdb:` ids, which
     * TMDB-catalogue addons resolve for streams.
     */
    suspend fun searchDirect(query: String): List<MetaPreview> {
        if (TMDB_API_KEY.isBlank() || query.isBlank()) return emptyList()
        val encoded = java.net.URLEncoder.encode(query.trim(), "UTF-8")
        val url = "https://api.themoviedb.org/3/search/multi?api_key=$TMDB_API_KEY&query=$encoded&include_adult=false&page=1"
        val body = client.fetchText(url)
        val results = Json.parseToJsonElement(body).jsonObject["results"]?.jsonArray ?: return emptyList()
        return results.mapNotNull { element ->
            val item = element.jsonObject
            val mediaType = item["media_type"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (mediaType != "movie" && mediaType != "tv") return@mapNotNull null
            val tmdbId = item["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = (item["title"] ?: item["name"])?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val posterPath = item["poster_path"]?.jsonPrimitive?.contentOrNull
            val backdropPath = item["backdrop_path"]?.jsonPrimitive?.contentOrNull
            val date = (item["release_date"] ?: item["first_air_date"])?.jsonPrimitive?.contentOrNull
            MetaPreview(
                id = "tmdb:$tmdbId",
                type = mediaType,
                name = name,
                poster = posterPath?.let { "https://image.tmdb.org/t/p/w342$it" },
                background = backdropPath?.let { "https://image.tmdb.org/t/p/w780$it" },
                year = date?.take(4),
                description = item["overview"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                moviedbId = tmdbId.toLongOrNull()
            )
        }
    }

    /**
     * Enabled addons whose manifest no longer answers (dead catalogue check).
     * Callers must not prune when every addon is dead — that means the
     * network is down, not that the addons are.
     */
    suspend fun deadAddons(): List<NovaAddon> = coroutineScope {
        _addons.value.filter { it.enabled }.map { addon ->
            async {
                val alive = withTimeoutOrNull(ADDON_CHECK_TIMEOUT_MS) {
                    runCatching { client.fetchText(addon.baseUrl.trimEnd('/') + "/manifest.json") }.isSuccess
                } ?: false
                if (alive) null else addon
            }
        }.awaitAll().filterNotNull()
    }

    suspend fun loadStreams(type: String, id: String): List<Stream> = coroutineScope {
        val enabled = _addons.value.filter { it.enabled && it.supportsStreams() && it.acceptsId(id) }
        val all = enabled.map { addon ->
            async {
                // One hung addon must not hold the fast path open: the caller
                // has no time bound of its own around this call.
                withTimeoutOrNull(STREAM_TIMEOUT_MS) {
                    runCatching { client.fetchStreams(addon, type, id) }.getOrDefault(emptyList())
                }.orEmpty()
            }
        }.awaitAll().flatten()
        AddonClient.rank(all)
    }

    /** External subtitles from addons that declare a `subtitles` resource (OpenSubtitles). */
    suspend fun loadSubtitles(type: String, id: String): List<SubtitleRef> = coroutineScope {
        _addons.value.filter { it.enabled && it.supportsSubtitles() }.map { addon ->
            async {
                withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                    runCatching { client.fetchSubtitles(addon, type, id) }.getOrDefault(emptyList())
                }.orEmpty()
            }
        }.awaitAll().flatten().distinctBy { it.url }
    }

    /** De-duplicate by id, preferring the higher-rated copy. */
    internal fun merge(items: List<MetaPreview>): List<MetaPreview> =
        items.groupBy { it.id }
            .mapNotNull { (_, copies) -> copies.maxByOrNull { it.rating } }
            .sortedByDescending { it.rating }

    private fun same(a: String, b: String): Boolean =
        a.trim().trimEnd('/').equals(b.trim().trimEnd('/'), ignoreCase = true)

    private companion object {
        /** Set a free TMDB v3 API key to enable direct search; blank = addon search only. */
        private const val TMDB_API_KEY = ""

        const val ADDON_CHECK_TIMEOUT_MS = 6_000L
        const val SEARCH_TIMEOUT_MS = 8_000L
        const val STREAM_TIMEOUT_MS = 10_000L
        const val PAGE_TIMEOUT_MS = 10_000L
        const val INSTALL_TIMEOUT_MS = 12_000L
    }
}
```

### `app/src/main/java/dev/nova/tv/data/repo/LibraryStore.kt`

```kotlin
package dev.nova.tv.data.repo

import android.content.SharedPreferences
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.finder.website.SavedWebsite
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** What a Continue Watching card needs, and where to resume. */
@Serializable
data class WatchProgress(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val background: String? = null,
    val season: Int = 0,
    val episode: Int = 0,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val updatedAt: Long = 0
) {
    val fraction: Float get() = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

    /** Within the last 5 % (credits) counts as finished. */
    val finished: Boolean get() = durationMs > 0 && positionMs >= durationMs * 0.95

    fun toMeta() = MetaPreview(id = id, type = type, name = name, poster = poster, background = background)
}

@Serializable
data class SavedTitle(val id: String, val type: String, val name: String, val poster: String? = null, val background: String? = null) {
    fun toMeta() = MetaPreview(id = id, type = type, name = name, poster = poster, background = background)
}

/** The source family that last played a series, so the next episode starts there. */
@Serializable
data class LastSource(val titleId: String, val bingeGroup: String? = null, val sourceBase: String = "")

@Serializable
private data class WebsiteRecord(val url: String, val name: String, val templates: List<String> = emptyList())

/**
 * ZeroPlay's library features on the device: Continue Watching, My List, the
 * last good source per series, and the user's websites. One JSON value per
 * list in SharedPreferences; nothing here needs an account.
 */
class LibraryStore(private val prefs: SharedPreferences) {

    private val json = Json { ignoreUnknownKeys = true }

    private val _progress = MutableStateFlow(read(KEY_PROGRESS, WatchProgress.serializer()))
    val progress: StateFlow<List<WatchProgress>> = _progress.asStateFlow()

    private val _myList = MutableStateFlow(read(KEY_LIST, SavedTitle.serializer()))
    val myList: StateFlow<List<SavedTitle>> = _myList.asStateFlow()

    private val _websites = MutableStateFlow(
        read(KEY_SITES, WebsiteRecord.serializer()).map { SavedWebsite(it.url, it.name, it.templates) }
    )
    val websites: StateFlow<List<SavedWebsite>> = _websites.asStateFlow()

    private val lastSources = read(KEY_LAST, LastSource.serializer()).associateBy { it.titleId }.toMutableMap()

    // -- continue watching -------------------------------------------------

    fun continueWatching(): List<WatchProgress> =
        _progress.value.filter { !it.finished && it.positionMs > MIN_POSITION_MS }.sortedByDescending { it.updatedAt }

    fun progressFor(id: String, season: Int = 0, episode: Int = 0): WatchProgress? =
        _progress.value.firstOrNull { it.id == id && it.season == season && it.episode == episode }

    fun saveProgress(p: WatchProgress) {
        if (p.positionMs < MIN_POSITION_MS && !p.finished) return
        // One entry per title: a series shows its latest episode.
        val next = listOf(p.copy(updatedAt = System.currentTimeMillis())) + _progress.value.filterNot { it.id == p.id }
        _progress.value = next.take(MAX_PROGRESS)
        write(KEY_PROGRESS, WatchProgress.serializer(), _progress.value)
    }

    fun removeProgress(id: String) {
        _progress.value = _progress.value.filterNot { it.id == id }
        write(KEY_PROGRESS, WatchProgress.serializer(), _progress.value)
    }

    // -- my list -------------------------------------------------------------

    fun inList(id: String) = _myList.value.any { it.id == id }

    fun toggleList(meta: MetaPreview): Boolean {
        val present = inList(meta.id)
        _myList.value = if (present) _myList.value.filterNot { it.id == meta.id }
        else listOf(SavedTitle(meta.id, meta.type, meta.name, meta.poster, meta.background)) + _myList.value
        write(KEY_LIST, SavedTitle.serializer(), _myList.value)
        return !present
    }

    // -- last source -----------------------------------------------------------

    fun lastSource(titleId: String): LastSource? = lastSources[titleId.substringBefore(':')]

    fun saveLastSource(titleId: String, bingeGroup: String?, sourceBase: String) {
        val key = titleId.substringBefore(':')
        lastSources[key] = LastSource(key, bingeGroup, sourceBase)
        write(KEY_LAST, LastSource.serializer(), lastSources.values.toList().takeLast(MAX_PROGRESS))
    }

    // -- websites --------------------------------------------------------------

    fun addWebsite(site: SavedWebsite) {
        _websites.value = _websites.value.filterNot { sameHost(it.url, site.url) } + site
        persistSites()
    }

    fun removeWebsite(url: String) {
        _websites.value = _websites.value.filterNot { it.url == url }
        persistSites()
    }

    private fun persistSites() =
        write(KEY_SITES, WebsiteRecord.serializer(), _websites.value.map { WebsiteRecord(it.url, it.name, it.templates) })

    private fun sameHost(a: String, b: String) = runCatching {
        java.net.URI(a).host.removePrefix("www.").equals(java.net.URI(b).host.removePrefix("www."), true)
    }.getOrDefault(false)

    fun clear() {
        prefs.edit().remove(KEY_PROGRESS).remove(KEY_LIST).remove(KEY_LAST).remove(KEY_SITES).apply()
        _progress.value = emptyList(); _myList.value = emptyList(); _websites.value = emptyList(); lastSources.clear()
    }

    private fun <T> read(key: String, serializer: kotlinx.serialization.KSerializer<T>): List<T> =
        prefs.getString(key, null)?.let { runCatching { json.decodeFromString(ListSerializer(serializer), it) }.getOrNull() }.orEmpty()

    private fun <T> write(key: String, serializer: kotlinx.serialization.KSerializer<T>, value: List<T>) {
        prefs.edit().putString(key, json.encodeToString(ListSerializer(serializer), value)).apply()
    }

    companion object {
        private const val KEY_PROGRESS = "library_progress"
        private const val KEY_LIST = "library_my_list"
        private const val KEY_LAST = "library_last_source"
        private const val KEY_SITES = "library_websites"
        private const val MAX_PROGRESS = 60
        private const val MIN_POSITION_MS = 30_000L
    }
}
```

### `app/src/main/java/dev/nova/tv/data/repo/SettingsStore.kt`

```kotlin
package dev.nova.tv.data.repo

import android.content.SharedPreferences
import dev.nova.tv.data.remote.DnsProvider
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.player.CaptionTone
import dev.nova.tv.player.SubtitleStyle
import dev.nova.tv.player.preload.PreloadMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Persisted preferences. Addon URLs are user data, never hard-coded. */
class SettingsStore(private val prefs: SharedPreferences) : CatalogRepository.AddonUrlStore {

    data class Settings(
        val addonUrls: List<String> = emptyList(),
        val autoplayNext: Boolean = true,
        /** Standard play starts at 720p: less buffering than 1080p or 4K. */
        val preferredQuality: String = "720p",
        /** Playback ceiling: auto (4K only when the link sustains it), 1080p, or 4k. */
        val qualityCeiling: String = "auto",
        val subtitleSize: Int = 100,
        /** Caption box opacity and lift off the bottom edge, see [SubtitleStyle]. */
        val subtitleBackground: Int = 55,
        val subtitleBottom: Int = 8,
        val subtitleTone: String = CaptionTone.CINEMA.name,
        /** Caption axes; null until the viewer changes them (tone presets seed them). */
        val subtitleFont: String? = null,
        val subtitleText: String? = null,
        val subtitleBorder: String? = null,
        val reduceMotion: Boolean = false,
        val volume: Float = 1f,
        val playbackRate: Float = 1f,
        val finders: Set<FinderKind> = FinderKind.entries.toSet(),
        /** FastStream-style pre-download; on by default, switched from the player. */
        val preload: PreloadMode = PreloadMode.ON,
        val dns: DnsProvider = DnsProvider.AUTO,
        /** Dual Audio picks: prefer English audio and dual/multi audio files. */
        val preferEnglishAudio: Boolean = true
    ) {
        val subtitleStyle: SubtitleStyle
            get() = SubtitleStyle.from(
                subtitleSize, subtitleBackground, subtitleBottom, subtitleTone,
                subtitleFont, subtitleText, subtitleBorder
            )
    }

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private fun load(): Settings = Settings(
        addonUrls = prefs.getString(KEY_ADDONS, null)
            ?.split("\n")
            ?.filter { it.isNotBlank() }
            ?: emptyList(),
        autoplayNext = prefs.getBoolean(KEY_AUTOPLAY, true),
        preferredQuality = prefs.getString(KEY_QUALITY, "720p") ?: "720p",
        qualityCeiling = prefs.getString(KEY_CEILING, "auto") ?: "auto",
        subtitleSize = prefs.getInt(KEY_SUBTITLE, 100),
        subtitleBackground = prefs.getInt(KEY_SUBTITLE_BG, 55),
        subtitleBottom = prefs.getInt(KEY_SUBTITLE_BOTTOM, 8),
        subtitleTone = prefs.getString(KEY_SUBTITLE_TONE, CaptionTone.CINEMA.name) ?: CaptionTone.CINEMA.name,
        subtitleFont = prefs.getString(KEY_SUBTITLE_FONT, null),
        subtitleText = prefs.getString(KEY_SUBTITLE_TEXT, null),
        subtitleBorder = prefs.getString(KEY_SUBTITLE_BORDER, null),
        reduceMotion = prefs.getBoolean(KEY_MOTION, false),
        volume = prefs.getFloat(KEY_VOLUME, 1f),
        playbackRate = prefs.getFloat(KEY_RATE, 1f),
        finders = FinderKind.entries.filter { prefs.getBoolean(KEY_FINDER + it.name, true) }.toSet(),
        preload = PreloadMode.entries.firstOrNull { it.name == prefs.getString(KEY_PRELOAD, null) } ?: PreloadMode.ON,
        dns = DnsProvider.entries.firstOrNull { it.name == prefs.getString(KEY_DNS, null) } ?: DnsProvider.AUTO,
        preferEnglishAudio = prefs.getBoolean(KEY_ENGLISH, true)
    )

    override fun savedAddonUrls(): List<String> = _settings.value.addonUrls

    override fun saveAddonUrls(urls: List<String>) = saveAddons(urls)

    fun saveAddons(urls: List<String>) {
        prefs.edit().putString(KEY_ADDONS, urls.distinct().joinToString("\n")).apply()
        _settings.value = _settings.value.copy(addonUrls = urls.distinct())
    }

    fun setAutoplayNext(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTOPLAY, enabled).apply()
        _settings.value = _settings.value.copy(autoplayNext = enabled)
    }

    fun setPreferredQuality(quality: String) {
        val normalised = quality.ifBlank { "720p" }
        prefs.edit().putString(KEY_QUALITY, normalised).apply()
        _settings.value = _settings.value.copy(preferredQuality = normalised)
    }

    fun setReduceMotion(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MOTION, enabled).apply()
        _settings.value = _settings.value.copy(reduceMotion = enabled)
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        prefs.edit().putFloat(KEY_VOLUME, clamped).apply()
        _settings.value = _settings.value.copy(volume = clamped)
    }

    fun setPlaybackRate(rate: Float) {
        val clamped = rate.coerceIn(0.25f, 3f)
        prefs.edit().putFloat(KEY_RATE, clamped).apply()
        _settings.value = _settings.value.copy(playbackRate = clamped)
    }

    fun setFinders(kinds: Set<FinderKind>) {
        val edit = prefs.edit()
        FinderKind.entries.forEach { edit.putBoolean(KEY_FINDER + it.name, it in kinds) }
        edit.apply()
        _settings.value = _settings.value.copy(finders = kinds)
    }

    fun setPreload(mode: PreloadMode) {
        prefs.edit().putString(KEY_PRELOAD, mode.name).apply()
        _settings.value = _settings.value.copy(preload = mode)
    }

    fun setQualityCeiling(ceiling: String) {
        val normalised = when (ceiling) {
            "1080p" -> "1080p"
            "4k" -> "4k"
            else -> "auto"
        }
        prefs.edit().putString(KEY_CEILING, normalised).apply()
        _settings.value = _settings.value.copy(qualityCeiling = normalised)
    }

    fun setSubtitleStyle(style: SubtitleStyle) {
        prefs.edit()
            .putInt(KEY_SUBTITLE, style.sizePercent)
            .putInt(KEY_SUBTITLE_BG, style.backgroundPercent)
            .putInt(KEY_SUBTITLE_BOTTOM, style.bottomPercent)
            .putString(KEY_SUBTITLE_TONE, style.tone.name)
            .putString(KEY_SUBTITLE_FONT, style.font.name)
            .putString(KEY_SUBTITLE_TEXT, style.textColor.name)
            .putString(KEY_SUBTITLE_BORDER, style.border.name)
            .apply()
        _settings.value = _settings.value.copy(
            subtitleSize = style.sizePercent,
            subtitleBackground = style.backgroundPercent,
            subtitleBottom = style.bottomPercent,
            subtitleTone = style.tone.name,
            subtitleFont = style.font.name,
            subtitleText = style.textColor.name,
            subtitleBorder = style.border.name
        )
    }

    fun setDns(provider: DnsProvider) {
        prefs.edit().putString(KEY_DNS, provider.name).apply()
        _settings.value = _settings.value.copy(dns = provider)
    }

    fun setPreferEnglishAudio(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENGLISH, enabled).apply()
        _settings.value = _settings.value.copy(preferEnglishAudio = enabled)
    }

    fun clear() {
        prefs.edit().clear().apply()
        _settings.value = Settings()
    }

    companion object {
        private const val KEY_ADDONS = "addon_urls"
        private const val KEY_AUTOPLAY = "autoplay_next"
        private const val KEY_QUALITY = "preferred_quality"
        private const val KEY_CEILING = "quality_ceiling"
        private const val KEY_SUBTITLE = "subtitle_size"
        private const val KEY_SUBTITLE_BG = "subtitle_background"
        private const val KEY_SUBTITLE_BOTTOM = "subtitle_bottom"
        private const val KEY_SUBTITLE_TONE = "subtitle_tone"
        private const val KEY_SUBTITLE_FONT = "subtitle_font"
        private const val KEY_SUBTITLE_TEXT = "subtitle_text_color"
        private const val KEY_SUBTITLE_BORDER = "subtitle_border"
        private const val KEY_MOTION = "reduce_motion"
        private const val KEY_VOLUME = "volume"
        private const val KEY_RATE = "playback_rate"
        private const val KEY_FINDER = "finder_"
        private const val KEY_PRELOAD = "preload_mode"
        private const val KEY_DNS = "dns_provider"
        private const val KEY_ENGLISH = "prefer_english_audio"
    }
}
```

### `app/src/main/java/dev/nova/tv/download/DownloadManager.kt`

```kotlin
package dev.nova.tv.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import android.os.StatFs
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

enum class DownloadStatus { QUEUED, RUNNING, PAUSED, DONE, FAILED }

/**
 * One offline download. [connections] is how many HTTP range requests were
 * used; 1 means the server ignored ranges and the file came down in one piece.
 */
@Serializable
data class DownloadJob(
    val id: String,
    val title: String,
    val subtitle: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val path: String = "",
    val totalBytes: Long = 0,
    val bytes: Long = 0,
    val connections: Int = 1,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val error: String = "",
    /** Bytes already on disk per range slice, so a stopped download resumes. */
    val slices: List<Long> = emptyList(),
    /**
     * Range support is decided once per download and remembered: a later
     * attempt reuses this instead of re-probing, so one odd answer cannot
     * flip the plan and discard progress already on disk.
     */
    val rangeProbed: Boolean = false,
    val rangesSupported: Boolean = false
) {
    val progress: Float get() = if (totalBytes <= 0) 0f else (bytes.toFloat() / totalBytes).coerceIn(0f, 1f)
}

/**
 * Multithreaded downloader for direct HTTP sources, the only kind Nova plays.
 *
 * A file that advertises range support is fetched over [CONNECTIONS] parallel
 * requests, each writing its own slice of the same `.part` file, so a slow
 * single connection is not the ceiling. Servers that ignore ranges fall back
 * to one stream. Files are stored in app-specific external storage, which
 * needs no permission, and are only renamed into place when complete.
 */
class DownloadManager(
    private val dir: File,
    private val client: OkHttpClient,
    private val scope: CoroutineScope,
    /** Supplied by the app (it owns connectivity), never reached for directly. */
    private val meteredProvider: () -> Boolean = { false }
) {

    /** Paused because the connection is metered; distinct from a user pause. */
    private class MeteredPause : Exception("Paused on mobile data")

    /** No progress for [STALL_MS]; retried once from the resume point. */
    private class StallException(message: String) : Exception(message)
    private val _jobs = MutableStateFlow<List<DownloadJob>>(emptyList())
    val jobs: StateFlow<List<DownloadJob>> = _jobs.asStateFlow()

    /** Touched from the main thread and from IO; completed entries remove themselves. */
    private val tasks = java.util.concurrent.ConcurrentHashMap<String, Job>()

    /**
     * The job list outlives the process. Without this file a relaunch showed an
     * empty Downloads screen and the partial bytes sat on disk with no record.
     */
    private val json = Json { ignoreUnknownKeys = true }
    private val storeFile = File(dir, "downloads.json")
    private val saveLock = Any()
    @Volatile private var lastSave = 0L

    /** Jobs the viewer explicitly resumed on a metered connection. */
    private val meteredAllowed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var lastMeteredCheckMs = 0L

    init { restore() }

    /** Returns the new job id, or null for a duplicate or non-HTTP url. */
    fun start(title: String, subtitle: String, url: String, headers: Map<String, String>): String? {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        if (_jobs.value.any { it.url == url && it.status != DownloadStatus.DONE }) return null
        val id = UUID.randomUUID().toString().take(8)
        val job = DownloadJob(
            id = id,
            title = title.ifBlank { "Nova download" },
            subtitle = subtitle,
            url = url,
            headers = headers,
            path = File(dir, fileName(title, url, id)).absolutePath
        )
        _jobs.update { it + job }
        save(force = true)
        launch(job)
        return id
    }

    fun pause(id: String) {
        val job = _jobs.value.firstOrNull { it.id == id } ?: return
        if (job.status == DownloadStatus.DONE) return
        tasks[id]?.cancel()
        update(id, force = true) { it.copy(status = DownloadStatus.PAUSED) }
    }

    fun resume(id: String) {
        val job = _jobs.value.firstOrNull { it.id == id } ?: return
        if (job.status == DownloadStatus.RUNNING || job.status == DownloadStatus.QUEUED) return
        // An explicit tap is consent to spend metered data on this job.
        meteredAllowed.add(id)
        launch(job)
    }

    /** Mobile-data pauses resume by themselves back on unmetered Wi-Fi. */
    fun resumeMeteredPaused() {
        _jobs.value.filter { it.status == DownloadStatus.PAUSED && it.error == METERED_ERROR }
            .forEach { launch(it) }
    }

    fun remove(id: String) {
        meteredAllowed.remove(id)
        tasks.remove(id)?.cancel()
        val job = _jobs.value.firstOrNull { it.id == id }
        if (job != null) {
            runCatching { File(job.path).delete() }
            runCatching { File(job.path + ".part").delete() }
        }
        _jobs.update { list -> list.filterNot { it.id == id } }
        save(force = true)
    }

    private fun launch(job: DownloadJob) {
        tasks[job.id]?.cancel()
        val task = scope.launch(Dispatchers.IO) { download(job) }
        tasks[job.id] = task
        // Only drop the entry if it is still this attempt: pause + resume can
        // start the next attempt before the cancelled one finishes unwinding,
        // and its exit used to disconnect the live job from [pause].
        task.invokeOnCompletion { if (tasks[job.id] === task) tasks.remove(job.id) }
    }

    private suspend fun download(job: DownloadJob) {
        // A trickling connection that makes no progress for a while is
        // retried once from the resume point instead of crawling forever.
        var stallRetries = 0
        while (true) {
            try {
                downloadOnce(_jobs.value.firstOrNull { it.id == job.id } ?: job)
                meteredAllowed.remove(job.id)
                return
            } catch (paused: MeteredPause) {
                update(job.id, force = true) {
                    it.copy(status = DownloadStatus.PAUSED, error = METERED_ERROR)
                }
                return
            } catch (stall: StallException) {
                stallRetries++
                if (stallRetries > 1) {
                    update(job.id, force = true) {
                        it.copy(status = DownloadStatus.FAILED, error = stall.message?.take(140) ?: "Download stalled")
                    }
                    return
                }
            }
        }
    }

    private suspend fun downloadOnce(job: DownloadJob) {
        val target = File(job.path)
        val part = File(job.path + ".part")
        // Resume where the previous attempt stopped instead of restarting at 0.
        val onDisk = bytesOnDisk(job, part)
        update(job.id, force = true) {
            it.copy(status = DownloadStatus.RUNNING, error = "", bytes = onDisk)
        }
        try {
            dir.mkdirs()
            checkMetered(job.id)
            // Range support was decided once (first attempt) and remembered
            // on the job; later attempts reuse it rather than re-probing.
            val (total, ranges) = if (job.rangeProbed) {
                job.totalBytes to job.rangesSupported
            } else {
                val probed = probe(job)
                update(job.id, force = true) {
                    it.copy(rangeProbed = true, rangesSupported = probed.second)
                }
                probed
            }
            if (total > 0) checkFreeSpace(part, total)
            val connections = if (ranges && total > 0) CONNECTIONS else 1
            // Slice offsets only describe this attempt if its shape did not
            // change; a host that stopped honouring ranges starts over.
            val slices = if (connections > 1 && job.slices.size == connections) job.slices else emptyList()
            update(job.id, force = true) {
                it.copy(
                    totalBytes = if (total > 0) total else it.totalBytes,
                    connections = connections,
                    slices = slices,
                    bytes = if (slices.isNotEmpty()) slices.sum() else onDisk
                )
            }
            if (connections > 1) {
                rangeDownload(job, part, total, slices)
            } else {
                // A previous ranged attempt pre-allocated the file to its full
                // length; a single stream must resume from the real bytes.
                if (job.connections > 1 && part.isFile) {
                    RandomAccessFile(part, "rw").use { it.setLength(job.slices.sum()) }
                }
                streamDownload(job, part)
            }
            // Finished means the bytes written match the expected size.
            // A short or holed file is failed for retry, never shown done.
            val written = _jobs.value.firstOrNull { it.id == job.id }?.let { current ->
                if (connections > 1) current.slices.sum() else current.bytes
            } ?: part.length()
            if (total > 0 && written != total) {
                throw IOException("Incomplete download ($written of $total bytes)")
            }
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            update(job.id, force = true) {
                it.copy(status = DownloadStatus.DONE, bytes = maxOf(it.bytes, it.totalBytes), slices = emptyList())
            }
        } catch (cancelled: CancellationException) {
            update(job.id, force = true) { it.copy(status = DownloadStatus.PAUSED) }
            throw cancelled
        } catch (e: SocketTimeoutException) {
            throw StallException("Download stalled — retrying")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (e is MeteredPause || e is StallException) throw e
            update(job.id, force = true) {
                it.copy(status = DownloadStatus.FAILED, error = e.message?.take(140) ?: "Download failed")
            }
        }
    }

    /** How far a previous attempt got, before any network call. */
    private fun bytesOnDisk(job: DownloadJob, part: File): Long {
        if (!part.isFile) return 0L
        return if (job.slices.isNotEmpty()) job.slices.sum() else if (job.connections <= 1) part.length() else 0L
    }

    /** Total size and whether the server honours Range requests. */
    private fun probe(job: DownloadJob): Pair<Long, Boolean> {
        val request = request(job).header("Range", "bytes=0-0").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val fromRange = totalFrom(response.header("Content-Range"))
            val total = fromRange ?: response.body?.contentLength() ?: -1L
            // 206 means the range was honoured; a 200 means it was not.
            return (if (total > 0) total else 0L) to (response.code == 206 && total > 0)
        }
    }

    private suspend fun rangeDownload(
        job: DownloadJob,
        part: File,
        total: Long,
        slices: List<Long> = emptyList()
    ) = coroutineScope {
        val written = AtomicLongArray(CONNECTIONS)
        slices.forEachIndexed { i, done -> if (i < CONNECTIONS) written.set(i, done.coerceAtLeast(0)) }
        val lastPublish = AtomicLong(0)
        RandomAccessFile(part, "rw").use { file ->
            if (file.length() != total) file.setLength(total)
            val chunk = (total + CONNECTIONS - 1) / CONNECTIONS
            (0 until CONNECTIONS).map { i ->
                async(Dispatchers.IO) {
                    val start = i * chunk
                    val end = minOf(total - 1, start + chunk - 1)
                    if (start > end) return@async
                    // Resume this slice where the previous attempt stopped.
                    val from = resumeOffset(start, end, written.get(i))
                    if (from > end) return@async
                    val request = request(job).header("Range", "bytes=$from-$end").build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                        // The probe saw 206 for bytes=0-0, but a host may answer a
                        // later range with the whole file. Writing that body here
                        // would corrupt the download and still mark it DONE.
                        if (response.code != 206) throw IOException("Range ignored (HTTP ${response.code})")
                        val body = response.body ?: throw IOException("Empty body")
                        val expected = end - from + 1
                        body.byteStream().use { input ->
                            val buffer = ByteArray(BUFFER_BYTES)
                            var offset = from
                            while (offset <= end) {
                                checkMetered(job.id)
                                // Never write past this slice, however much the
                                // server sends.
                                val room = (end - offset + 1).coerceAtMost(buffer.size.toLong()).toInt()
                                val readStartedMs = System.currentTimeMillis()
                                val read = input.read(buffer, 0, room)
                                if (read < 0) break
                                synchronized(file) {
                                    file.seek(offset)
                                    file.write(buffer, 0, read)
                                }
                                offset += read
                                written.addAndGet(i, read.toLong())
                                publishProgress(job, written, lastPublish)
                                if (System.currentTimeMillis() - readStartedMs > STALL_MS) {
                                    publishProgress(job, written, lastPublish, force = true)
                                    throw StallException("Download stalled — retrying")
                                }
                            }
                            // A body that ends early leaves a zero-filled tail. Fail
                            // so the job is retried instead of renamed into place.
                            if (offset != end + 1) {
                                throw IOException("Short range response (${offset - from}/$expected bytes)")
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        publishProgress(job, written, lastPublish, force = true)
    }

    private fun streamDownload(job: DownloadJob, part: File) {
        // A single stream has no slice map: its length on disk is the resume point.
        val have = if (part.isFile) part.length() else 0L
        val builder = request(job)
        if (have > 0) builder.header("Range", "bytes=$have-")
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty body")
            // 206 means the bytes on disk were kept; 200 means the host ignored
            // the range and the file starts again from zero.
            val resuming = have > 0 && response.code == 206
            val total = totalFrom(response.header("Content-Range"))
                ?: body.contentLength().takeIf { it > 0 }?.plus(if (resuming) have else 0L)
                ?: -1L
            if (total > 0) update(job.id) { it.copy(totalBytes = total) }
            // Appending keeps the bytes a previous attempt already wrote;
            // not resuming truncates the file back to zero.
            java.io.FileOutputStream(part, resuming).use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    var bytes = if (resuming) have else 0L
                    var last = 0L
                    while (true) {
                        checkMetered(job.id)
                        val readStartedMs = System.currentTimeMillis()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        bytes += read
                        if (System.currentTimeMillis() - readStartedMs > STALL_MS) {
                            update(job.id) { it.copy(bytes = bytes) }
                            throw StallException("Download stalled — retrying")
                        }
                        val now = System.currentTimeMillis()
                        if (now - last > PROGRESS_MS) {
                            last = now
                            update(job.id) { it.copy(bytes = bytes) }
                        }
                    }
                    update(job.id) { it.copy(bytes = bytes) }
                }
            }
        }
    }

    private fun publishProgress(job: DownloadJob, written: AtomicLongArray, lastPublish: AtomicLong, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPublish.get() < PROGRESS_MS) return
        lastPublish.set(now)
        var sum = 0L
        val slices = ArrayList<Long>(written.length())
        for (i in 0 until written.length()) {
            val done = written.get(i)
            sum += done
            slices += done
        }
        update(job.id) { it.copy(bytes = sum, slices = slices) }
    }

    /** Throws [MeteredPause] on a metered connection (unless the viewer
     *  explicitly resumed this job there). Checked at most once a second. */
    private fun checkMetered(id: String) {
        if (id in meteredAllowed) return
        val now = System.currentTimeMillis()
        if (now - lastMeteredCheckMs < 1_000L) return
        lastMeteredCheckMs = now
        if (runCatching { meteredProvider() }.getOrDefault(false)) throw MeteredPause()
    }

    private fun checkFreeSpace(part: File, totalBytes: Long) {
        val parent = part.parentFile ?: return
        val available = runCatching { StatFs(parent.path).availableBytes }.getOrDefault(Long.MAX_VALUE)
        if (available < totalBytes + SPACE_SLACK_BYTES) {
            throw IOException("Not enough free space for this download")
        }
    }

    private fun request(job: DownloadJob): Request.Builder {
        val builder = Request.Builder().url(job.url).header("User-Agent", USER_AGENT)
        job.headers.forEach { (key, value) -> runCatching { builder.header(key, value) } }
        return builder
    }

    private fun update(id: String, force: Boolean = false, block: (DownloadJob) -> DownloadJob) {
        _jobs.update { list -> list.map { if (it.id == id) block(it) else it } }
        save(force)
    }

    /** Reload the job list from disk. Nothing resumes until the viewer asks. */
    private fun restore() {
        val stored = runCatching {
            if (storeFile.isFile) json.decodeFromString(ListSerializer(DownloadJob.serializer()), storeFile.readText()) else null
        }.getOrNull().orEmpty()
        if (stored.isEmpty()) return
        _jobs.value = stored.map { job ->
            val target = File(job.path)
            when {
                // A finished file that the viewer deleted is not still finished.
                job.status == DownloadStatus.DONE && !target.isFile ->
                    job.copy(status = DownloadStatus.FAILED, error = "File removed")
                job.status == DownloadStatus.DONE -> job.copy(bytes = maxOf(job.bytes, job.totalBytes))
                else -> {
                    // Bytes only exist while the .part file does, and a job that
                    // was mid-flight when the process died comes back paused.
                    val part = File(job.path + ".part")
                    val slices = if (part.isFile) job.slices else emptyList()
                    job.copy(
                        status = when (job.status) {
                            DownloadStatus.RUNNING, DownloadStatus.QUEUED -> DownloadStatus.PAUSED
                            else -> job.status
                        },
                        slices = slices,
                        bytes = when {
                            slices.isNotEmpty() -> slices.sum()
                            !part.isFile -> 0L
                            else -> job.bytes
                        }
                    )
                }
            }
        }
    }

    /** Persist the list, throttled so progress updates do not hammer the disk. */
    private fun save(force: Boolean = false) {
        val now = System.currentTimeMillis()
        synchronized(saveLock) {
            if (!force && now - lastSave < SAVE_MS) return
            lastSave = now
            val text = runCatching {
                json.encodeToString(ListSerializer(DownloadJob.serializer()), _jobs.value)
            }.getOrNull() ?: return
            runCatching {
                dir.mkdirs()
                val tmp = File(storeFile.path + ".tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(storeFile)) {
                    storeFile.writeText(text)
                    tmp.delete()
                }
            }
        }
    }

    private fun fileName(title: String, url: String, id: String): String {
        val cleaned = title.replace(Regex("[^A-Za-z0-9._ -]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(70)
            .ifBlank { "nova-download" }
        val extension = url.substringBefore('?').substringBefore('#')
            .substringAfterLast('/')
            .substringAfterLast('.', "")
            .lowercase()
            .takeIf { it in EXTENSIONS } ?: "mp4"
        return "$cleaned-$id.$extension"
    }

    companion object {
        /** Parallel range requests per file. Four saturates a typical phone link. */
        const val CONNECTIONS = 4
        private const val BUFFER_BYTES = 256 * 1024
        private const val PROGRESS_MS = 250L
        /** No bytes for this long while reading counts as stalled. */
        private const val STALL_MS = 12_000L
        private const val SPACE_SLACK_BYTES = 16L * 1024 * 1024
        const val METERED_ERROR = "Paused on mobile data"
        /** Progress writes are throttled to this; state changes are not. */
        private const val SAVE_MS = 1_500L
        private const val USER_AGENT = "Nova/1.0 (Android)"
        private val EXTENSIONS = setOf("mp4", "mkv", "webm", "m4v", "mov", "avi", "ts")

        /**
         * Where slice [sliceStart]..[sliceEnd] must restart, given [done] bytes
         * already written. [sliceEnd] + 1 means the slice is complete.
         */
        fun resumeOffset(sliceStart: Long, sliceEnd: Long, done: Long): Long =
            sliceStart + done.coerceIn(0L, sliceEnd - sliceStart + 1)

        /** "bytes 0-0/12345" -> 12345. */
        fun totalFrom(contentRange: String?): Long? =
            contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()?.takeIf { it > 0 }
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/DualAudio.kt`

```kotlin
package dev.nova.tv.finder

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.Stream

/**
 * Dual audio: titles made in another language that also carry English audio.
 *
 * Two halves, both pure so they are unit-tested:
 *  - catalogue side: [isInternational] keeps titles whose first production
 *    country is not English-speaking (Cinemeta previews carry `country`);
 *  - stream side: [languagesOf] reads the release name the way addons write
 *    it ("Dual Audio", "MULTI", "ENG-JPN", "Hindi + English", flag emoji), and
 *    [hasEnglishPlusOther] is what the ranker boosts.
 *
 * The player then asks for English first (`setPreferredAudioLanguage("en")`),
 * and ARVIO's audio panel switches to the original track at any time.
 */
object DualAudio {

    private val ENGLISH_COUNTRIES = setOf(
        "united states", "usa", "united kingdom", "uk", "canada", "australia",
        "new zealand", "ireland"
    )

    /** First listed country, which Cinemeta orders by production weight. */
    fun primaryCountry(meta: MetaPreview): String =
        meta.country.orEmpty().split(',').firstOrNull()?.trim()?.lowercase().orEmpty()

    fun isInternational(meta: MetaPreview): Boolean {
        val primary = primaryCountry(meta)
        if (primary.isNotEmpty()) return primary !in ENGLISH_COUNTRIES
        // Full metadata has `language`; the first one is the original.
        val firstLanguage = meta.language.orEmpty().split(',').firstOrNull()?.trim()?.lowercase().orEmpty()
        return firstLanguage.isNotEmpty() && firstLanguage != "english"
    }

    /** ISO-639-1 code → the words and tags releases use for it. */
    private val LANGUAGE_TOKENS: Map<String, List<String>> = mapOf(
        "en" to listOf("english", "eng"),
        "ja" to listOf("japanese", "jpn", "jap"),
        "ko" to listOf("korean", "kor"),
        "hi" to listOf("hindi", "hin"),
        "es" to listOf("spanish", "spa", "esp", "castellano", "latino", "lat"),
        "fr" to listOf("french", "fre", "fra", "vff", "truefrench"),
        "de" to listOf("german", "ger", "deu"),
        "it" to listOf("italian", "ita"),
        "pt" to listOf("portuguese", "por", "dublado"),
        "ru" to listOf("russian", "rus"),
        "zh" to listOf("chinese", "chi", "mandarin", "cantonese"),
        "ta" to listOf("tamil", "tam"),
        "te" to listOf("telugu", "tel"),
        "tr" to listOf("turkish", "tur"),
        "ar" to listOf("arabic", "ara"),
        "th" to listOf("thai"),
        "pl" to listOf("polish", "pol"),
        "nl" to listOf("dutch", "nld")
    )

    private val FLAGS: Map<String, String> = mapOf(
        "🇬🇧" to "en", "🇺🇸" to "en", "🇯🇵" to "ja", "🇰🇷" to "ko", "🇮🇳" to "hi",
        "🇪🇸" to "es", "🇲🇽" to "es", "🇫🇷" to "fr", "🇩🇪" to "de", "🇮🇹" to "it",
        "🇵🇹" to "pt", "🇧🇷" to "pt", "🇷🇺" to "ru", "🇨🇳" to "zh", "🇹🇷" to "tr"
    )

    private val EN_TAG = Regex("""(^|[\[(|/+,\s])EN([\])|/+,\s]|$)""")

    private val DUAL = Regex("""\b(dual[ ._-]?audio|dual|multi[ ._-]?audio|multi)\b""", RegexOption.IGNORE_CASE)

    private fun text(stream: Stream) =
        listOfNotNull(stream.name, stream.title, stream.description, stream.behaviorHints?.filename).joinToString(" ")

    /** Languages named in the release, as ISO codes. */
    fun languagesOf(stream: Stream): Set<String> {
        val raw = text(stream)
        val words = raw.lowercase().split(Regex("""[^a-z]+""")).filter { it.isNotEmpty() }.toSet()
        val found = LANGUAGE_TOKENS.filter { (_, tokens) -> tokens.any { it.length >= 3 && it in words } }.keys.toMutableSet()
        // "en" alone is too common a fragment; only trust it as a tag ("[EN]", "EN/JA").
        if (EN_TAG.containsMatchIn(raw)) found += "en"
        FLAGS.forEach { (flag, code) -> if (flag in raw) found += code }
        return found
    }

    fun isDual(stream: Stream): Boolean = DUAL.containsMatchIn(text(stream)) || languagesOf(stream).size >= 2

    /** Presentation lanes for source lists: dual/multi first, then English,
     *  original-language, and unspecified. Order inside a lane keeps the
     *  caller's ranking; failover order is never changed by grouping. */
    enum class AudioLane(val label: String) {
        DUAL("Dual / multi audio"),
        ENGLISH("English audio"),
        ORIGINAL("Original language"),
        UNSPECIFIED("Audio not specified")
    }

    fun audioLane(stream: Stream): AudioLane {
        val langs = languagesOf(stream)
        return when {
            isDual(stream) -> AudioLane.DUAL
            langs.size == 1 && langs.first() == "en" -> AudioLane.ENGLISH
            langs.size == 1 -> AudioLane.ORIGINAL
            else -> AudioLane.UNSPECIFIED
        }
    }

    /** Streams grouped by lane (empty lanes omitted), each entry keeping
     *  its index in the original ranked list for play(index) calls. */
    fun groupByLane(streams: List<Stream>): List<Pair<AudioLane, List<Pair<Int, Stream>>>> =
        AudioLane.entries.mapNotNull { lane ->
            val entries = streams.mapIndexedNotNull { index, stream ->
                if (audioLane(stream) == lane) index to stream else null
            }
            if (entries.isEmpty()) null else lane to entries
        }

    /** English plus at least one other language, or a release marked dual/multi. */
    fun hasEnglishPlusOther(stream: Stream): Boolean {
        val langs = languagesOf(stream)
        if ("en" in langs && langs.size >= 2) return true
        return DUAL.containsMatchIn(text(stream)) && (langs.isEmpty() || "en" in langs)
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/FinderRules.kt`

```kotlin
package dev.nova.tv.finder

import dev.nova.tv.data.model.Stream
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI

/**
 * The rules of the ZeroPlay source finder, ported line for line to Kotlin.
 *
 * Origin, same repository:
 *  - `tv/zeroplay-debrid/lib/server-finder/core.js` (branch arena/acbde91b):
 *    [publicHttpsUrl], [parseManifest], [extractManifestUrls], [entryUrl],
 *    [baseFromManifestUrl], MAX_PER_SOURCE / MAX_MANIFEST_BYTES.
 *  - `tv/zeroplay-debrid/lib/global-resolver/sources.js` (this branch):
 *    [catalogueId], [streamSegment], [manifestSupports], [classifyStream],
 *    [guessQuality], [DEFAULT_SOURCES].
 *
 * Everything here is pure (no Android, no network) so it runs as a JVM unit
 * test, and the JS test cases can be replayed against it.
 */
object FinderRules {

    const val MAX_PER_SOURCE = 8
    const val MAX_CANDIDATES = 1000
    const val MAX_MANIFEST_BYTES = 160_000L
    const val MAX_JSON_BYTES = 1_200_000L

    /**
     * The file-size cap: nothing larger than 5 GB is played or even offered.
     * GiB, because that is what addons print ("4.98 GB" is 4.98 GiB).
     */
    const val MAX_FILE_BYTES = 5L * 1024 * 1024 * 1024

    /** core.js SOURCE_IDS. */
    val SOURCE_IDS = listOf("stremio-addons", "catalog-graph", "github")

    /**
     * sources.js DEFAULT_ADDON_SOURCES minus the `skip` entries: Torrentio is
     * stream-only torrents, which the guard refuses anyway, so it is not
     * registered at all.
     */
    val DEFAULT_SOURCES = listOf(
        "https://v3-cinemeta.strem.io",
        "https://opensubtitles-v3.strem.io"
    )

    /**
     * core.js publicHttpsUrl: https only, no credentials in the URL, no IP
     * literal, no localhost / .local / .internal. Returns "" when refused, so
     * callers can treat the result as a value rather than a nullable.
     */
    fun publicHttpsUrl(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return ""
        val uri = runCatching { URI(text) }.getOrNull() ?: return ""
        if (!uri.scheme.equals("https", ignoreCase = true)) return ""
        if (uri.rawUserInfo != null) return ""
        val host = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return ""
        if (host.isEmpty() || isIpLiteral(host)) return ""
        if (host == "localhost" || host.endsWith(".localhost") ||
            host.endsWith(".local") || host.endsWith(".internal")
        ) return ""
        return uri.toString().take(1800)
    }

    internal fun isIpLiteral(host: String): Boolean =
        Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(host) || host.contains(':')

    /** What a manifest says about itself, after the finder's checks. */
    data class ManifestInfo(
        val id: String,
        val name: String,
        val version: String,
        val description: String,
        val resources: List<String>,
        val types: List<String>,
        val idPrefixes: List<String>,
        val searchable: Boolean
    )

    /**
     * core.js parseManifest: a manifest is only a source if it declares a
     * `stream` resource and at least one of movie / series / tv.
     */
    fun parseManifest(raw: JsonElement?): ManifestInfo? {
        val obj = raw as? JsonObject ?: return null
        val resourceRows = obj["resources"] as? JsonArray ?: JsonArray(emptyList())
        val resources = resourceRows.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull
                is JsonObject -> (item["name"] as? JsonPrimitive)?.contentOrNull
                else -> null
            }
        }.filter { it.isNotBlank() }.distinct()
        if ("stream" !in resources) return null
        // A manifest that declares itself peer-to-peer serves torrents.
        val hints = obj["behaviorHints"] as? JsonObject
        if ((hints?.get("p2p") as? JsonPrimitive)?.contentOrNull == "true") return null
        val types = (obj["types"] as? JsonArray).strings().map { it.lowercase() }.distinct()
        if (types.none { it == "movie" || it == "series" || it == "tv" }) return null
        if (isRedundantSource(obj.string("name"))) return null
        val prefixPattern = Regex("^[a-z0-9_-]{1,24}$")
        val prefixes = ((obj["idPrefixes"] as? JsonArray).strings() +
            resourceRows.filterIsInstance<JsonObject>().flatMap { (it["idPrefixes"] as? JsonArray).strings() })
            .map { it.lowercase() }
            .filter { prefixPattern.matches(it) }
            .distinct()
        val catalogs = (obj["catalogs"] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        val searchable = catalogs.any { catalog ->
            (catalog["extra"] as? JsonArray)?.filterIsInstance<JsonObject>()
                ?.any { (it["name"] as? JsonPrimitive)?.contentOrNull == "search" } == true
        }
        val id = obj.string("id")
        return ManifestInfo(
            id = clean(id, 120),
            name = clean(obj.string("name").ifBlank { id.ifBlank { "Streaming addon" } }, 80),
            version = clean(obj.string("version"), 40),
            description = clean(obj.string("description"), 240),
            resources = resources,
            types = types.map { if (it == "tv") "series" else it }.distinct(),
            idPrefixes = prefixes,
            searchable = searchable
        )
    }

    /** core.js providerRecord's base: strip /manifest.json and the trailing slash. */
    fun baseFromManifestUrl(manifestUrl: String): String {
        val safe = publicHttpsUrl(manifestUrl)
        if (safe.isEmpty()) return ""
        return safe.replace(Regex("""/manifest\.json(?:[?#].*)?$""", RegexOption.IGNORE_CASE), "")
            .trimEnd('/')
    }

    /** core.js extractManifestUrls: at most 12 public manifest links from free text. */
    fun extractManifestUrls(text: String?): List<String> {
        val urls = LinkedHashSet<String>()
        val pattern = Regex("""https?://[^\s"'<>()\[\]{}]+""", RegexOption.IGNORE_CASE)
        for (match in pattern.findAll(text.orEmpty())) {
            val raw = match.value.trimEnd('.', ',', ';', '!', '?').replace("&amp;", "&")
            if (!Regex("""manifest\.json(?:[?#].*)?$""", RegexOption.IGNORE_CASE).containsMatchIn(raw)) continue
            val url = publicHttpsUrl(raw)
            if (url.isNotEmpty()) urls += url
            if (urls.size >= 12) break
        }
        return urls.toList()
    }

    /** core.js entryUrl: the manifest a directory entry points at. */
    fun entryUrl(entry: JsonObject): String {
        val transport = (entry["transport"] as? JsonObject)?.string("url").orEmpty()
        val raw = listOf(entry.string("manifestUrl"), entry.string("transportUrl"), transport, entry.string("url"))
            .firstOrNull { it.isNotBlank() }
        return publicHttpsUrl(raw)
    }

    // -- stream rules (global-resolver/sources.js) --------------------------

    /**
     * Providers Nova deliberately does not use: torrent indexes (no torrents
     * here) and VOD addons that only repeat the same catalogue under another
     * name (penguplay). Matched against the addon name and its host, never its
     * description, so a legitimate provider cannot be dropped by prose.
     */
    private val REDUNDANT_NAMES = listOf(
        "penguplay", "pengu play", "pengu-play", "torrentio", "torrent",
        "thepiratebay", "pirate bay", "1337x", "rarbg", "yts", "nyaa",
        "eztv", "kickass", "limetorrents", "magnetdl", "bitsearch"
    )

    fun isRedundantSource(name: String?, baseUrl: String? = null): Boolean {
        val haystack = (name.orEmpty() + " " + baseUrl.orEmpty()).lowercase()
        if (haystack.isBlank()) return false
        return REDUNDANT_NAMES.any { it in haystack }
    }

    /**
     * sources.js catalogueId: `tt0903747` for a film, `tt0903747:1:2` for an
     * episode. Colons stay literal; encoding them is the 404 the feed layer
     * already hit once.
     */
    fun catalogueId(id: String, isSeries: Boolean, season: Int = 1, episode: Int = 1): String {
        val base = id.substringBefore(':')
        if (!isSeries) return base
        return "$base:${season.coerceAtLeast(1)}:${episode.coerceAtLeast(1)}"
    }

    /** sources.js streamSegment: URL-encode everything except the protocol's colons. */
    fun streamSegment(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20").replace("%3A", ":", ignoreCase = true)

    /** sources.js manifestSupports. */
    fun manifestSupports(resources: List<String>, types: List<String>, type: String): Boolean {
        if (resources.none { it.equals("stream", ignoreCase = true) }) return false
        val declared = types.ifEmpty { listOf("movie", "series") }.map { it.lowercase() }
        val wanted = if (type == "tv" || type == "series") setOf("series", "tv") else setOf("movie")
        return declared.any { it in wanted }
    }

    enum class StreamKind { HLS, DASH, DIRECT }

    /** Either a kind Nova can play, or the reason it cannot. */
    sealed interface Verdict {
        data class Playable(val kind: StreamKind) : Verdict
        data class Rejected(val reason: String) : Verdict
    }

    /**
     * sources.js streamEntryToResult, minus one rule: the web player had to
     * refuse `proxyHeaders` because a browser cannot set them on a <video>.
     * ExoPlayer can, so on TV those streams are kept and the headers are sent.
     */
    fun classifyStream(stream: Stream): Verdict {
        if (!stream.infoHash.isNullOrBlank()) return Verdict.Rejected("torrent-only")
        if (!stream.nzbUrl.isNullOrBlank()) return Verdict.Rejected("usenet-only")
        if (!stream.ytId.isNullOrBlank()) return Verdict.Rejected("youtube-only")
        if (!stream.externalUrl.isNullOrBlank() && stream.url.isNullOrBlank()) return Verdict.Rejected("external-page")
        val url = stream.url?.trim().orEmpty()
        if (url.isEmpty()) return Verdict.Rejected("no-url")
        if (Regex("^(magnet:|ed2k:|thunder:)", RegexOption.IGNORE_CASE).containsMatchIn(url)) return Verdict.Rejected("magnet")
        if (Regex("""\.torrent(\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(url)) return Verdict.Rejected("torrent-file")
        if (stream.behaviorHints?.notWebReady == true) return Verdict.Rejected("not-web-ready")
        if (stream.sizeBytes > MAX_FILE_BYTES) return Verdict.Rejected("oversize")
        // ExoPlayer only speaks http(s); anything else is not a stream here.
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return Verdict.Rejected("unsupported-scheme")
        }
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            Regex("""\.m3u8?$""").containsMatchIn(path) -> Verdict.Playable(StreamKind.HLS)
            path.endsWith(".mpd") -> Verdict.Playable(StreamKind.DASH)
            Regex("""\.(mp4|m4v|mov|webm|mkv|avi|ts)$""").containsMatchIn(path) -> Verdict.Playable(StreamKind.DIRECT)
            // Extensionless is fine for a CDN; a page is not a stream.
            Regex("""/(watch|embed|player|page)/""").containsMatchIn(path) -> Verdict.Rejected("page-not-stream")
            else -> Verdict.Playable(StreamKind.DIRECT)
        }
    }

    /** sources.js guessQuality: "2160p", "1080p", ... or "". */
    fun guessQuality(text: String?): String {
        val match = Regex("""(\d{3,4})p|4k|2160p|1080p|720p""", RegexOption.IGNORE_CASE).find(text.orEmpty())
            ?: return ""
        val found = (match.groupValues[1].ifEmpty { match.value }).lowercase()
        if (found == "4k") return "2160p"
        return if (found.endsWith("p")) found else found + "p"
    }

    /**
     * "2.5 GB", "800 MB", "5,71 GB" -> bytes; 0 when no size is printed.
     * Ported from ARVIO's StreamRepository.parseSizeToBytes (Apache-2.0).
     */
    fun parseSizeBytes(text: String?): Long {
        val match = Regex("""(\d+(?:[.,]\d+)?)\s*(TB|GB|MB|GiB|MiB|TiB)\b""", RegexOption.IGNORE_CASE)
            .find(text.orEmpty()) ?: return 0L
        val value = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return 0L
        val unit = when (match.groupValues[2].uppercase().replace("I", "")) {
            "TB" -> 1024.0 * 1024 * 1024 * 1024
            "GB" -> 1024.0 * 1024 * 1024
            "MB" -> 1024.0 * 1024
            else -> 0.0
        }
        return (value * unit).toLong()
    }

    /** 2254857830 -> "2.1 GB"; "" for unknown. */
    fun formatSize(bytes: Long): String = when {
        bytes <= 0 -> ""
        bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(java.util.Locale.US, bytes / (1024.0 * 1024 * 1024))
        else -> "%d MB".format(java.util.Locale.US, bytes / (1024 * 1024))
    }

    /** Ranking weight for a quality label, highest first. */
    fun qualityRank(quality: String): Int = quality.removeSuffix("p").toIntOrNull() ?: 0

    // -- helpers -----------------------------------------------------------

    internal fun clean(value: String?, max: Int = 240): String =
        value.orEmpty().replace(Regex("\\s+"), " ").trim().take(max)

    private fun JsonArray?.strings(): List<String> =
        this?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    internal fun JsonObject.string(key: String): String =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString || it.contentOrNull != null }?.contentOrNull.orEmpty()
}
```

### `app/src/main/java/dev/nova/tv/finder/SourceEngine.kt`

```kotlin
package dev.nova.tv.finder

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.repo.CatalogRepository
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.finder.website.WebsiteFinder
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.finder.pool.ServerHarvester
import dev.nova.tv.finder.pool.ServerPool
import dev.nova.tv.player.HostHealth
import dev.nova.tv.player.ProbeResult
import dev.nova.tv.player.StreamProbe
import dev.nova.tv.player.StreamRanker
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
    val preferredQuality: String = StreamRanker.DEFAULT_QUALITY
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
    private val harvester: ServerHarvester? = null
) {
    /** At most [PARALLELISM] network calls at once, across every finder. */
    private val io = Dispatchers.IO.limitedParallelism(PARALLELISM)
    private val background = CoroutineScope(SupervisorJob() + io)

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
                runCatching { fillPool(kinds) }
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
                for (site in library.websites.value) {
                    launch {
                        state.track(site.name) {
                            val query = WebsiteRules.Query(
                                titles = listOfNotNull(request.meta.name),
                                type = request.type,
                                year = request.meta.year.orEmpty().take(4),
                                season = request.season.coerceAtLeast(1),
                                episode = request.episode.coerceAtLeast(1),
                                imdb = request.meta.id.substringBefore(':')
                            )
                            state.add(websites.findStreams(site, query).filter { it.url != null })
                        }
                        publish(state)
                    }
                }
            }
        }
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
            val working = tiered.filter { val u = it.url; u != null && p[u]?.ok == true }
            SourceSnapshot(
                streams = shownStreams(tiered, working),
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
            val shown = working.take(MAX_SHOWN).toMutableList()
            if (working.size > MAX_SHOWN) {
                val known = shown.mapNotNull { it.url }.toSet()
                shown += tiered.filter {
                    val u = it.url
                    !it.isWebsiteServer && !u.isNullOrBlank() && u !in known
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
        const val SCRAMBLE_LABEL = "New servers"
        private const val MAX_VERIFY = 60
        /** The source sheet lists at most this many entries; the rest add noise. */
        private const val MAX_SHOWN = 24
        /** Secondaries kept reachable behind a full server tier; see shownStreams. */
        private const val MAX_FALLBACK_TAIL = 2
        private const val MAX_AUTO_INSTALL = 3
        private const val DISCOVERY_TTL_MS = 30 * 60_000L
        private const val DISCOVERY_BUDGET_MS = 30_000L
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/SourceFinder.kt`

```kotlin
package dev.nova.tv.finder

import dev.nova.tv.data.model.NovaAddon
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.remote.AddonClient
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.FinderRules.string
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.net.URLEncoder

/** One addon the finder discovered. Not installed until it proves itself. */
data class FinderCandidate(
    val manifestUrl: String,
    val baseUrl: String,
    val name: String,
    val description: String,
    val version: String,
    val types: List<String>,
    val idPrefixes: List<String>,
    val searchable: Boolean,
    val stars: Int,
    /** "Server Finder · github", as in core.js providerRecord. */
    val from: String
) {
    /** Only imdb-keyed addons can answer for Cinemeta titles. */
    val acceptsImdbIds: Boolean get() = idPrefixes.isEmpty() || idPrefixes.any { it == "tt" }
}

/** Per-directory outcome, so the UI can say which directory failed. */
data class FinderSourceReport(
    val id: String,
    val status: Status,
    val seen: Int,
    val checked: Int,
    val candidates: Int,
    val error: String = "",
    val elapsedMs: Long = 0
) {
    enum class Status { COMPLETE, PARTIAL, FAILED }
}

data class FinderReport(
    val candidates: List<FinderCandidate>,
    val sources: List<FinderSourceReport>
) {
    val sourcesFailed: Int get() = sources.count { it.status == FinderSourceReport.Status.FAILED }
}

/** A candidate that returned at least one playable stream for a real title. */
data class VerifiedSource(val candidate: FinderCandidate, val streams: List<Stream>)

/**
 * The ZeroPlay Server Finder (`lib/server-finder/core.js`), ported to Kotlin.
 *
 * It reads three public addon directories -- stremio-addons.net, Cinemeta's
 * addon_catalog, and GitHub repositories tagged `stremio-addon` -- fetches at
 * most [FinderRules.MAX_PER_SOURCE] manifests from each, and keeps the ones
 * that declare a stream resource for films or series.
 *
 * The JS ran each directory in a worker thread; here each one is a coroutine
 * with its own time budget, so one slow directory cannot stall the others.
 * Discovery only produces candidates: [verify] is what promotes one, and only
 * after it returns a playable stream for an actual title (core.js:
 * "candidate requires title-scoped identity-verified playback match").
 */
class SourceFinder(
    private val http: HttpClient,
    private val addons: AddonClient
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun find(
        sourceIds: List<String> = FinderRules.SOURCE_IDS,
        maxPerSource: Int = FinderRules.MAX_PER_SOURCE,
        exclude: Set<String> = emptySet()
    ): FinderReport = coroutineScope {
        val ids = sourceIds.filter { it in FinderRules.SOURCE_IDS }.distinct()
        val reports = ids.map { id -> async { runSource(id, maxPerSource.coerceIn(1, FinderRules.MAX_PER_SOURCE)) } }
            .awaitAll()
        val seen = HashSet<String>()
        val excluded = exclude.map { it.trimEnd('/').lowercase() }.toSet()
        val candidates = reports.flatMap { it.second }
            .filter { seen.add(it.manifestUrl) && it.baseUrl.lowercase() !in excluded }
            .take(FinderRules.MAX_CANDIDATES)
        FinderReport(candidates, reports.map { it.first })
    }

    /**
     * Ask each candidate for streams of one title; keep those that answer with
     * something Nova can play. This is the only path to "installed".
     */
    suspend fun verify(
        candidates: List<FinderCandidate>,
        type: String,
        id: String
    ): List<VerifiedSource> = coroutineScope {
        val gate = Semaphore(MANIFEST_CONCURRENCY)
        candidates
            .filter { it.acceptsImdbIds && FinderRules.manifestSupports(listOf("stream"), it.types, type) }
            .map { candidate ->
                async {
                    gate.withPermit {
                        val streams = withTimeoutOrNull(VERIFY_TIMEOUT_MS) {
                            runCatching {
                                addons.fetchStreams(candidate.toAddon(), type, id)
                            }.getOrDefault(emptyList())
                        }.orEmpty().filter { it.isPlayable }
                        if (streams.isEmpty()) null else VerifiedSource(candidate, streams)
                    }
                }
            }.awaitAll().filterNotNull()
    }

    // -- directories -------------------------------------------------------

    private suspend fun runSource(id: String, maxPerSource: Int): Pair<FinderSourceReport, List<FinderCandidate>> {
        val started = System.currentTimeMillis()
        return try {
            val discovered = withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                when (id) {
                    "stremio-addons" -> crawlStremioAddons()
                    "catalog-graph" -> crawlCatalogGraph()
                    "github" -> crawlGitHub()
                    else -> error("Unknown crawler source")
                }
            } ?: error("Directory timed out")
            val identified = identifyEntries(id, discovered.entries, maxPerSource)
            val partial = discovered.errors.isNotEmpty()
            FinderSourceReport(
                id = id,
                status = if (partial) FinderSourceReport.Status.PARTIAL else FinderSourceReport.Status.COMPLETE,
                seen = discovered.seen,
                checked = identified.second,
                candidates = identified.first.size,
                error = if (partial) "${discovered.errors.size} catalogue endpoint(s) unavailable" else "",
                elapsedMs = System.currentTimeMillis() - started
            ) to identified.first
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException) throw error
            FinderSourceReport(
                id = id,
                status = FinderSourceReport.Status.FAILED,
                seen = 0, checked = 0, candidates = 0,
                error = FinderRules.clean(error.message ?: "Source unavailable", 140),
                elapsedMs = System.currentTimeMillis() - started
            ) to emptyList()
        }
    }

    private class Discovered(val entries: List<JsonObject>, val seen: Int, val errors: List<String> = emptyList())

    private suspend fun fetchJson(url: String, maxBytes: Long = FinderRules.MAX_JSON_BYTES): JsonElement {
        val safe = FinderRules.publicHttpsUrl(url)
        require(safe.isNotEmpty()) { "Blocked URL" }
        val text = http.get(safe, headers = ACCEPT_JSON, attempts = 1, limitBytes = maxBytes)
        return json.parseToJsonElement(text)
    }

    private suspend fun fetchText(url: String): String {
        val safe = FinderRules.publicHttpsUrl(url)
        require(safe.isNotEmpty()) { "Blocked URL" }
        return http.get(safe, headers = ACCEPT_JSON, attempts = 1, limitBytes = FinderRules.MAX_JSON_BYTES)
    }

    private suspend fun crawlStremioAddons(): Discovered {
        val data = fetchJson(
            "https://stremio-addons.net/api/v0/addons?limit=100&nsfw=exclude&sort_by=stars&order=desc&page=1"
        ) as? JsonObject ?: JsonObject(emptyMap())
        val entries = mutableListOf<JsonObject>()
        for (addon in (data["addons"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
            entries += addon
            entries += (addon["instances"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        }
        return Discovered(entries.take(100), entries.size)
    }

    private suspend fun crawlCatalogGraph(): Discovered = coroutineScope {
        val endpoints = listOf(
            "https://v3-cinemeta.strem.io/addon_catalog/all/community.json",
            "https://v3-cinemeta.strem.io/addon_catalog/all/official.json"
        )
        val results = endpoints.map { endpoint ->
            async {
                runCatching {
                    ((fetchJson(endpoint) as? JsonObject)?.get("addons") as? JsonArray)
                        .orEmpty().filterIsInstance<JsonObject>()
                }
            }
        }.awaitAll()
        val errors = results.mapNotNull { it.exceptionOrNull()?.message?.let { m -> FinderRules.clean(m, 120) } }
        if (errors.size == endpoints.size) error(errors.firstOrNull() ?: "Catalogues unavailable")
        val entries = results.flatMap { it.getOrDefault(emptyList()) }
        Discovered(entries.take(100), entries.size, errors)
    }

    private suspend fun crawlGitHub(): Discovered = coroutineScope {
        val query = URLEncoder.encode("topic:stremio-addon", "UTF-8")
        val data = fetchJson(
            "https://api.github.com/search/repositories?q=$query&sort=updated&order=desc&per_page=30"
        ) as? JsonObject ?: JsonObject(emptyMap())
        val repos = (data["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val gate = Semaphore(4)
        var readmes = 0
        val readmeLock = Any()
        val entries = repos.take(12).map { repo ->
            async {
                gate.withPermit { githubEntries(repo) { synchronized(readmeLock) { if (readmes < 4) { readmes++; true } else false } } }
            }
        }.awaitAll().flatten()
        Discovered(entries.take(100), repos.size)
    }

    /** core.js crawlGitHub's per-repository body. */
    private suspend fun githubEntries(repo: JsonObject, takeReadmeSlot: () -> Boolean): List<JsonObject> {
        val homepage = FinderRules.publicHttpsUrl(repo.string("homepage"))
        val description = FinderRules.clean(repo.string("description"), 240)
        val stars = (repo["stargazers_count"] as? JsonPrimitive)?.intOrNull ?: 0
        val name = repo.string("name")
        fun entry(manifestUrl: String, repoUrl: String = "") = JsonObject(
            buildMap {
                put("manifestUrl", JsonPrimitive(manifestUrl))
                put("stars", JsonPrimitive(stars))
                put("description", JsonPrimitive(description))
                put("homepage", JsonPrimitive(homepage))
                put("name", JsonPrimitive(name))
                if (repoUrl.isNotEmpty()) put("repoUrl", JsonPrimitive(repoUrl))
            }
        )
        val inline = FinderRules.extractManifestUrls("$description $homepage")
        if (inline.isNotEmpty()) return inline.map { entry(it) }

        val fullName = repo.string("full_name")
        if (!Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(fullName) || !takeReadmeSlot()) return emptyList()
        val branch = repo.string("default_branch").ifBlank { "main" }
            .replace(Regex("[^A-Za-z0-9_.-]"), "").take(80).ifBlank { "main" }
        val repoUrl = "https://github.com/$fullName"
        val out = mutableListOf<JsonObject>()
        runCatching {
            val readme = fetchText("https://raw.githubusercontent.com/$fullName/$branch/README.md")
            FinderRules.extractManifestUrls(readme).forEach { out += entry(it, repoUrl) }
        }
        val hasPages = (repo["has_pages"] as? JsonPrimitive)?.booleanOrNull == true
        val owner = ((repo["owner"] as? JsonObject)?.get("login") as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (hasPages && owner.isNotEmpty() && name.isNotEmpty()) {
            val pages = FinderRules.publicHttpsUrl("https://$owner.github.io/$name/manifest.json")
            if (pages.isNotEmpty()) out += entry(pages, repoUrl)
        }
        return out
    }

    /** core.js identifyEntries: fetch up to [maxPerSource] manifests and keep the stream addons. */
    private suspend fun identifyEntries(
        sourceId: String,
        entries: List<JsonObject>,
        maxPerSource: Int
    ): Pair<List<FinderCandidate>, Int> = coroutineScope {
        val seen = LinkedHashMap<String, JsonObject>()
        for (entry in entries) {
            val url = FinderRules.entryUrl(entry)
            if (url.isEmpty() || url in seen) continue
            seen[url] = entry
            if (seen.size >= maxPerSource) break
        }
        val gate = Semaphore(MANIFEST_CONCURRENCY)
        val candidates = seen.map { (manifestUrl, entry) ->
            async {
                gate.withPermit {
                    runCatching {
                        val manifest = entry["manifest"] as? JsonObject
                            ?: fetchJson(manifestUrl, FinderRules.MAX_MANIFEST_BYTES)
                        candidateFor(manifestUrl, manifest, sourceId, entry)
                    }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull()
        candidates to seen.size
    }

    companion object {
        private const val SOURCE_TIMEOUT_MS = 20_000L
        private const val VERIFY_TIMEOUT_MS = 8_000L
        private const val MANIFEST_CONCURRENCY = 6
        private val ACCEPT_JSON = mapOf(
            "Accept" to "application/json,text/plain;q=0.9,*/*;q=0.8",
            "User-Agent" to "NovaTV-Source-Finder/1.0"
        )

        /** core.js providerRecord, minus the bookkeeping the UI never reads. */
        fun candidateFor(manifestUrl: String, manifest: JsonElement, sourceId: String, meta: JsonObject): FinderCandidate? {
            val safe = FinderRules.publicHttpsUrl(manifestUrl)
            val info = FinderRules.parseManifest(manifest) ?: return null
            if (safe.isEmpty()) return null
            val base = FinderRules.baseFromManifestUrl(safe)
            if (base.isEmpty()) return null
            // Torrent indexes and duplicate VOD providers never enter the pool.
            if (FinderRules.isRedundantSource(info.name, base)) return null
            return FinderCandidate(
                manifestUrl = safe,
                baseUrl = base,
                name = info.name,
                description = info.description.ifBlank { FinderRules.clean(meta.string("description"), 240) },
                version = info.version,
                types = info.types,
                idPrefixes = info.idPrefixes,
                searchable = info.searchable,
                stars = (meta["stars"] as? JsonPrimitive)?.intOrNull ?: 0,
                from = "Server Finder · $sourceId"
            )
        }
    }
}

/** A candidate wears an addon shape just long enough to be asked for streams. */
internal fun FinderCandidate.toAddon(): NovaAddon = NovaAddon(
    baseUrl = baseUrl,
    manifest = dev.nova.tv.data.model.Manifest(
        id = baseUrl,
        name = name,
        version = version,
        description = description,
        types = types,
        idPrefixes = idPrefixes,
        resources = listOf(dev.nova.tv.data.model.ResourceDef(name = "stream"))
    )
)
```

### `app/src/main/java/dev/nova/tv/finder/StremioFinder.kt`

```kotlin
package dev.nova.tv.finder

import dev.nova.tv.data.remote.HttpClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The Stremio-only finder.
 *
 * Unlike the ZeroPlay finder (three directories, 8 manifests each), this one
 * stays inside the Stremio ecosystem and goes deeper:
 *
 *  - stremio-addons.net, pages 1..[DIRECTORY_PAGES] fetched in parallel;
 *  - the `addon_catalog` graph: Cinemeta's community/official lists, then the
 *    `addon_catalog` resource of every addon found there, breadth-first to
 *    depth [GRAPH_DEPTH]. This is how Stremio itself discovers addon
 *    collections, and it finds addons no single directory lists.
 *
 * Only manifests that declare a `stream` resource for movie/series survive
 * [FinderRules.parseManifest]; torrents and oversize files are filtered later
 * per stream, because an addon can serve both kinds.
 */
class StremioFinder(private val http: HttpClient) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun find(exclude: Set<String> = emptySet()): FinderReport = coroutineScope {
        val started = System.currentTimeMillis()
        val directory = async { withTimeoutOrNull(BUDGET_MS) { directoryEntries() } }
        val graph = async { withTimeoutOrNull(BUDGET_MS) { graphEntries() } }
        val dirEntries = directory.await()
        val graphResult = graph.await()

        val excluded = exclude.map { it.trimEnd('/').lowercase() }.toSet()
        val gate = Semaphore(MANIFEST_CONCURRENCY)
        val seen = LinkedHashMap<String, Pair<String, JsonObject>>()
        (dirEntries.orEmpty().map { "stremio-addons" to it } + graphResult?.first.orEmpty().map { "catalog-graph" to it })
            .forEach { (source, entry) ->
                val url = FinderRules.entryUrl(entry)
                if (url.isNotEmpty() && url !in seen && seen.size < MAX_MANIFESTS) seen[url] = source to entry
            }
        val candidates = seen.map { (url, pair) ->
            async {
                gate.withPermit {
                    withTimeoutOrNull(MANIFEST_TIMEOUT_MS) {
                        runCatching {
                            val manifest = pair.second["manifest"] as? JsonObject ?: fetch(url, FinderRules.MAX_MANIFEST_BYTES)
                            SourceFinder.candidateFor(url, manifest, pair.first, pair.second)
                                ?.copy(from = "Stremio · ${pair.first}")
                        }.getOrNull()
                    }
                }
            }
        }.awaitAll().filterNotNull()
            .filter { it.baseUrl.lowercase() !in excluded }
            .distinctBy { it.baseUrl.lowercase() }

        val elapsed = System.currentTimeMillis() - started
        FinderReport(
            candidates = candidates,
            sources = listOf(
                report("stremio-addons", dirEntries, candidates.count { it.from.endsWith("stremio-addons") }, elapsed),
                report("catalog-graph", graphResult?.first, candidates.count { it.from.endsWith("catalog-graph") }, elapsed)
            )
        )
    }

    private fun report(id: String, entries: List<JsonObject>?, found: Int, elapsed: Long) = FinderSourceReport(
        id = id,
        status = if (entries == null) FinderSourceReport.Status.FAILED else FinderSourceReport.Status.COMPLETE,
        seen = entries?.size ?: 0,
        checked = entries?.size ?: 0,
        candidates = found,
        error = if (entries == null) "Directory unavailable" else "",
        elapsedMs = elapsed
    )

    /** stremio-addons.net, several pages at once. A failed page is skipped. */
    private suspend fun directoryEntries(): List<JsonObject> = coroutineScope {
        (1..DIRECTORY_PAGES).map { page ->
            async {
                runCatching {
                    val data = fetch(
                        "https://stremio-addons.net/api/v0/addons?limit=100&nsfw=exclude&sort_by=stars&order=desc&page=$page"
                    ) as? JsonObject
                    (data?.get("addons") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().flatMap { addon ->
                        listOf(addon) + (addon["instances"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    }
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten()
    }

    /**
     * Breadth-first over `addon_catalog`. Depth 0 is Cinemeta's lists; each
     * further level asks the addons just found that themselves publish an
     * addon catalogue.
     */
    private suspend fun graphEntries(): Pair<List<JsonObject>, Int> = coroutineScope {
        val visited = HashSet<String>()
        val all = mutableListOf<JsonObject>()
        var frontier = listOf(
            "https://v3-cinemeta.strem.io/addon_catalog/all/community.json",
            "https://v3-cinemeta.strem.io/addon_catalog/all/official.json"
        )
        var depth = 0
        while (frontier.isNotEmpty() && depth <= GRAPH_DEPTH) {
            visited += frontier
            val gate = Semaphore(MANIFEST_CONCURRENCY)
            val found = frontier.map { endpoint ->
                async {
                    gate.withPermit {
                        runCatching {
                            ((fetch(endpoint) as? JsonObject)?.get("addons") as? JsonArray)
                                .orEmpty().filterIsInstance<JsonObject>()
                        }.getOrDefault(emptyList())
                    }
                }
            }.awaitAll().flatten()
            all += found
            frontier = found.flatMap { addonCatalogEndpoints(it) }.filter { it !in visited }.distinct().take(MAX_FRONTIER)
            depth++
        }
        all to depth
    }

    private suspend fun fetch(url: String, maxBytes: Long = FinderRules.MAX_JSON_BYTES): JsonElement {
        val safe = FinderRules.publicHttpsUrl(url)
        require(safe.isNotEmpty()) { "Blocked URL" }
        return json.parseToJsonElement(http.get(safe, headers = ACCEPT_JSON, attempts = 1, limitBytes = maxBytes))
    }

    companion object {
        const val DIRECTORY_PAGES = 5
        const val GRAPH_DEPTH = 2
        private const val MAX_FRONTIER = 12
        private const val MAX_MANIFESTS = 160
        private const val MANIFEST_CONCURRENCY = 8
        private const val BUDGET_MS = 25_000L
        private const val MANIFEST_TIMEOUT_MS = 6_000L
        private val ACCEPT_JSON = mapOf("Accept" to "application/json", "User-Agent" to "NovaTV-Stremio-Finder/1.0")

        /**
         * The addon_catalog URLs an entry publishes:
         * `{base}/addon_catalog/{type}/{id}.json` for each declared catalogue.
         * Pure, so it is unit-tested.
         */
        fun addonCatalogEndpoints(entry: JsonObject): List<String> {
            val manifest = entry["manifest"] as? JsonObject ?: return emptyList()
            val resources = (manifest["resources"] as? JsonArray).orEmpty().mapNotNull {
                when (it) {
                    is JsonPrimitive -> it.contentOrNull
                    is JsonObject -> (it["name"] as? JsonPrimitive)?.contentOrNull
                    else -> null
                }
            }
            if ("addon_catalog" !in resources) return emptyList()
            val transport = (entry["transportUrl"] as? JsonPrimitive)?.contentOrNull
                ?: (entry["manifestUrl"] as? JsonPrimitive)?.contentOrNull
                ?: return emptyList()
            val base = FinderRules.baseFromManifestUrl(transport)
            if (base.isEmpty()) return emptyList()
            val catalogs = (manifest["addonCatalogs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            return catalogs.mapNotNull { c ->
                val type = (c["type"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val id = (c["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                if (!Regex("^[A-Za-z0-9_.-]{1,60}$").matches(type) || !Regex("^[A-Za-z0-9_.-]{1,60}$").matches(id)) return@mapNotNull null
                "$base/addon_catalog/$type/$id.json"
            }.take(4)
        }
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/pool/ServerHarvester.kt`

```kotlin
package dev.nova.tv.finder.pool

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.FinderCandidate
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.SourceFinder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URLEncoder

/**
 * Feeds [ServerPool]. Each [harvest] call reads the next slice of every
 * keyless directory, so repeated calls (one per scramble) keep reaching
 * servers the pool has not seen:
 *
 *  - stremio-addons.net: every page (700+ addons plus their hosted instances,
 *    manifests inline);
 *  - Stremio's official collection and Cinemeta's community / official
 *    addon catalogues (manifests inline);
 *  - GitHub repository search for two queries, one 100-result page per query
 *    per round (unauthenticated search allows 10 calls a minute), with
 *    manifest links read from the description, homepage and README.
 */
class ServerHarvester(private val http: HttpClient) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun harvest(round: Int): List<FinderCandidate> = coroutineScope {
        val inline = async { withTimeoutOrNull(BUDGET_MS) { inlineDirectories(round) }.orEmpty() }
        val github = async { withTimeoutOrNull(BUDGET_MS) { github(round) }.orEmpty() }
        (inline.await() + github.await()).distinctBy { ServerPool.key(it.baseUrl) }
    }

    /** Directories that ship the manifest with the entry: no extra request per server. */
    private suspend fun inlineDirectories(round: Int): List<FinderCandidate> = coroutineScope {
        // All stremio-addons.net pages on the first round, then two per round in rotation.
        val pages = if (round == 0) (1..STREMIO_PAGES).toList() else listOf((round * 2) % STREMIO_PAGES + 1, (round * 2 + 1) % STREMIO_PAGES + 1)
        val directory = pages.map { page ->
            async {
                runCatching {
                    val data = fetch("https://stremio-addons.net/api/v0/addons?limit=100&nsfw=exclude&sort_by=stars&order=desc&page=$page") as? JsonObject
                    (data?.get("addons") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().flatMap { addon ->
                        listOf(addon) + (addon["instances"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    }
                }.getOrDefault(emptyList())
            }
        }
        val catalogues = listOf(
            "https://api.strem.io/addonscollection.json",
            "https://v3-cinemeta.strem.io/addon_catalog/all/community.json",
            "https://v3-cinemeta.strem.io/addon_catalog/all/official.json"
        ).map { url ->
            async {
                runCatching {
                    when (val body = fetch(url)) {
                        is JsonArray -> body.filterIsInstance<JsonObject>()
                        is JsonObject -> (body["addons"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                        else -> emptyList()
                    }
                }.getOrDefault(emptyList())
            }
        }
        (directory + catalogues).awaitAll().flatten().mapNotNull { entry ->
            val url = FinderRules.entryUrl(entry)
            val manifest = entry["manifest"] as? JsonObject ?: return@mapNotNull null
            if (url.isEmpty()) null else SourceFinder.candidateFor(url, manifest, "pool", entry)?.copy(from = "Server pool")
        }
    }

    private suspend fun github(round: Int): List<FinderCandidate> = coroutineScope {
        val page = round % GITHUB_PAGES + 1
        val repos = GITHUB_QUERIES.map { q ->
            async {
                runCatching {
                    val query = URLEncoder.encode(q, "UTF-8")
                    val data = fetch("https://api.github.com/search/repositories?q=$query&sort=updated&order=desc&per_page=100&page=$page") as? JsonObject
                    (data?.get("items") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten().distinctBy { it.str("full_name") }

        val gate = Semaphore(CONCURRENCY)
        var readmes = 0
        val readmeLock = Any()
        val manifestUrls = repos.map { repo ->
            async {
                gate.withPermit {
                    val text = "${repo.str("description")} ${repo.str("homepage")}"
                    val inline = FinderRules.extractManifestUrls(text)
                    if (inline.isNotEmpty()) return@withPermit inline.map { it to repo }
                    val take = synchronized(readmeLock) { if (readmes < MAX_READMES) { readmes++; true } else false }
                    val full = repo.str("full_name")
                    if (!take || !Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(full)) return@withPermit emptyList()
                    val branch = repo.str("default_branch").ifBlank { "main" }.replace(Regex("[^A-Za-z0-9_.-]"), "")
                    runCatching {
                        val readme = http.get("https://raw.githubusercontent.com/$full/$branch/README.md", attempts = 1, limitBytes = FinderRules.MAX_JSON_BYTES)
                        FinderRules.extractManifestUrls(readme).map { it to repo }
                    }.getOrDefault(emptyList())
                }
            }
        }.awaitAll().flatten().distinctBy { it.first }.take(MAX_GITHUB_MANIFESTS)

        manifestUrls.map { (url, repo) ->
            async {
                gate.withPermit {
                    withTimeoutOrNull(MANIFEST_TIMEOUT_MS) {
                        runCatching {
                            val manifest = fetch(url, FinderRules.MAX_MANIFEST_BYTES)
                            val meta = JsonObject(mapOf("stars" to (repo["stargazers_count"] ?: JsonPrimitive(0))))
                            SourceFinder.candidateFor(url, manifest, "github", meta)?.copy(from = "Server pool · GitHub")
                        }.getOrNull()
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }

    private suspend fun fetch(url: String, maxBytes: Long = FinderRules.MAX_JSON_BYTES): JsonElement {
        val safe = FinderRules.publicHttpsUrl(url)
        require(safe.isNotEmpty()) { "Blocked URL" }
        return json.parseToJsonElement(http.get(safe, headers = ACCEPT_JSON, attempts = 1, limitBytes = maxBytes))
    }

    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    companion object {
        const val STREMIO_PAGES = 8
        const val GITHUB_PAGES = 10
        private val GITHUB_QUERIES = listOf("topic:stremio-addon", "stremio addon")
        private const val CONCURRENCY = 8
        private const val MAX_READMES = 60
        private const val MAX_GITHUB_MANIFESTS = 120
        private const val BUDGET_MS = 45_000L
        private const val MANIFEST_TIMEOUT_MS = 6_000L
        private val ACCEPT_JSON = mapOf("Accept" to "application/json", "User-Agent" to "NovaTV-Server-Pool/1.0")
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/pool/ServerPool.kt`

```kotlin
package dev.nova.tv.finder.pool

import dev.nova.tv.finder.FinderCandidate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.random.Random

/** One server option. Stats are global (across titles), so good servers stay. */
@Serializable
data class PoolEntry(
    val manifestUrl: String,
    val baseUrl: String,
    val name: String = "",
    val types: List<String> = emptyList(),
    val idPrefixes: List<String> = emptyList(),
    val stars: Int = 0,
    val from: String = "",
    val hits: Int = 0,
    val misses: Int = 0
) {
    fun toCandidate() = FinderCandidate(
        manifestUrl = manifestUrl, baseUrl = baseUrl, name = name, description = "", version = "",
        types = types, idPrefixes = idPrefixes, searchable = false, stars = stars, from = from
    )
}

@Serializable
private data class Snapshot(val generation: Int, val entries: List<PoolEntry>)

@Serializable
private data class Persisted(
    val generation: Int = 0,
    val entries: List<PoolEntry> = emptyList(),
    val history: List<Snapshot> = emptyList(),
    val retired: List<String> = emptyList(),
    val cursor: Int = 0
)

data class PoolState(
    val size: Int = 0,
    /** Servers that have answered for at least one title; the only ones offered. */
    val working: Int = 0,
    val capacity: Int = ServerPool.CAPACITY,
    val generation: Int = 0,
    val canRevert: Boolean = false,
    val retired: Int = 0,
    /** How many options the last scramble brought in that were never in the pool. */
    val lastAdded: Int = 0
)

/** Where the pool is saved; a file on device, a string in tests. */
interface PoolStore {
    fun read(): String?
    fun write(text: String)
}

/**
 * Up to [CAPACITY] server options at once.
 *
 *  - [add] merges what the finders discover. The same server is never added
 *    twice: entries are keyed by [key] (scheme-less host + path, lower case,
 *    no manifest.json), and one host may hold at most [PER_HOST] entries, so a
 *    hundred configurations of one addon cannot crowd out everything else.
 *  - [scramble] runs when a title is not found: the current pool is pushed to
 *    history, servers that failed twice and never answered for anything are
 *    retired (never re-added), and the freed slots are filled with options that
 *    have never been in the pool, in shuffled order.
 *  - [revert] restores the previous pool exactly and un-retires its servers.
 */
class ServerPool(private val store: PoolStore, private val random: Random = Random.Default) {

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private var data: Persisted = runCatching { store.read()?.let { json.decodeFromString<Persisted>(it) } }.getOrNull() ?: Persisted()
    private var lastAdded = 0

    private val _state = MutableStateFlow(stateOf())
    val state: StateFlow<PoolState> = _state.asStateFlow()

    /** Pages already harvested; the harvester resumes from here. */
    var cursor: Int
        get() = synchronized(lock) { data.cursor }
        set(value) = synchronized(lock) { data = data.copy(cursor = value); save() }

    fun entries(): List<PoolEntry> = synchronized(lock) { data.entries }

    /**
     * Only servers that have actually answered for a title. The pool may hold
     * 3000 discoveries, but an unproven one is not a source the UI should show:
     * the Sources screen lists exactly what has worked.
     */
    fun working(): List<PoolEntry> = synchronized(lock) {
        data.entries.filter { it.hits > 0 }
            .sortedWith(compareByDescending<PoolEntry> { it.hits }.thenBy { it.misses }.thenByDescending { it.stars })
    }

    /** Merge discovered servers; returns how many were new. */
    fun add(candidates: List<FinderCandidate>): Int = synchronized(lock) {
        val (merged, added) = merge(data.entries, candidates.map { it.toEntry() }, data.retired.toHashSet())
        data = data.copy(entries = merged)
        save()
        added
    }

    /**
     * The next [size] servers to ask for one title: proven ones first, then
     * untried, then the rest; [skip] removes ones this title already asked.
     */
    fun batch(size: Int, skip: (String) -> Boolean): List<FinderCandidate> = synchronized(lock) {
        data.entries
            .filterNot { skip(it.baseUrl) }
            .sortedWith(compareByDescending<PoolEntry> { it.hits }.thenBy { it.misses }.thenByDescending { it.stars })
            .take(size)
            .map { it.toCandidate() }
    }

    fun noteResult(baseUrl: String, hit: Boolean) = synchronized(lock) {
        val k = key(baseUrl)
        data = data.copy(entries = data.entries.map {
            if (key(it.baseUrl) != k) it else if (hit) it.copy(hits = it.hits + 1) else it.copy(misses = it.misses + 1)
        })
        // Saved on the next add / scramble; stats are cheap to lose, writes are not.
        publish()
    }

    /** Write hit / miss counts; the engine calls this when a title finishes. */
    fun flush() = synchronized(lock) { save() }

    /** A title was not found: rotate in new servers. Returns how many are new. */
    fun scramble(fresh: List<FinderCandidate>): Int = synchronized(lock) {
        val previous = data.entries
        // Nothing to go back to: just fill, no history entry.
        if (previous.isEmpty()) {
            val (merged, added) = merge(emptyList(), fresh.map { it.toEntry() }.shuffled(random), data.retired.toHashSet())
            lastAdded = added
            data = data.copy(entries = merged)
            save()
            return@synchronized added
        }
        val dead = previous.filter { it.hits == 0 && it.misses >= RETIRE_AFTER_MISSES }.map { key(it.baseUrl) }
        val retired = (data.retired + dead).distinct().takeLast(MAX_RETIRED)
        val keep = previous.filter { it.hits > 0 }
        // Zero hits and fewer than [RETIRE_AFTER_MISSES] misses survives the
        // scramble. Filtering on misses == 0 silently binned every server that
        // had failed exactly once but had never been given a second chance.
        val untried = previous
            .filter { it.hits == 0 && it.misses < RETIRE_AFTER_MISSES }
            .sortedBy { it.misses }
        val known = previous.map { key(it.baseUrl) }.toHashSet()
        val newOnes = fresh.map { it.toEntry() }.filter { key(it.baseUrl) !in known }.shuffled(random)
        // Proven servers stay; never-seen options come next; untried old ones fill the rest.
        val (merged, _) = merge(keep, newOnes + untried.shuffled(random), retired.toHashSet())
        lastAdded = merged.count { key(it.baseUrl) !in known }
        data = data.copy(
            generation = data.generation + 1,
            entries = merged,
            history = (data.history + Snapshot(data.generation, previous)).takeLast(MAX_HISTORY),
            retired = retired
        )
        save()
        lastAdded
    }

    /** Go back to the previous pool. False when there is nothing to go back to. */
    fun revert(): Boolean = synchronized(lock) {
        val last = data.history.lastOrNull() ?: return false
        val restored = last.entries.map { key(it.baseUrl) }.toHashSet()
        data = data.copy(
            generation = last.generation,
            entries = last.entries,
            history = data.history.dropLast(1),
            retired = data.retired.filterNot { it in restored }
        )
        lastAdded = 0
        save()
        true
    }

    private fun merge(base: List<PoolEntry>, incoming: List<PoolEntry>, retired: Set<String>): Pair<List<PoolEntry>, Int> {
        val out = LinkedHashMap<String, PoolEntry>()
        val perHost = HashMap<String, Int>()
        fun offer(e: PoolEntry): Boolean {
            val k = key(e.baseUrl)
            if (k.isEmpty() || k in out || k in retired) return false
            val host = k.substringBefore('/')
            if ((perHost[host] ?: 0) >= PER_HOST) return false
            if (out.size >= CAPACITY) return false
            perHost[host] = (perHost[host] ?: 0) + 1
            out[k] = e
            return true
        }
        base.forEach { offer(it) }
        var added = 0
        incoming.forEach { if (offer(it)) added++ }
        return out.values.toList() to added
    }

    private fun stateOf() = PoolState(
        size = data.entries.size,
        working = data.entries.count { it.hits > 0 },
        generation = data.generation,
        canRevert = data.history.isNotEmpty(),
        retired = data.retired.size,
        lastAdded = lastAdded
    )

    private fun publish() { _state.value = stateOf() }

    private fun save() {
        runCatching { store.write(json.encodeToString(Persisted.serializer(), data)) }
        publish()
    }

    private fun FinderCandidate.toEntry() = PoolEntry(
        manifestUrl = manifestUrl, baseUrl = baseUrl, name = name, types = types,
        idPrefixes = idPrefixes, stars = stars, from = from
    )

    companion object {
        const val CAPACITY = 3000
        const val PER_HOST = 4
        const val RETIRE_AFTER_MISSES = 2
        private const val MAX_HISTORY = 3
        private const val MAX_RETIRED = 20_000

        /** "https://Torrentio.strem.fun/abc/manifest.json" → "torrentio.strem.fun/abc". */
        fun key(url: String): String = url.trim().lowercase()
            .substringAfter("://")
            .replace(Regex("""/manifest\.json.*$"""), "")
            .substringBefore('?').substringBefore('#')
            .trimEnd('/')
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/servers/Admission.kt`

```kotlin
package dev.nova.tv.finder.servers

import java.util.concurrent.ConcurrentHashMap

/**
 * Gate 0. Offline, synchronous, no socket. This is where the asset
 * rejections in a trace die instead of burning a fetch each.
 */
object Admission {

    private val assetExt = Regex("""\.(png|jpe?g|gif|webp|svg|ico|bmp|css|js|mjs|woff2?|ttf|txt|xml|map|pdf|zip|apk)$""")
    private val assetSeg = Regex("""/(logo|icon|favicon|badge|sprite|static|assets|img|images|fonts?|css|js)(/|\.|$)""")
    private val staticHosts = setOf(
        "i.imgur.com", "imgur.com", "files.catbox.moe", "styles.redditmedia.com",
        "i.redd.it", "preview.redd.it", "i.postimg.cc", "raw.githubusercontent.com",
        "cdn.jsdelivr.net", "unpkg.com", "fonts.googleapis.com", "gravatar.com"
    )
    /** Multi-tenant sites: the first label is the site, so the key must keep it. */
    private val platforms = setOf(
        "vercel.app", "netlify.app", "fly.dev", "duckdns.org", "dpdns.org", "qzz.io",
        "herokuapp.com", "pages.dev", "onrender.com", "elfhosted.com",
        "midnightignite.me", "github.io", "workers.dev", "replit.app", "glitch.me"
    )

    private val perKey = ConcurrentHashMap<String, Int>()
    private const val MAX_PER_KEY = 3

    fun key(raw: String): String? {
        val host = hostOf(raw) ?: return null
        val labels = host.split('.')
        val platform = platforms.firstOrNull { host.endsWith(".$it") }
        return if (platform != null && labels.size >= 3) {
            labels[labels.size - platform.split('.').size - 1] + "." + platform
        } else {
            labels.takeLast(2).joinToString(".")
        }
    }

    /** null means "worth a socket". Anything else is a final outcome. */
    fun classify(raw: String): Outcome? {
        val host = hostOf(raw) ?: return Outcome.NOT_A_SITE
        if (host in staticHosts) return Outcome.STATIC_ASSET
        if (host.count { it == '.' } > 4) return Outcome.NOT_A_SITE
        val path = raw.substringAfter(host, "").substringBefore('?')
        if (assetExt.containsMatchIn(path.lowercase())) return Outcome.STATIC_ASSET
        if (assetSeg.containsMatchIn(path.lowercase())) return Outcome.STATIC_ASSET
        if (path.trim('/').split('/').size > 3) return Outcome.BAD_PATH
        return null
    }

    fun claim(url: String): Outcome? {
        val k = key(url) ?: return Outcome.NOT_A_SITE
        val n = perKey.merge(k, 1, Int::plus) ?: 1
        return if (n > MAX_PER_KEY) Outcome.DUPLICATE_HOST else null
    }

    /** Round-scoped counters: a new round starts with a clean slate. */
    fun reset() = perKey.clear()
}
```

### `app/src/main/java/dev/nova/tv/finder/servers/Discovery.kt`

```kotlin
package dev.nova.tv.finder.servers

import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.PriorityBlockingQueue

/**
 * Frontier plus a per-source precision ledger. The ledger is what keeps
 * "no seeding" from turning into "no filtering": a source that stops paying
 * gets parked instead of eaten.
 */
class Discovery(private val stateFile: File) {

    private val front = PriorityBlockingQueue(64, compareByDescending<Candidate> { it.priority })
    private val tried = ConcurrentHashMap<String, Boolean>()

    private class Stat(var attempts: Int = 0, var accepted: Int = 0) {
        fun ratio() = if (attempts == 0) 0.0 else accepted.toDouble() / attempts
    }
    private val stats = ConcurrentHashMap<Source, Stat>()

    init { load() }

    fun offer(raw: String, source: Source, parent: String? = null, agreement: Int = 1): Boolean {
        val key = Admission.key(raw) ?: return false
        if (tried.putIfAbsent(key, true) != null) return false
        if (!enabled(source)) return false
        return front.offer(Candidate(raw, source, parent, agreement))
    }

    fun poll(): Candidate? = front.poll()
    fun depth(): Int = front.size

    fun record(source: Source, ok: Boolean) {
        val s = stats.getOrPut(source) { Stat() }
        synchronized(s) { s.attempts++; if (ok) s.accepted++ }
        save()
    }

    /** Under 5% after 40 attempts is parked; 25%+ reopens. */
    fun enabled(source: Source): Boolean {
        val s = stats[source] ?: return true
        return synchronized(s) {
            when {
                s.attempts >= 40 && s.ratio() < 0.05 -> false
                s.attempts >= 10 && s.ratio() >= 0.25 -> true
                else -> s.attempts < 40 || s.ratio() >= 0.05
            }
        }
    }

    fun report(): Map<String, String> = Source.entries.associate { s ->
        val st = stats[s]
        s.name to "n=${st?.attempts ?: 0} acc=${st?.accepted ?: 0} r=${"%.2f".format(st?.ratio() ?: 0.0)}${if (enabled(s)) "" else " PARKED"}"
    }

    private fun save() {
        val o = JSONObject()
        stats.forEach { (s, st) -> o.put(s.name, JSONObject().put("a", st.attempts).put("c", st.accepted)) }
        stateFile.parentFile?.mkdirs()
        stateFile.writeText(o.toString())
    }

    private fun load() {
        if (!stateFile.exists()) return
        try {
            val o = JSONObject(stateFile.readText())
            o.keys().forEach { k ->
                val s = Source.entries.firstOrNull { it.name == k } ?: return@forEach
                val b = o.getJSONObject(k)
                stats[s] = Stat(b.getInt("a"), b.getInt("c"))
            }
        } catch (e: Exception) { }
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/servers/FreshSearch.kt`

```kotlin
package dev.nova.tv.finder.servers

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Low precision, wide horizon. Every adapter is optional and failing one is
 * never fatal. Nothing here trusts a whole page: URLs are extracted, then
 * gated, then verified.
 */
object FreshSearch {

    private val queries = listOf(
        "\"best free streaming sites\" 2026",
        "best sites to watch movies free 2026",
        "new free movie streaming site no signup",
        "free streaming site watch series online 2026"
    )
    private val subs = listOf("StremioAddons", "Stremio", "Piracy", "addons4kodi", "animepiracy", "FREEMEDIAHECKYEAH")
    private val tlds = listOf("to", "com", "net", "ag", "am", "cx", "is", "ru", "io", "su", "st", "ws", "pw", "cc", "top", "vip", "nl", "se", "la", "bar", "win", "biz", "app")
    private val link = Regex("""href="(https?://[^"]+)"""")
    private val noise = setOf(
        "google.com", "youtube.com", "facebook.com", "twitter.com", "x.com", "reddit.com",
        "instagram.com", "pinterest.com", "wikipedia.org", "cloudflare.com", "gstatic.com",
        "bing.com", "microsoft.com", "duckduckgo.com", "quora.com", "medium.com", "github.com",
        "amazon.com", "netflix.com", "primevideo.com", "disneyplus.com", "hulu.com", "max.com"
    )

    suspend fun listicles(): List<String> =
        queries.flatMap { q ->
            val enc = java.net.URLEncoder.encode(q, "UTF-8")
            val pages = listOf(
                Net.get("https://html.duckduckgo.com/html/?q=$enc&df=y", 300_000),
                Net.get("https://www.bing.com/search?q=$enc&qft=+filterui:age-lt43200", 300_000, mobile = false),
                Net.get("https://search.marginalia.nu/search?query=$enc", 300_000, mobile = false)
            )
            pages.mapNotNull { it?.body }
        }.flatMap { body ->
            link.findAll(body).map { it.groupValues[1] }
                .mapNotNull { Similarity.unwrapDdg(it) }
                .toList()
        }.mapNotNull { registrable(hostOf(it)) }.filter { it !in noise }.distinct()

    suspend fun reddit(limit: Int = 100): List<String> =
        subs.flatMap { sub ->
            val r = Net.get("https://www.reddit.com/r/$sub/new.json?limit=$limit", 400_000)
                ?: return@flatMap emptyList<String>()
            val dest = Regex(""""url_overridden_by_dest"\s*:\s*"([^"]+)"""")
            dest.findAll(r.body).map { it.groupValues[1] }.toList() +
                link.findAll(r.body).map { it.groupValues[1].replace("\\/", "/") }.toList()
        }.mapNotNull { registrable(hostOf(it)) }.filter { it !in noise }.distinct()

    suspend fun github(token: String?): List<String> {
        if (token.isNullOrBlank()) return emptyList()
        val queries = listOf("topic:stremio-addon", "stremio+addon+catalog", "filename:manifest.json+stremio")
        return queries.flatMap { q ->
            val r = Net.get(
                "https://api.github.com/search/repositories?q=$q&per_page=50&sort=updated",
                400_000, mobile = false
            ) ?: return@flatMap emptyList<String>()
            val homepage = Regex(""""homepage"\s*:\s*"([^"]+)"""")
            homepage.findAll(r.body).mapNotNull { it.groupValues[1].takeIf { h -> h.startsWith("http") } }.toList()
        }.mapNotNull { registrable(hostOf(it)) }.distinct()
    }

    /** Domains first seen in the archive inside the window: these are new, not stale. */
    suspend fun cdxyRecent(stems: List<String>): List<String> {
        val from = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(now() - 90L * 86_400_000))
        return stems.take(25).flatMap { stem ->
            val r = Net.get(
                "http://web.archive.org/cdx/search/cdx?url=$stem&matchType=domain&from=$from&fl=original&collapse=urlkey&limit=400",
                500_000, mobile = false
            ) ?: return@flatMap emptyList<String>()
            r.body.lineSequence().mapNotNull { registrable(hostOf(it)) }.toList()
        }.distinct()
    }

    fun stems(acceptedHosts: List<String>): List<String> =
        acceptedHosts.mapNotNull { registrable(it)?.substringBefore('.') }
            .filter { it.length in 3..24 && it.none { c -> c.isDigit() } }.distinct()

    fun sweep(stems: List<String>): List<String> =
        stems.flatMap { s -> tlds.map { "$s.$it" } }
}
```

### `app/src/main/java/dev/nova/tv/finder/servers/Net.kt`

```kotlin
package dev.nova.tv.finder.servers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object Ua {
    private val pool = listOf(
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/127.0.0.0 Mobile Safari/537.36",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36",
        "Mozilla/5.0 (X11; Linux x86_64; rv:129.0) Gecko/20100101 Firefox/129.0"
    )
    private val cursor = AtomicInteger()
    fun next(): String = pool[Math.floorMod(cursor.getAndIncrement(), pool.size)]
    fun desktop(): String = pool[1]
}

/** [location] is the raw Location header; redirects are walked by hand. */
data class Fetch(
    val status: Int,
    val type: String,
    val body: String,
    val finalUrl: String,
    val location: String? = null
)

object Net {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(9, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .connectionPool(ConnectionPool(24, 4, TimeUnit.MINUTES))
        .build()

    /** Manual redirects: the verifier needs the Location to detect a domain move. */
    suspend fun get(
        url: String,
        cap: Int = 200_000,
        mobile: Boolean = true,
        referer: String? = null
    ): Fetch? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", if (mobile) Ua.next() else Ua.desktop())
            .header("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .apply { referer?.let { header("Referer", it) } }
            .build()
        try {
            client.newCall(req).execute().use { r ->
                Fetch(
                    r.code,
                    r.header("Content-Type").orEmpty().lowercase(),
                    if (r.body == null) "" else r.peekBody(cap.toLong()).string(),
                    r.request.url.toString(),
                    r.header("Location")
                )
            }
        } catch (e: Exception) { null }
    }

    suspend fun head(url: String): Fetch? = withContext(Dispatchers.IO) {
        try {
            client.newCall(
                Request.Builder().url(url).header("User-Agent", Ua.next()).head().build()
            ).execute().use {
                Fetch(
                    it.code,
                    it.header("Content-Type").orEmpty(),
                    "",
                    url,
                    it.header("Location")
                )
            }
        } catch (e: Exception) { null }
    }
}

suspend fun tcpAlive(host: String, ms: Long = 2_500): Boolean = withContext(Dispatchers.IO) {
    try {
        Socket().use { it.connect(InetSocketAddress(host, 443), ms.toInt()) }
        true
    } catch (e: Exception) { false }
}

fun hostOf(url: String): String? = try {
    URI(if ("://" in url) url else "https://$url").host?.lowercase()?.removePrefix("www.")
} catch (e: Exception) { null }

fun registrable(host: String?): String? {
    if (host.isNullOrBlank()) return null
    val p = host.split('.')
    return if (p.size >= 2) p.takeLast(2).joinToString(".") else host
}

fun now(): Long = System.currentTimeMillis()
```

### `app/src/main/java/dev/nova/tv/finder/servers/Pool.kt`

```kotlin
package dev.nova.tv.finder.servers

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.PriorityBlockingQueue

/**
 * Capped, ranked, persisted. Cap 6000 across both natures; the lowest score
 * is evicted, never a random one. Recheck is two-strike.
 */
class Pool(private val file: File, private val cap: Int = 6000) {

    private class Entry(val host: String, val nature: Nature, val score: Double, val record: Any)

    private val byHost = ConcurrentHashMap<String, Entry>()
    private val order = PriorityBlockingQueue(16, compareBy<Entry> { it.score })

    init { load() }

    val size: Int get() = byHost.size
    fun full(): Boolean = byHost.size >= cap
    fun known(host: String) = byHost.containsKey(host)
    fun all(): List<Any> = byHost.values.map { it.record }

    fun putSite(r: SiteRecord): Boolean = insert(Entry(r.host, Nature.SITE, r.score, r))
    fun putAddon(r: AddonRecord): Boolean = insert(Entry(r.host, Nature.ADDON, r.score, r))

    private fun insert(e: Entry): Boolean {
        if (byHost.containsKey(e.host)) return false
        if (full()) {
            val worst = order.poll() ?: return false
            if (worst.score >= e.score) { order.offer(worst); return false }
            byHost.remove(worst.host)
        }
        byHost[e.host] = e
        order.offer(e)
        return true
    }

    /** Returns the hosts that survived; evicts the ones that did not. */
    suspend fun recheck(candidates: Int = 40): Pair<List<String>, List<String>> {
        val lowest = byHost.values.sortedBy { it.score }.take(candidates)
        val dead = mutableListOf<String>()
        val live = mutableListOf<String>()
        lowest.forEach { e ->
            if (violate(e.host)) {
                dead += e.host
                byHost.remove(e.host)?.let { order.remove(it) }
            } else {
                order.remove(e)
                live += e.host
            }
        }
        return live to dead
    }

    private suspend fun violate(host: String): Boolean =
        !tcpAlive(host) || (Net.get("https://$host/", 40_000)?.status?.let { it >= 400 } ?: true)

    fun save() {
        val arr = JSONArray()
        byHost.values.forEach { e ->
            val o = JSONObject()
                .put("host", e.host)
                .put("n", e.nature.name)
                .put("s", e.score)
            when (val r = e.record) {
                is SiteRecord -> o.put("cat", r.catalogue)
                    .put("emb", r.embeds)
                    .put("sea", r.searchable)
                    .put("src", r.source.name)
                    .put("at", r.at)
                is AddonRecord -> o.put("man", r.manifestUrl)
                    .put("cat", r.catalogue)
                    .put("str", r.streams)
                    .put("src", r.source.name)
                    .put("at", r.at)
            }
            arr.put(o)
        }
        file.parentFile?.mkdirs()
        file.writeText(arr.toString())
    }

    private fun load() {
        if (!file.exists()) return
        try {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val host = o.getString("host")
                val nature = Nature.valueOf(o.getString("n"))
                val score = o.getDouble("s")
                val source = Source.entries.firstOrNull { it.name == o.optString("src") } ?: Source.LISTICLE
                val at = o.optLong("at", System.currentTimeMillis())
                val record: Any = if (nature == Nature.SITE) {
                    SiteRecord(host, score, o.optInt("cat"), o.optInt("emb"), o.optBoolean("sea"), source, at)
                } else {
                    AddonRecord(host, o.optString("man"), score, o.optInt("cat"), o.optInt("str"), source, at)
                }
                val e = Entry(host, nature, score, record)
                byHost[host] = e
                order.offer(e)
            }
        } catch (e: Exception) { }
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/servers/RoundLog.kt`

```kotlin
package dev.nova.tv.finder.servers

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Append-only ledger. A ticket that closes unresolved resolves as UNRECORDED,
 * so a cancel, a throw or a process kill still writes a line and audit()
 * always balances. Resume reads the host keys back out of earlier rounds.
 */
class RoundLog(
    private val file: File,
    private val roundId: String,
    private val flushEvery: Int = 20
) : Closeable {

    private val out = FileOutputStream(file, true)
    private val lock = Any()
    private val seq = AtomicInteger()
    private val entered = AtomicInteger()
    private val seen = ConcurrentHashMap<String, Byte>()

    init { loadSeen() }

    fun enter(host: String, source: Source): Ticket {
        entered.incrementAndGet()
        val fresh = seen.putIfAbsent(host, 1) == null
        return Ticket(host, source, fresh)
    }

    inner class Ticket internal constructor(
        val host: String,
        private val source: Source,
        private val fresh: Boolean
    ) : Closeable {
        private val done = AtomicBoolean()
        val isNewHost: Boolean get() = fresh
        val from: Source get() = source

        fun resolve(o: Outcome, detail: String = "") {
            if (!done.compareAndSet(false, true)) return
            write(o, host, detail)
        }

        override fun close() = resolve(Outcome.UNRECORDED)
    }

    fun hosts(): Set<String> = seen.keys

    fun snapshot(): Map<Outcome, Int> {
        val out = Outcome.entries.associateWith { 0 }.toMutableMap()
        if (!file.exists()) return out
        file.useLines { lines ->
            lines.forEach { line ->
                val p = line.split('\t')
                if (p.size >= 3 && p[0] == roundId) {
                    val o = Outcome.entries.firstOrNull { it.name == p[2] } ?: return@forEach
                    out[o] = (out[o] ?: 0) + 1
                }
            }
        }
        return out
    }

    fun audit() {
        val sum = snapshot().values.sum()
        check(sum == entered.get()) { "round $roundId leaked: $sum for ${entered.get()}" }
    }

    override fun close() = synchronized(lock) { out.flush(); out.close() }

    private fun write(o: Outcome, host: String, detail: String) {
        val line = "${roundId}\t${seq.incrementAndGet()}\t${o.name}\t$host\t${detail.replace('\n', ' ').take(280)}\n"
        synchronized(lock) {
            out.write(line.toByteArray())
            if (seq.get() % flushEvery == 0) out.flush()
        }
    }

    private fun loadSeen() {
        if (!file.exists()) return
        file.useLines { lines ->
            lines.forEach { line ->
                line.split('\t').getOrNull(3)?.let { host -> seen.putIfAbsent(host, 1) }
            }
        }
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/servers/ServerFinder.kt`

```kotlin
package dev.nova.tv.finder.servers

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

class ServerFinder(ctx: Context) {

    private val dir = File(ctx.filesDir, "finder").apply { mkdirs() }
    private val verifier = Verifier(blocklist = Blocklist.load(dir))
    private val pool = Pool(File(dir, "pool.json"))
    private val discovery = Discovery(File(dir, "sources.json"))

    private val expansion = Semaphore(10)
    private val fresh = Semaphore(8)
    private val roundId = UUID.randomUUID().toString().take(8)
    private var booted = false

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
        if (booted) return
        booted = true
        coroutineScope {
            launch { FreshSearch.listicles().forEach { discovery.offer(it, Source.LISTICLE) } }
            launch { FreshSearch.reddit().forEach { discovery.offer(it, Source.REDDIT) } }
            launch { FreshSearch.github(token()).forEach { discovery.offer(it, Source.GITHUB) } }
        }
    }

    suspend fun runRound(budgetMs: Long = 240_000, cap: Int = 10_000): Report {
        bootstrap()
        val started = now()
        Admission.reset()
        val log = RoundLog(File(dir, "rounds/$roundId.log"), roundId)
        var entered = 0

        try {
            coroutineScope {
                repeat(cap) {             // loop guard
                    if (now() - started > budgetMs) return@repeat
                    if (pool.full()) return@repeat
                    var next = discovery.poll()
                    if (next == null) {
                        refill()
                        next = discovery.poll()
                    }
                    val c = next ?: return@repeat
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

    private fun gateFree() = expansion.availablePermits + fresh.availablePermits

    private suspend fun handle(c: Candidate, log: RoundLog) {
        val key = Admission.key(c.url) ?: return
        log.enter(key, c.source).use { ticket ->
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
                    discovery.record(c.source, true)
                    pool.putSite(v.record)
                    ticket.resolve(Outcome.ACCEPT_SITE, "cat=${v.record.catalogue}")
                    expandSite(v.record.host)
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
```

### `app/src/main/java/dev/nova/tv/finder/servers/Similarity.kt`

```kotlin
package dev.nova.tv.finder.servers

import java.net.URLDecoder

/**
 * High-precision expansion from an accepted host. Two signals:
 *  - the page's own outbound footer links (best);
 *  - third-party similar-sites adapters, crossed for agreement.
 * Markup on the adapters churns, so extraction is token-based and each host
 * seen in more than one adapter gains agreement, which raises its priority.
 */
object Similarity {

    private val noise = setOf(
        "google.com", "youtube.com", "facebook.com", "twitter.com", "instagram.com",
        "cloudflare.com", "gstatic.com", "jquery.com", "bootstrapcdn.com", "fontawesome.com",
        "googleapis.com", "doubleclick.net", "googletagmanager.com", "cloudfront.net",
        "w3.org", "schema.org", "sitelike.org", "similarsites.com", "siteslike.com",
        "hypestat.com", "statshow.com", "similarweb.com", "alexa.com", "patreon.com",
        "discord.gg", "discord.com", "t.me", "telegram.org", "reddit.com", "github.com"
    )
    private val domain = Regex("""(?<![\w.-])((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+([a-z]{2,24}))(?![\w-])""")

    private val adapters = listOf(
        "https://www.similarsites.com/sites-like/",
        "https://www.siteslike.com/sites-like/",
        "https://hypestat.com/info/",
        "https://www.statshow.com/www/"
    )

    /** Footer-biased outbound links. Cheap, local, highest precision. */
    fun siteLinks(html: String, fromHost: String): List<String> {
        val self = registrable(fromHost)
        val tail = html.substring(html.length / 2).lowercase()   // footers live in the back half
        return domain.findAll(tail)
            .map { it.groupValues[1] }
            .mapNotNull { registrable(it) }
            .filter { it != self && it !in noise && !it.endsWith(".js") }
            .distinct()
            .take(40)
            .toList()
    }

    /** Ask every adapter; hosts appearing in 2+ are agreement > 1. */
    suspend fun similar(host: String): List<Pair<String, Int>> {
        val votes = HashMap<String, Int>()
        val self = registrable(host)
        adapters.forEach { base ->
            val r = Net.get(base + host, 240_000, mobile = false) ?: return@forEach
            if (r.status >= 400) return@forEach
            val low = r.body.lowercase()
            domain.findAll(low)
                .map { it.groupValues[1] }
                .mapNotNull { registrable(it) }
                .filter { it != self && it !in noise }
                .distinct()
                .take(60)
                .forEach { votes.merge(it, 1, Int::plus) }
        }
        return votes.entries.map { (h, n) -> h to n }.sortedByDescending { (_, n) -> n }.take(60)
    }

    /** Addon manifests point at a config host, repo or homepage; those are sites. */
    fun addonGraph(manifest: String, host: String): List<String> {
        val out = mutableListOf<String>()
        Regex("""https?://([^"'\\\s]+)""").findAll(manifest).forEach { m ->
            val raw = m.value
            if (raw.contains(host)) return@forEach
            val r = registrable(hostOf(raw))
            if (r != null && r in noise) return@forEach
            if (r != null && r.endsWith(".vercel.app")) out += raw else if (r != null) out += "https://$r/"
        }
        return out.distinct().take(10)
    }

    fun unwrapDdg(href: String): String? = try {
        if (href.contains("uddg=")) URLDecoder.decode(href.substringAfter("uddg=").substringBefore('&'), "UTF-8") else href
    } catch (e: Exception) { null }
}
```

### `app/src/main/java/dev/nova/tv/finder/servers/Types.kt`

```kotlin
package dev.nova.tv.finder.servers

/** Every admitted candidate leaves through exactly one Outcome. */
enum class Outcome {
    ACCEPT_SITE, ACCEPT_ADDON, MOVE,
    STATIC_ASSET, DUPLICATE_HOST, NOT_A_SITE, BAD_PATH,
    DEAD_DNS, DEAD_TCP, DEAD_HTTP, PARKED, RESELLER,
    NO_EMBEDS, NOT_JSON, NOT_SEARCHABLE, THIN_CATALOGUE,
    MANIFEST_MISSING, MANIFEST_PARSE, MANIFEST_NO_CATALOG, MANIFEST_NO_STREAM,
    ENDPOINT_EMPTY, BLOCKED, BUDGET, UNRECORDED;

    val accepted get() = this == ACCEPT_SITE || this == ACCEPT_ADDON
}

enum class Nature { SITE, ADDON }

/** `base` is the prior accept rate; it orders the frontier, never the verdict. */
enum class Source(val base: Double) {
    SITELINKS(0.55), SIMILAR(0.24), ADDON_GRAPH(0.34),
    GITHUB(0.10), REDDIT(0.12), CDX_RECENT(0.09), STEM_TLD(0.06), LISTICLE(0.05);

    val expansion get() = this == SITELINKS || this == SIMILAR || this == ADDON_GRAPH
}

data class Candidate(
    val url: String,
    val source: Source,
    val parent: String? = null,
    var agreement: Int = 1
) {
    val priority: Double get() = source.base * (1.0 + agreement * 0.5)
}

data class SiteRecord(
    val host: String,
    val score: Double,
    val catalogue: Int,
    val embeds: Int,
    val searchable: Boolean,
    val source: Source,
    val at: Long = System.currentTimeMillis()
) {
    /** Catalogues drift; a two-strike recheck drops the record. */
    var strikes: Int = 0
}

data class AddonRecord(
    val host: String,
    val manifestUrl: String,
    val score: Double,
    val catalogue: Int,
    val streams: Int,
    val source: Source,
    val at: Long = System.currentTimeMillis()
) {
    var strikes: Int = 0
}

sealed class Verdict {
    data class Reject(val outcome: Outcome, val detail: String = "") : Verdict()
    data class Move(val to: String) : Verdict()
    data class PassSite(val record: SiteRecord) : Verdict()
    data class PassAddon(val record: AddonRecord) : Verdict()
}
```

### `app/src/main/java/dev/nova/tv/finder/servers/Verifier.kt`

```kotlin
package dev.nova.tv.finder.servers

import dev.nova.tv.finder.website.PackerUnpacker
import dev.nova.tv.player.HostHealth
import org.json.JSONObject

/**
 * Two natures, one verdict. A website and a Stremio addon are different
 * objects and must not be judged by the same addon-shaped test.
 */
class Verifier(private val blocklist: Set<String>) {

    private val embedHosts = listOf(
        "vidstream", "vidcloud", "filemoon", "mp4upload", "streamtape", "dood", "dooood",
        "vidsrc", "embedsito", "rabbitstream", "mixdrop", "upcloud", "streamwish", "streamhub",
        "luluvdo", "abyss", "filelions", "vidhide", "vidguard", "megaup", "uqload", "veev",
        "voe", "wolfstream", "streamlare", "asianembed", "platinumvip", "mcloud", "streamsb",
        "gdriveplayer", "vidsrc.to", "vidsrc.xyz", "superembed", "2embed", "multiembed"
    )
    private val embedMark = Regex("""<iframe|<video|\.m3u8|data-embed|class="[^"]*player""")
    private val slug = Regex("""href="[^"]*/(?:watch|movie|movies|series|serie|tv|anime|film|filme|episode|ep|show|assistir|ver|pelicula|dorama)/([a-z0-9-]{3,})""")
    private val searchForm = Regex("""<input[^>]+(type="search"|name="[qs]"|name="query")""")
    private val searchLink = Regex("""href="[^"]*(/search|\?s=|\?q=|/buscar|/recherche)""")
    private val parked = listOf(
        "sedoparking", "parkingcrew", "bodis.com", "dan.com", "hugedomains",
        "afternic", "domain is for sale", "buy this domain", "this domain is parked",
        "namecheap parking", "godaddy.com/domainsearch"
    )
    private val resellers = listOf("sedo.com", "dan.com", "afternic.com", "hugedomains.com", "bodis.com", "namecheap.com")

    suspend fun verify(c: Candidate): Verdict {
        val start = hostOf(c.url) ?: return Verdict.Reject(Outcome.NOT_A_SITE)
        if (start in blocklist) return Verdict.Reject(Outcome.BLOCKED)

        // Session reputation: a host whose playback/probes keep failing is
        // not re-verified until its (decaying) score recovers. Saves the
        // probe budget for hosts that might actually serve.
        if (HostHealth.score(c.url) <= HostHealth.KNOWN_BAD_SCORE) {
            return Verdict.Reject(Outcome.UNRECORDED, "known-bad host")
        }

        if (!tcpAlive(start)) return Verdict.Reject(Outcome.DEAD_TCP)

        // Root fetch, redirects walked by hand so a move is detectable.
        var host = start
        var page: Fetch? = null
        for (hop in 0 until 3) {
            val r = Net.get("https://$host/", cap = 220_000)
                ?: return Verdict.Reject(Outcome.DEAD_HTTP, "unreachable")

            if (r.status in 300..399) {
                val raw = r.location ?: return Verdict.Reject(Outcome.DEAD_HTTP, "redirect:${r.status}")
                val to = hostOf(absolute(raw, host)) ?: return Verdict.Reject(Outcome.DEAD_HTTP, "redirect-host")
                val reg = registrable(to)
                if (reg != null && resellers.any { reg == it || reg.endsWith(".$it") }) {
                    return Verdict.Reject(Outcome.RESELLER, reg)
                }
                if (registrable(to) != registrable(host)) return Verdict.Move("https://$to/")
                host = to
                continue
            }
            if (r.status == 403 || r.status == 429) return Verdict.Reject(Outcome.BLOCKED, "http-${r.status}")
            if (r.status >= 400) return Verdict.Reject(Outcome.DEAD_HTTP, "http-${r.status}")
            page = r
            break
        }

        val fetch = page ?: return Verdict.Reject(Outcome.DEAD_HTTP, "hops")
        val body = fetch.body
        val low = body.lowercase()
        if (parked.any { low.contains(it) }) return Verdict.Reject(Outcome.PARKED)

        // A root that serves a manifest is an addon, not a website.
        if (low.trimStart().startsWith("{") && low.contains("\"resources\"")) {
            return addon(host, "https://$host/manifest.json", c.source)
        }
        if (low.contains("\"resources\"") && low.contains("manifest.json")) {
            val m = addon(host, "https://$host/manifest.json", c.source)
            if (m is Verdict.PassAddon) return m
        }

        if ("json" in fetch.type) return Verdict.Reject(Outcome.NOT_JSON, "root")

        site(host, body, c.source)?.let { return it }
        return Verdict.Reject(Outcome.NO_EMBEDS)
    }

    private suspend fun site(host: String, index: String, source: Source): Verdict? {
        val low = index.lowercase()
        if (!embedMark.containsMatchIn(low)) return null

        val embeds = embedHosts.count { low.contains(it) }
        val page1 = slug.findAll(low).map { it.groupValues[1] }.toSet()
        val page2 = Net.get("https://$host/browse?page=2", 150_000)
            ?.body?.lowercase()
            ?.let { b -> slug.findAll(b).map { it.groupValues[1] }.toSet() }
            ?: emptySet()

        val catalogue = (page1 + page2).size
        if (catalogue < 40) return Verdict.Reject(Outcome.THIN_CATALOGUE, "n=$catalogue")
        if (page2.isNotEmpty() && catalogue < page1.size * 2) {
            return Verdict.Reject(Outcome.THIN_CATALOGUE, "shallow")
        }

        val searchable = searchForm.containsMatchIn(low) || searchLink.containsMatchIn(low)
        if (!searchable && catalogue < 150) return Verdict.Reject(Outcome.NOT_SEARCHABLE)

        val score = (catalogue / 100.0).coerceAtMost(12.0) + embeds * 1.5 + if (searchable) 4.0 else 0.0
        if (score < 6.0) return Verdict.Reject(Outcome.THIN_CATALOGUE, "score=$score")

        return Verdict.PassSite(SiteRecord(host, score, catalogue, embeds, searchable, source))
    }

    private suspend fun addon(host: String, manifestUrl: String, source: Source): Verdict {
        val r = Net.get(manifestUrl, 120_000) ?: return Verdict.Reject(Outcome.DEAD_HTTP, "manifest")
        if (r.status == 404) return Verdict.Reject(Outcome.MANIFEST_MISSING)
        if (r.status >= 400) return Verdict.Reject(Outcome.DEAD_HTTP, "manifest:${r.status}")
        if (r.body.trimStart().startsWith("<")) return Verdict.Reject(Outcome.MANIFEST_PARSE, "html")

        val json = try { JSONObject(r.body) } catch (e: Exception) {
            return Verdict.Reject(Outcome.MANIFEST_PARSE, r.body.take(1))
        }
        val res = json.optJSONArray("resources") ?: return Verdict.Reject(Outcome.MANIFEST_PARSE, "no-resources")
        val flat = res.toString()
        if (!flat.contains("catalog")) return Verdict.Reject(Outcome.MANIFEST_NO_CATALOG)
        if (!flat.contains("stream")) return Verdict.Reject(Outcome.MANIFEST_NO_STREAM)

        val catalogs = json.optJSONArray("catalogs") ?: return Verdict.Reject(Outcome.MANIFEST_NO_CATALOG)
        val first = catalogs.optJSONObject(0) ?: return Verdict.Reject(Outcome.MANIFEST_NO_CATALOG)
        val type = first.optString("type", "movie")
        val id = first.optString("id").ifBlank { return Verdict.Reject(Outcome.MANIFEST_NO_CATALOG) }

        // Catalogue must actually list things, and page.
        val base = "https://$host/catalog/$type/$id.json"
        val p1 = Net.get(base, 200_000) ?: return Verdict.Reject(Outcome.DEAD_HTTP, "catalog")
        if (p1.status >= 400) return Verdict.Reject(Outcome.ENDPOINT_EMPTY, "catalog:${p1.status}")
        val metas1 = ids(p1.body)
        if (metas1.isEmpty()) return Verdict.Reject(Outcome.ENDPOINT_EMPTY, "catalog-empty")
        val p2 = Net.get("$base?skip=${metas1.size}", 200_000)
        val listed = metas1.size + (p2?.let { ids(it.body).size } ?: 0)
        if (listed < 40) return Verdict.Reject(Outcome.THIN_CATALOGUE, "n=$listed")

        // And the first item must yield a stream.
        val stream = Net.get("https://$host/stream/$type/${metas1.first()}.json", 200_000)
            ?: return Verdict.Reject(Outcome.ENDPOINT_EMPTY, "stream")
        if (stream.status >= 400) return Verdict.Reject(Outcome.ENDPOINT_EMPTY, "stream:${stream.status}")
        val streams = Regex(""""url"\s*:""").findAll(stream.body).count()
        if (streams == 0) return Verdict.Reject(Outcome.ENDPOINT_EMPTY, "no-streams")

        val score = (listed / 100.0).coerceAtMost(20.0) + streams * 2.0 + 6.0
        return Verdict.PassAddon(AddonRecord(host, manifestUrl, score, listed, streams, source))
    }

    private fun ids(body: String) =
        Regex(""""id"\s*:\s*"([^"]{4,})"""").findAll(body).map { it.groupValues[1] }.toList()

    /** A Location header may be relative; the verifier needs an absolute host. */
    private fun absolute(location: String, host: String): String = when {
        location.startsWith("http://") || location.startsWith("https://") -> location
        location.startsWith("/") -> "https://$host$location"
        else -> "https://$host/$location"
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/website/HosterExtractors.kt`

```kotlin
package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A direct stream pulled out of a known embed hoster's page, with the Referer its CDN wants. */
data class HosterStream(val url: String, val referer: String, val host: String)

/**
 * Per-host extractors for the embed hosts website servers iframe in
 * (FileMoon/Byse, StreamWish, VidHide, Voe, Mp4Upload, Vidmoly, ok.ru).
 *
 * Each host is a small failsafe chain of its own — e.g. FileMoon tries the
 * Byse playback API (proof-of-work + AES-GCM payload) first and falls back to
 * the classic p.a.c.k.e.r-packed player page. Every stage returns empty on
 * mismatch instead of throwing, so [extract] can layer hosts under the
 * caller's other stages without one bad page sinking the rest.
 *
 * Techniques follow the public behavior of these players as implemented by
 * the MIT-licensed OpenStream (Android), MoonGetter (Kotlin) and streamvid
 * (Python) projects; the code here is written against Nova's own HttpClient.
 */
class HosterExtractors(
    private val http: HttpClient,
    /** Extra domain-substring -> host-kind aliases from the remote bundle. */
    private val bundleKinds: () -> Map<String, String> = { emptyMap() }
) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Tier-1 handshake protocols (Doodstream, Abyss, RPMStream, Fireload, \u2026). */
    private val protocols = HostProtocols(http)

    private val client by lazy {
        http.okHttp.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()
    }

    private enum class Host(val label: String, val domains: List<String>) {
        FILEMOON(
            "Filemoon", listOf(
                "filemoon", "moonplayer", "byse", "bysedikamoum", "n1mwq", "fmoonembed",
                "kerapoxy", "bf0skv", "moflix", "cinegrab"
            )
        ),
        STREAMWISH(
            "StreamWish", listOf(
                "streamwish", "wishembed", "swdyu", "wishfast", "sfastwish", "strwish", "playerwish",
                "hlswish", "awish", "dwish", "embedwish", "mwish", "flaswish", "obeywish", "cdnwish",
                "asnwish", "jodwish", "streamhg", "dhcplay", "hglink"
            )
        ),
        VIDHIDE(
            "VidHide", listOf(
                "vidhide", "filelions", "alions", "dlions", "mlions", "vidhidepro", "vidhidevip",
                "vidhidefast", "ryderjet", "smoothpre", "movearnpre", "dinisglows", "mivalyo", "dintezuvio"
            )
        ),
        VOE(
            "Voe", listOf(
                "voe.sx", "voe-", "voeun", "voeunblock", "tubelessceliolymph", "maxfinishseveral",
                "crystaltreatmenteast", "graceaddresscommunity", "christopheruntilpoint",
                "launchreliantcleaverriver", "jennifercertaindevelopment"
            )
        ),
        MP4UPLOAD("Mp4Upload", listOf("mp4upload")),
        VIDMOLY("Vidmoly", listOf("vidmoly")),
        OKRU("ok.ru", listOf("ok.ru", "odnoklassniki")),
        DOODSTREAM("Doodstream", listOf("doodstream", "dood.")),
        STREAMTAPE("Streamtape", listOf("streamtape")),
        ABYSS("Abyss", listOf("abyss")),
        RPMSTREAM("RPMStream", listOf("rpmstream")),
        FIRELOAD("Fireload", listOf("fireload")),
        HEXLOAD("Hexload", listOf("hexload")),
        MIXDROP("Mixdrop", listOf("mixdrop")),
        UQLOAD("Uqload", listOf("uqload")),
        SAVEFILES("Savefiles", listOf("savefiles")),
        LULUSTREAM("Lulustream", listOf("lulustream")),
        VIMEOS("Vimeos", listOf("vimeos")),
        SENVID("Senvid", listOf("senvid"));

        fun matches(host: String): Boolean = domains.any { host.contains(it) }
    }

    /** True when [url] is on a host this class knows how to extract. */
    fun supports(url: String): Boolean = hostOf(url) != null

    private fun hostOf(url: String): Host? {
        val host = runCatching { URL(url).host.lowercase() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        Host.entries.firstOrNull { it.matches(host) }?.let { return it }
        // Remote-bundle domain aliases: embed mirrors drift constantly, and
        // the bundle (extractor-bundle.json) can name a new mirror without
        // an app release.
        for ((domain, kind) in bundleKinds()) {
            if (domain.isNotEmpty() && host.contains(domain.lowercase())) {
                runCatching { Host.valueOf(kind.uppercase()) }.getOrNull()?.let { return it }
            }
        }
        return null
    }

    /**
     * Direct streams from a hoster embed URL. Never throws: a host that stops
     * matching simply contributes nothing and the caller's next stage runs.
     */
    suspend fun extract(url: String, referer: String? = null): List<HosterStream> {
        val host = hostOf(url) ?: return emptyList()
        return runCatching {
            when (host) {
                Host.FILEMOON -> filemoon(url, referer)
                Host.STREAMWISH, Host.VIDHIDE -> packedPlayer(url, referer, host)
                Host.VOE -> voe(url, referer)
                Host.MP4UPLOAD -> mp4upload(url, referer)
                Host.VIDMOLY -> vidmoly(url, referer)
                Host.OKRU -> okru(url)
                Host.DOODSTREAM -> protocols.doodstream(url)
                Host.STREAMTAPE -> protocols.streamtape(url)
                Host.ABYSS -> protocols.abyss(url)
                Host.RPMSTREAM -> protocols.rpmstream(url)
                Host.FIRELOAD -> protocols.fireload(url)
                Host.HEXLOAD -> protocols.hexload(url)
                Host.MIXDROP, Host.UQLOAD, Host.SAVEFILES,
                Host.LULUSTREAM, Host.VIMEOS, Host.SENVID -> protocols.packedPage(url, host.label)
            }
        }.onFailure { runCatching { android.util.Log.w("NovaFinder", "host extractor failed for $host", it) } }.getOrDefault(emptyList())
    }

    /**
     * Extraction from already-fetched HTML (no network): unpack packed scripts,
     * then read the player config the way each host writes it. This is the
     * stage that rescues pages whose config Nova's plain-HTML regex cannot see.
     */
    fun extractFromHtml(html: String, pageUrl: String): List<HosterStream> {
        val unpacked = PackerUnpacker.unpack(html)
        // Tier-3 string-array stage: decode obfuscator.io indexed lookups
        // statically, then unpack the result as well. Unchanged pages are
        // never re-scanned, so this costs nothing on plain HTML.
        val decoded = StringArrayDeobfuscator.decode(html)
        val texts = buildList {
            if (unpacked != html) add(unpacked)
            add(html)
            if (decoded != html) {
                add(decoded)
                val unpackedDecoded = PackerUnpacker.unpack(decoded)
                if (unpackedDecoded != decoded) add(unpackedDecoded)
            }
        }.distinct()
        val label = hostOf(pageUrl)?.label ?: "Web"
        val out = LinkedHashMap<String, HosterStream>()
        fun add(url: String?) {
            val resolved = url?.trim()?.takeIf { it.isNotEmpty() }?.let { resolve(it, pageUrl) } ?: return
            if (resolved in out || WebsiteRules.guardUrl(resolved) == null) return
            if (!MEDIA_HINT.containsMatchIn(resolved) && !resolved.contains(".m3u8")) return
            out[resolved] = HosterStream(resolved, pageUrl, label)
        }
        for (text in texts) {
            // StreamWish / VidHide: `links: {"hls4": ..., "hls2": ..., "hls3": ...}`
            val links = Regex(""""(hls\d)"\s*:\s*"([^"]+)"""").findAll(text)
                .associate { it.groupValues[1] to it.groupValues[2] }
            listOf("hls4", "hls2", "hls3").forEach { add(links[it]) }
            // FileMoon classic / Vidmoly: jwplayer `file: "...m3u8"`
            Regex("""file\s*:\s*"([^"]+\.m3u8[^"]*)"""").find(text)?.let { add(it.groupValues[1]) }
            // Mp4Upload: `player.src({src: "...mp4"})`
            Regex("""src\s*:\s*"(https?://[^"]+\.(?:mp4|m3u8)[^"]*)"""").find(text)?.let { add(it.groupValues[1]) }
            // Voe: `'hls': '<url or base64>'`
            Regex("""['"]hls['"]\s*:\s*['"]([^'"]+)['"]""").find(text)?.let { m ->
                val v = m.groupValues[1]
                add(if (v.startsWith("http")) v else decodeBase64(v))
            }
            // ok.ru: `data-options` JSON
            add(parseOkRu(text)?.first)
            // Tier-1 packed-host page shapes: Streamtape robotlink, Abyss
            // `datas` blob, Mixdrop `wurl`, Uqload/Savefiles sources.file,
            // Senvid <source>, Lulustream/Vimeos packed .m3u8.
            for (u in PackedHosts.all(text, pageUrl)) add(u)
        }
        // Universal: any remaining literal playlist in the (unpacked) text.
        val anyText = texts.first()
        for (m in Regex("""https?://[^\s"'<>]+?\.m3u8(?:\?[^\s"'<>]*)?""").findAll(anyText)) add(m.value)
        return out.values.take(6).toList()
    }

    // -- FileMoon / Byse ------------------------------------------------------

    private suspend fun filemoon(url: String, referer: String?): List<HosterStream> {
        val first = runCatching { fetchText(url, referer) }.getOrNull()
        // Failsafe 1: Byse playback API (modern FileMoon player shell).
        if (first != null && isByse(first)) {
            byseApi(url)?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        // Failsafe 2: classic packed player page, following <=2 inner iframes.
        var pageUrl = url
        var html = first
        repeat(3) {
            if (html == null) html = runCatching { fetchText(pageUrl, referer) }.getOrNull() ?: return emptyList()
            val streams = extractFromHtml(html, pageUrl)
            if (streams.isNotEmpty()) return streams
            if (isByse(html)) byseApi(pageUrl)?.takeIf { it.isNotEmpty() }?.let { return it }
            val inner = iframeSrc(html, pageUrl) ?: return emptyList()
            referer?.let { } // (referer chain kept simple: each hop refers to its parent below)
            html = runCatching { fetchText(inner, pageUrl) }.getOrNull() ?: return emptyList()
            pageUrl = inner
        }
        return emptyList()
    }

    private fun isByse(html: String): Boolean =
        html.contains("Byse Frontend", ignoreCase = true) && html.contains("id=\"root\"")

    /**
     * Byse protocol: POST captcha -> solve proof-of-work -> verify -> playback
     * (AES-GCM payload). Mirrors MoonGetter's Filemoon module (MIT).
     */
    private suspend fun byseApi(embedUrl: String): List<HosterStream>? {
        val parsed = runCatching { URL(embedUrl) }.getOrNull() ?: return null
        val code = parsed.path.trim('/').substringAfterLast('/').substringBefore('?')
            .substringBefore('#').takeIf { it.isNotEmpty() } ?: return null
        val endpoint = "${parsed.protocol}://${parsed.authority}/api/videos/$code/embed"

        val challenge = postJson("$endpoint/captcha", "{}", embedUrl, null)
        val nonce = challenge.str("pow_nonce") ?: return null
        val difficulty = challenge.int("pow_difficulty") ?: return null
        val powToken = challenge.str("pow_token") ?: return null
        val solution = withTimeoutOrNull(BYSE_POW_TIMEOUT_MS) { ByseProofOfWork.solve(nonce, difficulty) } ?: return null

        val verification = postJson(
            "$endpoint/captcha/verify",
            """{"pow_token":${jsonString(powToken)},"solution":${jsonString(solution)}}""",
            embedUrl, null
        )
        if (verification.str("status") != "ok") return null
        val token = verification.str("token")?.takeIf { it.isNotEmpty() } ?: return null

        val playbackResponse = postJson(
            "$endpoint/playback",
            """{"fingerprint":{"token":"","viewer_id":"","device_id":""}}""",
            embedUrl, token
        )
        val playback = playbackResponse.obj("playback") ?: return null
        val decoded = BysePlayback.decode(json, playback) ?: return null
        val sources = decoded["sources"] as? JsonArray ?: return null
        val streams = sources.mapNotNull { element ->
            val source = element as? JsonObject ?: return@mapNotNull null
            val mediaUrl = source.str("url")?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            HosterStream(mediaUrl, embedUrl, Host.FILEMOON.label)
        }
        return streams.ifEmpty { null }
    }

    // -- StreamWish / VidHide ---------------------------------------------------

    /** Packed jwplayer setup whose `links` object lists hls4/hls2/hls3 playlists. */
    private suspend fun packedPlayer(url: String, referer: String?, host: Host): List<HosterStream> {
        val embed = url.replace("/f/", "/e/").replace("/d/", "/e/")
        val html = try {
            fetchText(embed, referer)
        } catch (e: Exception) {
            if (embed != url) fetchText(url, referer) else throw e
        }
        // Some StreamWish-family mirrors are actually Byse shells now.
        if (isByse(html)) byseApi(embed)?.takeIf { it.isNotEmpty() }?.let { return it }
        return extractFromHtml(html, embed)
    }

    // -- Voe --------------------------------------------------------------------

    private suspend fun voe(url: String, referer: String?): List<HosterStream> {
        var pageUrl = url
        var html = fetchText(url, referer)
        Regex("""window\.location\.href\s*=\s*'(https?://[^']+)'""").find(html)?.let { m ->
            pageUrl = m.groupValues[1]
            html = runCatching { fetchText(pageUrl, url) }.getOrDefault(html)
        }
        val streams = extractFromHtml(html, pageUrl)
        if (streams.isNotEmpty()) return streams
        val source = Regex(
            """<script type="application/json">\s*\[?"?(.*?)"?\s*</script>""",
            RegexOption.DOT_MATCHES_ALL
        ).find(html)?.let { voeDecode(it.groupValues[1]) } ?: return emptyList()
        val resolved = resolve(source, pageUrl)
        return if (WebsiteRules.guardUrl(resolved) != null) {
            listOf(HosterStream(resolved, pageUrl, Host.VOE.label))
        } else emptyList()
    }

    /** Voe's newer config: rot13, junk markers, base64, char shift -3, reverse, base64, JSON. */
    private fun voeDecode(encoded: String): String? = runCatching {
        val rot13 = encoded.map { c ->
            when (c) {
                in 'a'..'z' -> 'a' + (c - 'a' + 13) % 26
                in 'A'..'Z' -> 'A' + (c - 'A' + 13) % 26
                else -> c
            }
        }.joinToString("")
        val cleaned = VOE_JUNK.fold(rot13) { text, junk -> text.replace(junk, "") }
        val step1 = decodeBase64(cleaned) ?: return null
        val shifted = step1.map { (it.code - 3).toChar() }.joinToString("").reversed()
        val configText = decodeBase64(shifted) ?: return null
        val config = json.parseToJsonElement(configText) as? JsonObject ?: return null
        config.str("source") ?: config.str("direct_access_url")
    }.getOrNull()

    // -- Mp4Upload / Vidmoly ------------------------------------------------------

    private suspend fun mp4upload(url: String, referer: String?): List<HosterStream> {
        val id = Regex("""(?:embed-)?([a-z0-9]{12})""").findAll(url.substringAfterLast('/'))
            .lastOrNull()?.groupValues?.get(1)
        val origin = runCatching { URL(url) }.getOrNull()?.let { "${it.protocol}://${it.authority}" }
        val embed = if (id != null && origin != null) "$origin/embed-$id.html" else url
        val html = fetchText(embed, referer ?: "https://www.mp4upload.com/")
        return extractFromHtml(html, embed)
    }

    private suspend fun vidmoly(url: String, referer: String?): List<HosterStream> {
        val embed = url.replace("/w/", "/embed-").let {
            if ("/embed-" in it && !it.substringBefore('?').endsWith(".html")) "$it.html" else it
        }
        val html = fetchText(embed, referer ?: "https://vidmoly.to/")
        return extractFromHtml(html, embed)
    }

    // -- ok.ru --------------------------------------------------------------------

    private suspend fun okru(url: String): List<HosterStream> {
        val id = Regex("""/video(?:embed)?/(\d+)""").find(url)?.groupValues?.get(1) ?: return emptyList()
        val embed = "https://ok.ru/videoembed/$id"
        val html = fetchText(embed, "https://ok.ru/")
        val (media, _) = parseOkRu(html) ?: return emptyList()
        return listOf(HosterStream(media, "https://ok.ru/", Host.OKRU.label))
    }

    /** data-options JSON -> (best media URL, isHls). HLS manifest wins, else best MP4 rendition. */
    private fun parseOkRu(html: String): Pair<String, Boolean>? = runCatching {
        val optionsText = Regex("""data-options="([^"]+)"""").find(html)?.groupValues?.get(1) ?: return null
        val options = json.parseToJsonElement(unescapeHtml(optionsText)) as? JsonObject ?: return null
        val metadata: JsonObject = when (val raw = (options["flashvars"] as? JsonObject)?.get("metadata")) {
            is JsonObject -> raw
            is JsonPrimitive -> raw.contentOrNull?.let { json.parseToJsonElement(it) as? JsonObject }
                ?: return null
            else -> return null
        }
        metadata.str("hlsManifestUrl")?.takeIf { it.startsWith("http") }?.let { return it to true }
        val best = (metadata["videos"] as? JsonArray).orEmpty()
            .mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val name = obj.str("name") ?: return@mapNotNull null
                val videoUrl = obj.str("url")?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
                name to videoUrl
            }
            .maxByOrNull { (name, _) -> OKRU_QUALITIES.indexOf(name) } ?: return null
        best.second to false
    }.getOrNull()

    // -- plumbing -------------------------------------------------------------------

    private suspend fun fetchText(url: String, referer: String?): String {
        WebsiteRules.guardUrl(url) ?: throw IllegalArgumentException("Blocked URL")
        val headers = buildMap {
            put("User-Agent", WebsiteRules.BROWSER_UA)
            put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            put("Accept-Language", "en-US,en;q=0.5")
            referer?.let { put("Referer", it) }
        }
        return http.get(url, headers = headers, attempts = 1, limitBytes = WebsiteRules.MAX_BYTES)
    }

    /** POST JSON for the Byse API. Same-origin by construction (endpoint derives from the embed URL). */
    private suspend fun postJson(url: String, body: String, embedUrl: String, token: String?): JsonObject =
        withContext(Dispatchers.IO) {
            WebsiteRules.guardUrl(url) ?: throw IllegalArgumentException("Blocked URL")
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", WebsiteRules.BROWSER_UA)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("Referer", embedUrl)
                .apply { if (!token.isNullOrEmpty()) header("X-Captcha-Token", token) }
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                val text = response.body?.let { body ->
                    val source = body.source()
                    source.request(1_000_001L)
                    val size = minOf(source.buffer.size, 1_000_000L)
                    source.buffer.readUtf8(size)
                }.orEmpty()
                if (!response.isSuccessful) {
                    throw HttpClient.HttpFailure("HTTP ${response.code} for $url", response.code)
                }
                (json.parseToJsonElement(text) as? JsonObject)
                    ?: throw HttpClient.HttpFailure("Non-JSON response from $url")
            }
        }

    private fun iframeSrc(html: String, base: String): String? {
        val raw = Regex("""<iframe\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() } ?: return null
        return resolve(raw, base).takeIf { WebsiteRules.guardUrl(it) != null }
    }

    private fun resolve(file: String, pageUrl: String): String = runCatching {
        URL(URL(pageUrl), file).toString()
    }.getOrDefault(file)

    private fun decodeBase64(value: String): String? = runCatching {
        val decoder = try {
            Base64.getMimeDecoder()
        } catch (e: Exception) {
            Base64.getDecoder()
        }
        String(decoder.decode(value), Charsets.UTF_8)
    }.getOrNull()

    private fun unescapeHtml(value: String): String = value
        .replace("&quot;", "\"").replace("&#34;", "\"").replace("&apos;", "'")
        .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun jsonString(value: String): String = buildString {
        append('"')
        for (c in value) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n")
            '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }

    private companion object {
        const val BYSE_POW_TIMEOUT_MS = 15_000L
        val MEDIA_HINT = Regex("""\.(?:m3u8|mp4|mpd|webm)(?:\?|#|$)""", RegexOption.IGNORE_CASE)
        val OKRU_QUALITIES = listOf("mobile", "lowest", "low", "sd", "hd", "full")
        val VOE_JUNK = listOf("@$", "^^", "~@", "%?", "*~", "!!", "#&")
    }
}

/**
 * Decodes the authenticated AES-GCM playback payload from the Byse API.
 *
 * Key derivation follows the inspected Byse player bundle (as in MoonGetter's
 * BysePlayback / streamvid's decryptor, both MIT): `key_parts` are base64url
 * fragments that must be reordered by the payload `version` before joining.
 * Several orderings/derivations are tried; the first that authenticates wins.
 */
private object BysePlayback {

    fun decode(json: Json, payload: JsonObject): JsonObject? {
        val algorithm = payload.str("algorithm") ?: return null
        if (algorithm !in listOf("AES-GCM", "AES-256-GCM")) return null
        val parts = (payload["key_parts"] as? JsonArray)?.mapNotNull { element ->
            (element as? JsonPrimitive)?.contentOrNull
        }.orEmpty()
        if (parts.isEmpty() || parts.size > 64) return null
        val version = payload.str("version")?.toIntOrNull()
        val keys = keyCandidates(parts, version)
        val ivPairs = listOf("iv" to "payload", "iv2" to "payload2")
            .mapNotNull { (ivKey, payloadKey) ->
                val iv = payload.str(ivKey)?.let { decodeB64Url(it) } ?: return@mapNotNull null
                val cipherText = payload.str(payloadKey)?.let { decodeB64Url(it) } ?: return@mapNotNull null
                if (iv.size != 12 || cipherText.size !in 16..1_048_576) null else iv to cipherText
            }
        for ((iv, cipherText) in ivPairs) {
            for (key in keys) {
                val clear = decrypt(key, iv, cipherText) ?: continue
                val text = runCatching { clear.toString(Charsets.UTF_8) }.getOrNull() ?: continue
                val decoded = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                if (decoded != null) return decoded
            }
        }
        return null
    }

    private fun keyCandidates(parts: List<String>, version: Int?): List<ByteArray> {
        val orderings = mutableListOf<List<Int>>()
        // Player bundle order: [version, 31-version] (1-based) for versions 1..20.
        if (version != null && version in 1..20 && version <= parts.size && 31 - version <= parts.size) {
            orderings += listOf(version - 1, 30 - version)
        }
        // Generalized version permutation (streamvid's Ea() reconstruction).
        if (version != null && version in 1..20) {
            orderings += eaOrder(version, parts.size)
        }
        orderings += parts.indices.toList()

        val keys = mutableListOf<ByteArray>()
        fun offer(bytes: ByteArray) {
            if (bytes.size in listOf(16, 24, 32) && keys.none { it.contentEquals(bytes) }) keys += bytes
        }
        for (ordering in orderings) {
            val decoded = ordering.mapNotNull { index -> parts.getOrNull(index)?.let { decodeB64Url(it) } }
            if (decoded.isEmpty()) continue
            val joined = decoded.fold(byteArrayOf()) { acc, part -> acc + part }
            offer(joined)
            if (joined.size >= 32) offer(joined.copyOfRange(0, 32))
            if (decoded.size >= 2 && decoded[0].size == 16 && decoded[1].size == 16) {
                offer(decoded[0] + decoded[1])
            }
            if (joined.size == 32) offer(joined)
            offer(MessageDigest.getInstance("SHA-256").digest(joined))
        }
        return keys
    }

    /** streamvid Ea(version, length): alternating sequence outward from version and 31-version. */
    private fun eaOrder(version: Int, length: Int): List<Int> {
        val lo = version
        val hi = 31 - version
        val order = mutableListOf(lo, hi)
        var i = 1
        while (order.size < length && i <= length * 2) {
            val a = lo + i
            val b = hi - i
            if (a in 1..length && a !in order) order += a
            if (b in 1..length && b !in order) order += b
            i++
        }
        for (k in 1..length) if (k !in order) order += k
        return order.take(length).map { it - 1 }
    }

    private fun decrypt(key: ByteArray, iv: ByteArray, cipherText: ByteArray): ByteArray? = runCatching {
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            doFinal(cipherText)
        }
    }.getOrNull()

    private fun decodeB64Url(value: String): ByteArray? = runCatching {
        val normalized = value.trim().replace('-', '+').replace('_', '/')
        val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
        Base64.getDecoder().decode(padded)
    }.getOrNull()
}

/**
 * Proof-of-work solver for the Byse captcha (custom hash, despite the API's
 * SHA-256 label). Algorithm ported from MoonGetter's ByseProofOfWork (MIT):
 * find the smallest candidate whose hash of "$nonce:$candidate" has at least
 * [difficulty] leading zero bits.
 */
private object ByseProofOfWork {

    suspend fun solve(nonce: String, difficulty: Int, maxAttempts: Int = 1_000_000): String? {
        require(nonce.length in 1..256 && nonce.all { it.code in 0..127 })
        require(difficulty in 0..24 && maxAttempts > 0)
        repeat(maxAttempts) { candidate ->
            if (candidate % 1024 == 0) yield()
            if (leadingZeros(hash("$nonce:$candidate")) >= difficulty) return candidate.toString()
        }
        return null
    }

    private fun rotate(value: Int, bits: Int): Int = (value shl bits) or (value ushr (32 - bits))

    private fun mix(state: IntArray) {
        state[0] += state[1]
        state[3] = rotate(state[3] xor state[0], 16)
        state[2] += state[3]
        state[1] = rotate(state[1] xor state[2], 12)
        state[0] += state[1]
        state[3] = rotate(state[3] xor state[0], 8)
        state[2] += state[3]
        state[1] = rotate(state[1] xor state[2], 7)
    }

    private fun hash(input: String): IntArray {
        val state = intArrayOf(1779033703, 3144134277L.toInt(), 1013904242, 2773480762L.toInt())
        for (char in input) {
            state[0] += char.code and 255
            state[0] = rotate(state[0], 7)
            mix(state)
        }
        repeat(8) { mix(state) }
        val memory = IntArray(512) {
            mix(state)
            state[0] xor state[2]
        }
        repeat(2) {
            for (index in memory.indices) {
                val address = memory[index] and 511
                var value = rotate(memory[index] + memory[address], 13)
                value = value xor (memory[(index + 1) and 511] * 2654435761L.toInt())
                memory[index] = value
                state[0] = state[0] xor value
                mix(state)
            }
        }
        return IntArray(8) { index ->
            mix(state)
            var value = state[0]
            repeat(64) { offset ->
                val item = memory[index * 64 + offset]
                value = rotate(value + item, 5) xor (item * 2246822519L.toInt())
            }
            value xor state[2]
        }
    }

    private fun leadingZeros(hash: IntArray): Int {
        var total = 0
        for (word in hash) {
            total += word.countLeadingZeroBits()
            if (word != 0) break
        }
        return total
    }
}

// JSON access helpers used by the hoster parsers above.
private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
```

### `app/src/main/java/dev/nova/tv/finder/website/PackerUnpacker.kt`

```kotlin
package dev.nova.tv.finder.website

/**
 * Expands Dean Edwards' p.a.c.k.e.r scripts:
 * `eval(function(p,a,c,k,e,d){...}('payload',radix,count,'dict'.split('|'),0,{}))`.
 *
 * FileMoon / StreamWish / VidHide player pages ship their jwplayer setup packed
 * this way, so the media URL only exists as dictionary tokens until the packer
 * is reversed. The unpacking algorithm is the well-known public one (the same
 * approach as OpenStream's PackerUnpacker and MoonGetter's JsUnpacker, both MIT).
 *
 * Pure string work — no network — so it is unit-testable on the JVM.
 */
object PackerUnpacker {

    /** One packed block. The payload group is non-greedy so several blocks unpack independently. */
    private val PACKED = Regex(
        """\}\('(.*?)',\s*(\d+),\s*(\d+),\s*'(.*?)'\.split\('\|'\)""",
        RegexOption.DOT_MATCHES_ALL
    )

    private val PACKED_HEAD = Regex("""eval\(function\(p,a,c,k,e,[dr]\)""")

    private val WORD = Regex("""\b\w+\b""")

    /** True when [js] carries at least one p.a.c.k.e.r block. */
    fun hasPacked(js: String): Boolean = PACKED_HEAD.containsMatchIn(js) && PACKED.containsMatchIn(js)

    /**
     * All unpacked script text in [js], concatenated. Returns [js] unchanged
     * when nothing packed is found, so callers can compare to detect "no-op".
     */
    fun unpack(js: String): String {
        if (!hasPacked(js)) return js
        val out = StringBuilder(js.length)
        var rest = js
        var guard = 0
        while (guard++ < 8) {
            val match = PACKED.find(rest) ?: break
            val (payload, radixRaw, countRaw, wordsRaw) = match.destructured
            out.append(unpackBlock(payload, radixRaw.toIntOrNull() ?: 62, countRaw.toIntOrNull() ?: 0, wordsRaw))
            out.append('\n')
            rest = rest.substring(match.range.last + 1)
        }
        return if (out.isEmpty()) js else out.toString()
    }

    private fun unpackBlock(payload: String, radix: Int, count: Int, wordsRaw: String): String {
        if (radix !in 2..62 || count <= 0) return payload
        val words = wordsRaw.split('|')
        val dictionary = HashMap<String, String>(count)
        for (i in 0 until count) {
            val key = encode(i, radix)
            dictionary[key] = words.getOrNull(i)?.takeIf { it.isNotEmpty() } ?: key
        }
        return WORD.replace(payload.replace("\\'", "'")) { dictionary[it.value] ?: it.value }
    }

    /** Token for dictionary index [n] in base [radix]: 0-9, then a-z, then A-Z. */
    private fun encode(n: Int, radix: Int): String {
        val prefix = if (n < radix) "" else encode(n / radix, radix)
        val digit = n % radix
        val char = if (digit > 35) (digit + 29).toChar().toString() else digit.toString(36)
        return prefix + char
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/website/ProviderProtocols.kt`

```kotlin
package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.FormBody
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Extraction protocols that go beyond "find the playlist in the page":
 *
 *  - Tier 1 host handshakes (MoonGetter, MIT): Doodstream's /pass_md5 token
 *    handshake, Streamtape's robotlink split, Abyss's AES-CTR payload,
 *    RPMStream's hex AES-CBC API, Fireload's single-use ticket jump, and the
 *    packed-player hosts (Mixdrop/Uqload/Lulustream/Vimeos/Savefiles/Senvid/
 *    Hexload).
 *  - Tier 2 provider protocols (sussy-code/providers, MIT; Consumet's public
 *    VidCloud flow): VidCloud's encrypted getSources, VidPlay's RC4 id
 *    encoding + fuToken handshake, VidSrc.to's RC4 source list, and Miruro's
 *    base64+gzip pipe.
 *
 * Every function returns empty on mismatch and never throws: these run inside
 * [WebsiteFinder]'s failsafe chain, where the next stage is always entitled
 * to try. Key material that rotates upstream (VidCloud/VidPlay keys) is
 * fetched through [ExtractorBundle] URLs so it can be repointed without an
 * app release; built-in defaults apply when the bundle is unavailable.
 */

// -- small JSON helpers (file-local names; HosterExtractors has its own) ------

private fun JsonObject.prStr(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

private fun JsonObject.prInt(key: String): Int? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

private fun JsonObject.prLong(key: String): Long? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

private fun JsonObject.prObj(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.prArr(key: String): JsonArray? = this[key] as? JsonArray

private val protocolJson = Json { ignoreUnknownKeys = true; isLenient = true }

// -- shared URL helpers --------------------------------------------------------

private fun pUrlOrNull(url: String): URL? = runCatching { URL(url) }.getOrNull()

private fun pOriginOf(url: String): String =
    pUrlOrNull(url)?.let { "${it.protocol}://${it.authority}" } ?: url

private fun pLastSegment(url: String): String =
    pUrlOrNull(url)?.path?.trimEnd('/')?.substringAfterLast('/').orEmpty()

private fun pQueryParams(url: String): Map<String, String> {
    val raw = pUrlOrNull(url)?.query ?: return emptyMap()
    return raw.split('&').mapNotNull { pair ->
        val eq = pair.indexOf('=')
        if (eq < 0) null else runCatching {
            URLDecoder.decode(pair.substring(0, eq), "UTF-8") to
                URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
        }.getOrNull()
    }.toMap()
}

private fun pResolve(value: String, base: String): String =
    runCatching { URL(URL(base), value).toString() }.getOrDefault(value)

private fun pUnescapeHtml(value: String): String =
    value.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")

/** JS decodeURIComponent, run twice (VidSrc.to double-encodes its payload). */
private fun pJsDecodeTwice(value: String): String {
    fun once(s: String): String = runCatching {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(s)
    return once(once(value))
}

private fun pIsMediaUrl(value: String): Boolean =
    WebsiteRules.guardUrl(value) != null &&
        listOf(".m3u8", ".mp4", ".mpd", ".webm").any { value.contains(it, ignoreCase = true) }

// -- crypto --------------------------------------------------------------------

internal object ProtocolCrypto {

    /** RC4 stream cipher (symmetric: encrypts and decrypts). */
    fun rc4(key: ByteArray, data: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0..255) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val t = s[i]; s[i] = s[j]; s[j] = t
        }
        val out = ByteArray(data.size)
        var i = 0; j = 0
        for (n in data.indices) {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            val t = s[i]; s[i] = s[j]; s[j] = t
            out[n] = (data[n].toInt() xor s[(s[i] + s[j]) and 0xFF]).toByte()
        }
        return out
    }

    fun rc4Text(key: String, latin1Data: String): String =
        String(rc4(key.toByteArray(Charsets.UTF_8), latin1Data.toByteArray(Charsets.ISO_8859_1)), Charsets.ISO_8859_1)

    fun aesCbcDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray? = runCatching {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        cipher.doFinal(data)
    }.getOrNull()

    fun aesCtrDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray? = runCatching {
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        cipher.doFinal(data)
    }.getOrNull()

    /**
     * CryptoJS passphrase decryption (the VidCloud getSources format):
     * base64 "Salted__" payload, EVP_BytesToKey (MD5) key+IV derivation.
     * Falls back to a raw-key interpretation for non-salted payloads.
     */
    fun cryptoJsDecrypt(base64Cipher: String, passphrase: String): String? = runCatching {
        val cipherBytes = Base64.getDecoder().decode(base64Cipher.trim())
        val password = passphrase.trim().toByteArray(Charsets.UTF_8)
        val salted = cipherBytes.size > 16 &&
            String(cipherBytes, 0, 8, Charsets.US_ASCII) == "Salted__"
        val (key, iv, data) = if (salted) {
            val derived = evpBytesToKey(password, cipherBytes.copyOfRange(8, 16), 48)
            Triple(
                derived.copyOfRange(0, 32),
                derived.copyOfRange(32, 48),
                cipherBytes.copyOfRange(16, cipherBytes.size)
            )
        } else {
            Triple(ByteArray(32).also { password.copyInto(it) }, ByteArray(16), cipherBytes)
        }
        aesCbcDecrypt(key, iv, data)?.toString(Charsets.UTF_8)
    }.getOrNull()

    private fun evpBytesToKey(password: ByteArray, salt: ByteArray, total: Int): ByteArray {
        val out = ByteArray(total)
        var produced = 0
        var previous = ByteArray(0)
        val md = MessageDigest.getInstance("MD5")
        while (produced < total) {
            md.update(previous); md.update(password); md.update(salt)
            previous = md.digest()
            val n = minOf(previous.size, total - produced)
            previous.copyInto(out, produced, 0, n)
            produced += n
        }
        return out
    }

    fun md5Hex(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    fun hexToBytes(hex: String): ByteArray? = runCatching {
        if (hex.length % 2 != 0) null else ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[2 * i], 16) shl 4) + Character.digit(hex[2 * i + 1], 16)).toByte()
        }
    }.getOrNull()
}

// -- HTTP helpers ---------------------------------------------------------------

private suspend fun pGetText(
    http: HttpClient,
    url: String,
    referer: String? = null,
    extraHeaders: Map<String, String> = emptyMap(),
    limitBytes: Long = WebsiteRules.MAX_BYTES
): String {
    WebsiteRules.guardUrl(url) ?: throw IllegalArgumentException("Blocked URL")
    val headers = buildMap {
        put("User-Agent", WebsiteRules.BROWSER_UA)
        put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
        put("Accept-Language", "en-US,en;q=0.5")
        referer?.let { put("Referer", it) }
        putAll(extraHeaders)
    }
    return http.get(url, headers = headers, attempts = 1, limitBytes = limitBytes)
}

private fun pClient(http: HttpClient) =
    http.okHttp.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()

private fun pReadBodyLimited(call: okhttp3.Call, limit: Long = 1_500_000L): String =
    call.execute().use { response ->
        if (!response.isSuccessful) throw HttpClient.HttpFailure("HTTP ${response.code}", response.code)
        val source = response.body?.source()
        if (source == null) "" else {
            source.request(limit + 1)
            val size = minOf(source.buffer.size, limit)
            source.buffer.readUtf8(size)
        }
    }

// =============================================================================
// Tier 1 — packed-host page parsers (pure HTML in, URLs out)
// Patterns follow MoonGetter (MIT).
// =============================================================================

object PackedHosts {

    /** Mixdrop: after unpacking, `wurl="...mp4"` (protocol-relative). */
    fun mixdrop(html: String, pageUrl: String): List<String> {
        val text = PackerUnpacker.unpack(html)
        val found = Regex("""wurl\s*=\s*"?'?([^"';\s]+)""").find(text)?.groupValues?.get(1)
            ?: return emptyList()
        val url = if (found.startsWith("//")) "https:$found" else pResolve(found, pageUrl)
        return listOf(url).filter { pIsMediaUrl(it) }
    }

    /** Uqload / Savefiles: `sources:[{file:"http://...mp4"}]` after unpacking. */
    fun sourcesFile(html: String, pageUrl: String): List<String> {
        val text = PackerUnpacker.unpack(html)
        val block = Regex("""["']?sources["']?\s*:\s*\[([\s\S]*?)]""").find(text)?.groupValues?.get(1)
            ?: return emptyList()
        val files = Regex("""["']?file["']?\s*:\s*["']([^"']+)["']""").findAll(block)
            .map { it.groupValues[1] }.toList()
        val urls = files.ifEmpty {
            Regex("""["'](https?://[^"']+)["']""").findAll(block).map { it.groupValues[1] }.toList()
        }
        return urls.map { pResolve(pUnescapeHtml(it), pageUrl) }.filter { pIsMediaUrl(it) }.distinct()
    }

    /** Lulustream / Vimeos / Vihide-style: packed page yields a literal .m3u8. */
    fun packedM3u8(html: String): List<String> {
        val text = PackerUnpacker.unpack(html)
        return Regex("""https://[^\s"']+\.m3u8(?:\?[^\s"']*)?""").findAll(text)
            .map { it.value }.filter { pIsMediaUrl(it) }.distinct().take(3).toList()
    }

    /** Senvid: `<source src="...">`. */
    fun senvid(html: String, pageUrl: String): List<String> {
        val found = Regex("""<source\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1) ?: return emptyList()
        return listOf(pResolve(pUnescapeHtml(found), pageUrl)).filter { pIsMediaUrl(it) }
    }

    /**
     * Streamtape: the direct link is split across a hidden div (everything up
     * to `token=`) and the token a script writes into it.
     */
    fun streamtape(html: String): List<String> {
        val pre = Regex("""div id="robotlink" style="display:none;">(.*?token=)[^&]*""")
            .find(html)?.groupValues?.get(1) ?: return emptyList()
        val token = Regex("""document\.getElementById\('robotlink'\)\.innerHTML\s*=\s*.*?token=([\w-]+)""")
            .find(html)?.groupValues?.get(1) ?: return emptyList()
        val url = "https:" + pUnescapeHtml(pre) + token
        // Streamtape download links are extensionless token URLs (/dl/...?token=...),
        // so the extension-based media check would always reject them; the two
        // regexes above already constrain the shape, guardUrl still applies.
        return if (WebsiteRules.guardUrl(url) != null && url.contains("token=")) listOf(url) else emptyList()
    }

    /**
     * Abyss: the page carries a base64 JSON blob (`const datas = "..."`); when
     * its `media` is a ciphertext string it is AES-CTR encrypted with a key
     * derived as MD5("user_id:slug:md5_id") hex. Sources must validate as
     * .sssrr.org part files.
     */
    fun abyss(html: String, pageUrl: String): List<String> {
        val slug = pLastSegment(pageUrl)
        val payload = Regex("""\bconst\s+datas\s*=\s*["']([A-Za-z0-9+/=]+)["']""")
            .find(html)?.groupValues?.get(1)?.takeIf { it.length <= 262_144 } ?: return emptyList()
        val decoded = runCatching { Base64.getDecoder().decode(payload) }.getOrNull() ?: return emptyList()
        val root = runCatching {
            protocolJson.parseToJsonElement(String(decoded, Charsets.ISO_8859_1)) as? JsonObject
        }.getOrNull() ?: return emptyList()
        if (root.prStr("slug") != slug) return emptyList()

        val media = root["media"]
        val sourcesJson: JsonArray = when (media) {
            is JsonPrimitive -> {
                val cipherText = media.contentOrNull ?: return emptyList()
                val secret = "${root.prStr("user_id") ?: ""}:$slug:${root.prStr("md5_id") ?: ""}"
                val key = ProtocolCrypto.md5Hex(secret).toByteArray(Charsets.UTF_8) // 32 bytes
                if (key.size != 32) return emptyList()
                val plain = ProtocolCrypto.aesCtrDecrypt(
                    key, key.copyOfRange(0, 16),
                    cipherText.map { it.code.toByte() }.toByteArray()
                )?.toString(Charsets.UTF_8) ?: return emptyList()
                val parsed = runCatching { protocolJson.parseToJsonElement(plain) as? JsonObject }
                    .getOrNull() ?: return emptyList()
                parsed.prObj("mp4")?.prArr("sources") ?: return emptyList()
            }
            is JsonObject -> media.prObj("mp4")?.prArr("sources")
                ?: media.prArr("sources") ?: return emptyList()
            else -> return emptyList()
        }

        val pathRe = Regex("""[a-f0-9]/[a-f0-9]/[a-f0-9]/[a-f0-9]{29}\.[0-9]+\.[0-9]+""")
        val out = LinkedHashMap<String, String>()
        for (srcEl in sourcesJson) {
            val src = srcEl as? JsonObject ?: continue
            if (src.prStr("codec") == "h264" || src.prStr("codec") == null) {
                val base = src.prStr("url") ?: continue
                val path = src.prStr("path") ?: continue
                val size = src.prStr("size") ?: continue
                val partSize = src.prLong("partSize") ?: continue
                val sizeLong = size.toLongOrNull() ?: continue
                val baseUrl = pUrlOrNull(base) ?: continue
                if (!baseUrl.host.endsWith(".sssrr.org") || baseUrl.path != "/") continue
                if (!pathRe.containsMatchIn(path)) continue
                if (path.split('.').getOrNull(1) != size) continue
                if (partSize !in 65_536L..sizeLong) continue
                val label = src.prStr("label") ?: path
                val finalUrl = base.trimEnd('/') + "/" + path
                if (pIsMediaUrl(finalUrl) || finalUrl.startsWith("https://")) out[label] = finalUrl
            }
        }
        return out.values.distinct().toList()
    }

    /** Every pure-HTML packed-host parser, for the extract-from-HTML stage. */
    fun all(html: String, pageUrl: String): List<String> =
        (streamtape(html) + abyss(html, pageUrl) + mixdrop(html, pageUrl) +
            sourcesFile(html, pageUrl) + senvid(html, pageUrl) + packedM3u8(html)).distinct()
}

// =============================================================================
// Tier 1 — network handshakes (HTML fetch + token/API round-trips)
// =============================================================================

class HostProtocols(private val http: HttpClient) {

    /** Doodstream: GET the /pass_md5 endpoint, append random chars + expiry + token suffix. */
    suspend fun doodstream(embedUrl: String): List<HosterStream> = runCatching {
        val html = pGetText(http, embedUrl)
        val endpoint = Regex("""["'](/pass_md5/[^"']+)["']""").find(html)?.groupValues?.get(1)
            ?: return@runCatching emptyList()
        val suffix = Regex("""makePlay[\s\S]*?return[\s\S]*?["'](\?token=[^"']+)["']""")
            .find(html)?.groupValues?.get(1)?.replace("&amp;", "&") ?: return@runCatching emptyList()
        val secondsMode = Regex("""(?:Date\.now\(\)|getTime\(\))\s*/\s*1000""").containsMatchIn(html)
        val origin = pOriginOf(embedUrl)
        val base = pGetText(
            http, pResolve(endpoint, embedUrl), referer = embedUrl,
            extraHeaders = mapOf("Origin" to origin)
        ).trim()
        if (!base.startsWith("https://") || base.any { it.isWhitespace() }) return@runCatching emptyList()
        val random = (1..10).map { ALNUM.random() }.joinToString("")
        val expiry = if (secondsMode) System.currentTimeMillis() / 1000 else System.currentTimeMillis()
        listOf(HosterStream(base + random + suffix + expiry, embedUrl, "Doodstream"))
    }.getOrDefault(emptyList())

    /** Streamtape: fetch the watch page, then the robotlink split. */
    suspend fun streamtape(embedUrl: String): List<HosterStream> = runCatching {
        val html = pGetText(http, embedUrl)
        PackedHosts.streamtape(html).map { HosterStream(it, embedUrl, "Streamtape") }
    }.getOrDefault(emptyList())

    /** Abyss: fetch the embed page, then the datas-blob protocol. */
    suspend fun abyss(embedUrl: String): List<HosterStream> = runCatching {
        val html = pGetText(http, embedUrl)
        PackedHosts.abyss(html, embedUrl).map { HosterStream(it, embedUrl, "Abyss") }
    }.getOrDefault(emptyList())

    /** Mixdrop/Uqload/Lulustream/Vimeos/Savefiles/Senvid fetched-page variants. */
    suspend fun packedPage(embedUrl: String, label: String): List<HosterStream> = runCatching {
        val html = pGetText(http, embedUrl)
        PackedHosts.all(html, embedUrl).map { HosterStream(it, embedUrl, label) }
    }.getOrDefault(emptyList())

    /**
     * RPMStream: GET /api/v1/video?id=... returns a hex AES-CBC payload;
     * the plaintext names the Cloudflare-native HLS variant for this video.
     */
    suspend fun rpmstream(embedUrl: String): List<HosterStream> = runCatching {
        val id = pLastSegment(embedUrl).takeIf { it.isNotEmpty() } ?: return@runCatching emptyList()
        val origin = pOriginOf(embedUrl)
        val hex = pGetText(
            http, "$origin/api/v1/video?id=$id&w=1920&h=1080&r=",
            referer = "$origin/", extraHeaders = mapOf("Origin" to origin)
        ).trim()
        if (hex.length !in 32..2_097_152 || hex.length % 32 != 0) return@runCatching emptyList()
        val cipherBytes = ProtocolCrypto.hexToBytes(hex) ?: return@runCatching emptyList()
        val plain = ProtocolCrypto.aesCbcDecrypt(
            "kiemtienmua911ca".toByteArray(Charsets.UTF_8),
            "1234567890oiuytr".toByteArray(Charsets.UTF_8),
            cipherBytes
        )?.toString(Charsets.UTF_8) ?: return@runCatching emptyList()
        val root = protocolJson.parseToJsonElement(plain) as? JsonObject ?: return@runCatching emptyList()
        if (root.prStr("swarmId") != id) return@runCatching emptyList()
        val player = root.prObj("player") ?: return@runCatching emptyList()
        val visitor = root.prStr("visitorCountry")
        val restrictions = player.prStr("restrictCountry").orEmpty()
        if (visitor != null && restrictions.contains("\"$visitor\"")) return@runCatching emptyList()
        val source = player.prStr("cfNative") ?: return@runCatching emptyList()
        val parsed = pUrlOrNull(source) ?: return@runCatching emptyList()
        val embedHost = pUrlOrNull(embedUrl)?.host
        if (parsed.protocol != "https" || parsed.host != embedHost || parsed.port !in listOf(443, -1)) {
            return@runCatching emptyList()
        }
        if (!parsed.path.endsWith(".m3u8")) return@runCatching emptyList()
        val params = pQueryParams(source)
        if (params["k"].isNullOrBlank() || params["kx"].isNullOrBlank()) return@runCatching emptyList()
        if (source.any { it.isWhitespace() }) return@runCatching emptyList()
        // Light playlist verification when reachable; a blocked probe keeps
        // the source (the player sends richer headers than this client).
        val looksLive = runCatching {
            pGetText(http, source, referer = "$origin/", limitBytes = 4096).trimStart().startsWith("#EXTM3U")
        }.getOrDefault(true)
        if (!looksLive) return@runCatching emptyList()
        listOf(HosterStream(source, embedUrl, "RPMStream"))
    }.getOrDefault(emptyList())

    /**
     * Fireload: the page embeds a single-use download ticket (window.Fl).
     * After the ticket's wait, one GET consumes it and lands on the real
     * file server. The player gets the page as Referer (Origin is derivable
     * from it); the one-use ticket URL itself is never handed out.
     */
    suspend fun fireload(embedUrl: String): List<HosterStream> = runCatching {
        val id = FIRELOAD_FILE_RE.matchEntire(embedUrl)?.groupValues?.get(1)
            ?: return@runCatching emptyList()
        val client = pClient(http)
        val (html, canonical, setCookie) = withContext(Dispatchers.IO) {
            WebsiteRules.guardUrl(embedUrl) ?: throw IllegalArgumentException("Blocked URL")
            val request = Request.Builder().url(embedUrl)
                .header("User-Agent", WebsiteRules.BROWSER_UA)
                .header("Referer", embedUrl)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw HttpClient.HttpFailure("HTTP ${response.code}", response.code)
                val canonicalUrl = response.request.url.toString()
                val cookieHeader = response.headers.values("Set-Cookie").firstOrNull()
                val body = response.body?.let { b ->
                    val source = b.source()
                    source.request(1_500_001L)
                    source.buffer.readUtf8(minOf(source.buffer.size, 1_500_000L))
                }.orEmpty()
                Triple(body, canonicalUrl, cookieHeader)
            }
        }
        if (FIRELOAD_FILE_RE.matchEntire(canonical)?.groupValues?.get(1) != id) return@runCatching emptyList()
        if (html.contains("Error | Fireload")) return@runCatching emptyList()
        val ticket = fireloadTicket(html, id) ?: return@runCatching emptyList()
        val origin = pOriginOf(canonical)
        val cookie = setCookie?.let { FIRELOAD_COOKIE_RE.find(it)?.groupValues?.get(1) }
        if (ticket.waitSeconds > 0) delay(ticket.waitSeconds * 1000L)
        val source = withContext(Dispatchers.IO) {
            val builder = Request.Builder().url(ticket.url)
                .header("User-Agent", WebsiteRules.BROWSER_UA)
                .header("Referer", canonical)
                .header("Origin", origin)
            cookie?.let { builder.header("Cookie", "filehosting=$it") }
            client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) throw HttpClient.HttpFailure("HTTP ${response.code}", response.code)
                run {
                    val ct = response.header("Content-Type")?.substringBefore(';')?.trim().orEmpty()
                    if (ct !in setOf("video/mp4", "video/webm", "video/x-matroska", "application/octet-stream")) {
                        throw IllegalStateException("placeholder response")
                    }
                }
                response.request.url.toString()
            }
        }
        if (!fireloadValidMedia(source, id)) return@runCatching emptyList()
        listOf(HosterStream(source, canonical, "Fireload"))
    }.getOrDefault(emptyList())

    /** Hexload: the page's `data:{...}` form posts back a JSON result URL. */
    suspend fun hexload(embedUrl: String): List<HosterStream> = runCatching {
        val html = pGetText(http, embedUrl)
        val fieldsBlock = Regex("""data:\s*\{\s*(.*?)\s*\}""", RegexOption.MULTILINE)
            .find(html)?.groupValues?.get(1) ?: return@runCatching emptyList()
        val fields = Regex("""(\w+):\s*['"]([^'"]+)['"]""").findAll(fieldsBlock)
            .associate { it.groupValues[1] to it.groupValues[2] }
        if (fields.isEmpty()) return@runCatching emptyList()
        val result = withContext(Dispatchers.IO) {
            val form = FormBody.Builder()
            fields.forEach { (k, v) -> form.add(k, v) }
            val request = Request.Builder().url(embedUrl)
                .header("User-Agent", WebsiteRules.BROWSER_UA)
                .header("Referer", embedUrl)
                .header("X-Requested-With", "XMLHttpRequest")
                .post(form.build())
                .build()
            pReadBodyLimited(pClient(http).newCall(request))
        }
        val root = protocolJson.parseToJsonElement(result) as? JsonObject ?: return@runCatching emptyList()
        val url = root.prObj("result")?.prStr("url") ?: root.prStr("url")
            ?: return@runCatching emptyList()
        listOf(HosterStream(url, embedUrl, "Hexload")).filter { pIsMediaUrl(it.url) }
    }.getOrDefault(emptyList())

    // -- Fireload pure helpers --------------------------------------------------

    private data class FireloadTicket(val url: String, val waitSeconds: Long)

    private fun fireloadTicket(html: String, id: String): FireloadTicket? {
        val start = Regex("""\bwindow\.Fl\s*=\s*\{""").find(html)?.range?.last ?: return null
        var quoted = false
        var escaped = false
        var depth = 0
        var end = -1
        var i = start
        while (i < minOf(html.length, start + 16_384) && end < 0) {
            val c = html[i]
            if (quoted) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) end = i }
            }
            i++
        }
        if (end < 0) return null
        val root = runCatching {
            protocolJson.parseToJsonElement(html.substring(start, end + 1)) as? JsonObject
        }.getOrNull() ?: return null
        val link = root.prStr("dlink") ?: return null
        if (FIRELOAD_FILE_RE.matchEntire(link)?.groupValues?.get(1) != id) return null
        val parsed = pUrlOrNull(link) ?: return null
        if (parsed.port !in listOf(443, -1)) return null
        if (pQueryParams(link)["pt"].isNullOrBlank()) return null
        val wait = root.prLong("dwait") ?: return null
        if (wait !in 0L..60L) return null
        return FireloadTicket(link, wait)
    }

    private fun fireloadValidMedia(value: String, id: String): Boolean {
        val u = pUrlOrNull(value) ?: return false
        return u.protocol == "https" &&
            Regex("""^srv[0-9]+\.fireload\.com$""").matches(u.host) &&
            u.port in listOf(443, -1) &&
            value.none { it.isWhitespace() || it.code < 32 } &&
            u.path.startsWith("/$id/") &&
            listOf(".mp4", ".webm", ".mkv").any { u.path.endsWith(it, ignoreCase = true) }
    }

    private companion object {
        val ALNUM = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789".toCharArray()
        val FIRELOAD_FILE_RE = Regex("""^https://(?:www\.)?fireload\.com/([a-fA-F0-9]{16})(?:/[^\s?#]+)?(?:\?[^\s#]*)?$""")
        val FIRELOAD_COOKIE_RE = Regex("""(?:^|[,;]\s*)filehosting=([^;,\s]+)""")
    }
}

// =============================================================================
// Tier 2 — provider protocols (VidCloud / VidPlay / VidSrc.to / Miruro)
// Patterns follow sussy-code/providers (MIT) and Consumet's VidCloud flow.
// =============================================================================

class ProviderExtractors(
    private val http: HttpClient,
    private val bundle: () -> ExtractorBundle = { ExtractorBundle.builtIn() }
) {
    @Volatile private var vidcloudKey: String? = null
    @Volatile private var vidplayKeys: List<String>? = null

    fun supports(url: String): Boolean {
        val host = pUrlOrNull(url)?.host?.lowercase().orEmpty()
        return "vidcloud" in host || "vidplay" in host || "vidsrc" in host || "miruro" in host
    }

    suspend fun extract(url: String, referer: String? = null): List<ResolvedMedia> {
        val host = pUrlOrNull(url)?.host?.lowercase().orEmpty()
        return runCatching {
            when {
                "miruro" in host -> miruro(url)
                "vidcloud" in host -> vidcloud(url)
                "vidplay" in host -> vidplay(url)
                "vidsrc" in host -> vidsrcto(url)
                else -> emptyList()
            }
        }.onFailure { runCatching { android.util.Log.w("NovaFinder", "provider protocol failed for host=$host", it) } }.getOrDefault(emptyList())
    }

    // -- VidCloud ---------------------------------------------------------------

    /**
     * GET /ajax/embed-4/getSources?id=... — `sources` is either a plain list
     * or a CryptoJS-AES ciphertext whose key lives in the bundle's GitHub
     * key file (Consumet's `enimax-anime/key`).
     */
    private suspend fun vidcloud(embedUrl: String): List<ResolvedMedia> {
        val id = pLastSegment(embedUrl).takeIf { it.isNotEmpty() } ?: return emptyList()
        val origin = pOriginOf(embedUrl)
        val text = pGetText(
            http, "$origin/ajax/embed-4/getSources?id=$id", referer = embedUrl,
            extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json")
        )
        val root = protocolJson.parseToJsonElement(text) as? JsonObject ?: return emptyList()
        val holder = root.prObj("result") ?: root
        val sourcesEl = holder["sources"] ?: return emptyList()
        val items: List<JsonObject> = when (sourcesEl) {
            is JsonArray -> sourcesEl.mapNotNull { it as? JsonObject }
            is JsonPrimitive -> {
                val cipherText = sourcesEl.contentOrNull ?: return emptyList()
                val key = vidcloudKey ?: run {
                    val fetched = pGetText(http, bundle().vidcloudKeyUrl, limitBytes = 64_000).trim()
                    if (fetched.isEmpty()) {
                        runCatching { android.util.Log.w("NovaFinder", "vidcloud key fetch returned empty") }
                        return emptyList()
                    }
                    fetched.also { vidcloudKey = it }
                }
                val plain = ProtocolCrypto.cryptoJsDecrypt(cipherText, key) ?: return emptyList()
                val parsed = protocolJson.parseToJsonElement(plain) as? JsonArray ?: return emptyList()
                parsed.mapNotNull { it as? JsonObject }
            }
            else -> return emptyList()
        }
        return items.mapNotNull { item ->
            item.prStr("file")?.takeIf { pIsMediaUrl(it) }?.let { ResolvedMedia(it, embedUrl) }
        }.distinctBy { it.url }
    }

    // -- VidPlay ----------------------------------------------------------------

    /**
     * RC4-encode the embed id with two rotating keys (bundle), trade it for a
     * fuToken at /futoken, then read the stream from /mediainfo/{fuToken}.
     */
    private suspend fun vidplay(embedUrl: String): List<ResolvedMedia> {
        val origin = pOriginOf(embedUrl)
        val path = pUrlOrNull(embedUrl)?.path.orEmpty()
        val id = path.removePrefix("/e/").trimStart('/').substringBefore('?')
            .takeIf { it.isNotEmpty() } ?: return emptyList()
        val keys = vidplayKeys ?: run {
            val text = pGetText(http, bundle().vidplayKeysUrl, limitBytes = 200_000)
            val rawLines = Regex(""""rawLines"\s*:\s*\[([\s\S]*?)]""").find(text)?.groupValues?.get(1)
                ?: return emptyList()
            Regex("""["']([^"']+)["']""").findAll(rawLines).map { it.groupValues[1] }.toList()
                .takeIf { it.size >= 2 }?.also { vidplayKeys = it }
        } ?: return emptyList()

        val decodedId = ProtocolCrypto.rc4Text(keys[0], id)
        val encodedBytes = ProtocolCrypto.rc4(
            keys[1].toByteArray(Charsets.UTF_8), decodedId.toByteArray(Charsets.ISO_8859_1)
        )
        val encodedId = Base64.getEncoder().encodeToString(encodedBytes).replace("/", "_")

        val tokenPage = pGetText(http, "$origin/futoken", referer = embedUrl)
        val fuKey = Regex("""var\s+k\s*=\s*'([^']+)'""").find(tokenPage)?.groupValues?.get(1)
            ?: return emptyList()
        val tokens = encodedId.indices.map { i ->
            fuKey[i % fuKey.length].code + encodedId[i].code
        }
        val fuToken = "$fuKey,${tokens.joinToString(",")}"

        val params = pQueryParams(embedUrl).toMutableMap()
        params["autostart"] = "true"
        val query = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val mediaText = pGetText(
            http, "$origin/mediainfo/$fuToken?$query", referer = embedUrl,
            extraHeaders = mapOf("Accept" to "application/json")
        )
        val root = protocolJson.parseToJsonElement(mediaText) as? JsonObject ?: return emptyList()
        val result = root.prObj("result") ?: return emptyList()
        val file = result.prArr("sources")?.firstOrNull()?.let { it as? JsonObject }?.prStr("file")
            ?: return emptyList()
        return listOf(ResolvedMedia(file, embedUrl)).filter { pIsMediaUrl(it.url) }
    }

    // -- VidSrc.to --------------------------------------------------------------

    /**
     * The embed page carries `a[data-id]`; /ajax/embed/episode/{id}/sources
     * lists servers, each /ajax/embed/source/{id} returns a base64url+RC4
     * wrapped direct URL.
     */
    private suspend fun vidsrcto(embedUrl: String): List<ResolvedMedia> {
        val origin = pOriginOf(embedUrl)
        val page = pGetText(http, embedUrl)
        val dataId = Regex("""<a\b[^>]*\bdata-id\s*=\s*["']([^"']+)["']""")
            .find(page)?.groupValues?.get(1)
            ?: Regex("""\bdata-id\s*=\s*["']([^"']+)["']""").find(page)?.groupValues?.get(1)
            ?: return emptyList()
        val listText = pGetText(
            http, "$origin/ajax/embed/episode/$dataId/sources", referer = embedUrl,
            extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json")
        )
        val listRoot = protocolJson.parseToJsonElement(listText) as? JsonObject ?: return emptyList()
        val sources = listRoot.prArr("result") ?: return emptyList()
        val out = LinkedHashMap<String, ResolvedMedia>()
        for (entryEl in sources.take(4)) {
            val entry = entryEl as? JsonObject ?: continue
            val sourceId = entry.prStr("id") ?: continue
            val detailText = runCatching {
                pGetText(
                    http, "$origin/ajax/embed/source/$sourceId", referer = embedUrl,
                    extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json")
                )
            }.getOrNull() ?: continue
            val detail = protocolJson.parseToJsonElement(detailText) as? JsonObject ?: continue
            val wrapped = detail.prStr("url") ?: detail.prObj("result")?.prStr("url") ?: continue
            val decoded = decodeVidSrcTo(wrapped) ?: continue
            if (pIsMediaUrl(decoded)) out[decoded] = ResolvedMedia(decoded, embedUrl)
        }
        return out.values.toList()
    }

    private fun decodeVidSrcTo(wrapped: String): String? = runCatching {
        val padded = wrapped.trim() + "=".repeat((4 - wrapped.trim().length % 4) % 4)
        val bytes = Base64.getUrlDecoder().decode(padded)
        String(
            ProtocolCrypto.rc4(VIDSRC_TO_KEY.toByteArray(Charsets.UTF_8), bytes),
            Charsets.ISO_8859_1
        ).let { pJsDecodeTwice(it) }
    }.getOrNull()

    // -- Miruro pipe --------------------------------------------------------------

    /**
     * Miruro's /api/secure/pipe: request is base64url(JSON), response is
     * base64url(gzip(JSON)). No AES. The upstream sits behind Cloudflare, so
     * the request impersonates Chrome 110's header set; a data-center IP may
     * still be blocked, in which case this stage simply yields nothing.
     */
    private suspend fun miruro(pageUrl: String): List<ResolvedMedia> {
        val params = pQueryParams(pageUrl)
        val episodeId = params["episodeId"] ?: params["id"] ?: return emptyList()
        val anilistId = params["anilistId"]
            ?: pUrlOrNull(pageUrl)?.path?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.all(Char::isDigit) }
            ?: return emptyList()
        val provider = params["provider"] ?: "vidcloud"
        val category = params["category"] ?: "sub"
        fun b64UrlNoPad(text: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))
        fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

        val payload = buildString {
            append("{\"path\":\"sources\",\"method\":\"GET\",\"query\":{")
            append("\"episodeId\":\"").append(b64UrlNoPad(episodeId)).append("\",")
            append("\"provider\":\"").append(esc(provider)).append("\",")
            append("\"category\":\"").append(esc(category)).append("\",")
            append("\"anilistId\":\"").append(esc(anilistId)).append("\"")
            append("},\"body\":null,\"version\":\"0.1.0\"}")
        }
        val pipeUrl = "https://www.miruro.tv/api/secure/pipe?e=" +
            URLEncoder.encode(b64UrlNoPad(payload), "UTF-8")
        val headers = mapOf(
            "Referer" to "https://www.miruro.tv/",
            "Origin" to "https://www.miruro.tv",
            "Accept" to "application/json",
            "sec-fetch-site" to "same-origin",
            "sec-fetch-mode" to "cors",
            "sec-fetch-dest" to "empty",
            "sec-ch-ua" to "\"Chromium\";v=\"110\", \"Not A(Brand\";v=\"24\", \"Google Chrome\";v=\"110\"",
            "sec-ch-ua-mobile" to "?0",
            "sec-ch-ua-platform" to "\"Windows\""
        )
        val encoded = pGetText(http, pipeUrl, extraHeaders = headers, limitBytes = 2_000_000)
        val gzipped = runCatching {
            val padded = encoded.trim() + "=".repeat((4 - encoded.trim().length % 4) % 4)
            Base64.getUrlDecoder().decode(padded)
        }.getOrNull() ?: return emptyList()
        val plain = runCatching {
            GZIPInputStream(ByteArrayInputStream(gzipped)).use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull() ?: return emptyList()
        val root = protocolJson.parseToJsonElement(plain)
        val urls = mutableListOf<String>()
        findSourceUrls(root, urls)
        return urls.distinct()
            .filter { pIsMediaUrl(it) }
            .sortedByDescending { it.contains(".m3u8") }
            .take(6)
            .map { ResolvedMedia(it, "https://www.miruro.tv/") }
    }

    private fun findSourceUrls(element: JsonElement, out: MutableList<String>) {
        when (element) {
            is JsonObject -> {
                (element["sources"] as? JsonArray)?.forEach { item ->
                    (item as? JsonObject)?.prStr("url")?.let { out += it }
                }
                element.values.forEach { findSourceUrls(it, out) }
            }
            is JsonArray -> element.forEach { findSourceUrls(it, out) }
            else -> Unit
        }
    }

    private companion object {
        const val VIDSRC_TO_KEY = "WXrUARXb1aDLaZjI"
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/website/RemoteExtractorBundle.kt`

```kotlin
package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Rotating extraction knowledge that must be able to change without an app
 * release: protocol key locations (VidCloud/VidPlay keys rotate upstream) and
 * embed-host domain aliases (mirrors drift constantly).
 *
 * The bundle is fetched from [BUNDLE_URL] (this repository) on launch and
 * cached in memory; every consumer falls back to the built-in defaults when
 * the fetch fails, so a dead bundle URL degrades to today's behavior.
 * Pattern follows MoonGetter's server bundle and Consumet's GitHub-hosted
 * VidCloud key file.
 */
data class ExtractorBundle(
    /** Domain substring -> HosterExtractors.Host kind name (e.g. "dood.watch" -> "DOODSTREAM"). */
    val hostKinds: Map<String, String> = emptyMap(),
    val vidcloudKeyUrl: String = DEFAULT_VIDCLOUD_KEY_URL,
    val vidplayKeysUrl: String = DEFAULT_VIDPLAY_KEYS_URL
) {
    companion object {
        const val DEFAULT_VIDCLOUD_KEY_URL =
            "https://raw.githubusercontent.com/enimax-anime/key/e4/key.txt"
        const val DEFAULT_VIDPLAY_KEYS_URL =
            "https://raw.githubusercontent.com/Ciarands/vidsrc-keys/main/keys.json"

        fun builtIn() = ExtractorBundle(
            hostKinds = mapOf(
                "sfastwish" to "STREAMWISH",
                "flaswish" to "STREAMWISH",
                "bysedikamoum" to "FILEMOON",
                "n1mwq" to "FILEMOON"
            )
        )
    }
}

class RemoteExtractorBundle(private val http: HttpClient) {

    @Volatile
    var current: ExtractorBundle = ExtractorBundle.builtIn()
        private set

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Fetch the remote bundle once; failures keep the last good (or built-in) copy. */
    suspend fun refresh() {
        val parsed = runCatching {
            val text = http.get(BUNDLE_URL, attempts = 1, limitBytes = MAX_BUNDLE_BYTES)
            val root = json.parseToJsonElement(text) as? JsonObject ?: return@runCatching null
            val kinds = (root["hostKinds"] as? JsonObject)?.mapNotNull { (domain, value) ->
                val kind = (value as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                domain.lowercase() to kind.uppercase()
            }?.toMap().orEmpty()
            ExtractorBundle(
                hostKinds = kinds.ifEmpty { ExtractorBundle.builtIn().hostKinds },
                vidcloudKeyUrl = root.str("vidcloudKeyUrl") ?: ExtractorBundle.DEFAULT_VIDCLOUD_KEY_URL,
                vidplayKeysUrl = root.str("vidplayKeysUrl") ?: ExtractorBundle.DEFAULT_VIDPLAY_KEYS_URL
            )
        }.onFailure { runCatching { android.util.Log.w("NovaFinder", "remote extractor bundle refresh failed; keeping built-in bundle", it) } }
            .getOrNull() ?: return
        current = parsed
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    companion object {
        const val BUNDLE_URL =
            "https://raw.githubusercontent.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/arena/d8921aa9-savage-tech-corner/extractor-bundle.json"
        private const val MAX_BUNDLE_BYTES = 200_000L
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/website/StringArrayDeobfuscator.kt`

```kotlin
package dev.nova.tv.finder.website

/**
 * obfuscator.io string-array decoder — the subset of webcrack/Synchrony-style
 * deobfuscation that is regex-portable to Kotlin (no AST available on-device).
 *
 * What it handles:
 *  - A function that returns an array of string literals:
 *    `function _0xabc(){ var arr = ['a','b']; _0xabc = function(){ return arr; }; return _0xabc(); }`
 *  - An index function that adds a numeric offset and looks the string up:
 *    `function _0x1234(a,b){ var arr = _0xabc(); return _0x1234 = function(c,d){ c = c - 0x1a2; return arr[c]; }; }`
 *  - Optional rotation IIFE that shuffles the array until a checksum matches:
 *    `(function(a,b){ var x = a(); while(true){ try{ if(parseInt(_0x1234(0x1)) === 12345) break; else a.push(a.shift()); }catch(e){ a.push(a.shift()); } } })(_0xabc, 12345);`
 *
 * Algorithm: extract the string array, then evaluate index expressions
 * `name(<index>[, <ignored>])` by static arithmetic on the offset — WITHOUT
 * executing the page's JavaScript. The obfuscator's own rotation checksum is
 * re-implemented (parseInt of the four indexed strings summed with divisions)
 * over the candidate array rotations, so the recovered table matches what the
 * page computes at runtime. If no supported rotation exists the page is left
 * untouched. The original page is returned verbatim when anything looks off,
 * so this stage can never make extraction worse.
 *
 * Mutating a string array that the page also uses for non-indexed lookups
 * could change its meaning — but this output is only ever used for pattern
 * extraction of media URLs, never executed.
 */
object StringArrayDeobfuscator {

    private val ARRAY_BLOCK = Regex(
        """function\s+([A-Za-z_$][\w$]*)\s*\(\s*\)\s*\{\s*(?:var|let|const)?\s*[A-Za-z_$][\w$]*\s*=\s*\[([^\]]*)\]\s*;""",
        RegexOption.DOT_MATCHES_ALL
    )
    private val ROTATION_BLOCK = Regex(
        """\(\s*function\s*\(\s*[A-Za-z_$][\w$]*\s*,\s*[A-Za-z_$][\w$]*\s*\)\s*\{([\s\S]{0,2000}?)\}\s*\)\s*\(\s*([A-Za-z_$][\w$]*)\s*,""",
        RegexOption.DOT_MATCHES_ALL
    )
    private val ROTATION_CHECKSUM = Regex(
        """parseInt\(\s*([A-Za-z_$][\w$]*)\(\s*([^()]+?)\s*\)\s*\)\s*/\s*(0x[0-9a-fA-F]+|\d+(?:\.\d+)?)"""
    )
    private val INDEX_FN = Regex(
        """function\s+([A-Za-z_$][\w$]*)\s*\([^)]*\)\s*\{\s*var\s+[A-Za-z_$][\w$]*\s*=\s*([A-Za-z_$][\w$]*)\(\)\s*;\s*(?:return\s+)?\1\s*=\s*function\s*\(\s*([A-Za-z_$][\w$]*)(?:\s*,[^)]*)?\s*\)\s*\{\s*([A-Za-z_$][\w$]*)\s*=\s*\3\s*-\s*(0x[0-9a-fA-F]+|\d+)\s*;\s*return\s+([A-Za-z_$][\w$]*)\s*\[\s*\4\s*\]"""
    )
    private val STRING_LITERAL = Regex("""'((?:\\.|[^'\\])*)'|"((?:\\.|[^"\\])*)["]""")

    /**
     * Return [html] with obfuscator.io indexed lookups replaced by their
     * decoded string literals, or [html] unchanged when no supported string
     * array is found.
     */
    fun decode(html: String): String {
        if (html.length < 80) return html
        val arrays = ARRAY_BLOCK.findAll(html).mapNotNull { m ->
            val name = m.groupValues[1]
            val strings = STRING_LITERAL.findAll(m.groupValues[2])
                .map { unescape(it.groupValues[1].ifEmpty { it.groupValues[2] }) }
                .toList()
            if (strings.size >= 8) name to strings else null
        }.toMap()
        if (arrays.isEmpty()) return html

        val indexFns = INDEX_FN.findAll(html).mapNotNull { m ->
            val fnName = m.groupValues[1]
            val arrayName = m.groupValues[2]
            val offset = m.groupValues[5].let { parseJsInt(it) } ?: return@mapNotNull null
            if (arrays.containsKey(arrayName)) IndexFn(fnName, arrayName, offset) else null
        }.toList()
        if (indexFns.isEmpty()) return html

        val rotated = applyRotation(html, arrays, indexFns)
        val table = rotated ?: arrays

        val result = StringBuilder(html.length)
        var cursor = 0
        var replaced = 0
        val pattern = Regex(indexFns.joinToString("|") { Regex.escape(it.name) + """\(\s*(0x[0-9a-fA-F]+|\d+)\s*\)""" })
        for (m in pattern.findAll(html)) {
            val fn = indexFns.firstOrNull { m.value.startsWith(it.name + "(") } ?: continue
            val idx = (parseJsInt(m.groupValues.last()) ?: continue) - fn.offset
            val arr = table[fn.arrayName] ?: continue
            if (idx !in arr.indices) continue
            val decoded = jsQuote(arr[idx])
            result.append(html, cursor, m.range.first)
            result.append(decoded)
            cursor = m.range.last + 1
            replaced++
        }
        result.append(html, cursor, html.length)
        if (replaced == 0) return html
        // Players commonly build the URL as 'part' + decoded + 'part';
        // joining pure-literal concatenations makes it one findable URL.
        return joinAdjacentLiterals(result.toString())
    }

    private data class IndexFn(val name: String, val arrayName: String, val offset: Int)

    /** Collapse `'a' + 'b' + ...` pure-literal chains into single literals. */
    private fun joinAdjacentLiterals(text: String): String {
        var current = text
        val pair = Regex("""'((?:\\.|[^'\\])*)'\s*\+\s*'((?:\\.|[^'\\])*)'""")
        repeat(64) {
            var changed = false
            current = pair.replace(current) { m ->
                changed = true
                jsQuote(unescape(m.groupValues[1]) + unescape(m.groupValues[2]))
            }
            if (!changed) return current
        }
        return current
    }

    /**
     * Reproduce the page's own rotation IIFE checksum over the candidate
     * arrays. Returns the rotated tables, or null when no supported checksum
     * exists (callers then use the as-written order).
     */
    private fun applyRotation(html: String, arrays: Map<String, List<String>>, indexFns: List<IndexFn>): Map<String, List<String>>? {
        val block = ROTATION_BLOCK.find(html) ?: return null
        val body = block.groupValues[1]
        val arrayArg = block.groupValues[2]
        val baseTable = arrays[arrayArg] ?: return null
        val checksum = ROTATION_CHECKSUM.findAll(body).mapNotNull { m ->
            Triple(m.groupValues[1], m.groupValues[2], parseJsNumber(m.groupValues[3]) ?: return@mapNotNull null)
        }.toList()
        if (checksum.isEmpty()) return null
        val byName = indexFns.associateBy { it.name }
        val terms = checksum.mapNotNull { (fnName, arg, divisor) ->
            val fn = byName[fnName] ?: return@mapNotNull null
            parseJsInt(arg.trim())?.let { idx -> Triple(fn, idx, divisor) }
        }
        if (terms.isEmpty()) return null
        val target = Regex("""\(\s*${Regex.escape(arrayArg)}\s*,\s*(0x[0-9a-fA-F]+|\d+(?:\.\d+)?)\s*\)\s*;""")
            .find(html.substring(block.range.first))?.groupValues?.get(1)?.let { parseJsNumber(it) } ?: return null

        for (rotation in 0 until baseTable.size) {
            val rotated = baseTable.drop(rotation) + baseTable.take(rotation)
            var sum = 0.0
            for ((fn, rawIndex, divisor) in terms) {
                val idx = rawIndex - fn.offset
                val s = rotated.getOrNull(idx) ?: break
                sum += (parseJsLeadingInt(s) ?: 0).toDouble() / divisor
            }
            if (kotlin.math.abs(sum - target) < 1e-9) {
                return arrays + (arrayArg to rotated)
            }
        }
        return null
    }

    /** JS `parseInt(s) || 0`: leading optional sign + digits, hex with 0x prefix. */
    private fun parseJsLeadingInt(s: String): Int? {
        val trimmed = s.trimStart()
        var i = 0
        var sign = 1
        if (i < trimmed.length && (trimmed[i] == '-' || trimmed[i] == '+')) {
            if (trimmed[i] == '-') sign = -1
            i++
        }
        if (trimmed.startsWith("0x", i) || trimmed.startsWith("0X", i)) {
            val hex = trimmed.drop(i + 2).takeWhile { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
            return hex.toIntOrNull(16)?.let { it * sign }
        }
        val digits = trimmed.drop(i).takeWhile { it.isDigit() }
        if (digits.isEmpty()) return null
        return digits.toIntOrNull()?.let { it * sign }
    }

    /** JS numeric literal (decimal, float, or 0x-hex) as a Double. */
    private fun parseJsNumber(text: String): Double? {
        val t = text.trim()
        return if (t.startsWith("0x") || t.startsWith("0X")) t.drop(2).toIntOrNull(16)?.toDouble()
        else t.toDoubleOrNull()
    }

    private fun parseJsInt(text: String): Int? {
        val t = text.trim()
        return if (t.startsWith("0x") || t.startsWith("0X")) t.drop(2).toIntOrNull(16)
        else t.toIntOrNull()
    }

    /** Minimal JS string unescape for array entries (ids, hosts, path fragments). */
    private fun unescape(raw: String): String {
        if ('\\' !in raw) return raw
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (raw[i + 1]) {
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    '\\' -> out.append('\\')
                    '\'' -> out.append('\'')
                    '"' -> out.append('"')
                    'u' -> {
                        val hex = raw.substring(i + 2, minOf(raw.length, i + 6))
                        val cp = hex.toIntOrNull(16)
                        if (cp != null && hex.length == 4) {
                            out.append(cp.toChar())
                            i += 4
                        }
                    }
                    else -> out.append(raw[i + 1])
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /** Quote a decoded string as a single-quoted JS literal for safe splicing. */
    private fun jsQuote(value: String): String {
        val out = StringBuilder(value.length + 2)
        out.append('\'')
        for (c in value) when (c) {
            '\'' -> out.append("\\'")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            else -> out.append(c)
        }
        out.append('\'')
        return out.toString()
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/website/WebEmbedSniffer.kt`

```kotlin
package dev.nova.tv.finder.website

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** What one WebView sniff produced: direct media URLs, plus the player/embed
 *  URLs discovered along the way (iframes, API responses, server-list clicks)
 *  that the caller can feed back into the static chain. */
data class SniffResult(
    val media: List<String> = emptyList(),
    val embeds: List<String> = emptyList()
)

/**
 * Last-resort extraction stage: render the page in a hidden WebView and sniff
 * the media requests it makes (.m3u8/.mp4/.mpd). This is the on-device
 * equivalent of the headless-browser tools (Puppeteer/Selenium), and the only
 * stage that works on JS-player sites like BingeBox24, whose server picker
 * never appears in static HTML.
 *
 * Generic by design — no site constants. Besides media requests it harvests:
 *  - embed/player URLs from fetch/XHR *responses* (modern SPA sites return
 *    their server lists as JSON, e.g. {"serverName","dataLink"} entries, or
 *    iframe URLs in "src"/"url" fields),
 *  - iframe srcs present in the DOM,
 *  - subframe navigations,
 * and it generically interacts with the page the way a user would: dismiss
 * overlays, tap play affordances, expand "show all servers", and click
 * server entries (class/data-attribute/name heuristics — see CLICK_SCRIPT).
 * That makes the same code path work across differently-structured sites.
 *
 * Injected into [WebsiteFinder] as `webSniff`; pass `null` (tests, previews)
 * to disable. The WebView always runs on the main thread and is destroyed
 * before returning.
 */
object WebEmbedSniffer {

    private val MEDIA = Regex("""\.(?:m3u8|mp4|mpd)(?:\?|#|$)""", RegexOption.IGNORE_CASE)
    private val EMBED_PATH = Regex("""/(e|embed|stream|player|watch)/""")

    /**
     * JS-hook capture (Tier 3b): wrap fetch/XHR so media URLs the player
     * constructs at runtime are recorded even when the request itself is
     * served from cache or a service worker (which request interception
     * cannot see), and scan JSON/text responses for embed URLs so API-driven
     * server lists are harvested without knowing the site's API shape.
     * Injected at page start and again on finish; the guard flag makes
     * re-injection a no-op. Results are polled from `window.__novaMedia`
     * and `window.__novaEmbeds`.
     */
    private const val HOOK_SCRIPT = """
(function(){if(window.__novaHooked)return;window.__novaHooked=true;
window.__novaMedia=window.__novaMedia||[];window.__novaEmbeds=window.__novaEmbeds||[];
function pushM(u){try{if(u&&/\.(m3u8|mp4|mpd)(\?|#|$)/i.test(u)&&window.__novaMedia.indexOf(u)<0)window.__novaMedia.push(u);}catch(e){}}
function pushE(u){try{if(u&&window.__novaEmbeds.indexOf(u)<0)window.__novaEmbeds.push(u);}catch(e){}}
function scanText(t){try{
if(!t||t.length<10)return;var s=t.length>80000?t.slice(0,80000):t;var m;
var r1=/"(?:dataLink|embedUrl|embed_url|iframeUrl|embed)"\s*:\s*"(https?:\/\/[^"]+)"/g;
while((m=r1.exec(s))){pushE(m[1]);}
var r2=/"(?:sourceUrl|source_url|url|link|src)"\s*:\s*"(https?:\/\/[^"]+)"/g;
while((m=r2.exec(s))){if(/\/(e|embed|stream|player|watch)\//.test(m[1]))pushE(m[1]);}
var r3=/"(https?:\/\/[^"\s]+)"/g;
while((m=r3.exec(s))){if(/\/(e|embed|stream|player|watch)\//.test(m[1]))pushE(m[1]);}
}catch(e){}}
try{var of=window.fetch;if(of){window.fetch=function(r,o){
try{pushM(typeof r==='string'?r:(r&&r.url));}catch(e){}
var p=of.apply(this,arguments);
try{p.then(function(resp){try{
var ct=(resp.headers&&resp.headers.get&&resp.headers.get('content-type'))||'';
pushM(resp.url);
if(/(json|text|html|javascript|xml)/i.test(ct)&&resp.clone){resp.clone().text().then(function(t){scanText(t);}).catch(function(){});}
}catch(e){}}).catch(function(){});}catch(e){}
return p;};}}catch(e){}
try{var oo=XMLHttpRequest.prototype.open;var os=XMLHttpRequest.prototype.send;
XMLHttpRequest.prototype.open=function(m,u){try{pushM(u);}catch(e){}return oo.apply(this,arguments);};
XMLHttpRequest.prototype.send=function(b){try{
var x=this;
x.addEventListener('load',function(){try{
var t=null;
if(x.responseType===''||x.responseType==='text')t=x.responseText;
else if(x.responseType==='json'&&x.response)t=JSON.stringify(x.response);
if(t)scanText(t);
}catch(e){}});
}catch(e){}return os.apply(this,arguments);};}catch(e){}
try{document.querySelectorAll('source,video').forEach(function(v){pushM(v.src||v.getAttribute('src'));});}catch(e){}
try{document.querySelectorAll('iframe').forEach(function(f){if(f.src&&f.src.indexOf('about:')!==0)pushE(f.src);});}catch(e){}
})()"""

    /**
     * Generic interaction, run on page finish and on every poll tick:
     * dismiss adblock/notice overlays, tap play affordances, start any
     * <video>, expand "show all servers", and click server entries by
     * class name, data attributes (data-link-id, data-sv-id, data-ep-id… —
     * the shapes AniSuge-style sites use), or short known server-name text.
     * Also harvests current iframe srcs into `__novaEmbeds`.
     */
    private const val CLICK_SCRIPT = """
(function(){
function click(el){try{if(el&&el.click)el.click();}catch(e){}}
try{document.querySelectorAll('.sn-no,.tg-mlater,.btn-close,[aria-label="Close"]').forEach(click);}catch(e){}
try{document.querySelectorAll('button,a,[role="button"],li,div,span').forEach(function(b){
var t=((b.innerText||b.title||'')+'').trim().toLowerCase();
if(t.length<40&&/(not now|later|close|got it|dismiss)/.test(t))click(b);
});}catch(e){}
try{document.querySelectorAll('.player-main.playable,.movie-player,.player-bg,[class*="playable"]').forEach(click);}catch(e){}
try{document.querySelectorAll('.fa-circle-play').forEach(function(i){click(i.closest('button,a,div'));});}catch(e){}
try{document.querySelectorAll('.vjs-big-play-button,[class*="play-btn"],[class*="big-play"],#playbutton,.play-btn').forEach(click);}catch(e){}
try{var v=document.querySelector('video');if(v){v.muted=true;v.play().catch(function(){});}}catch(e){}
try{document.querySelectorAll('button,a,[role="button"],li,div,span').forEach(function(b){
var t=((b.innerText||'')+'').trim().toLowerCase();
if(t.length<60&&/^(server\s*\d+|keepfast|vidfast|vidbuzz|vidsrc|vidapi|vidcore|cinextream|1taptv|111movies|vidrift|embedmaster|embedbandit|vidlink|vidnest|vixsrc|vip|vidstream|vidplay|megaplay|flixcloud|hd[- ]?\d|kiwi|gdrive|megacloud|upcloud|rapidcloud|vizcloud|gogocdn|streamsb|filemoon|streamwish|doodstream)/.test(t))click(b);
});}catch(e){}
try{document.querySelectorAll('div,button,a,li,span').forEach(function(b){
var c=(b.className&&b.className.toString)?b.className.toString():'';
var t=((b.innerText||'')+'').trim();
if(t&&t.length<40&&/(^|[\s_-])server($|[\s_-])/.test(c))click(b);
});}catch(e){}
try{document.querySelectorAll('[data-link-id],[data-sv-id],[data-ep-id],[data-server],[data-embed],[data-source]').forEach(function(b){click(b.closest('button,a,[role="button"],div,li')||b);});}catch(e){}
try{document.querySelectorAll('button,a,div,span').forEach(function(b){
var t=((b.innerText||'')+'').trim().toLowerCase();
if(t.length<40&&(t.indexOf('show all')===0||t.indexOf('view all')===0))click(b);
});}catch(e){}
try{
var E=window.__novaEmbeds||(window.__novaEmbeds=[]);
document.querySelectorAll('iframe').forEach(function(f){
if(f.src&&f.src.indexOf('about:')!==0&&E.indexOf(f.src)<0)E.push(f.src);
});
}catch(e){}
try{window.scrollTo(0,Math.floor(document.body?document.body.scrollHeight/2:0));}catch(e){}
return true;})()"""

    const val DEFAULT_TIMEOUT_MS = 12_000L

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(
        context: Context,
        url: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        stopOnFirstMedia: Boolean = true
    ): SniffResult {
        if (WebsiteRules.guardUrl(url) == null) return SniffResult()
        val found = LinkedHashSet<String>()
        val embeds = LinkedHashMap<String, String>()
        fun recordEmbed(u: String) {
            if (u.isNotEmpty() && !MEDIA.containsMatchIn(u) && WebsiteRules.guardUrl(u) != null) {
                synchronized(embeds) { embeds.putIfAbsent(WebsiteRules.embedKey(u), u) }
            }
        }
        fun result(): SniffResult = synchronized(found) {
            SniffResult(found.toList(), synchronized(embeds) { embeds.values.toList() })
        }
        return withContext(Dispatchers.Main) {
            val view = WebView(context.applicationContext)
            try {
                view.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    userAgentString = WebsiteRules.BROWSER_UA
                }
                view.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val hit = request?.url?.toString().orEmpty()
                        if (hit.isNotEmpty() && WebsiteRules.guardUrl(hit) != null) {
                            if (MEDIA.containsMatchIn(hit)) {
                                synchronized(found) { found += hit }
                            } else if (request?.isForMainFrame == false && EMBED_PATH.containsMatchIn(hit)) {
                                recordEmbed(hit)
                            }
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageStarted(view: WebView?, startedUrl: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, startedUrl, favicon)
                        // Hook fetch/XHR as early as the JS context exists.
                        view?.evaluateJavascript(HOOK_SCRIPT, null)
                    }

                    override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                        view?.evaluateJavascript(HOOK_SCRIPT, null)
                        // Interact the way a user would: overlays, play, servers.
                        view?.evaluateJavascript(CLICK_SCRIPT, null)
                    }
                }
                withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine<Unit> { cont ->
                        val handler = Handler(Looper.getMainLooper())
                        val ticker = object : Runnable {
                            override fun run() {
                                // Poll the JS-hook capture lists and merge.
                                runCatching {
                                    view.evaluateJavascript("JSON.stringify(window.__novaMedia||[])") { raw ->
                                        runCatching {
                                            val arr = JSONArray(raw)
                                            for (i in 0 until arr.length()) {
                                                val hitUrl = arr.optString(i)
                                                if (hitUrl.isNotEmpty() && WebsiteRules.guardUrl(hitUrl) != null) {
                                                    synchronized(found) { found += hitUrl }
                                                }
                                            }
                                        }
                                    }
                                }
                                runCatching {
                                    view.evaluateJavascript("JSON.stringify(window.__novaEmbeds||[])") { raw ->
                                        runCatching {
                                            val arr = JSONArray(raw)
                                            for (i in 0 until arr.length()) {
                                                recordEmbed(arr.optString(i))
                                            }
                                        }
                                    }
                                }
                                // Keep interacting: sites render server lists
                                // and players asynchronously.
                                runCatching { view.evaluateJavascript(CLICK_SCRIPT, null) }
                                val hit = synchronized(found) { found.any { it.contains(".m3u8") } }
                                if (hit && stopOnFirstMedia) {
                                    if (cont.isActive) cont.resume(Unit)
                                } else if (cont.isActive) {
                                    handler.postDelayed(this, 750L)
                                }
                            }
                        }
                        val timeout = Runnable { if (cont.isActive) cont.resume(Unit) }
                        handler.postDelayed(ticker, 750L)
                        handler.postDelayed(timeout, timeoutMs)
                        cont.invokeOnCancellation {
                            handler.removeCallbacks(ticker)
                            handler.removeCallbacks(timeout)
                        }
                        view.loadUrl(url)
                    }
                }
                result()
            } catch (e: Exception) {
                runCatching { android.util.Log.w("NovaFinder", "sniff crashed for $url", e) }
                result()
            } finally {
                runCatching {
                    view.stopLoading()
                    view.loadUrl("about:blank")
                    view.destroy()
                }
            }
        }
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/website/WebsiteFinder.kt`

```kotlin
package dev.nova.tv.finder.website

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.FinderRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** A website the user added. Only its address and search templates are stored. */
data class SavedWebsite(val url: String, val name: String, val templates: List<String> = emptyList())

/** One resolved direct-media URL and the page Referer its CDN expects. */
data class ResolvedMedia(val url: String, val referer: String)

/**
 * The network half of the ZeroPlay website features (extract.js
 * profileSite / findTitleOnSite / resolve), on the device.
 *
 * The result is only ever *direct media*. A page or an embed is never shown:
 * the resolver follows the page and up to two player frames and keeps the
 * .m3u8 / .mp4 / .mpd links it finds, exactly like ZeroPlay's `resolve` mode.
 * Those become ordinary [Stream]s and go through the same size cap and probe
 * as addon streams.
 *
 * Resolution is a failsafe chain ([resolveMedia]): each stage runs only when
 * every earlier stage found nothing —
 *  1. static regex over the raw HTML (the original ZeroPlay behavior),
 *  2. p.a.c.k.e.r-unpacked text + per-host player-config regexes,
 *  3. per-host extractors by embed URL (incl. the Byse playback API inside
 *     the FileMoon extractor, itself API-first with a packed-page fallback,
 *     plus the Tier-1 handshake hosts: Doodstream, Streamtape, Abyss,
 *     RPMStream, Fireload, Hexload and the packed-player hosts),
 *  4. provider protocols (VidCloud/VidPlay/VidSrc.to/Miruro) whose source
 *     lists are encrypted or encoded rather than present in the page,
 *  4b. across up to [MAX_PAGES] pages (watch page + embed frames, depth <= 2),
 *  5. last resort: render the page in a hidden WebView and sniff its media
 *     requests — the only stage that works on JS-player sites. Injected via
 *     [webSniff]; null disables it.
 *
 * The search flow ([findStreams]) uses the fast path: first hit wins. The
 * paste-a-link flow passes `collectAll = true` to [resolveMedia]: the
 * sniffer runs FIRST to surface embeds on JS/API-driven sites, every stage
 * then runs on every reachable page, and embeds the static stages could not
 * crack get individual WebView visits — so a pasted watch link lists each
 * server on the page as its own result, whatever the site's layout.
 */
class WebsiteFinder(
    private val http: HttpClient,
    extractors: HosterExtractors? = null,
    private val webSniff: (suspend (String, Boolean) -> SniffResult)? = null,
    bundle: RemoteExtractorBundle? = null,
    providers: ProviderExtractors? = null
) {
    private val extractors: HosterExtractors =
        extractors ?: HosterExtractors(http) { bundle?.current?.hostKinds ?: emptyMap() }

    /** Tier-2 provider protocols (VidCloud/VidPlay/VidSrc.to/Miruro). */
    private val providers: ProviderExtractors =
        providers ?: ProviderExtractors(http) { bundle?.current ?: ExtractorBundle.builtIn() }

    private val client = http.okHttp.newBuilder()
        .callTimeout(DOC_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    data class Document(val text: String, val finalUrl: String)

    /** extract.js fetchDocument: GET, guarded on every hop, body capped at 1.5 MB. */
    suspend fun fetchDocument(url: String): Document = withContext(Dispatchers.IO) {
        val safe = WebsiteRules.guardUrl(url) ?: throw IllegalArgumentException("Blocked URL")
        val request = Request.Builder().url(safe.toString())
            .header("User-Agent", WebsiteRules.BROWSER_UA)
            .header("Accept", "text/html,application/xhtml+xml,*/*")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw HttpClient.HttpFailure("HTTP ${response.code}", response.code)
            val finalUrl = response.request.url.toString()
            if (WebsiteRules.guardUrl(finalUrl) == null) throw HttpClient.HttpFailure("Blocked redirect")
            val source = response.body?.source() ?: throw HttpClient.HttpFailure("Empty body")
            source.request(WebsiteRules.MAX_BYTES)
            val size = minOf(source.buffer.size, WebsiteRules.MAX_BYTES)
            Document(source.buffer.readUtf8(size), finalUrl)
        }
    }

    /** extract.js profileSite: where this site's search lives. */
    suspend fun profile(rawUrl: String): SavedWebsite {
        val safe = WebsiteRules.guardUrl(normaliseInput(rawUrl)) ?: throw IllegalArgumentException("That address is not allowed.")
        val first = fetchDocument(safe.toString())
        var templates = WebsiteRules.searchTemplatesFromHtml(first.text, first.finalUrl)
        if (templates.isEmpty() && safe.path.length > 1) {
            runCatching {
                val root = fetchDocument("${safe.protocol}://${safe.authority}/")
                templates = WebsiteRules.searchTemplatesFromHtml(root.text, root.finalUrl)
            }
        }
        if (templates.isEmpty()) templates = WebsiteRules.commonSearchTemplates(first.finalUrl).take(4)
        val name = WebsiteRules.pageTitle(first.text).replace(Regex("""\s+[-|–—].*$"""), "").take(40)
            .ifBlank { safe.host.removePrefix("www.") }
        return SavedWebsite(url = first.finalUrl, name = name, templates = templates.take(5))
    }

    /**
     * extract.js findTitleOnSite + resolve: find the title page, step to the
     * episode, then follow frames to direct media. Returns streams, possibly
     * empty; never throws for an unhelpful site.
     */
    suspend fun findStreams(site: SavedWebsite, query: WebsiteRules.Query): List<Stream> =
        withTimeoutOrNull(SITE_BUDGET_MS) {
            runCatching { findOnSite(site, query) }.getOrDefault(emptyList())
        }.orEmpty()

    private suspend fun findOnSite(site: SavedWebsite, query: WebsiteRules.Query): List<Stream> {
        val home = runCatching { fetchDocument(site.url) }.getOrNull()
        val templates = LinkedHashSet<String>()
        templates += site.templates
        if (home != null) templates += WebsiteRules.searchTemplatesFromHtml(home.text, home.finalUrl)
        templates += WebsiteRules.commonSearchTemplates(site.url)

        var best: Pair<Int, String>? = null
        fun consider(candidates: List<WebsiteRules.Candidate>) {
            for (c in candidates) {
                if (!WebsiteRules.sameSite(c.url, site.url)) continue
                val score = WebsiteRules.titleScore(c, query)
                val tie = best != null && score == best!!.first && query.isSeries &&
                    WebsiteRules.isEpisodeUrl(c.url) && !WebsiteRules.isEpisodeUrl(best!!.second)
                if (best == null || score > best!!.first || tie) best = score to c.url
            }
        }
        if (home != null) consider(WebsiteRules.parseResultLinks(home.text, home.finalUrl))

        // Search pages are fetched in parallel: the JS did them one by one,
        // which is most of why a site lookup took ten seconds.
        val variants = query.titles.filter { it.isNotBlank() }.distinct().take(3)
        for (variant in variants) {
            if ((best?.first ?: 0) >= 95) break
            val urls = templates.take(8).map { WebsiteRules.buildSearchUrl(it, variant) }
                .filter { WebsiteRules.guardUrl(it) != null && WebsiteRules.sameSite(it, site.url) }
            val docs = coroutineScope {
                urls.map { async { runCatching { fetchDocument(it) }.getOrNull() } }.awaitAll().filterNotNull()
            }
            for (doc in docs) {
                consider(WebsiteRules.parseResultLinks(doc.text, doc.finalUrl))
                if (!WebsiteRules.isBlockedPath(doc.finalUrl)) {
                    val title = WebsiteRules.pageTitle(doc.text).replace(Regex("""\s+[-|–—].*$"""), "")
                    consider(listOf(WebsiteRules.Candidate(title, WebsiteRules.candidateSlugTitle(doc.finalUrl), doc.finalUrl)))
                }
            }
        }
        val match = best?.takeIf { it.first >= 80 }?.second ?: return emptyList()
        val watchUrl = resolveEpisode(match, query)
        return resolveMedia(watchUrl).map { media -> toStream(site, media.url, media.referer, query) }
    }

    /** extract.js resolveMatchedWatch, reduced to "which page is the episode". */
    private suspend fun resolveEpisode(matchUrl: String, query: WebsiteRules.Query): String {
        if (!query.isSeries) return matchUrl
        val adjusted = WebsiteRules.adjustEpisodeInUrl(matchUrl, query.season, query.episode)
        if (adjusted != matchUrl) return adjusted
        val doc = runCatching { fetchDocument(matchUrl) }.getOrNull() ?: return matchUrl
        WebsiteRules.findEpisodeUrl(doc.text, doc.finalUrl, query.season, query.episode).takeIf { it.isNotEmpty() }?.let { return it }
        for (guess in WebsiteRules.episodeCandidateUrls(doc.finalUrl, query.episode)) {
            val ok = runCatching { fetchDocument(guess) }.getOrNull()
            if (ok != null && WebsiteRules.isEpisodeUrl(ok.finalUrl)) return ok.finalUrl
        }
        return matchUrl
    }

    /** extract.js `resolve` mode: the page, then up to two frames, direct media only. */
    suspend fun resolveDirect(pageUrl: String): List<String> = resolveMedia(pageUrl).map { it.url }

    /**
     * The failsafe extraction chain. Pages are visited breadth-first (the watch
     * page, then its embed frames to depth [MAX_FRAME_DEPTH], at most
     * [MAX_PAGES] fetches); at each page the stages run in order and the first
     * stage that yields direct media ends the search. Only when every static
     * stage on every reachable page comes up empty does the injected WebView
     * sniffer get its turn.
     */
    suspend fun resolveMedia(pageUrl: String, collectAll: Boolean = false): List<ResolvedMedia> {
        val out = LinkedHashMap<String, ResolvedMedia>()
        fun add(url: String, referer: String) {
            if (url !in out && WebsiteRules.guardUrl(url) != null) out[url] = ResolvedMedia(url, referer)
        }
        val maxPages = if (collectAll) MAX_PAGES_ALL else MAX_PAGES
        val embedsPerPage = if (collectAll) EMBEDS_PER_PAGE_ALL else 3
        val maxDirect = if (collectAll) MAX_DIRECT_ALL else MAX_DIRECT
        val queue = ArrayDeque<Pair<String, Int>>()
        val visited = HashSet<String>()
        val seenKeys = HashSet<String>()
        val allEmbeds = LinkedHashSet<String>()
        val productive = HashSet<String>()
        fun enqueue(u: String, depth: Int) {
            if (seenKeys.add(WebsiteRules.embedKey(u))) {
                queue.addLast(u to depth)
                if (depth > 0) allEmbeds += u
            }
        }
        enqueue(pageUrl, 0)
        // Collect-all (paste-a-link): sniff the watch page FIRST. On modern
        // SPA sites the server list lives behind JS/API calls; the sniffer's
        // fetch/XHR hooks, DOM scan and generic server clicks surface embeds
        // no static HTML scan can see, and those join the BFS queue below.
        if (collectAll && webSniff != null) {
            val beforeSniff = out.size
            runCatching { webSniff(pageUrl, true) }
                .onFailure { runCatching { android.util.Log.w("NovaFinder", "watch-page sniff (collect-all) failed", it) } }
                .getOrNull()?.let { sniffed ->
                sniffed.media.forEach { add(it, pageUrl) }
                sniffed.embeds.forEach { enqueue(it, 1) }
            }
            if (out.size > beforeSniff) productive += pageUrl
        }
        var pages = 0
        while (queue.isNotEmpty() && pages < maxPages && (collectAll || out.isEmpty())) {
            val (url, depth) = queue.removeFirst()
            if (!visited.add(url)) continue
            pages++
            val before = out.size
            val doc = runCatching { fetchDocument(url) }.getOrNull() ?: continue
            if (WebsiteRules.isM3uText(doc.text)) {
                add(doc.finalUrl, url)
                if (!collectAll) break
            } else {
                // Stage 1 — static regex over the raw HTML (original behavior).
                val watch = WebsiteRules.parseWatch(doc.text, doc.finalUrl)
                watch.direct.forEach { add(it, doc.finalUrl) }
                // Stage 2 — unpack p.a.c.k.e.r scripts, then host-config regexes.
                if (collectAll || out.isEmpty()) {
                    extractors.extractFromHtml(doc.text, doc.finalUrl).forEach { add(it.url, it.referer) }
                }
                // Stages 3-4 — per-host extractor by URL (FileMoon's includes the Byse API).
                if (collectAll || out.isEmpty()) {
                    if (extractors.supports(doc.finalUrl)) {
                        extractors.extract(doc.finalUrl, referer = url).forEach { add(it.url, it.referer) }
                    }
                    if (doc.finalUrl != url && extractors.supports(url)) {
                        extractors.extract(url, referer = url).forEach { add(it.url, it.referer) }
                    }
                }
                // Stage 4b — provider protocols: encrypted/encoded source lists
                // (VidCloud AES, VidPlay RC4+fuToken, VidSrc.to, Miruro pipe)
                // that no page-shape regex can see.
                if (collectAll || out.isEmpty()) {
                    if (providers.supports(doc.finalUrl)) {
                        providers.extract(doc.finalUrl, referer = url).forEach { add(it.url, it.referer) }
                    }
                    if (providers.supports(url)) {
                        providers.extract(url, referer = url).forEach { add(it.url, it.referer) }
                    }
                }
                if (depth < MAX_FRAME_DEPTH) {
                    watch.embeds.take(embedsPerPage).forEach { enqueue(it, depth + 1) }
                }
            }
            if (out.size > before) productive += url
            if (out.isNotEmpty() && !collectAll) break
        }
        // Stage 5 — last resort: render the page and sniff its media requests.
        if (!collectAll && out.isEmpty() && webSniff != null) {
            runCatching { webSniff(pageUrl, false) }
                .onFailure { runCatching { android.util.Log.w("NovaFinder", "watch-page sniff failed", it) } }
                .getOrNull()?.media?.forEach { add(it, pageUrl) }
        }
        // Collect-all: WebView-visit every discovered embed the static stages
        // could not crack (generic per-embed play + sniff; capped so the
        // paste budget holds). Embeds load top-level here, so sites that
        // block framing still play.
        if (collectAll && webSniff != null) {
            var visits = 0
            for (embed in allEmbeds) {
                if (visits >= MAX_SNIFF_VISITS || out.size >= maxDirect) break
                if (embed in productive) continue
                visits++
                runCatching { webSniff(embed, false) }
                    .onFailure { runCatching { android.util.Log.w("NovaFinder", "embed sniff failed for $embed", it) } }
                    .getOrNull()?.media?.forEach { add(it, embed) }
            }
        }
        return out.values.take(maxDirect).toList()
    }

    private fun toStream(site: SavedWebsite, media: String, referer: String, query: WebsiteRules.Query): Stream {
        val host = runCatching { java.net.URL(site.url).host.removePrefix("www.") }.getOrDefault(site.name)
        // Label by site AND media host: every server from one site otherwise
        // shares an identical label in the source pickers (the paste-flow
        // fix in playPasted applies here too).
        val mediaHost = runCatching { java.net.URL(media).host.removePrefix("www.") }.getOrDefault("")
        return Stream(
            url = media,
            name = site.name.ifBlank { host },
            title = query.titles.firstOrNull().orEmpty() + if (query.isSeries) " S${query.season}E${query.episode}" else "",
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(request = mapOf("Referer" to referer, "User-Agent" to WebsiteRules.BROWSER_UA)),
                bingeGroup = "website:$host"
            ),
            sourceName = site.name.ifBlank { host }.let { label ->
                if (mediaHost.isNotBlank() && mediaHost != host) "$label · $mediaHost" else label
            },
            sourceBase = site.url
        ).let { s -> if (FinderRules.classifyStream(s) is FinderRules.Verdict.Rejected) s.copy(url = null) else s }
    }

    companion object {
        private const val DOC_TIMEOUT_MS = 8_000L
        private const val SITE_BUDGET_MS = 25_000L
        private const val MAX_FRAME_DEPTH = 2
        private const val MAX_PAGES = 4
        private const val MAX_DIRECT = 6
        // Collect-all (paste-a-link) budgets: wider page/embed sweep, more
        // results kept, and a cap on per-embed WebView visits.
        private const val MAX_PAGES_ALL = 10
        private const val EMBEDS_PER_PAGE_ALL = 5
        private const val MAX_DIRECT_ALL = 24
        private const val MAX_SNIFF_VISITS = 3

        /** "example.com" -> "https://example.com/". */
        fun normaliseInput(raw: String): String {
            val t = raw.trim()
            return if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(t)) t else "https://$t"
        }
    }
}
```

### `app/src/main/java/dev/nova/tv/finder/website/WebsiteRules.kt`

```kotlin
package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.Normalizer

/**
 * The ZeroPlay website features, ported from `tv/zeroplay-debrid/api/extract.js`.
 *
 * ZeroPlay ran these on a serverless function; Nova runs them on the device.
 * Everything here is pure string work -- no network -- so each rule is a JVM
 * unit test (WebsiteRulesTest), and the network half lives in [WebsiteFinder].
 *
 * Function names match the JS so the two can be compared side by side:
 * guardUrl, parseWatch, m3uPlaylistInfo, normalizeTitle, titleScore,
 * identifyTitleCandidate, explicitEpisodeInfo, parseResultLinks,
 * searchTemplatesFromHtml, commonSearchTemplates, buildSearchUrl,
 * adjustEpisodeInUrl, episodeCandidateUrls, findEpisodeUrl.
 */
object WebsiteRules {

    const val SEARCH_PLACEHOLDER = "__ZP_Q__"
    const val MAX_BYTES = 1_500_000L
    const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36"

    private val I = RegexOption.IGNORE_CASE
    private val BLOCKED_PATH =
        Regex("""/(login|register|signup|filter|search|genre|genres|tag|tags|category|categories|type|types|year|years|status|user|profile|dmca|terms|privacy|contact|about|home)(/|\?|$)""", I)
    private val NOISE = Regex("""facebook|twitter|sharethis|googletagmanager|google\.com/recaptcha|disqus|platform-cdn""", I)
    private val MEDIA = Regex("""\.(?:m3u8|mp4|mpd|webm)(?:\?|#|$)""", I)
    private val EP_IN_URL = Regex("""(?:/(?:ep|episode)[-_/]\d+|-ep(?:isode)?-\d+|[?&](?:ep|episode|episode_id)=\d+|[?&]s=\d+&e=\d+|[?&]e=\d+&s=\d+)""", I)

    // -- url helpers ---------------------------------------------------------

    /** extract.js guardUrl + Nova's private-address guard. Null when refused. */
    fun guardUrl(raw: String?): URL? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val url = runCatching { URL(text) }.getOrNull() ?: return null
        if (url.protocol != "https" && url.protocol != "http") return null
        if (!url.host.contains('.')) return null
        if (!HttpClient.isAllowedUrl(text)) return null
        return url
    }

    fun abs(href: String, base: String): String =
        runCatching { URL(URL(base), href.trim()).toString() }.getOrDefault("")

    private fun canonicalHost(host: String) = host.lowercase().removePrefix("www.")

    fun sameSite(a: String, b: String): Boolean = runCatching {
        canonicalHost(URL(a).host) == canonicalHost(URL(b).host)
    }.getOrDefault(false)

    fun stripTags(s: String): String = s
        .replace(Regex("""<script[\s\S]*?</script>""", I), " ")
        .replace(Regex("""<style[\s\S]*?</style>""", I), " ")
        .replace(Regex("""<[^>]*>"""), " ")
        .replace(Regex("""\s+"""), " ").trim()

    fun decodeEntities(s: String): String = s
        .replace(Regex("""&#x([0-9a-f]+);""", I)) { m -> m.groupValues[1].toIntOrNull(16)?.let { cp(it) } ?: "" }
        .replace(Regex("""&#(\d+);""")) { m -> m.groupValues[1].toIntOrNull()?.let { cp(it) } ?: "" }
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&apos;", "'")
        .replace("&lt;", "<").replace("&gt;", ">")

    private fun cp(code: Int): String = runCatching { String(Character.toChars(code)) }.getOrDefault("")

    fun attr(tag: String, name: String): String {
        val m = Regex("""$name\s*=\s*"([^"]*)"""", I).find(tag) ?: Regex("""$name\s*=\s*'([^']*)'""", I).find(tag)
        return m?.let { decodeEntities(it.groupValues[1]) }.orEmpty()
    }

    fun pageTitle(html: String): String =
        Regex("""<title[^>]*>([^<]{1,220})</title>""", I).find(html)
            ?.let { decodeEntities(stripTags(it.groupValues[1])).take(160) }.orEmpty()

    // -- watch pages ---------------------------------------------------------

    data class Watch(
        val title: String,
        val embeds: List<String>,
        val direct: List<String>,
        val subtitles: List<String>,
        val servers: List<String>
    ) {
        val embed: String get() = embeds.firstOrNull().orEmpty()
    }

    fun embedScore(url: String): Int {
        var score = 0
        if (Regex("embed|player|stream|video|play|watch", I).containsMatchIn(url)) score += 30
        if (Regex("""\.(m3u8|mp4|mpd)(\?|$)""", I).containsMatchIn(url)) score -= 10
        if (Regex("vid|stream|play|tube|cloud|hide|wish|tape|moly", I).containsMatchIn(url)) score += 10
        return score
    }

    /** extract.js parseWatch: the embeds, direct media and subtitles a page carries. */
    fun parseWatch(html: String, base: String): Watch {
        val embeds = mutableListOf<String>()
        fun addEmbed(raw: String, guarded: Boolean) {
            var src = decodeEntities(raw).replace("\\/", "/").replace(Regex("""[),.;]+$"""), "")
            if (src.isEmpty() || src.equals("about:blank", true)) return
            if (src.startsWith("//")) src = "https:$src"
            src = abs(src, base)
            if (src.isEmpty() || (guarded && guardUrl(src) == null)) return
            if (NOISE.containsMatchIn(src)) return
            if (Regex("""\.(?:js|css|png|jpe?g|gif|webp|svg|ico|woff2?)(?:\?|#|$)""", I).containsMatchIn(src)) return
            if (src !in embeds) embeds += src
        }
        for (m in Regex("""<iframe\b[^>]*>""", I).findAll(html)) {
            val src = attr(m.value, "src").ifEmpty { attr(m.value, "data-src") }.ifEmpty { attr(m.value, "data-lazy-src") }
            if (src.isNotEmpty()) addEmbed(src, guarded = false)
        }
        for (m in Regex("""\bdata-(?:src|url|embed|video|link|player)\s*=\s*["']([^"']+)["']""", I).findAll(html)) {
            val candidate = abs(decodeEntities(m.groupValues[1]), base)
            if (candidate.isNotEmpty() && (embedScore(candidate) >= 30 || MEDIA.containsMatchIn(candidate))) addEmbed(candidate, true)
        }
        val normalized = html.replace("\\/", "/").replace(Regex("""\\u0026""", I), "&").replace("&amp;", "&")
        for (m in Regex("""https?://[^\s"'<>]+""", I).findAll(normalized)) {
            val c = m.value
            if (Regex("""/(?:embed|player)(?:/|\?|#|[-_])""", I).containsMatchIn(c) ||
                Regex("""[?&](?:embed|player|video)=""", I).containsMatchIn(c)
            ) addEmbed(c, true)
        }
        val sorted = embeds.filter { guardUrl(it) != null }.sortedByDescending { embedScore(it) }

        val direct = LinkedHashSet<String>()
        for (m in Regex("""<(?:video|source)\b[^>]*>""", I).findAll(html)) {
            val src = abs(attr(m.value, "src"), base)
            if (src.isNotEmpty() && MEDIA.containsMatchIn(src)) direct += src
        }
        for (m in Regex("""https?://[^\s"'<>]+?\.(?:m3u8|mp4|mpd)(?:\?[^\s"'<>]*)?""", I).findAll(normalized)) {
            direct += m.value
            if (direct.size >= 5) break
        }
        return Watch(
            title = pageTitle(html),
            embeds = sorted.take(4),
            direct = direct.filter { guardUrl(it) != null }.take(5),
            subtitles = subtitleTracks(html, base),
            servers = serverNames(html)
        )
    }

    /** Timed-text files only: `<track>` tags and .vtt/.srt strings in player config. */
    fun subtitleTracks(html: String, base: String): List<String> {
        val out = LinkedHashSet<String>()
        val pattern = Regex("""\.(?:vtt|srt|ass|ssa)(?:\?|#|$)""", I)
        fun push(src: String) {
            val url = abs(decodeEntities(src).replace("\\/", "/"), base)
            if (url.isNotEmpty() && pattern.containsMatchIn(url) && guardUrl(url) != null) out += url
        }
        Regex("""<track\b[^>]*>""", I).findAll(html).forEach { push(attr(it.value, "src")) }
        for (m in Regex("""["']([^"']+?\.(?:vtt|srt|ass|ssa)(?:\?[^"']*)?)["']""", I).findAll(html)) {
            push(m.groupValues[1]); if (out.size >= 12) break
        }
        return out.take(12)
    }

    fun serverNames(html: String): List<String> {
        val names = LinkedHashSet<String>()
        val looks = Regex("""(?:^|[\s_-])(?:server|servers|server[-_](?:item|btn|button|name|link|tab|option)|btn[-_]server|sv[-_]item)(?:$|[\s_-])""", I)
        val reject = Regex("""^(server|servers|choose|select|watch|episode|sub|dub|signup|login|register|forgot|settings?|auto(?:[-_ ]?.*)?)$""", I)
        for (m in Regex("""<(a|li|button|div|span|option)\b([^>]*)>([\s\S]{0,300}?)</\1>""", I).findAll(html)) {
            val tag = "<x ${m.groupValues[2]}>"
            val declaredServer = attr(tag, "data-server")
            val declared = declaredServer.ifEmpty { attr(tag, "data-name") }
            val classId = " " + (attr(tag, "class") + " " + attr(tag, "id")).lowercase() + " "
            val raw = decodeEntities(stripTags(declared.ifEmpty { m.groupValues[3] }))
            val t = raw.take(40)
            if (declaredServer.isEmpty() && raw.length > 40) continue
            if ((looks.containsMatchIn(classId) || declaredServer.isNotEmpty()) && t.isNotEmpty() && !reject.matches(t)) names += t
            if (names.size >= 12) break
        }
        return names.toList()
    }

    // -- m3u -----------------------------------------------------------------

    data class PlaylistInfo(val variants: List<String>, val segmentCount: Int, val duration: Int, val encrypted: Boolean, val live: Boolean)

    fun isM3uText(text: String): Boolean = text.trim().startsWith("#EXTM3U", ignoreCase = true)

    /**
     * Dedupe identity for embed/player URLs. Player iframes frequently carry
     * rotating cache-buster/token query params (project_r_ts, ts, token…)
     * for the SAME embed — identity is host + path plus meaningful params.
     */
    fun embedKey(rawUrl: String): String {
        val u = runCatching { URL(rawUrl.trim()) }.getOrNull() ?: return rawUrl
        val volatile = setOf(
            "project_r_ts", "ts", "_ts", "timestamp", "_t", "r", "rand", "_rand",
            "random", "token", "_token", "sig", "signature", "expires", "exp", "_"
        )
        val kept = u.query.orEmpty().split("&").filter { part ->
            val k = part.substringBefore("=").trim().lowercase()
            k.isNotEmpty() && k !in volatile
        }.sorted()
        val q = if (kept.isEmpty()) "" else kept.joinToString("&", "?")
        return "${u.protocol.lowercase()}://${u.host.lowercase()}${u.path.orEmpty()}$q"
    }

    fun m3uPlaylistInfo(text: String, base: String): PlaylistInfo {
        val variants = LinkedHashSet<String>()
        var pendingVariant = false
        var pendingDuration = 0.0
        var segments = 0
        var duration = 0.0
        var encrypted = false
        var live = true
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF:")) { pendingVariant = true; continue }
            if (line.startsWith("#EXTINF:")) { pendingDuration = line.substring(8).substringBefore(',').toDoubleOrNull() ?: 0.0; continue }
            if (line.startsWith("#EXT-X-KEY:") && !line.contains("METHOD=NONE", ignoreCase = true)) encrypted = true
            if (line == "#EXT-X-ENDLIST") live = false
            if (line.startsWith("#")) continue
            val url = abs(line, base)
            if (url.isEmpty()) continue
            if (pendingVariant) { variants += url; pendingVariant = false; continue }
            segments++
            duration += pendingDuration
            pendingDuration = 0.0
        }
        if (segments == 0) live = false
        return PlaylistInfo(variants.toList(), segments, Math.round(duration).toInt(), encrypted, live)
    }

    // -- titles --------------------------------------------------------------

    fun normalizeTitle(s: String): String {
        val decoded = decodeEntities(s).replace(Regex("""\s*\(source test\)\s*$""", I), "")
        return Normalizer.normalize(decoded, Normalizer.Form.NFKD)
            .replace(Regex("""[\u0300-\u036f]"""), "")
            .lowercase()
            .replace("&", " and ")
            .replace(Regex("""\b(the|a|an)\b"""), " ")
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun slugTitle(s: String) = normalizeTitle(s).replace(' ', '-')

    /** Search slugs keep articles: sites index "the-bear", not "bear". */
    fun searchSlug(s: String): String =
        Normalizer.normalize(decodeEntities(s), Normalizer.Form.NFKD)
            .replace(Regex("""[\u0300-\u036f]"""), "")
            .lowercase().replace("&", " and ")
            .replace(Regex("""[^a-z0-9]+"""), "-").trim('-')

    private fun stripSeasonSuffix(n: String) =
        n.replace(Regex("""\b(season|series|part|cour)\s+\d+\b"""), " ").replace(Regex("""\s+"""), " ").trim()

    fun explicitSeason(text: String): Int? {
        Regex("""\b(?:season|series|part|cour)\s+(\d{1,3})\b""")
            .find(normalizeTitle(text))?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        // Query-style addressing (?s=2 / ?season=2), e.g. BingeBox watch URLs.
        return Regex("""[?&](?:s|season)=(\d{1,3})\b""", I)
            .find(text)?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun tokenSet(s: String) = normalizeTitle(s).split(' ').filter { it.isNotEmpty() }.toSet()

    data class EpisodeInfo(val season: Int?, val episode: Int?)

    fun explicitEpisodeInfo(text: String): EpisodeInfo {
        val normalized = text.replace(Regex("""[_./-]+"""), " ").lowercase()
        Regex("""\bs\s*(\d{1,3})\s*e\s*(\d{1,4})\b""").find(normalized)?.let {
            return EpisodeInfo(it.groupValues[1].toInt(), it.groupValues[2].toInt())
        }
        Regex("""\bseason\s*(\d{1,3})\b[^\d]{0,24}\bepisode\s*(\d{1,4})\b""").find(normalized)?.let {
            return EpisodeInfo(it.groupValues[1].toInt(), it.groupValues[2].toInt())
        }
        val urlEp = Regex("""(?:/(?:ep|episode)[-_/]|[?&](?:ep|episode|episode_id)=|-ep(?:isode)?-)(\d{1,4})\b""", I).find(text)
        val episode = urlEp?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("""\b(?:episode|ep)\s*(\d{1,4})\b""").find(normalized)?.groupValues?.get(1)?.toIntOrNull()
        return EpisodeInfo(explicitSeason(text), episode)
    }

    data class Candidate(val title: String, val slugTitle: String, val url: String)

    data class Query(
        val titles: List<String>,
        val type: String = "movie",
        val year: String = "",
        val season: Int = 1,
        val episode: Int = 1,
        val imdb: String = ""
    ) {
        val isSeries: Boolean get() = type == "series" || type == "tv"
    }

    private fun candidateImdb(c: Candidate): String =
        Regex("""\btt\d{6,}\b""", I).find(listOf(c.title, c.slugTitle, c.url).joinToString(" "))?.value?.lowercase().orEmpty()

    /** extract.js titleScore: 0..100, with hard zeros for the wrong id or episode. */
    fun titleScore(c: Candidate, q: Query): Int {
        val ep = explicitEpisodeInfo(listOf(c.title, c.slugTitle, c.url).joinToString(" "))
        val episodeConflict = q.isSeries && ((ep.season != null && ep.season != q.season) || (ep.episode != null && ep.episode != q.episode))
        val imdb = candidateImdb(c)
        val wanted = q.imdb.lowercase()
        if (wanted.isNotEmpty() && imdb.isNotEmpty() && wanted != imdb) return 0
        if (wanted.isNotEmpty() && imdb == wanted && !episodeConflict) return 100
        if (episodeConflict) return 0
        var best = 0
        for (rawTarget in q.titles) {
            val target = normalizeTitle(rawTarget)
            if (target.isEmpty()) continue
            val targetTokens = tokenSet(target)
            for (rawCand in listOf(c.title, c.slugTitle).filter { it.isNotBlank() }) {
                val cand = normalizeTitle(rawCand)
                if (cand.isEmpty()) continue
                var score = when {
                    cand == target -> 100
                    stripSeasonSuffix(cand) == target || cand == stripSeasonSuffix(target) -> 95
                    // A one-word title ("bear") prefixing a longer one ("bear grylls") is
                    // usually a different show, so it stays under the accept line.
                    cand.startsWith("$target ") ->
                        if (targetTokens.size < 2) 72
                        else maxOf(68, 88 - (cand.split(' ').size - target.split(' ').size) * 4)
                    target.startsWith("$cand ") -> 82
                    else -> {
                        val candTokens = tokenSet(cand)
                        val hit = targetTokens.count { it in candTokens }
                        val containment = hit.toDouble() / maxOf(1, targetTokens.size)
                        val jaccard = hit.toDouble() / maxOf(1, (targetTokens + candTokens).size)
                        var s = Math.round(containment * 58 + jaccard * 34).toInt()
                        if (hit == targetTokens.size && targetTokens.size > 1) s = maxOf(s, 84)
                        s
                    }
                }
                val season = explicitSeason(rawCand)
                if (season != null) score += if (q.season == season) 3 else -22
                best = maxOf(best, score)
            }
        }
        val years = Regex("""\b(19\d{2}|20\d{2})\b""").findAll(c.title + " " + c.url).map { it.value }.toList()
        if (q.year.isNotEmpty() && years.isNotEmpty()) best += if (q.year in years) 4 else -14
        val anime = Regex("""/anime/""", I).containsMatchIn(c.url)
        if (q.type == "movie" && Regex("""/(tv|series|season|episode)(/|-)""", I).containsMatchIn(c.url) && !anime) best -= 10
        if (q.isSeries && Regex("""/movies?(/|-)""", I).containsMatchIn(c.url) && !anime) best -= 10
        if (q.isSeries && ep.episode != null && ep.episode == q.episode) best += 3
        return best.coerceIn(0, 100)
    }

    /** extract.js identifyTitleCandidate's verdict: accepted at 80 and up. */
    fun isAccepted(c: Candidate, q: Query): Boolean = titleScore(c, q) >= 80

    fun candidateSlugTitle(url: String): String = runCatching {
        val parts = URL(url).path.split('/').filter { it.isNotEmpty() }
            .map { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
        val useful = parts.filterNot {
            Regex("""^(anime|movie|movies|tv|series|show|watch|detail|info|play|title|video|episode|ep-\d+|\d+)$""", I).matches(it)
        }
        normalizeTitle(useful.joinToString(" ").replace(Regex("[-_]+"), " "))
    }.getOrDefault("")

    /** extract.js parseResultLinks: same-site, non-navigation links with a title. */
    fun parseResultLinks(html: String, base: String): List<Candidate> {
        val byUrl = LinkedHashMap<String, Candidate>()
        for (m in Regex("""<a\s[^>]*href\s*=\s*"([^"]+)"[^>]*>([\s\S]{0,1200}?)</a>""", I).findAll(html)) {
            val href = decodeEntities(m.groupValues[1])
            if (href.isEmpty() || href.startsWith("#") || href.startsWith("javascript:", true)) continue
            var url = abs(href, base)
            if (url.isEmpty() || guardUrl(url) == null || !sameSite(url, base)) continue
            val parsed = runCatching { URL(url) }.getOrNull() ?: continue
            url = url.substringBefore('#')
            if (parsed.path == "/" || parsed.path.isEmpty() || BLOCKED_PATH.containsMatchIn(parsed.path + (parsed.query?.let { "?$it" } ?: ""))) continue
            val inner = m.groupValues[2]
            val img = Regex("""<img\s[^>]*>""", I).find(inner)?.value.orEmpty()
            val open = m.value.substring(0, m.value.indexOf('>') + 1)
            val title = decodeEntities(stripTags(attr(open, "title").ifEmpty { attr(img, "alt") }.ifEmpty { inner })).take(140)
            val slug = candidateSlugTitle(url)
            if (title.length < 2 && slug.length < 2) continue
            val prior = byUrl[url]
            if (prior == null || (prior.title.isEmpty() && title.isNotEmpty()) ||
                (title.isNotEmpty() && title.length < prior.title.length && normalizeTitle(title).length >= 2)
            ) byUrl[url] = Candidate(title.ifEmpty { prior?.title.orEmpty() }, slug, url)
            if (byUrl.size >= 220) break
        }
        return byUrl.values.toList()
    }

    // -- search templates ----------------------------------------------------

    private fun addTemplate(out: MutableList<String>, template: String, base: String) {
        val t = template.replace("%7B", "{", true).replace("%7D", "}", true).replace(SEARCH_PLACEHOLDER, "{q}")
        if (!t.contains("{q}") && !t.contains("{slug}")) return
        val probe = abs(t.replace("{q}", "test").replace("{slug}", "test"), base)
        if (guardUrl(probe) == null || !sameSite(probe, base)) return
        if (t !in out) out += t
    }

    /** Rebuild a URL with one query parameter set, keeping the rest. */
    private fun withParam(url: String, name: String, value: String, extra: Map<String, String> = emptyMap()): String {
        val base = url.substringBefore('#')
        val path = base.substringBefore('?')
        val existing = base.substringAfter('?', "").split('&').filter { it.isNotEmpty() }
            .map { it.substringBefore('=') to it.substringAfter('=', "") }
            .filter { it.first != name && it.first !in extra }
        val params = existing + extra.map { it.key to URLEncoder.encode(it.value, "UTF-8") } + (name to value)
        return path + "?" + params.joinToString("&") { "${it.first}=${it.second}" }
    }

    fun searchTemplatesFromHtml(html: String, base: String): List<String> {
        val out = mutableListOf<String>()
        val names = setOf("q", "query", "search", "keyword", "keywords", "s", "title", "text", "term", "name")
        for (fm in Regex("""<form\b[^>]*>[\s\S]{0,4000}?</form>""", I).findAll(html)) {
            val form = fm.value
            val open = form.substring(0, form.indexOf('>') + 1)
            if (Regex("""method\s*=\s*["']?post""", I).containsMatchIn(open)) continue
            val inputs = Regex("""<input\b[^>]*>""", I).findAll(form).map { it.value }.toList()
            val search = inputs.firstOrNull { tag ->
                attr(tag, "name").lowercase() in names || attr(tag, "type").equals("search", true) ||
                    attr(tag, "placeholder").contains("search", true)
            } ?: continue
            val name = attr(search, "name").ifEmpty { "q" }
            val action = abs(attr(open, "action").ifEmpty { base }, base)
            if (guardUrl(action) == null) continue
            val hidden = inputs.filter { attr(it, "type").equals("hidden", true) && attr(it, "name").isNotEmpty() && attr(it, "name") != name }
                .associate { attr(it, "name") to attr(it, "value") }
            addTemplate(out, withParam(action, name, SEARCH_PLACEHOLDER, hidden), base)
        }
        for (m in Regex("""(?:href|action)\s*=\s*"([^"]*(?:search|filter)[^"]*)"""", I).findAll(html)) {
            val raw = abs(decodeEntities(m.groupValues[1]), base)
            if (guardUrl(raw) == null) continue
            val query = raw.substringAfter('?', "").split('&').map { it.substringBefore('=') }
            val key = listOf("keyword", "q", "query", "search", "s", "title").firstOrNull { it in query } ?: continue
            addTemplate(out, withParam(raw, key, SEARCH_PLACEHOLDER), base)
        }
        return out.take(8)
    }

    fun commonSearchTemplates(siteUrl: String): List<String> {
        val u = guardUrl(siteUrl) ?: return emptyList()
        val origin = "${u.protocol}://${u.authority}"
        val roots = linkedSetOf(origin, abs("./", u.toString()).trimEnd('/'))
        val suffixes = listOf("/search?keyword={q}", "/search?q={q}", "/search?query={q}", "/filter?keyword={q}", "/?s={q}", "/search/{slug}", "/search/{q}")
        return roots.filter { it.isNotEmpty() }.flatMap { root -> suffixes.map { root + it } }.distinct()
    }

    fun buildSearchUrl(template: String, query: String): String =
        template.replace("{slug}", searchSlug(query))
            .replace("{q}", URLEncoder.encode(query, "UTF-8").replace("+", "%20"))

    // -- episodes ------------------------------------------------------------

    fun adjustEpisodeInUrl(url: String, season: Int, episode: Int): String {
        var out = url
        out = out.replace(Regex("""([?&](?:ep|episode|episode_id)=)\d+""", I), "$1$episode")
        // BingeBox-style query addressing: ?s=<season>&e=<episode> (and ?season=).
        out = out.replace(Regex("""([?&](?:s|season)=)\d+""", I), "$1$season")
        out = out.replace(Regex("""([?&]e=)\d+""", I), "$1$episode")
        out = out.replace(Regex("""(/(?:ep|episode)[-_/])(\d+)(/?(?:[?#].*)?)$""", I), "$1$episode$3")
        out = out.replace(Regex("""(-ep(?:isode)?-)(\d+)(/?(?:[?#].*)?)$""", I), "$1$episode$3")
        out = out.replace(Regex("""(/season[-_/])(\d+)(/episode[-_/])(\d+)""", I), "$1$season$3$episode")
        if (Regex("""/(tv|series|show|anime)/""", I).containsMatchIn(out)) {
            out = out.replace(Regex("""(/)(\d{1,3})/(\d{1,4})(/?(?:[?#].*)?)$"""), "$1$season/$episode$4")
        }
        return out
    }

    fun episodeCandidateUrls(url: String, episode: Int): List<String> {
        val u = runCatching { URL(url) }.getOrNull() ?: return emptyList()
        if (EP_IN_URL.containsMatchIn(url)) return emptyList()
        val path = u.path.trimEnd('/')
        if (path.isEmpty()) return emptyList()
        val origin = "${u.protocol}://${u.authority}"
        return listOf("$origin$path/ep-$episode", "$origin$path/episode-$episode")
    }

    fun findEpisodeUrl(html: String, base: String, season: Int, episode: Int): String {
        fun strip(value: String): String = runCatching {
            val u = URL(value)
            "${u.protocol}://${u.authority}" + u.path
                .replace(Regex("""/(?:ep|episode)[-_/]\d+(?:/|$)""", I), "/")
                .replace(Regex("""-ep(?:isode)?-\d+(?:/|$)""", I), "/")
                .trimEnd('/')
        }.getOrDefault("")
        val baseKey = strip(base)
        var best = ""
        var bestScore = -1
        val patterns = listOf(
            Regex("""/(?:ep|episode)[-_/]$episode(?:[/?#]|$)""", I),
            Regex("""-ep(?:isode)?-$episode(?:[/?#]|$)""", I),
            Regex("""[?&](?:ep|episode|episode_id)=$episode(?:[&#]|$)""", I),
            Regex("""[?&]s=$season&e=$episode(?:[&#]|$)""", I),
            Regex("""[?&]e=$episode(?:&|[?#].*?[?&]s=$season)(?:[&#]|$)""", I),
            Regex("""[?&]season=$season&episode=$episode(?:[&#]|$)""", I)
        )
        for (m in Regex("""<a\s[^>]*href\s*=\s*"([^"]+)"[^>]*>([\s\S]{0,500}?)</a>""", I).findAll(html)) {
            val url = abs(decodeEntities(m.groupValues[1]), base)
            if (url.isEmpty() || guardUrl(url) == null || !sameSite(url, base)) continue
            val open = m.value.substring(0, m.value.indexOf('>') + 1)
            val text = normalizeTitle(attr(open, "title").ifEmpty { stripTags(m.groupValues[2]) })
            val epMatches = patterns.any { it.containsMatchIn(url) }
            val textMatches = text == "$episode" || text == "episode $episode" || text == "ep $episode"
            if (!epMatches && !textMatches) continue
            var score = if (epMatches) 60 else 40
            if (baseKey.isNotEmpty() && strip(url) == baseKey) score += 25
            explicitSeason(url)?.let { score += if (it == season) 20 else -50 }
            if (score > bestScore) { bestScore = score; best = url }
        }
        return if (bestScore >= 40) best else ""
    }

    fun isEpisodeUrl(url: String) = EP_IN_URL.containsMatchIn(url)

    fun isBlockedPath(url: String): Boolean = runCatching { BLOCKED_PATH.containsMatchIn(URL(url).path) }.getOrDefault(true)
}
```

### `app/src/main/java/dev/nova/tv/player/BufferingMeter.kt`

```kotlin
package dev.nova.tv.player

/**
 * What the buffering overlay shows: a percentage and a short reason.
 *
 * The percentage is honest about what it can know. Once playback has a
 * duration, ExoPlayer's own buffered-ahead figure is used; before that (a cold
 * start, where the container has not been parsed yet) it ramps with time, which
 * is what every other player does — an invisible spinner reads as a hang, a
 * moving number reads as progress.
 */
data class BufferingStatus(
    val percent: Int,
    val label: String = "Buffering"
)

object BufferingMeter {
    /** Buffer ExoPlayer needs before the first frame (matches the load control). */
    const val START_TARGET_MS = 1_500L

    /** How long the cold-start ramp takes to reach its ceiling. */
    const val RAMP_MS = 9_000L

    /** Never show 100%: the overlay disappears when it is true. */
    private const val CEILING = 97

    /**
     * @param bufferedAheadMs media buffered after the playhead
     * @param startTargetMs buffer needed to start
     * @param elapsedMs time since this buffering episode began
     */
    fun percent(
        bufferedAheadMs: Long,
        startTargetMs: Long = START_TARGET_MS,
        elapsedMs: Long = 0L,
        rampMs: Long = RAMP_MS
    ): Int {
        val buffered = if (startTargetMs <= 0) 0f
        else (bufferedAheadMs.toFloat() / startTargetMs).coerceIn(0f, 1f)
        val ramp = (elapsedMs.toFloat() / rampMs.coerceAtLeast(1L)).coerceIn(0f, 1f) * 0.9f
        val best = maxOf(buffered, ramp)
        return (best * 100).toInt().coerceIn(1, CEILING)
    }

    /** Keep the number moving forward inside one episode. */
    fun monotonic(previous: Int?, next: Int): Int =
        maxOf(previous ?: 0, next)
}
```

### `app/src/main/java/dev/nova/tv/player/ChromeController.kt`

```kotlin
package dev.nova.tv.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Owns the transient "hide the controls" deadline.
 *
 * One deadline, re-armed on activity — never a polling tick. Releasing the last
 * hold grants a *fresh full idle window* rather than hiding immediately, because
 * hiding on the same frame a menu closes loses the control the viewer just used.
 */
class ChromeController(
    private val scope: CoroutineScope,
    private val idleMs: Long = PlayerTimings.IDLE_MS
) {
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var idleJob: Job? = null
    private val holds = mutableSetOf<HoldReason>()

    fun update(transform: (PlayerUiState) -> PlayerUiState) {
        _state.update { current ->
            // Holds are authoritative here; the caller must not be able to drop them.
            transform(current).copy(holds = holds.toSet())
        }
    }

    /** Take a claim on the chrome. Returns a release that is safe to call twice. */
    fun hold(reason: HoldReason): () -> Unit {
        holds += reason
        idleJob?.cancel()
        publish()
        var released = false
        return {
            if (!released) {
                released = true
                holds -= reason
                publish()
                armIdle()
            }
        }
    }

    fun onUserActive() {
        _state.update { it.copy(userActive = true) }
        armIdle()
    }

    /**
     * Touch: a tap on the video hides the controls at once. Holds (an open
     * menu) still win, exactly like the idle timeout.
     */
    fun hideNow() {
        if (holds.isNotEmpty()) return
        idleJob?.cancel()
        _state.update { it.copy(userActive = false) }
    }

    private fun armIdle() {
        idleJob?.cancel()
        if (holds.isNotEmpty()) return
        idleJob = scope.launch {
            delay(idleMs)
            // Only go idle if nothing has claimed the chrome in the meantime.
            if (holds.isEmpty()) {
                _state.update { it.copy(userActive = false) }
            }
        }
    }

    private fun publish() {
        _state.update { it.copy(holds = holds.toSet()) }
    }

    fun clear() {
        holds.clear()
        idleJob?.cancel()
        idleJob = null
        publish()
    }
}
```

### `app/src/main/java/dev/nova/tv/player/ImportedTimings.kt`

```kotlin
package dev.nova.tv.player

/**
 * GENERATED — do not edit by hand.
 *
 * Imported from regularshowrigby8-create/SAVAGE-TECH-CORNER-:tv/zeroplay-debrid/lib/player-core.js by `nova/importers.py`.
 * Re-run: `python3 scripts/import_player_core.py`
 *
 * Taking the numbers from the already-proven implementation rather than
 * re-inventing them keeps the Android player and the web player in step.
 */
object ImportedTimings {
    const val IDLE_MS = 2000L
    const val IDLE_TOUCH_MS = 3000L
    const val TAP_THRESHOLD_MS = 250L
    const val TOUCH_SETTLE_MS = 500L
    const val CAPTURE_RELEASE_MS = 100L
    const val DOUBLE_TAP_MS = 280L
    const val LONG_PRESS_MS = 1500L
    const val SEEK_SETTLE_MS = 400L}

object ImportedSkipSeconds {
    const val TAP = 10000L
    const val KEY = 10000L
    const val HOLD = 30000L}

enum class ImportedHoldReason {
    LOCK,
    PAUSED,
    INTERACTING,
    MENU,
    ERROR,
    ENDED,
    CASTING
}
```

### `app/src/main/java/dev/nova/tv/player/NovaPlayer.kt`

```kotlin
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.nova.tv.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.player.engine.PlayerEngine
import dev.nova.tv.player.engine.ServerEngine
import dev.nova.tv.player.engine.PlayerEngineFactory
import dev.nova.tv.player.engine.PlayerEngineState
import dev.nova.tv.player.engine.PlayerEngineType
import dev.nova.tv.player.engine.exoplayer.NovaExoPlayerBundle
import dev.nova.tv.player.engine.exoplayer.NovaExoPlayerFactory
import dev.nova.tv.player.engine.exoplayer.compatibleSurroundTrack
import dev.nova.tv.player.engine.nextFailoverIndex
import dev.nova.tv.player.engine.safePlaybackHeaders
import dev.nova.tv.player.preload.FragmentPreloader
import dev.nova.tv.player.preload.PreloadCache
import dev.nova.tv.player.preload.PreloadMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The single player every source feeds.
 *
 * Playback is ARVIO's engine layer (`player/engine`, Apache-2.0): an ExoPlayer
 * built with ARVIO's buffer, renderer and track-selection settings, wrapped in
 * ARVIO's [PlayerEngine] so the UI reads one [PlayerEngineState] for position,
 * audio and subtitle tracks.
 *
 * Nova owns the part ARVIO kept inside its 7,000-line PlayerScreen: the ranked
 * source queue. Every stream the addons and the source finder returned is in
 * [Session.sources]; the viewer can switch with the Sources panel, and a
 * stream that fails is replaced by the next untried one automatically.
 *
 * Fixes against the previous NovaPlayer:
 *  - request headers were put in `RequestMetadata.extras`, which ExoPlayer
 *    never sends; they now go to the OkHttp data source;
 *  - the 500 ms position loop ran on the application scope forever, one more
 *    loop per title; the player now owns a scope that [release] cancels;
 *  - `isPlaying()` returned `playWhenReady`, so a buffering or failed stream
 *    read as "Playing".
 */
class NovaPlayer(
    context: Context,
    http: HttpClient,
    initialBitrateEstimate: Long = 0L,
    preferredAudioLanguage: String? = null,
    initialPreload: PreloadMode = PreloadMode.OFF
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val cache = PreloadCache.get(context)

    private val bundle: NovaExoPlayerBundle = NovaExoPlayerFactory.create(
        context, http.okHttp, http.agent,
        preferredAudioLanguage = preferredAudioLanguage,
        initialBitrateEstimate = initialBitrateEstimate,
        cache = cache
    )

    /** FastStream-style pre-download into the cache the player reads. */
    private val preloader = FragmentPreloader(cache, http.okHttp, http.agent)
    val preloadStatus: StateFlow<FragmentPreloader.Status> get() = preloader.status
    private var preloadMode: PreloadMode = initialPreload
    private var preloadTicker: Job? = null

    private val probe = StreamProbe(http.okHttp)
    private val exo: ExoPlayer = bundle.player

    /** ARVIO's engine abstraction; ExoPlayer is the only linked engine. */
    val engine: PlayerEngine =
        PlayerEngineFactory.createEngine(PlayerEngineType.EXOPLAYER, context, exo, scope)

    val engineState: StateFlow<PlayerEngineState> get() = engine.state

    /** The percentage ring both players draw while waiting; null when playing. */
    private val _buffering = MutableStateFlow<BufferingStatus?>(null)
    val buffering: StateFlow<BufferingStatus?> = _buffering.asStateFlow()
    private var bufferJob: Job? = null

    /** The source queue and what happened to it. */
    data class Session(
        val sources: List<Stream> = emptyList(),
        val index: Int = -1,
        val tried: Set<Int> = emptySet(),
        val subtitles: List<SubtitleRef> = emptyList(),
        val failure: PlaybackFailure? = null,
        /** Keep-or-change card is showing (stall escalation, see ServerEngine). */
        val stallPrompt: Boolean = false,
        /** "Source 2 failed (timeout) — trying source 3", shown for a few seconds. */
        val notice: String? = null,
        val started: Boolean = false,
        val ended: Boolean = false
    ) {
        val current: Stream? get() = sources.getOrNull(index)
    }

    private val _session = MutableStateFlow(Session())
    val session: StateFlow<Session> = _session.asStateFlow()

    /** Kept for the existing failure surface and tests. */
    private val _failure = MutableStateFlow<PlaybackFailure?>(null)
    val failure: StateFlow<PlaybackFailure?> = _failure.asStateFlow()

    private var startupJob: Job? = null
    private var noticeJob: Job? = null
    private var stallJob: Job? = null
    private val recoveredOnce = mutableSetOf<String>()
    /** Sources whose bitrate was already capped after a stall. */
    private val downshifted = mutableSetOf<String>()
    private val stalls = StallTracker()
    private val serverEngine = ServerEngine()
    private var ffJob: Job? = null
    private var currentRate = 1f
    private var ffPrevRate = 1f
    private var preloadRunning = false
    private var preloadPausedByBuffer = false
    private var lastSeekAt = 0L

    init {
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        startupJob?.cancel()
                        stallJob?.cancel()
                        endBuffering()
                        val firstStart = !_session.value.started
                        // Recovery dismisses the keep-or-change prompt silently.
                        _session.update { it.copy(started = true, stallPrompt = false) }
                        if (firstStart) {
                            HostHealth.noteSuccess(_session.value.current?.url)
                            serverEngine.noteSuccess(_session.value.current)
                            prewarmNext()
                        }
                        if (preloadPausedByBuffer) {
                            preloadPausedByBuffer = false
                            restartPreload(exo.currentPosition.coerceAtLeast(0L))
                        }
                    }
                    Player.STATE_BUFFERING -> {
                        beginBuffering()
                        // Preloading pauses the moment the video buffers so it
                        // never competes with the stream being watched; the
                        // READY branch resumes it.
                        if (preloadRunning) {
                            preloader.stop()
                            preloadPausedByBuffer = true
                            preloadRunning = false
                        }
                        if (_session.value.started) onRebuffer()
                    }
                    Player.STATE_ENDED -> {
                        stallJob?.cancel()
                        endBuffering()
                        _session.update { it.copy(ended = true) }
                    }
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (tryRecoverSameSource(error)) return
                fail(classify(error))
            }
        })
    }

    // -- source queue -------------------------------------------------------

    /** Load the whole ranked list and start at [index]. */
    fun load(
        sources: List<Stream>,
        index: Int,
        startPositionMs: Long = 0L,
        subtitles: List<SubtitleRef> = emptyList()
    ) {
        val playable = sources.filter { it.isPlayable }
        if (playable.isEmpty()) {
            fail(PlaybackFailure("no-source", "None of these sources can be played here.", retryable = false))
            return
        }
        val start = index.coerceIn(0, playable.lastIndex)
        stalls.reset()
        downshifted.clear()
        clearQualityCeiling()
        serverEngine.resetForTitle()
        _session.value = Session(sources = playable, index = start, tried = setOf(start), subtitles = subtitles)
        prepareCurrent(startPositionMs)
    }

    /**
     * Sources keep arriving after Play (slow addons, the finders). Add the
     * new ones to the end of the failover queue without touching playback.
     */
    fun appendSources(more: List<Stream>) {
        val current = _session.value
        val known = current.sources.mapNotNull { it.url }.toHashSet()
        val fresh = more.filter { it.isPlayable && it.url !in known }
        if (fresh.isEmpty()) return
        // Sources can arrive before there is a session to append to (Play was
        // pressed with nothing playable yet). Dropping them left the viewer on
        // the "no source" screen until another Play press.
        if (current.sources.isEmpty()) {
            _failure.value = null
            _session.value = Session(sources = fresh, index = 0, tried = setOf(0), subtitles = current.subtitles)
            prepareCurrent(0L)
            return
        }
        // Server-first: website streams arriving late (the websites are
        // the slow producers, so they usually land after Play) jump directly
        // behind the playing source in the failover queue instead of after
        // every secondary. Current playback is untouched either way.
        val serverFresh = fresh.filter { it.isWebsiteServer }
        val restFresh = fresh.filter { !it.isWebsiteServer }
        val merged = current.sources.toMutableList().apply {
            addAll(current.index + 1, serverFresh)
            addAll(restFresh)
        }
        // tried holds INDICES into sources. Inserting behind the playing
        // source shifts every later source by serverFresh.size, so remap
        // those entries -- otherwise tried points at the wrong streams and
        // a fresh server can land on a tried index and be skipped forever
        // by nextFailoverIndex.
        val shift = serverFresh.size
        val remappedTried = if (shift == 0) current.tried else current.tried.mapNotNull { i ->
            if (i > current.index) i + shift else i
        }.toSet()
        _session.value = current.copy(sources = merged, tried = remappedTried)
        // Every source had failed; the first new one gets its turn.
        if (current.failure != null) {
            _failure.value = null
            selectSource(if (serverFresh.isNotEmpty()) current.index + 1 else current.sources.size)
        }
    }

    fun durationMs(): Long = exo.duration.takeIf { it > 0 } ?: 0L

    /** The viewer picked another source; keep their place in the film. */
    fun selectSource(index: Int) {
        val current = _session.value
        if (index !in current.sources.indices) return
        val resumeAt = if (current.started) exo.currentPosition.coerceAtLeast(0L) else 0L
        _session.value = current.copy(index = index, tried = current.tried + index, failure = null, stallPrompt = false, notice = null, ended = false)
        stalls.reset()
        resetQualityForSourceChange()
        prepareCurrent(resumeAt)
    }

    // -- anti-buffering -------------------------------------------------------

    /** The player's Preload button: Off → Preload → Multi-thread → Off. */
    fun setPreload(mode: PreloadMode) {
        preloadMode = mode
        restartPreload()
    }

    fun preloadMode(): PreloadMode = preloadMode

    /**
     * Start preloading as soon as a source is prepared, not at READY: the
     * opening fragments land on disk while ExoPlayer is still opening the
     * container, which is the difference between an instant start and a
     * spinner. The head window needs no duration, so nothing waits here.
     */
    private fun restartPreload(startPositionMs: Long = 0L) {
        preloadTicker?.cancel()
        preloadPausedByBuffer = false
        preloader.stop()
        preloader.playheadMs = startPositionMs
        preloader.durationMs = 0
        val stream = _session.value.current ?: return
        val url = stream.url ?: return
        val kind = (FinderRules.classifyStream(stream) as? FinderRules.Verdict.Playable)?.kind
        when {
            preloadMode == PreloadMode.OFF -> { preloadRunning = false; preloader.waiting(PreloadMode.OFF); return }
            // HLS / DASH fetch their own segments ahead, and the cache data
            // source still serves them; byte-range preloading is for files.
            kind != FinderRules.StreamKind.DIRECT -> { preloadRunning = false; preloader.unavailable(preloadMode); return }
        }
        preloader.start(preloadMode, url, stream.requestHeaders.safePlaybackHeaders(), 0)
        preloadRunning = true
        // The workers run off the main thread; ExoPlayer may only be read on it.
        preloadTicker = scope.launch {
            while (true) {
                preloader.playheadMs = exo.currentPosition.coerceAtLeast(0)
                preloader.durationMs = exo.duration.takeIf { it > 0 } ?: 0
                delay(PRELOAD_TICK_MS)
            }
        }
    }

    // -- buffering meter ------------------------------------------------------

    private fun beginBuffering() {
        if (bufferJob?.isActive == true) return
        val startedAt = System.currentTimeMillis()
        _buffering.value = BufferingStatus(percent = 1, label = "Starting playback")
        bufferJob = scope.launch {
            while (true) {
                val ahead = (exo.bufferedPosition - exo.currentPosition).coerceAtLeast(0L)
                val elapsedMs = System.currentTimeMillis() - startedAt
                val raw = BufferingMeter.percent(ahead, elapsedMs = elapsedMs)
                val shown = BufferingMeter.monotonic(_buffering.value?.percent, raw)
                val session = _session.value
                val pre = preloader.status.value
                _buffering.value = BufferingStatus(
                    percent = shown,
                    label = when {
                        session.notice != null -> session.notice!!
                        !session.started && elapsedMs >= STILL_CONNECTING_MS -> "Still connecting…"
                        !session.started -> "Starting playback"
                        pre.sequential -> "Buffering · caching file"
                        pre.active -> "Buffering · ${pre.workers} ${if (pre.workers == 1) "connection" else "connections"}"
                        else -> "Buffering"
                    }
                )
                delay(BUFFER_TICK_MS)
            }
        }
    }

    private fun endBuffering() {
        bufferJob?.cancel()
        bufferJob = null
        _buffering.value = null
    }

    /**
     * Watchdog: a single rebuffer longer than [StallTracker.LONG_STALL_MS], or
     * [StallTracker.MAX_STALLS] rebuffers inside a minute, means this host
     * cannot keep up. Switch to the next healthy source at the same position
     * instead of letting the viewer watch a spinner.
     */
    private fun onRebuffer() {
        val now = System.currentTimeMillis()
        // A seek always buffers; that is the viewer's doing, not the host's.
        if (now - lastSeekAt < SEEK_GRACE_MS) return
        if (stalls.note(now)) {
            switchForStall()
            return
        }
        stallJob?.cancel()
        stallJob = scope.launch {
            delay(StallTracker.LONG_STALL_MS)
            if (exo.playbackState == Player.STATE_BUFFERING) switchForStall()
        }
    }

    private fun switchForStall() {
        stallJob?.cancel()
        val current = _session.value
        val stream = current.current
        // Blame the source only when the measured link could have carried
        // it; a slow link is answered with lower quality, not abandonment.
        val neededBps = runCatching { exo.videoFormat?.bitrate ?: 0 }.getOrDefault(0)
        if (serverEngine.blameStall(bundle.bandwidthMeter.bitrateEstimate, neededBps.toLong())) {
            HostHealth.noteStall(stream?.url)
            serverEngine.noteStall(stream)
        }
        // Fallback ladder, cheapest fix first: ask the same source for a lower
        // bitrate (ExoPlayer re-selects without re-preparing), and only move to
        // another host when even that keeps stalling.
        if (serverEngine.isLocked(stream)) {
            // Locked: never abandoned automatically. Lower quality and say so.
            if (downshiftQuality(stream?.url)) stalls.reset()
            _session.update { it.copy(notice = "Source locked — staying on it") }
            showNoticeBriefly()
            return
        }
        if (downshiftQuality(stream?.url)) {
            stalls.reset()
            _session.update { it.copy(notice = "Lowering quality to keep playing") }
            showNoticeBriefly()
            return
        }
        val next = nextFailoverIndex(current.sources, current.index, current.tried)
        if (next < 0) return // nothing better to go to; keep buffering
        if (!current.stallPrompt) {
            // Ask before abandoning the chosen source: keep (locks it for
            // this title) or change (resumes at the same spot). The card's
            // countdown changes for the viewer if they do nothing.
            _session.update { it.copy(stallPrompt = true) }
            return
        }
        // Prompt already on screen and still stalling: the decision
        // belongs to the card (keep / change / countdown expiry).
    }

    /** Viewer chose to stay: lock this source for the rest of the title. */
    fun keepCurrentSource() {
        serverEngine.lock(_session.value.current)
        stalls.reset()
        _session.update { it.copy(stallPrompt = false, notice = "Source locked for this title") }
        showNoticeBriefly()
    }

    /** Viewer chose to move, or the keep-or-change countdown ran out. */
    fun changeSourceAfterStall() {
        val current = _session.value
        if (!current.stallPrompt) return
        _session.update { it.copy(stallPrompt = false) }
        val next = nextFailoverIndex(current.sources, current.index, current.tried)
        if (next < 0) return
        performSwitch(next, exo.currentPosition.coerceAtLeast(0L), "Switching to a faster source")
    }

    private fun performSwitch(next: Int, resumeAt: Long, notice: String) {
        val current = _session.value
        stalls.reset()
        _session.value = current.copy(
            index = next,
            tried = current.tried + next,
            failure = null,
            stallPrompt = false,
            notice = notice
        )
        showNoticeBriefly()
        resetQualityForSourceChange()
        prepareCurrent(resumeAt)
    }

    /** Open connections to the next two failover sources while this one plays. */
    /**
     * Second anti-buffering fallback: cap the video bitrate the measured link
     * can actually sustain. Adaptive streams switch down by themselves, but a
     * progressive file has no switch — the track selector has to be told.
     */
    private fun downshiftQuality(url: String?): Boolean {
        if (url == null || url in downshifted) return false
        // A single-track file has nothing to switch down to. Capping there would
        // only delay the source switch and promise a fix that cannot happen.
        if (videoTrackCount() <= 1) return false
        val estimate = bundle.bandwidthMeter.bitrateEstimate.takeIf { it > 0 } ?: return false
        val cap = (estimate * BITRATE_MARGIN).toInt().coerceAtLeast(MIN_BITRATE_CAP)
        val currentCap = exo.trackSelectionParameters.maxVideoBitrate
        downshifted += url
        if (currentCap <= cap) return false
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setMaxVideoBitrate(cap)
            .build()
        return true
    }

    private fun videoTrackCount(): Int {
        val tracks = exo.currentTracks
        return tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }.sumOf { it.length }
    }

    /**
     * A source switch starts uncapped: a bitrate ceiling chosen for the host
     * that kept stalling must not follow the viewer onto a faster one.
     */
    private fun resetQualityForSourceChange() {
        downshifted.clear()
        clearQualityCeiling()
    }

    private fun clearQualityCeiling() {
        runCatching {
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .setMaxVideoBitrate(Integer.MAX_VALUE)
                .build()
        }
    }

    private fun prewarmNext() {
        val s = _session.value
        val upcoming = generateSequence(s.index) { i ->
            nextFailoverIndex(s.sources, i, s.tried + i).takeIf { it >= 0 && it != s.index }
        }.drop(1).take(PREWARM_COUNT).mapNotNull { s.sources.getOrNull(it) }.filter { !serverEngine.isKnownBad(it) }.toList()
        scope.launch { upcoming.forEach { probe.prewarm(it) } }
    }

    /** Retry the current source from where it stopped. */
    fun retry() {
        val current = _session.value
        _session.value = current.copy(failure = null)
        prepareCurrent(exo.currentPosition.coerceAtLeast(0L))
    }

    fun setSubtitles(subtitles: List<SubtitleRef>) {
        if (subtitles == _session.value.subtitles) return
        _session.update { it.copy(subtitles = subtitles) }
        // Sideloaded files are part of the MediaItem, so re-prepare in place.
        // The preloader is left running: a caption arriving must not throw away
        // fragments that are already in flight.
        if (_session.value.current != null && _session.value.started) {
            prepareCurrent(exo.currentPosition.coerceAtLeast(0L), keepPlaying = exo.playWhenReady, restartPreload = false)
        }
    }

    private fun prepareCurrent(startPositionMs: Long, keepPlaying: Boolean = true, restartPreload: Boolean = true) {
        val stream = _session.value.current ?: return
        val url = stream.url ?: return
        // A new source restarts the preloader once it is READY.
        preloadTicker?.cancel()
        preloader.waiting(preloadMode)
        _failure.value = null
        _session.update { it.copy(failure = null, started = false, ended = false) }

        bundle.setRequestHeaders(stream.requestHeaders.safePlaybackHeaders())
        val kind = (FinderRules.classifyStream(stream) as? FinderRules.Verdict.Playable)?.kind
        val item = MediaItem.Builder()
            .setUri(url)
            .apply {
                when (kind) {
                    FinderRules.StreamKind.HLS -> setMimeType(MimeTypes.APPLICATION_M3U8)
                    FinderRules.StreamKind.DASH -> setMimeType(MimeTypes.APPLICATION_MPD)
                    else -> Unit
                }
                val subs = _session.value.subtitles.mapIndexed { i, sub ->
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                        .setId("ext:$i")
                        .setMimeType(subtitleMime(sub.url))
                        .setLanguage(sub.lang.ifBlank { null })
                        .setLabel(sub.label)
                        .build()
                }
                if (subs.isNotEmpty()) setSubtitleConfigurations(subs)
            }
            .build()
        exo.setMediaSource(bundle.mediaSource(item, progressive = kind == FinderRules.StreamKind.DIRECT), startPositionMs)
        exo.prepare()
        exo.playWhenReady = keepPlaying
        // A new prepare is a new buffering episode: without this the ring would
        // hold the previous episode's 97% through a failover.
        endBuffering()
        beginBuffering()
        if (restartPreload) restartPreload(startPositionMs)
        armStartupTimeout()
    }

    /**
     * A dead CDN link often never errors, it just never answers. ARVIO times
     * out the first frame and moves on; so does Nova.
     */
    private fun armStartupTimeout() {
        startupJob?.cancel()
        startupJob = scope.launch {
            delay(STARTUP_TIMEOUT_MS)
            if (!_session.value.started && _session.value.failure == null) {
                fail(PlaybackFailure("timeout", "The stream did not start.", retryable = true))
            }
        }
    }

    /** Move to the next untried source, or surface the failure if none is left. */
    private fun fail(problem: PlaybackFailure) {
        startupJob?.cancel()
        stallJob?.cancel()
        endBuffering()
        val current = _session.value
        // Only genuine network problems count against a host; codec and
        // container failures say nothing about the server.
        if (serverEngine.isNetworkFailure(problem.reason)) {
            HostHealth.noteFailure(current.current?.url)
            serverEngine.noteNetworkFailure(current.current)
        }
        val resumeAt = if (current.started) exo.currentPosition.coerceAtLeast(0L) else 0L
        // A locked source is never abandoned automatically: surface the
        // failure and let the viewer choose (manual switching still works).
        val next = if (serverEngine.isLocked(current.current)) -1
            else nextFailoverIndex(current.sources, current.index, current.tried)
        if (next >= 0) {
            _session.value = current.copy(
                index = next,
                tried = current.tried + next,
                failure = null,
                stallPrompt = false,
                notice = "Trying another source"
            )
            showNoticeBriefly()
            resetQualityForSourceChange()
            // Keep the viewer's place: a source that dies mid-film resumes there.
            prepareCurrent(resumeAt)
        } else {
            _failure.value = problem
            _session.value = current.copy(failure = problem, stallPrompt = false, notice = null)
        }
    }

    private fun showNoticeBriefly() {
        noticeJob?.cancel()
        noticeJob = scope.launch {
            delay(NOTICE_MS)
            _session.update { it.copy(notice = null) }
        }
    }

    /**
     * ARVIO's audio recovery ladder, in order: block a crashed audio decoder
     * and use the software one; pick a compatible AC-3 track when surround
     * output fails; fall back from passthrough to PCM. Each runs once per
     * source and keeps the viewer's position.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun tryRecoverSameSource(error: PlaybackException): Boolean {
        val source = _session.value.current?.url ?: return false
        val exoError = error as? ExoPlaybackException
        val decoderName = (exoError?.cause as? androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException)
            ?.codecInfo?.name
            ?: (exoError?.cause as? androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException)?.codecInfo?.name
        val audioRenderer = exoError?.type == ExoPlaybackException.TYPE_RENDERER &&
            exoError.rendererFormat?.sampleMimeType?.let { MimeTypes.isAudio(it) } == true
        if (audioRenderer && decoderName != null && bundle.renderers.blockAudioDecoder(decoderName, exoError?.rendererFormat)) {
            return restartInPlace()
        }
        val outputFailure = error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
        val failedFormat = exoError?.rendererFormat ?: exo.audioFormat
        if (outputFailure && recoveredOnce.add("surround:$source")) {
            val alternate = compatibleSurroundTrack(failedFormat, exo.currentTracks)
            if (alternate != null) {
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .setOverrideForType(alternate).build()
                return restartInPlace()
            }
        }
        if (outputFailure && bundle.renderers.blockAudioPassthrough(failedFormat)) {
            return restartInPlace()
        }
        return false
    }

    private fun restartInPlace(): Boolean {
        val resumeAt = exo.currentPosition.coerceAtLeast(0L)
        val keepPlaying = exo.playWhenReady
        exo.stop()
        exo.prepare()
        exo.seekTo(resumeAt)
        exo.playWhenReady = keepPlaying
        return true
    }

    // -- transport ----------------------------------------------------------

    /** The engine, for the one thing Compose cannot do: attach a Surface. */
    val player: ExoPlayer get() = exo

    /** True only while frames are actually advancing. */
    fun isPlaying(): Boolean = exo.isPlaying

    fun play() = engine.play()
    fun pause() = engine.pause()
    fun togglePlay() = engine.togglePlayPause()

    fun seekBy(deltaMs: Long) {
        lastSeekAt = System.currentTimeMillis()
        cancelFastForward()
        val stream = _session.value.current
        val target = when (val result = seekBy(exo.currentPosition, deltaMs, exo.duration)) {
            is SeekResult.SeekedTo -> result.targetMs
            is SeekResult.Clamped -> result.targetMs
            is SeekResult.Ignored -> return
        }
        if (stream != null && serverEngine.seekable(stream) == false) {
            seekOnUnseekable(stream, target, deltaMs)
            return
        }
        engine.seekTo(target)
        if (stream != null) scheduleSeekCheck(stream, target)
    }

    /**
     * The skipping ladder for a host that cannot jump: land inside what
     * is already buffered, else switch to a source that can (resuming
     * at the exact target), else double-speed through a short hop,
     * else say so. A forward skip never sends the viewer backwards.
     */
    private fun seekOnUnseekable(stream: Stream, targetMs: Long, deltaMs: Long) {
        when {
            targetMs <= exo.bufferedPosition -> {
                engine.seekTo(targetMs)
                scheduleSeekCheck(stream, targetMs)
            }
            deltaMs > 0L -> {
                val alt = nextSeekableIndex(_session.value)
                if (alt >= 0) {
                    performSwitch(alt, targetMs, "Switching source to skip")
                } else if (deltaMs <= SHORT_FF_MAX_MS) {
                    fastForwardTo(targetMs)
                } else {
                    _session.update { it.copy(notice = "This source can't skip ahead here") }
                    showNoticeBriefly()
                }
            }
            else -> {
                _session.update { it.copy(notice = "This source can't skip back") }
                showNoticeBriefly()
            }
        }
    }

    /** Next untried source not already proven unable to skip. */
    private fun nextSeekableIndex(session: Session): Int {
        if (session.sources.isEmpty()) return -1
        for (step in 1 until session.sources.size) {
            val index = (session.index + step).mod(session.sources.size)
            if (index in session.tried || index == session.index) continue
            if (serverEngine.seekable(session.sources[index]) != false) return index
        }
        return -1
    }

    /** Short forward hop at double speed on a source that cannot jump. */
    private fun fastForwardTo(targetMs: Long) {
        ffPrevRate = currentRate
        engine.setPlaybackSpeed(2f)
        ffJob = scope.launch {
            while (true) {
                delay(FF_CHECK_MS)
                if (exo.currentPosition >= targetMs || !exo.isPlaying) break
            }
            ffJob = null
            engine.setPlaybackSpeed(ffPrevRate)
        }
    }

    private fun cancelFastForward() {
        if (ffJob != null) {
            ffJob?.cancel()
            ffJob = null
            engine.setPlaybackSpeed(ffPrevRate)
        }
    }

    /**
     * Learn whether this host honoured the seek: if the playhead is not
     * near the target shortly after, it restarted from the beginning.
     */
    private fun scheduleSeekCheck(stream: Stream, targetMs: Long) {
        scope.launch {
            delay(SEEK_CHECK_MS)
            val now = _session.value.current ?: return@launch
            if (now.url != stream.url) return@launch
            if (exo.playbackState != Player.STATE_READY || !exo.isPlaying) return@launch
            val honoured = kotlin.math.abs(exo.currentPosition - targetMs) <= SEEK_TOLERANCE_MS
            serverEngine.noteSeek(stream, honoured)
        }
    }

    fun setRate(rate: Float) {
        currentRate = rate.coerceIn(0.25f, 3f)
        engine.setPlaybackSpeed(currentRate)
    }

    /**
     * Global playback ceiling: auto allows 4K only when the measured
     * connection can sustain it; 1080p / 4k cap the rendition size.
     * Independent of the stall-downshift bitrate cap, and survives
     * source switches (only the bitrate cap resets per source).
     */
    fun setQualityCeiling(ceiling: String) {
        val (maxW, maxH) = when (ceiling) {
            "1080p" -> 1920 to 1080
            "4k" -> 3840 to 2160
            else -> {
                val estimate = bundle.bandwidthMeter.bitrateEstimate
                if (estimate > 0 && estimate < AUTO_4K_MIN_BPS) 1920 to 1080
                else Int.MAX_VALUE to Int.MAX_VALUE
            }
        }
        runCatching {
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .setMaxVideoSize(maxW, maxH)
                .build()
        }
    }

    fun resumePosition(): Long = exo.currentPosition.coerceAtLeast(0L)

    fun release() {
        preloadTicker?.cancel()
        preloader.release()
        startupJob?.cancel()
        stallJob?.cancel()
        noticeJob?.cancel()
        ffJob?.cancel()
        endBuffering()
        engine.release()
        exo.release()
        scope.cancel()
    }

    /** Turn an engine error into a reason the caller can act on. */
    private fun classify(error: PlaybackException): PlaybackFailure = classifyError(error.errorCode, error.message)

    companion object {
        /**
         * With probed sources a dead start is obvious sooner than ARVIO's
         * 20 s: drop it after 8 s, and say "still connecting" from 4 s so
         * the screen never looks frozen.
         */
        const val STARTUP_TIMEOUT_MS = 8_000L
        const val SHORT_FF_MAX_MS = 60_000L
        private const val AUTO_4K_MIN_BPS = 25_000_000L
        private const val FF_CHECK_MS = 250L
        private const val SEEK_CHECK_MS = 1_500L
        private const val SEEK_TOLERANCE_MS = 5_000L
        private const val STILL_CONNECTING_MS = 4_000L
        private const val PREWARM_COUNT = 2
        private const val SEEK_GRACE_MS = 4_000L
        private const val NOTICE_MS = 4_000L
        private const val PRELOAD_TICK_MS = 500L
        private const val BUFFER_TICK_MS = 150L
        private const val BITRATE_MARGIN = 0.7
        private const val MIN_BITRATE_CAP = 600_000

        internal fun classifyError(code: Int, message: String?): PlaybackFailure = when (code) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                PlaybackFailure("bad-http", "The server refused this stream.", retryable = false)
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                PlaybackFailure("network", "Network unreachable.", retryable = true)
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                PlaybackFailure("timeout", "The stream timed out.", retryable = true)
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ->
                PlaybackFailure("container", "This format cannot be decoded.", retryable = false)
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
                PlaybackFailure("decoder", "The device decoder rejected this stream.", retryable = false)
            else -> PlaybackFailure("unknown", message ?: "Playback failed.", retryable = true)
        }

        /** ARVIO defaults unknown subtitle files to SubRip; so does Nova. */
        internal fun subtitleMime(url: String): String {
            val path = url.substringBefore('?').lowercase()
            return when {
                path.endsWith(".vtt") -> MimeTypes.TEXT_VTT
                path.endsWith(".ass") || path.endsWith(".ssa") -> MimeTypes.TEXT_SSA
                path.endsWith(".ttml") || path.endsWith(".dfxp") -> MimeTypes.APPLICATION_TTML
                else -> MimeTypes.APPLICATION_SUBRIP
            }
        }
    }
}

/**
 * Counts rebuffers in a sliding minute. Pure, so the thresholds are tested.
 */
class StallTracker {
    private val times = ArrayDeque<Long>()

    /** Record a rebuffer; true when the source should be abandoned. */
    fun note(now: Long): Boolean {
        times.addLast(now)
        while (times.isNotEmpty() && now - times.first() > WINDOW_MS) times.removeFirst()
        return times.size >= MAX_STALLS
    }

    fun reset() = times.clear()

    companion object {
        const val WINDOW_MS = 60_000L
        const val MAX_STALLS = 3
        const val LONG_STALL_MS = 8_000L
    }
}

data class PlaybackFailure(
    val reason: String,
    val message: String,
    val retryable: Boolean
)
```

### `app/src/main/java/dev/nova/tv/player/PlaybackRates.kt`

```kotlin
package dev.nova.tv.player

/**
 * Speeds the player cycles through, normal first so "Speed" means 1x until the
 * viewer changes it.
 */
val PlaybackRates = listOf(1f, 1.25f, 1.5f, 2f, 0.75f)

/** The speed after [current]; an unknown rate restarts the cycle. */
fun nextPlaybackRate(current: Float): Float {
    val index = PlaybackRates.indexOfFirst { kotlin.math.abs(it - current) < 0.01f }
    return PlaybackRates[(if (index < 0) 0 else index + 1) % PlaybackRates.size]
}

/** "1x", "1.25x" — no pointless decimal on a whole number. */
fun formatPlaybackRate(rate: Float): String =
    if (rate % 1f == 0f) "${rate.toInt()}x" else "${rate}x"
```

### `app/src/main/java/dev/nova/tv/player/PlayerState.kt`

```kotlin
package dev.nova.tv.player

/**
 * Chrome visibility as a predicate over state, not a timer that mutates a flag.
 *
 * The rule is lifted from video.js v10 `controls.ts` `computeVisible()`: controls
 * are shown when something holds them, or the media is not playing, or the user
 * is active. A paused film must never hide its own controls, or the viewer is
 * stranded with no way to resume.
 */
enum class HoldReason { LOCK, PAUSED, INTERACTING, MENU, ERROR, ENDED, CASTING, BUFFERING }

data class PlayerUiState(
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val ended: Boolean = false,
    val error: String? = null,
    val menuOpen: Boolean = false,
    val holds: Set<HoldReason> = emptySet(),
    val userActive: Boolean = true,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float = 1f,
    val muted: Boolean = false,
    val playbackRate: Float = 1f
) {
    /** video.js: any hold, or paused, or ended, or errored, or menu open wins. */
    val chromeVisible: Boolean
        get() = when {
            holds.isNotEmpty() -> true
            ended -> true
            error != null -> true
            menuOpen -> true
            !playing -> true
            buffering -> userActive
            else -> userActive
        }

    val progress: Float
        get() = if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
}

/** Seek response shapes, matching what the browser player already uses. */
sealed interface SeekResult {
    data class SeekedTo(val targetMs: Long) : SeekResult
    data class Clamped(val targetMs: Long, val bound: String) : SeekResult
    data class Ignored(val reason: String) : SeekResult
}

/**
 * Timings are imported, not invented here.
 *
 * `ImportedTimings.kt` is generated by `python/scripts/import_player_core.py`
 * from the web player that these values were tuned against. Keeping this object
 * as a thin alias means the Android player follows the proven implementation,
 * and re-running the import updates both without a second place to edit.
 */
object PlayerTimings {
    const val IDLE_MS = ImportedTimings.IDLE_MS
    const val IDLE_TOUCH_MS = ImportedTimings.IDLE_TOUCH_MS
    const val TAP_THRESHOLD_MS = ImportedTimings.TAP_THRESHOLD_MS
    const val TOUCH_SETTLE_MS = ImportedTimings.TOUCH_SETTLE_MS
    const val CAPTURE_RELEASE_MS = ImportedTimings.CAPTURE_RELEASE_MS
    const val DOUBLE_TAP_MS = ImportedTimings.DOUBLE_TAP_MS
    const val LONG_PRESS_MS = ImportedTimings.LONG_PRESS_MS
    const val SEEK_SETTLE_MS = ImportedTimings.SEEK_SETTLE_MS
}

object SkipSeconds {
    const val TAP = ImportedSkipSeconds.TAP
    const val KEY = ImportedSkipSeconds.KEY
    const val HOLD = ImportedSkipSeconds.HOLD
}

fun seekBy(positionMs: Long, deltaMs: Long, durationMs: Long): SeekResult {
    if (durationMs <= 0L) return SeekResult.Ignored("duration unknown")
    val target = positionMs + deltaMs
    return when {
        target < 0L -> SeekResult.Clamped(0L, "start")
        target > durationMs -> SeekResult.Clamped(durationMs, "end")
        else -> SeekResult.SeekedTo(target)
    }
}
```

### `app/src/main/java/dev/nova/tv/player/StreamProbe.kt`

```kotlin
package dev.nova.tv.player
import kotlin.math.pow

import dev.nova.tv.data.model.Stream
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.player.engine.safePlaybackHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * What one short read of a stream told us.
 *
 * [bytesPerSecond] is measured over the first [StreamProbe.SAMPLE_BYTES] after
 * the first byte, which is the number that predicts buffering: a host that
 * answers fast but trickles data stalls ten minutes in.
 */
data class ProbeResult(
    val ok: Boolean,
    val status: Int = 0,
    val ttfbMs: Long = -1,
    val bytesPerSecond: Long = -1,
    /** From Content-Range / Content-Length; 0 when the server did not say. */
    val totalBytes: Long = 0
)

/**
 * Anti-buffering, step one: before anything plays, read the first 256 kB of
 * the best candidates in parallel and keep only the ones that are alive, under
 * the size cap and fast enough for their own bitrate.
 *
 * ARVIO warms connections (`warmHttpConnection`) and reorders by host health
 * after the fact; probing first means the stream that starts is the one that
 * will keep playing.
 */
class StreamProbe(baseClient: OkHttpClient) {

    private val client = baseClient.newBuilder()
        .connectTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(PROBE_TIMEOUT_MS + 1_000, TimeUnit.MILLISECONDS)
        .build()

    private val cache = ConcurrentHashMap<String, Pair<Long, ProbeResult>>()

    suspend fun probe(stream: Stream): ProbeResult {
        val url = stream.url ?: return ProbeResult(ok = false)
        val key = cacheKey(stream, url)
        cache[key]?.let { (at, result) -> if (System.currentTimeMillis() - at < CACHE_MS) return result }
        val result = withTimeoutOrNull(PROBE_TIMEOUT_MS + 1_500) { read(stream, url) } ?: ProbeResult(ok = false)
        cache[key] = System.currentTimeMillis() to result
        HostHealth.noteProbe(url, result)
        return result
    }

    /** Probe the first [limit] streams, [CONCURRENCY] at a time. */
    suspend fun probeAll(streams: List<Stream>, limit: Int = DEFAULT_LIMIT): Map<String, ProbeResult> = coroutineScope {
        val gate = Semaphore(CONCURRENCY)
        streams.take(limit).mapNotNull { s -> s.url?.let { it to s } }
            .distinctBy { (url, s) -> cacheKey(s, url) }
            .map { (url, s) -> async { url to gate.withPermit { probe(s) } } }
            .awaitAll().toMap()
    }

    /**
     * The same URL through two different proxies is two different hosts: a
     * cache keyed by URL alone served one host's probe result to the other.
     */
    private fun cacheKey(stream: Stream, url: String): String = url + "|" + stream.requestHeaders.hashCode()

    /**
     * ARVIO warmHttpConnection: a one-byte range request so the TLS session
     * and connection are pooled before a failover needs them.
     */
    suspend fun prewarm(stream: Stream) {
        val url = stream.url ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(request(stream, url, "bytes=0-1")).execute().close()
            }
        }
    }

    private suspend fun read(stream: Stream, url: String): ProbeResult = withContext(Dispatchers.IO) {
        val kind = (FinderRules.classifyStream(stream) as? FinderRules.Verdict.Playable)?.kind
        val adaptive = kind == FinderRules.StreamKind.HLS || kind == FinderRules.StreamKind.DASH
        val started = System.nanoTime()
        runCatching {
            client.newCall(request(stream, url, if (adaptive) null else "bytes=0-${SAMPLE_BYTES - 1}")).execute().use { response ->
                val status = response.code
                if (status !in 200..299) return@use ProbeResult(ok = false, status = status)
                val body = response.body ?: return@use ProbeResult(ok = false, status = status)
                val source = body.source()
                // First byte.
                if (!source.request(1)) return@use ProbeResult(ok = false, status = status)
                val firstByteAt = System.nanoTime()
                val ttfb = (firstByteAt - started) / 1_000_000
                if (adaptive) {
                    // A playlist is small and says nothing about segment speed;
                    // being alive and quick to answer is what matters.
                    return@use ProbeResult(ok = true, status = status, ttfbMs = ttfb)
                }
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                if (contentType.startsWith("text/html")) return@use ProbeResult(ok = false, status = status, ttfbMs = ttfb)
                val wanted = if (status == 206) SAMPLE_BYTES.toLong() else minOf(SAMPLE_BYTES.toLong(), body.contentLength().takeIf { it > 0 } ?: SAMPLE_BYTES.toLong())
                source.request(wanted)
                val read = minOf(source.buffer.size, wanted)
                val elapsedNs = (System.nanoTime() - firstByteAt).coerceAtLeast(1_000_000)
                val total = totalFrom(response.header("Content-Range"), if (status == 200) body.contentLength() else -1)
                ProbeResult(
                    ok = true,
                    status = status,
                    ttfbMs = ttfb,
                    bytesPerSecond = if (read >= MIN_SAMPLE_BYTES) read * 1_000_000_000 / elapsedNs else -1,
                    totalBytes = total
                )
            }
        }.getOrElse { ProbeResult(ok = false) }
    }

    private fun request(stream: Stream, url: String, range: String?): Request =
        Request.Builder().url(url).apply {
            stream.requestHeaders.safePlaybackHeaders().forEach { (k, v) -> header(k, v) }
            if (range != null) header("Range", range)
        }.build()

    companion object {
        const val SAMPLE_BYTES = 256 * 1024
        private const val MIN_SAMPLE_BYTES = 32 * 1024L
        const val PROBE_TIMEOUT_MS = 4_000L
        const val CONCURRENCY = 6
        const val DEFAULT_LIMIT = 10
        private const val CACHE_MS = 5 * 60_000L

        /** "bytes 0-262143/1234567" -> 1234567; falls back to Content-Length on a 200. */
        fun totalFrom(contentRange: String?, contentLength: Long): Long {
            val total = contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()
            return total ?: contentLength.coerceAtLeast(0)
        }
    }
}

/**
 * Per-host track record for this session, after ARVIO's
 * notePlaybackHostSuccess / notePlaybackHostFailure. A host that stalled or
 * failed is tried later; one that started cleanly is tried first.
 */
object HostHealth {
    private data class Record(
        var ok: Int = 0,
        var failed: Int = 0,
        var stalled: Int = 0,
        var lastTouchMs: Long = 0L
    )

    private val hosts = ConcurrentHashMap<String, Record>()

    fun host(url: String?): String =
        runCatching { java.net.URI(url ?: "").host?.lowercase()?.removePrefix("www.") }.getOrNull().orEmpty()

    private fun record(url: String?) =
        hosts.getOrPut(host(url)) { Record() }.also { it.lastTouchMs = System.currentTimeMillis() }

    fun noteSuccess(url: String?) = synchronized(this) { record(url).ok++ }
    fun noteFailure(url: String?) = synchronized(this) { record(url).failed++ }
    fun noteStall(url: String?) = synchronized(this) { record(url).stalled++ }

    fun noteProbe(url: String, result: ProbeResult) {
        if (!result.ok) noteFailure(url)
    }

    /**
     * Positive is good. Bounded, so one host cannot dominate the ranking
     * forever — and reputation fades with a half-life, so a host that
     * failed a while ago counts for less and can win its way back.
     */
    fun score(url: String?): Int = synchronized(this) {
        val r = hosts[host(url)] ?: return 0
        val ageMs = (System.currentTimeMillis() - r.lastTouchMs).coerceAtLeast(0L)
        if (ageMs > DECAY_HALF_LIFE_MS * 4) return 0
        val raw = r.ok * 10 - r.failed * 25 - r.stalled * 15
        val decayed = (raw * 0.5.pow(ageMs.toDouble() / DECAY_HALF_LIFE_MS.toDouble())).toInt()
        decayed.coerceIn(-60, 30)
    }

    /** At or below this score a host is treated as known-bad this session. */
    const val KNOWN_BAD_SCORE = -25

    private const val DECAY_HALF_LIFE_MS = 10 * 60_000L

    fun reset() = hosts.clear()
}
```

### `app/src/main/java/dev/nova/tv/player/StreamRanker.kt`

```kotlin
package dev.nova.tv.player

import dev.nova.tv.data.model.Stream
import dev.nova.tv.finder.DualAudio
import dev.nova.tv.finder.FinderRules

/**
 * Orders sources for anti-buffering, not for the biggest number.
 *
 * Pure, so every rule is a unit test (StreamRankerTest). The inputs are what
 * the app knows before pressing play: the stream itself, the probe, the host's
 * record this session, and the source that played the last episode.
 *
 * Rules, in order of weight:
 *  1. Dead, torrent, page, and anything over 5 GB never appear.
 *  2. Throughput headroom: measured bytes/s against the file's own bitrate
 *     (size x 8 / runtime). Under 1.3x will stall; it goes to the bottom.
 *  3. The source family that worked last time (bingeGroup, then addon) --
 *     WuPlay and ARVIO both continue a series on the same source.
 *  4. Quality, with 720p as the standard: it buffers less than 1080p or 4K on
 *     a phone or a TV stick. 1080p and 2160p are still offered, ranked below
 *     the preferred quality, and the preference is user-settable.
 *  5. Adaptive streams (HLS/DASH) get a small bonus: they step down instead
 *     of stalling when the network dips.
 */
object StreamRanker {

    data class Context(
        val probes: Map<String, ProbeResult> = emptyMap(),
        val runtimeSeconds: Int = 0,
        val preferredGroup: String? = null,
        val preferredSource: String? = null,
        val hostScore: (String?) -> Int = { 0 },
        /** Opened from Dual Audio: English-plus-original releases go first. */
        val preferDualAudio: Boolean = false,
        /** Standard play target: 720p unless changed in Settings. */
        val preferredQuality: String = DEFAULT_QUALITY
    )

    /** Streams that may be offered at all. */
    fun eligible(stream: Stream, probe: ProbeResult?): Boolean {
        if (!stream.isPlayable) return false
        if (probe != null && !probe.ok) return false
        if (probe != null && probe.totalBytes > FinderRules.MAX_FILE_BYTES) return false
        return true
    }

    fun rank(streams: List<Stream>, ctx: Context): List<Stream> =
        streams
            .distinctBy { it.url.orEmpty().trim() to it.requestHeaders }
            .filter { eligible(it, ctx.probes[it.url]) }
            .map { it to score(it, ctx) }
            .sortedByDescending { it.second }
            .map { it.first }

    fun score(stream: Stream, ctx: Context): Int {
        val probe = ctx.probes[stream.url]
        var score = qualityScore(stream.quality)
        if (ctx.preferredQuality.isNotBlank() && !ctx.preferredQuality.equals("auto", ignoreCase = true)) {
            score += qualityPreference(stream.quality, ctx.preferredQuality)
        }
        val kind = (FinderRules.classifyStream(stream) as? FinderRules.Verdict.Playable)?.kind
        if (kind == FinderRules.StreamKind.HLS || kind == FinderRules.StreamKind.DASH) {
            score += 15
            // Extra preference when the measured link comfortably exceeds
            // what this rendition needs (nominal bitrates by resolution).
            val bps = (probe?.bytesPerSecond ?: 0L) * 8
            val needed = nominalBitrateBps(stream.quality)
            if (bps > 0 && needed > 0) {
                val margin = bps.toDouble() / needed.toDouble()
                score += when {
                    margin >= 2.5 -> 20
                    margin >= 1.8 -> 10
                    else -> 0
                }
            }
        }

        val size = maxOf(stream.sizeBytes, probe?.totalBytes ?: 0)
        val headroom = headroom(size, ctx.runtimeSeconds, probe?.bytesPerSecond ?: -1)
        score += when {
            headroom == null -> 0
            headroom >= 3.0 -> 60
            headroom >= 1.8 -> 35
            headroom >= MIN_HEADROOM -> 10
            else -> -120
        }
        if (probe != null && probe.ok) {
            score += 25
            if (probe.ttfbMs >= 0) score -= (probe.ttfbMs / 100).toInt().coerceAtMost(40)
        }
        if (size in 1..FinderRules.MAX_FILE_BYTES) score += 5

        val group = stream.behaviorHints?.bingeGroup
        if (ctx.preferredGroup != null && group == ctx.preferredGroup) score += 60
        else if (ctx.preferredSource != null && stream.sourceBase == ctx.preferredSource) score += 40

        if (ctx.preferDualAudio && DualAudio.hasEnglishPlusOther(stream)) score += 90

        score += ctx.hostScore(stream.url)
        if (stream.requestHeaders.isEmpty()) score += 3
        return score
    }

    /** throughput / bitrate, or null when either side is unknown. */
    fun headroom(sizeBytes: Long, runtimeSeconds: Int, bytesPerSecond: Long): Double? {
        if (sizeBytes <= 0 || runtimeSeconds <= 0 || bytesPerSecond <= 0) return null
        val bitrateBytes = sizeBytes.toDouble() / runtimeSeconds
        return bytesPerSecond / bitrateBytes
    }

    /** bits/s estimate to seed ExoPlayer's bandwidth meter, or 0 for "let it measure". */
    fun bandwidthEstimate(probe: ProbeResult?): Long =
        probe?.bytesPerSecond?.takeIf { it > 0 }?.times(8)?.coerceIn(500_000, 200_000_000) ?: 0

    /** Typical bitrate a rendition of this resolution needs, bits/s. */
    private fun nominalBitrateBps(quality: String): Long = when (FinderRules.qualityRank(quality)) {
        in 2000..4400 -> 25_000_000L
        in 1080..1999 -> 10_000_000L
        in 700..1079 -> 5_000_000L
        in 480..699 -> 2_500_000L
        in 1..479 -> 1_200_000L
        else -> 0L
    }

    fun qualityScore(quality: String): Int = when (FinderRules.qualityRank(quality)) {
        in 1080..1440 -> 100
        in 2000..4400 -> 75
        in 700..1079 -> 80
        in 1..699 -> 45
        else -> 60
    }

    /**
     * Bonus for matching the standard-play quality. Large enough that the
     * preferred rendition beats a healthier-looking 1080p/4K source, while an
     * otherwise much better source can still win.
     */
    fun qualityPreference(quality: String, preferred: String): Int {
        val want = FinderRules.qualityRank(preferred)
        if (want <= 0) return 0
        val got = FinderRules.qualityRank(quality)
        if (got <= 0) return -10
        return when {
            got == want -> 70
            got > 1440 -> -45 // 4K costs bandwidth for no visible gain on a phone
            got > want -> -20 // 1080p when 720p is the target
            else -> -35 // 480p and below
        }
    }

    const val DEFAULT_QUALITY = "720p"
    const val MIN_HEADROOM = 1.3
}
```

### `app/src/main/java/dev/nova/tv/player/SubtitleStyle.kt`

```kotlin
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.nova.tv.player

import android.graphics.Color
import android.graphics.Typeface
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView

/**
 * Caption styling that blends captions into the picture instead of sitting on
 * top of it in the player's factory default.
 *
 * The presets are the ones subtitle users actually ask for:
 *  - Cinema: white text in a soft translucent box, slightly above the bottom
 *    edge, so it reads over both dark and bright scenes without covering the
 *    picture the way a solid box does;
 *  - Outline: no box at all, a black outline instead — the BBC/iPlayer
 *    approach, which never hides the image;
 *  - Minimal: white with a drop shadow, for people who want captions to be
 *    barely there;
 *  - High contrast: yellow on solid black, for low-vision viewing.
 *
 * The size, box opacity and how far the captions sit from the bottom edge are
 * all adjustable, and embedded styles are ignored so the settings always win.
 */
enum class CaptionTone(val label: String) {
    CINEMA("Cinema"),
    OUTLINE("Outline"),
    MINIMAL("Minimal"),
    HIGH_CONTRAST("High contrast");

    fun next(): CaptionTone = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromString(name: String?): CaptionTone =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: CINEMA
    }
}

/**
     * Independent caption axes (the four [CaptionTone] presets now only
     * seed the defaults for installs that predate the axes). Fonts are
     * the platform faces; "rounded" has no Android system face and is
     * honestly not offered — condensed uses the system condensed family
     * when the device ships one. Border thickness is not variable in
     * media3, so the choices are the real edge types.
     */
enum class CaptionFont(val label: String) {
    DEFAULT("Sans"),
    BOLD("Sans bold"),
    SERIF("Serif"),
    MONOSPACE("Monospace"),
    CONDENSED("Condensed");

    fun next(): CaptionFont = entries[(ordinal + 1) % entries.size]
    fun typeface(): Typeface = when (this) {
        DEFAULT -> Typeface.DEFAULT
        BOLD -> Typeface.DEFAULT_BOLD
        SERIF -> Typeface.SERIF
        MONOSPACE -> Typeface.MONOSPACE
        CONDENSED -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
    }

    companion object {
        fun fromString(name: String?): CaptionFont? =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

enum class CaptionTextColor(val label: String, val colorValue: Int) {
    WHITE("White", Color.WHITE),
    YELLOW("Yellow", Color.YELLOW),
    CYAN("Cyan", Color.argb(255, 0, 229, 255)),
    GREEN("Green", Color.argb(255, 105, 240, 174)),
    ORANGE("Orange", Color.argb(255, 255, 171, 64));

    fun next(): CaptionTextColor = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromString(name: String?): CaptionTextColor? =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

enum class CaptionBorder(val label: String) {
    NONE("None"),
    OUTLINE("Outline"),
    SHADOW("Soft shadow"),
    RAISED("Raised"),
    DEPRESSED("Depressed");

    fun next(): CaptionBorder = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromString(name: String?): CaptionBorder? =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

data class SubtitleStyle(
    /** 80..150, 100 = player default. */
    val sizePercent: Int = 100,
    /** 0..100 opacity of the caption box. */
    val backgroundPercent: Int = 55,
    /** How far from the bottom edge the captions sit, in percent of height. */
    val bottomPercent: Int = 8,
    val tone: CaptionTone = CaptionTone.CINEMA,
    val font: CaptionFont = CaptionFont.DEFAULT,
    val textColor: CaptionTextColor = CaptionTextColor.WHITE,
    val border: CaptionBorder = CaptionBorder.NONE
) {
    fun nextSize(): SubtitleStyle {
        val i = SIZES.indexOf(sizePercent).takeIf { it >= 0 } ?: 1
        return copy(sizePercent = SIZES[(i + 1) % SIZES.size])
    }

    fun nextBackground(): SubtitleStyle {
        val i = BACKGROUNDS.indexOf(backgroundPercent).takeIf { it >= 0 } ?: 2
        return copy(backgroundPercent = BACKGROUNDS[(i + 1) % BACKGROUNDS.size])
    }

    fun nextBottom(): SubtitleStyle {
        val i = BOTTOMS.indexOf(bottomPercent).takeIf { it >= 0 } ?: 2
        return copy(bottomPercent = BOTTOMS[(i + 1) % BOTTOMS.size])
    }

    fun nextTone(): SubtitleStyle = copy(tone = tone.next())

    fun nextFont(): SubtitleStyle = copy(font = font.next())
    fun nextTextColor(): SubtitleStyle = copy(textColor = textColor.next())
    fun nextBorder(): SubtitleStyle = copy(border = border.next())

    val sizeLabel: String get() = "$sizePercent%"
    val backgroundLabel: String get() = if (backgroundPercent <= 0) "No box" else "$backgroundPercent%"
    val bottomLabel: String get() = "$bottomPercent% up"

    companion object {
        val SIZES = listOf(80, 100, 115, 130, 150, 175)
        val BACKGROUNDS = listOf(0, 35, 55, 75, 100)
        val BOTTOMS = listOf(3, 5, 8, 12, 16)

        /** media3's DEFAULT_TEXT_SIZE_FRACTION: the 100% baseline. */
        const val BASE_TEXT_FRACTION = 0.0533f

        fun from(sizePercent: Int, backgroundPercent: Int, bottomPercent: Int, tone: String?): SubtitleStyle =
            from(sizePercent, backgroundPercent, bottomPercent, tone, null, null, null)

        /**
         * Axes not yet stored derive from the legacy tone preset, so an
         * established Cinema/Outline/Minimal/High-contrast choice keeps
         * looking exactly as it did before the axes existed.
         */
        fun from(
            sizePercent: Int,
            backgroundPercent: Int,
            bottomPercent: Int,
            tone: String?,
            font: String?,
            textColor: String?,
            border: String?
        ): SubtitleStyle {
            val legacy = CaptionTone.fromString(tone)
            return SubtitleStyle(
                sizePercent = sizePercent,
                backgroundPercent = backgroundPercent,
                bottomPercent = bottomPercent,
                tone = legacy,
                font = CaptionFont.fromString(font) ?: when (legacy) {
                    CaptionTone.HIGH_CONTRAST -> CaptionFont.BOLD
                    else -> CaptionFont.DEFAULT
                },
                textColor = CaptionTextColor.fromString(textColor) ?: when (legacy) {
                    CaptionTone.HIGH_CONTRAST -> CaptionTextColor.YELLOW
                    else -> CaptionTextColor.WHITE
                },
                border = CaptionBorder.fromString(border) ?: when (legacy) {
                    CaptionTone.OUTLINE -> CaptionBorder.OUTLINE
                    CaptionTone.MINIMAL -> CaptionBorder.SHADOW
                    else -> CaptionBorder.NONE
                }
            )
        }
    }
}

fun SubtitleStyle.toCaptionStyle(): CaptionStyleCompat {
    val background = if (backgroundPercent <= 0) Color.TRANSPARENT
        else Color.argb(backgroundPercent * 255 / 100, 0, 0, 0)
    val (edgeType, edgeColor) = when (border) {
        CaptionBorder.NONE -> CaptionStyleCompat.EDGE_TYPE_NONE to Color.TRANSPARENT
        CaptionBorder.OUTLINE -> CaptionStyleCompat.EDGE_TYPE_OUTLINE to Color.BLACK
        CaptionBorder.SHADOW -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW to Color.BLACK
        CaptionBorder.RAISED -> CaptionStyleCompat.EDGE_TYPE_RAISED to Color.BLACK
        CaptionBorder.DEPRESSED -> CaptionStyleCompat.EDGE_TYPE_DEPRESSED to Color.BLACK
    }
    return CaptionStyleCompat(textColor.colorValue, background, Color.TRANSPARENT, edgeType, edgeColor, font.typeface())
}

/**
 * Apply to a PlayerView's subtitle view. Embedded styles are disabled on
 * purpose: a track that ships its own font and colour would otherwise ignore
 * every setting here.
 */
fun PlayerView.applySubtitleStyle(style: SubtitleStyle) {
    val view = subtitleView ?: return
    view.setApplyEmbeddedStyles(false)
    view.setApplyEmbeddedFontSizes(false)
    view.setStyle(style.toCaptionStyle())
    view.setFractionalTextSize(SubtitleStyle.BASE_TEXT_FRACTION * (style.sizePercent / 100f))
    view.setBottomPaddingFraction((style.bottomPercent / 100f).coerceIn(0f, 0.5f))
}
```

### `app/src/main/java/dev/nova/tv/player/engine/PlayerEngine.kt`

```kotlin
// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original path:
//   app/src/main/kotlin/com/arflix/tv/ui/screens/player/engine/PlayerEngine.kt
// Changes for Nova are listed in nova-tv/android/THIRD_PARTY_NOTICES.md.
package dev.nova.tv.player.engine

import kotlinx.coroutines.flow.StateFlow

/**
 * Engine-agnostic interface for media playback (ExoPlayer, MPV, VLC, etc.).
 * UI layers (Mobile & TV) interact purely with this abstraction.
 */
interface PlayerEngine {
    val engineType: PlayerEngineType
    val state: StateFlow<PlayerEngineState>

    fun play()
    fun pause()
    fun togglePlayPause()
    fun seekTo(positionMs: Long)
    fun seekBy(deltaMs: Long) {
        val current = state.value.currentPositionMs
        val duration = state.value.durationMs
        val target = if (duration > 0L) (current + deltaMs).coerceIn(0L, duration) else (current + deltaMs).coerceAtLeast(0L)
        seekTo(target)
    }
    fun setPlaybackSpeed(speed: Float)
    fun setResizeMode(mode: ResizeMode)
    fun cycleResizeMode() {
        val next = when (state.value.resizeMode) {
            ResizeMode.AUTO -> ResizeMode.FIT
            ResizeMode.FIT -> ResizeMode.STRETCH
            ResizeMode.STRETCH -> ResizeMode.CROP
            ResizeMode.CROP -> ResizeMode.AUTO
        }
        setResizeMode(next)
    }
    /** -1 = auto. Default no-op so alternate engines stay compatible. */
    fun selectVideoTrack(index: Int) {}
    fun selectAudioTrack(index: Int)
    fun selectSubtitleTrack(track: SubtitleTrackItem?)
    fun setAudioDelayMs(delayMs: Long)
    fun setVolume(volume: Float)
    fun release()
}
```

### `app/src/main/java/dev/nova/tv/player/engine/PlayerEngineFactory.kt`

```kotlin
// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original path:
//   app/src/main/kotlin/com/arflix/tv/ui/screens/player/engine/PlayerEngineFactory.kt
// Changes for Nova are listed in nova-tv/android/THIRD_PARTY_NOTICES.md.
package dev.nova.tv.player.engine

import android.content.Context
import androidx.media3.exoplayer.ExoPlayer
import dev.nova.tv.player.engine.exoplayer.ExoPlayerEngine
import kotlinx.coroutines.CoroutineScope

object PlayerEngineFactory {
    fun createEngine(
        type: PlayerEngineType,
        context: Context,
        exoPlayer: ExoPlayer,
        scope: CoroutineScope
    ): PlayerEngine {
        return when (type) {
            PlayerEngineType.EXOPLAYER -> ExoPlayerEngine(exoPlayer, scope)
            // Nova links no MPV or VLC bindings either; both fall back, as in ARVIO.
            PlayerEngineType.MPV, PlayerEngineType.VLC -> ExoPlayerEngine(exoPlayer, scope)
        }
    }
}
```

### `app/src/main/java/dev/nova/tv/player/engine/PlayerEngineModels.kt`

```kotlin
// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original path:
//   app/src/main/kotlin/com/arflix/tv/ui/screens/player/engine/PlayerEngineModels.kt
// Changes for Nova are listed in nova-tv/android/THIRD_PARTY_NOTICES.md.
package dev.nova.tv.player.engine

import androidx.compose.runtime.Immutable

enum class ResizeMode(val label: String) {
    AUTO("Auto"),
    FIT("Fit to Screen"),
    STRETCH("Stretch"),
    CROP("Crop");

    companion object {
        fun fromString(str: String?): ResizeMode {
            if (str.isNullOrBlank()) return AUTO
            return when (str.trim().lowercase()) {
                "auto" -> AUTO
                "fit", "fit to screen" -> FIT
                "fill", "stretch" -> STRETCH
                "zoom", "crop" -> CROP
                else -> entries.firstOrNull { it.name.equals(str, ignoreCase = true) || it.label.equals(str, ignoreCase = true) } ?: AUTO
            }
        }
    }
}

enum class PlayerPlaybackState {
    IDLE,
    BUFFERING,
    READY,
    ENDED
}

@Immutable
data class AudioTrackItem(
    val id: String,
    val index: Int,
    val label: String? = null,
    val language: String? = null,
    val isDefault: Boolean = false,
    val mimeType: String? = null,
    val channelCount: Int = 0,
    val sampleRate: Int = 0
) {
    fun displayLabel(): String {
        return label?.takeIf { it.isNotBlank() }
            ?: language?.takeIf { it.isNotBlank() }
            ?: "Audio ${index + 1}"
    }
}

@Immutable
data class VideoTrackItem(
    val id: String,
    val index: Int,
    val width: Int = 0,
    val height: Int = 0,
    val bitrate: Int = 0,
    val frameRate: Float = 0f
) {
    /** "1080p · 8.0 Mbps" — the label the quality menu shows. */
    fun displayLabel(): String {
        val res = when {
            height >= 2000 -> "4K"
            height > 0 -> "${height}p"
            width > 0 -> "${width}w"
            else -> "Video"
        }
        val br = if (bitrate > 0) " · ${bitrate / 1_000_000}.${(bitrate % 1_000_000) / 100_000} Mbps" else ""
        return res + br
    }
}

data class SubtitleTrackItem(
    val id: String,
    val label: String? = null,
    val language: String? = null,
    val isDefault: Boolean = false,
    val isExternal: Boolean = false
) {
    fun displayLabel(): String {
        return label?.takeIf { it.isNotBlank() }
            ?: language?.takeIf { it.isNotBlank() }
            ?: "Track"
    }
}

@Immutable
data class PlayerEngineState(
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val hasPlaybackStarted: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val resizeMode: ResizeMode = ResizeMode.AUTO,
    val audioTracks: List<AudioTrackItem> = emptyList(),
    val selectedAudioIndex: Int = 0,
    val subtitleTracks: List<SubtitleTrackItem> = emptyList(),
    val selectedSubtitleTrack: SubtitleTrackItem? = null,
    val videoTracks: List<VideoTrackItem> = emptyList(),
    /** -1 = auto (engine chooses). */
    val selectedVideoIndex: Int = -1,
    val volume: Float = 1.0f,
    val isMuted: Boolean = false,
    val audioDelayMs: Long = 0L,
    val errorMessage: String? = null
)
```

### `app/src/main/java/dev/nova/tv/player/engine/PlayerEngineType.kt`

```kotlin
// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original path:
//   app/src/main/kotlin/com/arflix/tv/ui/screens/player/engine/PlayerEngineType.kt
// Changes for Nova are listed in nova-tv/android/THIRD_PARTY_NOTICES.md.
package dev.nova.tv.player.engine

enum class PlayerEngineType(val displayName: String) {
    EXOPLAYER("ExoPlayer"),
    MPV("MPV"),
    VLC("VLC");

    companion object {
        fun fromString(name: String?): PlayerEngineType {
            return entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: EXOPLAYER
        }
    }
}
```

### `app/src/main/java/dev/nova/tv/player/engine/ServerEngine.kt`

```kotlin
// Concepts adapted from ARVIO (https://github.com/ProdigyV21/ARVIO,
// Apache License 2.0). Nova additions are listed in
// nova-tv/android/THIRD_PARTY_NOTICES.md. Upstream references:
//   ui/screens/player/PlayerSourceDiscovery.kt
//     (eligiblePlayerAutoplayStreams / SequentialStreamCandidates:
//      candidate batches are accepted one at a time and judged on the
//      exact request identity, incl. headers)
//   ui/screens/details/AutoPlaySourcePlanner.kt
//     (per-title autoplay planning kept out of the player surface)
// Nova's ServerEngine is the playback-side home for server decisions:
// request-scoped health with decay, stall blame adjudication, the
// per-title source lock behind the keep-or-change prompt, known-bad
// pre-connect skipping, and per-host seekability memory for the
// skipping ladder. Pure decision logic only — no player or UI types —
// so every rule here is unit-testable without a device.
package dev.nova.tv.player.engine

import dev.nova.tv.data.model.Stream
import kotlin.math.pow

/**
 * Server-related playback handling for one player: health memory keyed
 * by exact request identity (URL + headers, via [playbackRequestIdentity]
 * from SourceFailoverPolicy), decaying over time so a recovered source
 * is trusted again; stall blame only when the measured link could have
 * carried the stream; a per-title lock; and seekability per host.
 *
 * Host-level reputation across titles stays in HostHealth (the ranker
 * reads it); this engine answers the in-session questions: have we
 * already failed this exact request, is this source locked, can this
 * host skip?
 */
class ServerEngine {

    private data class Record(
        var ok: Int = 0,
        var failed: Int = 0,
        var stalled: Int = 0,
        var lastTouchMs: Long = 0L
    )

    // Bounded LRU-style (access-order) so a marathon session cannot grow
    // these without limit; the eldest entry is evicted past MAX_ENTRIES.
    private val records = object : LinkedHashMap<PlaybackRequestIdentity, Record>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<PlaybackRequestIdentity, Record>
        ): Boolean = size > MAX_ENTRIES
    }
    private val seekableByHost = object : LinkedHashMap<String, Boolean>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>): Boolean =
            size > MAX_ENTRIES
    }

    /** Identity of the source the viewer chose to keep for this title. */
    @Volatile private var lockedIdentity: PlaybackRequestIdentity? = null

    // -- title scope ---------------------------------------------------------

    /** A new title starts unlocked; health and seekability carry over. */
    fun resetForTitle() {
        lockedIdentity = null
    }

    fun lock(stream: Stream?) {
        lockedIdentity = stream?.let { playbackRequestIdentity(it) }
    }

    fun unlock() {
        lockedIdentity = null
    }

    fun isLocked(stream: Stream?): Boolean {
        val locked = lockedIdentity ?: return false
        return stream != null && playbackRequestIdentity(stream) == locked
    }

    val hasLock: Boolean get() = lockedIdentity != null

    // -- health --------------------------------------------------------------

    fun noteSuccess(stream: Stream?, nowMs: Long = System.currentTimeMillis()) {
        val key = stream?.let { playbackRequestIdentity(it) } ?: return
        synchronized(this) { touch(key, nowMs).ok++ }
    }

    /** Caller gates on [isNetworkFailure]: codec/audio failures never land here. */
    fun noteNetworkFailure(stream: Stream?, nowMs: Long = System.currentTimeMillis()) {
        val key = stream?.let { playbackRequestIdentity(it) } ?: return
        synchronized(this) { touch(key, nowMs).failed++ }
    }

    fun noteStall(stream: Stream?, nowMs: Long = System.currentTimeMillis()) {
        val key = stream?.let { playbackRequestIdentity(it) } ?: return
        synchronized(this) { touch(key, nowMs).stalled++ }
    }

    /**
     * Decayed health of this exact request. Positive is good. Records
     * fade with a [HALF_LIFE_MS] half-life, so a source that failed ten
     * minutes ago counts for half and is fully forgiven after ~40.
     */
    fun score(stream: Stream?, nowMs: Long = System.currentTimeMillis()): Int {
        val key = stream?.let { playbackRequestIdentity(it) } ?: return 0
        return synchronized(this) {
            val record = records[key] ?: return 0
            decayed(record, nowMs)
        }
    }

    /** Recently failed hard enough that pre-connecting it is wasted bandwidth. */
    fun isKnownBad(stream: Stream?, nowMs: Long = System.currentTimeMillis()): Boolean =
        score(stream, nowMs) <= KNOWN_BAD_SCORE

    /**
     * ARVIO's candidate-acceptance rule, adapted: a batch counts only if
     * it carries a playable source that is not already known-bad.
     */
    fun acceptBatch(streams: List<Stream>, nowMs: Long = System.currentTimeMillis()): Boolean =
        streams.any { it.isPlayable && !isKnownBad(it, nowMs) }

    private fun touch(key: PlaybackRequestIdentity, nowMs: Long): Record =
        records.getOrPut(key) { Record() }.also { it.lastTouchMs = nowMs }

    private fun decayed(record: Record, nowMs: Long): Int {
        val age = (nowMs - record.lastTouchMs).coerceAtLeast(0L)
        if (age > HALF_LIFE_MS * 4) return 0
        val raw = record.ok * 10 - record.failed * 25 - record.stalled * 15
        val factor = 0.5.pow(age.toDouble() / HALF_LIFE_MS.toDouble())
        return (raw * factor).toInt()
    }

    // -- stall adjudication ----------------------------------------------------

    /**
     * A stall counts against the source only when the measured link
     * could have carried this stream — otherwise the link is the
     * problem and the answer is to lower quality, not to blame (and
     * abandon) the host. Unknown measurement keeps today's behaviour:
     * blame, because a probed source that stalls with no contrary
     * evidence is most likely itself slow.
     */
    fun blameStall(measuredBps: Long, neededBps: Long): Boolean {
        if (measuredBps <= 0L || neededBps <= 0L) return true
        return measuredBps >= STALL_BLAME_RATIO * neededBps
    }

    /** Only genuine network problems count against a host. */
    fun isNetworkFailure(reason: String): Boolean =
        reason == REASON_NETWORK || reason == REASON_TIMEOUT || reason == REASON_BAD_HTTP

    // -- seekability ------------------------------------------------------------

    /** null = never tested on this host. Keyed by host: signed URLs rotate. */
    fun seekable(stream: Stream?): Boolean? {
        val host = hostOf(stream?.url) ?: return null
        return synchronized(this) { seekableByHost[host] }
    }

    fun noteSeek(stream: Stream?, honoured: Boolean) {
        val host = hostOf(stream?.url) ?: return
        synchronized(this) { seekableByHost[host] = honoured }
    }

    private fun hostOf(url: String?): String? =
        url?.let { runCatching { java.net.URI(it).host?.lowercase() }.getOrNull() }
            ?.removePrefix("www.")?.takeIf { it.isNotBlank() }

    companion object {
        const val HALF_LIFE_MS = 10 * 60_000L
        const val KNOWN_BAD_SCORE = -25
        const val MAX_ENTRIES = 256
        const val STALL_BLAME_RATIO = 0.75

        const val REASON_NETWORK = "network"
        const val REASON_TIMEOUT = "timeout"
        const val REASON_BAD_HTTP = "bad-http"
    }
}
```

### `app/src/main/java/dev/nova/tv/player/engine/SourceFailoverPolicy.kt`

```kotlin
// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original path:
//   app/src/main/kotlin/com/arflix/tv/ui/screens/player/SourceFailoverPolicy.kt
// Changes for Nova are listed in nova-tv/android/THIRD_PARTY_NOTICES.md.
package dev.nova.tv.player.engine

import dev.nova.tv.data.model.Stream
import java.util.Locale

internal data class PlaybackRequestIdentity(val url: String, val headers: Map<String, String>) {
    // Identities are for in-memory comparison, never diagnostics: headers may contain credentials.
    override fun toString(): String = "PlaybackRequestIdentity(redacted)"
}

private fun isSafePlaybackHeader(name: String, value: String): Boolean =
    name.isNotBlank() && value.isNotBlank() &&
        name.all { ch -> ch.code in 33..126 &&
            ch !in setOf('(', ')', '<', '>', '@', ',', ';', ':', '\\', '"', '/', '[', ']', '?', '=', '{', '}') } &&
        value.all { ch -> ch == '\t' || ch.code in 32..126 }

internal fun Map<String, String>.safePlaybackHeaders(): Map<String, String> =
    filter { (name, value) -> isSafePlaybackHeader(name.trim(), value.trim()) }
        .mapKeys { (name, _) -> name.trim() }
        .mapValues { (_, value) -> value.trim() }

internal fun playbackRequestIdentity(
    stream: Stream?,
    playbackUrl: String? = stream?.url
): PlaybackRequestIdentity? {
    val url = playbackUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val headers = stream?.requestHeaders.orEmpty().safePlaybackHeaders()
        .mapKeys { (name, _) -> name.lowercase(Locale.ROOT) }
    return PlaybackRequestIdentity(url, headers)
}

internal fun canTryFailoverSource(
    candidate: Stream,
    playingStream: Stream?,
    playingUrl: String?,
    placeholders: Set<PlaybackRequestIdentity>
): Boolean {
    val request = playbackRequestIdentity(candidate) ?: return false
    return request != playbackRequestIdentity(playingStream, playingUrl) && request !in placeholders
}

internal fun playingRequestIndex(streams: List<Stream>, playing: Stream?, url: String?): Int {
    val request = playbackRequestIdentity(playing, url) ?: return -1
    return streams.indexOfFirst { playbackRequestIdentity(it) == request }
}

/**
 * Nova addition: the next index worth trying after [failedIndex], or -1.
 *
 * Walks forward then wraps, skipping anything already tried and anything that
 * is the same request as the one that just failed (two addons mirroring one
 * dead URL must not count as two attempts).
 */
internal fun nextFailoverIndex(
    streams: List<Stream>,
    failedIndex: Int,
    tried: Set<Int>
): Int {
    if (streams.isEmpty()) return -1
    val failed = streams.getOrNull(failedIndex)
    val failedIdentities = tried.mapNotNull { playbackRequestIdentity(streams.getOrNull(it)) }.toSet()
    for (step in 1 until streams.size) {
        val index = (failedIndex + step).mod(streams.size)
        if (index in tried) continue
        val candidate = streams[index]
        if (canTryFailoverSource(candidate, failed, failed?.url, failedIdentities)) return index
    }
    return -1
}
```

### `app/src/main/java/dev/nova/tv/player/engine/exoplayer/AudioDecoderFallback.kt`

```kotlin
// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original path:
//   app/src/main/kotlin/com/arflix/tv/ui/screens/player/engine/exoplayer/AudioDecoderFallback.kt
// Changes for Nova are listed in nova-tv/android/THIRD_PARTY_NOTICES.md.
package dev.nova.tv.player.engine.exoplayer

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AudioDecoderFallback {
    @Volatile
    var softwareCapabilities: List<RendererCapabilities> = emptyList()

    private val blockedDecoders = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val blockedPassthrough = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    fun blockPassthroughIfSupported(format: Format?): Boolean {
        if (format == null || format.sampleMimeType == MimeTypes.AUDIO_RAW ||
            !MimeTypes.isAudio(format.sampleMimeType) || format.cryptoType != C.CRYPTO_TYPE_NONE
        ) return false
        return softwareCapabilities.any {
            runCatching { RendererCapabilities.getFormatSupport(it.supportsFormat(format)) == C.FORMAT_HANDLED }
                .getOrDefault(false)
        } && blockedPassthrough.add(format.sampleMimeType!!)
    }

    fun wrapSink(delegate: AudioSink): AudioSink = object : ForwardingAudioSink(delegate) {
        override fun supportsFormat(format: Format): Boolean =
            format.sampleMimeType?.let { it in blockedPassthrough } != true && super.supportsFormat(format)

        override fun getFormatSupport(format: Format): Int =
            if (format.sampleMimeType?.let { it in blockedPassthrough } == true) AudioSink.SINK_FORMAT_UNSUPPORTED
            else super.getFormatSupport(format)
    }

    fun blockIfSupported(decoderName: String, format: Format?): Boolean {
        if (decoderName.isBlank() || format == null ||
            !MimeTypes.isAudio(format.sampleMimeType) || format.cryptoType != C.CRYPTO_TYPE_NONE
        ) return false

        // An installed extension can still lack this codec, native library, or PCM output support.
        val supported = softwareCapabilities.any { capabilities ->
            runCatching {
                RendererCapabilities.getFormatSupport(capabilities.supportsFormat(format)) == C.FORMAT_HANDLED
            }.getOrDefault(false)
        }
        return supported && blockedDecoders.add(decoderName)
    }

    fun wrapSelector(delegate: MediaCodecSelector): MediaCodecSelector =
        MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val infos = delegate.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
            if (blockedDecoders.isEmpty()) infos else infos.filterNot { it.name in blockedDecoders }
        }
}
```

### `app/src/main/java/dev/nova/tv/player/engine/exoplayer/ExoPlayerEngine.kt`

```kotlin
// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original path:
//   app/src/main/kotlin/com/arflix/tv/ui/screens/player/engine/exoplayer/ExoPlayerEngine.kt
// Changes for Nova are listed in nova-tv/android/THIRD_PARTY_NOTICES.md.
package dev.nova.tv.player.engine.exoplayer

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import dev.nova.tv.player.engine.AudioTrackItem
import dev.nova.tv.player.engine.PlayerEngine
import dev.nova.tv.player.engine.PlayerEngineState
import dev.nova.tv.player.engine.PlayerEngineType
import dev.nova.tv.player.engine.ResizeMode
import dev.nova.tv.player.engine.SubtitleTrackItem
import dev.nova.tv.player.engine.VideoTrackItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * ExoPlayer implementation of [PlayerEngine].
 */
@OptIn(UnstableApi::class)
class ExoPlayerEngine(
    val exoPlayer: ExoPlayer,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Main)
) : PlayerEngine, Player.Listener {

    override val engineType: PlayerEngineType = PlayerEngineType.EXOPLAYER

    private val _state = MutableStateFlow(PlayerEngineState())
    override val state: StateFlow<PlayerEngineState> = _state.asStateFlow()

    private var pollJob: Job? = null

    init {
        exoPlayer.addListener(this)
        startPositionPolling()
        updateInitialState()
    }

    private fun startPositionPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                val active = exoPlayer.isPlaying || exoPlayer.playbackState == Player.STATE_BUFFERING
                if (active) {
                    _state.update { current ->
                        current.copy(
                            currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
                            durationMs = exoPlayer.duration.coerceAtLeast(0L),
                            bufferedPositionMs = exoPlayer.bufferedPosition.coerceAtLeast(0L),
                            isPlaying = exoPlayer.isPlaying,
                            isBuffering = exoPlayer.playbackState == Player.STATE_BUFFERING && exoPlayer.playWhenReady,
                            hasPlaybackStarted = current.hasPlaybackStarted || (exoPlayer.currentPosition > 0L)
                        )
                    }
                }
                // 250 ms while playing/buffering drives the seek bar; a
                // paused player only needs a slow heartbeat (state is not
                // pushed at all while paused, events cover transitions).
                delay(if (active) 250 else 1_000)
            }
        }
    }

    private fun updateInitialState() {
        _state.update {
            it.copy(
                currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
                durationMs = exoPlayer.duration.coerceAtLeast(0L),
                bufferedPositionMs = exoPlayer.bufferedPosition.coerceAtLeast(0L),
                isPlaying = exoPlayer.isPlaying,
                isBuffering = exoPlayer.playbackState == Player.STATE_BUFFERING && exoPlayer.playWhenReady,
                playbackSpeed = exoPlayer.playbackParameters.speed,
                volume = exoPlayer.volume
            )
        }
    }

    override fun play() {
        exoPlayer.play()
    }

    override fun pause() {
        exoPlayer.pause()
    }

    override fun togglePlayPause() {
        if (exoPlayer.playWhenReady) {
            exoPlayer.pause()
        } else {
            exoPlayer.play()
        }
    }

    override fun seekTo(positionMs: Long) {
        val duration = exoPlayer.duration
        val target = if (duration > 0L) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
        exoPlayer.seekTo(target)
        _state.update { it.copy(currentPositionMs = target) }
    }

    override fun setPlaybackSpeed(speed: Float) {
        exoPlayer.setPlaybackSpeed(speed)
        _state.update { it.copy(playbackSpeed = speed) }
    }

    override fun setResizeMode(mode: ResizeMode) {
        _state.update { it.copy(resizeMode = mode) }
    }

    override fun selectVideoTrack(index: Int) {
        val tracks = exoPlayer.currentTracks
        if (index < 0) {
            // Auto: every rendition of the first video group stays eligible
            // and the adaptive selector chooses.
            val group = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO } ?: return
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                .setOverrideForType(
                    TrackSelectionOverride(group.mediaTrackGroup, (0 until group.length).toList())
                )
                .build()
            _state.update { it.copy(selectedVideoIndex = -1) }
            return
        }
        var flatVideo = 0
        for (group in tracks.groups) {
            if (group.type == C.TRACK_TYPE_VIDEO) {
                for (trackIdx in 0 until group.length) {
                    if (flatVideo == index) {
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                            .setOverrideForType(
                                TrackSelectionOverride(group.mediaTrackGroup, trackIdx)
                            )
                            .build()
                        _state.update { it.copy(selectedVideoIndex = index) }
                        return
                    }
                    flatVideo++
                }
            }
        }
    }

    override fun selectAudioTrack(index: Int) {
        val tracks = exoPlayer.currentTracks
        var flatTrackIndex = 0
        for (group in tracks.groups) {
            if (group.type == C.TRACK_TYPE_AUDIO) {
                for (trackIdx in 0 until group.length) {
                    if (flatTrackIndex == index) {
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                            .buildUpon()
                            .setOverrideForType(
                                TrackSelectionOverride(group.mediaTrackGroup, trackIdx)
                            )
                            .build()
                        _state.update { it.copy(selectedAudioIndex = index) }
                        return
                    }
                    flatTrackIndex++
                }
            }
        }
    }

    override fun selectSubtitleTrack(track: SubtitleTrackItem?) {
        if (track == null) {
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            _state.update { it.copy(selectedSubtitleTrack = null) }
        } else {
            val tracks = exoPlayer.currentTracks
            var textIndex = 0
            for (group in tracks.groups) {
                if (group.type == C.TRACK_TYPE_TEXT) {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)
                        val resolvedId = format.id ?: textIndex.toString()
                        if (format.id == track.id || resolvedId == track.id) {
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(
                                    TrackSelectionOverride(group.mediaTrackGroup, i)
                                )
                                .build()
                            _state.update { it.copy(selectedSubtitleTrack = track) }
                            return
                        }
                        textIndex++
                    }
                }
            }
        }
    }

    override fun setAudioDelayMs(delayMs: Long) {
        _state.update { it.copy(audioDelayMs = delayMs) }
    }

    override fun setVolume(volume: Float) {
        exoPlayer.volume = volume.coerceIn(0f, 1f)
        _state.update { it.copy(volume = volume, isMuted = volume == 0f) }
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
        _state.update { it.copy(playbackSpeed = playbackParameters.speed) }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        _state.update { it.copy(isPlaying = isPlaying) }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        val isBuffering = playbackState == Player.STATE_BUFFERING && exoPlayer.playWhenReady
        _state.update {
            it.copy(
                isBuffering = isBuffering,
                durationMs = exoPlayer.duration.coerceAtLeast(0L),
                bufferedPositionMs = exoPlayer.bufferedPosition.coerceAtLeast(0L)
            )
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        val isBuffering = exoPlayer.playbackState == Player.STATE_BUFFERING && playWhenReady
        _state.update { it.copy(isBuffering = isBuffering) }
    }

    override fun onTracksChanged(tracks: Tracks) {
        val audioList = mutableListOf<AudioTrackItem>()
        val subList = mutableListOf<SubtitleTrackItem>()
        val videoList = mutableListOf<VideoTrackItem>()
        var audioIndex = 0
        var videoIndex = 0

        for (group in tracks.groups) {
            when (group.type) {
                C.TRACK_TYPE_VIDEO -> {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)
                        videoList.add(
                            VideoTrackItem(
                                id = format.id ?: videoIndex.toString(),
                                index = videoIndex,
                                width = format.width,
                                height = format.height,
                                bitrate = format.bitrate,
                                frameRate = format.frameRate
                            )
                        )
                        videoIndex++
                    }
                }
                C.TRACK_TYPE_AUDIO -> {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)
                        audioList.add(
                            AudioTrackItem(
                                id = format.id ?: audioIndex.toString(),
                                index = audioIndex,
                                label = format.label,
                                language = format.language,
                                isDefault = (format.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0,
                                mimeType = format.sampleMimeType,
                                channelCount = format.channelCount,
                                sampleRate = format.sampleRate
                            )
                        )
                        audioIndex++
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)
                        subList.add(
                            SubtitleTrackItem(
                                id = format.id ?: subList.size.toString(),
                                label = format.label,
                                language = format.language,
                                isDefault = (format.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0,
                                // Nova: sideloaded tracks carry an "ext:" id (see NovaPlayer).
                                isExternal = format.id?.contains("ext:") == true
                            )
                        )
                    }
                }
            }
        }

        // Nova: publish what ExoPlayer actually selected, so the panel's
        // check mark is true on first open and after a source switch.
        var selectedAudio = 0
        var selectedText: SubtitleTrackItem? = null
        var selectedVideo = -1
        var flatAudio = 0
        var flatText = 0
        var flatVideo = 0
        for (group in tracks.groups) {
            for (i in 0 until group.length) {
                if (group.type == C.TRACK_TYPE_VIDEO) {
                    if (group.isTrackSelected(i)) selectedVideo = flatVideo
                    flatVideo++
                } else if (group.type == C.TRACK_TYPE_AUDIO) {
                    if (group.isTrackSelected(i)) selectedAudio = flatAudio
                    flatAudio++
                } else if (group.type == C.TRACK_TYPE_TEXT) {
                    if (group.isTrackSelected(i)) selectedText = subList.getOrNull(flatText)
                    flatText++
                }
            }
        }
        _state.update {
            it.copy(
                audioTracks = audioList,
                subtitleTracks = subList,
                selectedAudioIndex = selectedAudio,
                selectedSubtitleTrack = selectedText,
                videoTracks = videoList,
                selectedVideoIndex = selectedVideo
            )
        }
    }

    override fun release() {
        pollJob?.cancel()
        exoPlayer.removeListener(this)
    }
}
```

### `app/src/main/java/dev/nova/tv/player/engine/exoplayer/NovaExoPlayerFactory.kt`

```kotlin
// The ExoPlayer.Builder configuration is ARVIO's (PlayerScreen.kt,
// https://github.com/ProdigyV21/ARVIO commit 31ce7d7, Apache License 2.0):
// load control from the buffer profile, hardware-first renderers with decoder
// fallback and synchronous codec queueing, permissive track selection, and
// movie audio attributes with audio focus. The data source is OkHttp, as in
// ARVIO, so addon request headers actually reach the server.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.nova.tv.player.engine.exoplayer

import android.app.ActivityManager
import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** One player plus the handles Nova needs to recover it. */
class NovaExoPlayerBundle internal constructor(
    val player: ExoPlayer,
    val renderers: NovaRenderersFactory,
    val dataSource: OkHttpDataSource.Factory,
    /** Measured throughput, used by NovaPlayer's quality-downshift fallback. */
    val bandwidthMeter: BandwidthMeter,
    private val mediaSources: DefaultMediaSourceFactory
) {
    /**
     * Build the source for one stream with its own retry policy. ARVIO fails
     * fast on 400/404/410 only for progressive files and manifests; a single
     * missing HLS segment must not end the stream.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun mediaSource(item: androidx.media3.common.MediaItem, progressive: Boolean): androidx.media3.exoplayer.source.MediaSource =
        mediaSources
            .setLoadErrorHandlingPolicy(VodLoadErrorHandlingPolicy(progressive))
            .createMediaSource(item)

    /** Per-stream headers (Referer, User-Agent...) for the next prepare. */
    fun setRequestHeaders(headers: Map<String, String>) {
        dataSource.setDefaultRequestProperties(headers)
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object NovaExoPlayerFactory {

    private const val NOVA_START_BUFFER_MS = 1_200

    /**
     * ARVIO waits up to 8 s of media after a rebuffer before resuming; that is
     * a long spinner for a viewer who just wanted to keep watching. With the
     * preloader feeding the same cache, 2.5 s is enough to resume safely.
     */
    private const val NOVA_REBUFFER_BUFFER_MS = 2_500

    fun create(
        context: Context,
        baseClient: OkHttpClient,
        userAgent: String,
        preferredAudioLanguage: String? = null,
        /** bits/s measured by StreamProbe; 0 lets ExoPlayer start from its own table. */
        initialBitrateEstimate: Long = 0L,
        /** Nova preload cache: the player reads through it, the preloader fills it. */
        cache: Cache? = null
    ): NovaExoPlayerBundle {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val profile = buildPlaybackBufferProfile(
            memoryClassMb = activityManager?.memoryClass ?: 256,
            isLowRamDevice = activityManager?.isLowRamDevice == true,
            isTvDevice = context.packageManager.hasSystemFeature("android.software.leanback")
        )

        // Debrid/CDN files are large and slow to first byte; ARVIO uses a
        // 30 s read timeout for VOD rather than the 20 s addon-call default.
        val playbackClient = baseClient.newBuilder()
            .readTimeout(VOD_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
        val http = OkHttpDataSource.Factory(playbackClient).setUserAgent(userAgent)
        val direct = DefaultDataSource.Factory(context, http)
        // Reads come from disk when the preloader got there first; a cache
        // error never fails playback, it falls through to the network.
        val dataSourceFactory = if (cache == null) direct else CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(direct)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val mediaSourceFactory = DefaultMediaSourceFactory(context)
            .setDataSourceFactory(dataSourceFactory)

        // Nova anti-buffering: ARVIO starts after 450 ms of media, which is
        // quick but means the first network dip is a visible stall. 1.2 s is
        // still well under a second of extra wait on a healthy source.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                profile.minBufferMs,
                profile.maxBufferMs,
                maxOf(profile.bufferForPlaybackMs, NOVA_START_BUFFER_MS),
                minOf(profile.bufferForPlaybackAfterRebufferMs, NOVA_REBUFFER_BUFFER_MS)
            )
            .setTargetBufferBytes(profile.targetBufferBytes)
            .setPrioritizeTimeOverSizeThresholds(profile.prioritizeTimeOverSizeThresholds)
            .setBackBuffer(profile.backBufferMs, profile.prioritizeTimeOverSizeThresholds)
            .build()

        val renderers = NovaRenderersFactory(context).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            forceDisableMediaCodecAsynchronousQueueing()
            setEnableDecoderFallback(true)
        }

        val trackSelector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setPreferredAudioLanguage(
                    preferredAudioLanguage?.takeUnless { it.isBlank() || it.equals("none", ignoreCase = true) }
                )
                .setAllowVideoMixedMimeTypeAdaptiveness(true)
                .setAllowVideoNonSeamlessAdaptiveness(true)
                .setAllowAudioMixedMimeTypeAdaptiveness(true)
                .setForceLowestBitrate(false)
                // TV: ARVIO keeps video strict only on touch devices.
                .setExceedVideoConstraintsIfNecessary(true)
                .setExceedAudioConstraintsIfNecessary(true)
                .setExceedRendererCapabilitiesIfNecessary(true)
                .build()
        }

        // Seed adaptive selection with what the probe measured, so HLS starts
        // on a variant this connection can actually sustain.
        val bandwidthMeter = DefaultBandwidthMeter.Builder(context).apply {
            if (initialBitrateEstimate > 0) setInitialBitrateEstimate(initialBitrateEstimate)
        }.build()

        val player = ExoPlayer.Builder(context)
            .setBandwidthMeter(bandwidthMeter)
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
            .setMediaSourceFactory(mediaSourceFactory)
            .setRenderersFactory(renderers)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                volume = 1.0f
                // Exact seeks decode from the previous keyframe, which is a
                // visible pause on a remote; snapping to the nearest keyframe
                // is what makes skipping feel instant.
                setSeekParameters(SeekParameters.CLOSEST_SYNC)
            }

        return NovaExoPlayerBundle(player, renderers, http, bandwidthMeter, mediaSourceFactory)
    }
}
```

### `app/src/main/java/dev/nova/tv/player/engine/exoplayer/NovaRenderersFactory.kt`

```kotlin
// Adapted from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original:
//   app/src/main/kotlin/com/arflix/tv/ui/screens/player/engine/exoplayer/AiSubtitleRenderersFactory.kt
// Nova keeps ARVIO's audio/video renderer ordering and the AudioDecoderFallback
// wiring, and drops the AI subtitle translation, cue offset and audio-capture
// renderers, which depend on ARVIO services Nova does not ship.
package dev.nova.tv.player.engine.exoplayer

import android.content.Context
import android.os.Handler
import androidx.media3.common.Format
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NovaRenderersFactory(context: Context) : DefaultRenderersFactory(context) {

    private val audioDecoderFallback = AudioDecoderFallback()

    /** Retry a crashed decoder only when another renderer can handle the failing track. */
    fun blockAudioDecoder(decoderName: String, format: Format?): Boolean =
        audioDecoderFallback.blockIfSupported(decoderName, format)

    fun blockAudioPassthrough(format: Format?): Boolean =
        audioDecoderFallback.blockPassthroughIfSupported(format)

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>
    ) {
        // ARVIO: audio is always built with mode ON so the platform renderer
        // (with AVR passthrough) goes first and FFmpeg is strictly a fallback.
        val firstNewIndex = out.size
        super.buildAudioRenderers(
            context, EXTENSION_RENDERER_MODE_ON, audioDecoderFallback.wrapSelector(mediaCodecSelector),
            enableDecoderFallback, audioSink, eventHandler, eventListener, out
        )
        audioDecoderFallback.softwareCapabilities = out.subList(firstNewIndex, out.size)
            .filterNot { it is MediaCodecAudioRenderer }
            .map { it.capabilities }
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>
    ) {
        // ARVIO: video is hardware-first on every device; software 4K decode
        // cannot keep up on TV boxes. Decoder fallback handles real failures.
        super.buildVideoRenderers(
            context, EXTENSION_RENDERER_MODE_ON, mediaCodecSelector,
            enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out
        )
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink {
        val sink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .build()
        return audioDecoderFallback.wrapSink(sink)
    }
}
```

### `app/src/main/java/dev/nova/tv/player/engine/exoplayer/PlaybackBufferProfile.kt`

```kotlin
// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original: PlayerScreen.kt, PlaybackBufferProfile and
// buildPlaybackBufferProfile (unchanged apart from the package).
package dev.nova.tv.player.engine.exoplayer

import androidx.compose.runtime.Immutable

@Immutable
internal data class PlaybackBufferProfile(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
    val targetBufferBytes: Int,
    val backBufferMs: Int,
    val prioritizeTimeOverSizeThresholds: Boolean
)

internal fun buildPlaybackBufferProfile(
    memoryClassMb: Int,
    isLowRamDevice: Boolean,
    isTvDevice: Boolean
): PlaybackBufferProfile {
    val heapMb = memoryClassMb.coerceAtLeast(256)
    val targetMb = when {
        isLowRamDevice || heapMb <= 256 -> 80
        heapMb <= 384 -> 128
        heapMb <= 512 -> 224
        heapMb <= 768 -> 288
        else -> 384
    }
    val minBufferMs = when {
        isLowRamDevice || heapMb <= 256 -> 20_000
        heapMb <= 384 -> 26_000
        heapMb <= 512 -> 34_000
        else -> 40_000
    }
    val maxBufferMs = when {
        isLowRamDevice || heapMb <= 256 -> 70_000
        heapMb <= 384 -> 95_000
        heapMb <= 512 -> 130_000
        else -> 170_000
    }
    val startBufferMs = when {
        isTvDevice && (isLowRamDevice || heapMb <= 384) -> 550
        isTvDevice -> 450
        else -> 350
    }
    val rebufferMs = when {
        isLowRamDevice || heapMb <= 256 -> 4_000
        heapMb <= 384 -> 5_000
        heapMb <= 512 -> 6_500
        else -> 8_000
    }
    val backBufferMs = when {
        isLowRamDevice || heapMb <= 256 -> 2_000
        heapMb <= 384 -> 3_000
        heapMb <= 768 -> 5_000
        else -> 20_000
    }

    return PlaybackBufferProfile(
        minBufferMs = minBufferMs,
        maxBufferMs = maxBufferMs,
        bufferForPlaybackMs = startBufferMs,
        bufferForPlaybackAfterRebufferMs = rebufferMs,
        targetBufferBytes = targetMb * 1024 * 1024,
        backBufferMs = backBufferMs,
        prioritizeTimeOverSizeThresholds = !isLowRamDevice && heapMb > 768
    )
}
```

### `app/src/main/java/dev/nova/tv/player/engine/exoplayer/SurroundAudioRecovery.kt`

```kotlin
// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original path:
//   app/src/main/kotlin/com/arflix/tv/ui/screens/player/engine/exoplayer/SurroundAudioRecovery.kt
// Changes for Nova are listed in nova-tv/android/THIRD_PARTY_NOTICES.md.
package dev.nova.tv.player.engine.exoplayer

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun compatibleSurroundTrack(
    failed: Format?,
    tracks: Tracks,
    routeSupportsAc3: (Int) -> Boolean = ::supportsDirectAc3
): TrackSelectionOverride? {
    if (failed == null || failed.channelCount < 6 || failed.sampleMimeType == MimeTypes.AUDIO_AC3 ||
        failed.cryptoType != C.CRYPTO_TYPE_NONE
    ) return null
    for (group in tracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        for (index in 0 until group.length) {
            val format = group.getTrackFormat(index)
            if (!group.isTrackSupported(index) || format.sampleMimeType != MimeTypes.AUDIO_AC3 ||
                format.channelCount != 6 || format.sampleRate <= 0 || format.cryptoType != C.CRYPTO_TYPE_NONE ||
                format.roleFlags != failed.roleFlags || !sameLanguage(format.language, failed.language)
            ) continue
            if (routeSupportsAc3(format.sampleRate)) return TrackSelectionOverride(group.mediaTrackGroup, index)
        }
    }
    return null
}

private fun sameLanguage(first: String?, second: String?): Boolean =
    first?.takeIf { it.isNotBlank() && it != "und" }?.equals(second, ignoreCase = true) == true

private fun supportsDirectAc3(sampleRate: Int): Boolean {
    if (Build.VERSION.SDK_INT < 29) return false
    return runCatching {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_AC3)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1)
            .build()
        val media = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
        if (Build.VERSION.SDK_INT >= 33) {
            android.media.AudioManager.getDirectPlaybackSupport(format, media) and
                android.media.AudioManager.DIRECT_PLAYBACK_BITSTREAM_SUPPORTED != 0
        } else {
            AudioTrack.isDirectPlaybackSupported(format, media)
        }
    }.getOrDefault(false)
}
```

### `app/src/main/java/dev/nova/tv/player/engine/exoplayer/VodLoadErrorHandlingPolicy.kt`

```kotlin
// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original path:
//   app/src/main/kotlin/com/arflix/tv/ui/screens/player/engine/exoplayer/VodLoadErrorHandlingPolicy.kt
// Changes for Nova are listed in nova-tv/android/THIRD_PARTY_NOTICES.md.
package dev.nova.tv.player.engine.exoplayer

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

internal const val VOD_READ_TIMEOUT_SECONDS = 30L

// Nova has no IPTV sources, so the IPTV exclusions of the original are gone.
internal fun useVodPlaybackPolicy(isLive: Boolean, url: String?): Boolean {
    if (isLive || url == null) return false
    val host = runCatching { java.net.URI(url).host }.getOrNull()
    return host != null && host !in setOf("localhost", "127.0.0.1", "::1", "[::1]")
}

internal fun vodRetryAfterMs(value: String?, nowMs: Long): Long? {
    val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    text.toLongOrNull()?.let { seconds ->
        return seconds.coerceIn(0L, Long.MAX_VALUE / 1000L) * 1000L
    }
    return runCatching {
        val parser = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
            isLenient = false
        }
        parser.parse(text)?.time?.let { (it - nowMs).coerceAtLeast(0L) }
    }.getOrNull()
}

/** VOD only: IPTV keeps its provider/session-aware retry and URL renewal policy. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class VodLoadErrorHandlingPolicy(
    private val progressive: Boolean,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    private val wallMs: () -> Long = System::currentTimeMillis,
) : DefaultLoadErrorHandlingPolicy(8) {
    private var throttleTask: Long? = null
    private var throttleStarted = 0L

    @Synchronized
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val causes = generateSequence<Throwable>(info.exception) { it.cause }.take(16).toList()
        val http = causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        val code = http?.responseCode
        // Expired credentials fail fast so Nova's source failover moves on immediately.
        if (code == 401 || code == 403 ||
            (code in listOf(400, 404, 410) && (progressive || info.mediaLoadData.dataType == C.DATA_TYPE_MANIFEST))) {
            return C.TIME_UNSET
        }
        if (code == 429 || code == 503) {
            val task = info.loadEventInfo.loadTaskId
            if (throttleTask != task) {
                throttleTask = task
                throttleStarted = elapsedMs()
            }
            val remaining = 30_000L - (elapsedMs() - throttleStarted).coerceAtLeast(0L)
            val serverDelay = http?.headerFields.orEmpty().entries
                .firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }?.value?.firstOrNull()
                ?.let { vodRetryAfterMs(it, wallMs()) }
            val delay = maxOf(serverDelay ?: 0L, minOf(info.errorCount * 1000L, 5_000L))
            // Do not retry earlier than requested, or leave a loader retrying without a bound.
            return if (info.errorCount >= 8 || remaining <= 0L || delay > remaining) C.TIME_UNSET else delay
        }
        if (causes.any { it is SocketTimeoutException }) {
            return when (info.errorCount) {
                1 -> 500L
                2 -> 1_000L
                else -> C.TIME_UNSET
            }
        }
        return if (info.errorCount > 3) C.TIME_UNSET else super.getRetryDelayMsFor(info)
    }

    @Synchronized
    override fun getMinimumLoadableRetryCount(dataType: Int): Int = 8

    @Synchronized
    override fun onLoadTaskConcluded(loadTaskId: Long) {
        if (throttleTask == loadTaskId) throttleTask = null
        super.onLoadTaskConcluded(loadTaskId)
    }
}
```

### `app/src/main/java/dev/nova/tv/player/preload/FragmentPlan.kt`

```kotlin
package dev.nova.tv.player.preload

/**
 * The preloading rules, as pure functions so they are unit-tested.
 *
 * The mechanics follow FastStream (https://github.com/Andrews54757/FastStream),
 * a browser extension that stops buffering by pre-downloading the video in the
 * background. FastStream's code is "all rights reserved", so none of it is
 * copied; this is an independent Kotlin implementation of the same ideas:
 *
 *  - split the file into fixed-size byte-range fragments;
 *  - keep a window of fragments downloaded ahead of the playhead (FastStream
 *    defaults to 300 s ahead), never the whole file unless asked;
 *  - in parallel mode, start with few connections and add one at a time while
 *    the measured aggregate speed keeps rising, up to a cap (FastStream: 6),
 *    and stop adding as soon as a new connection does not help.
 *
 * Nova adds three things on top, all borrowed from desktop players:
 *  - mpv's `--cache-secs` idea of a *depth* that grows with spare bandwidth:
 *    [depthMs] keeps 300 s ahead on a link that only just keeps up, 30 min when
 *    it has 2x the bitrate, and the whole remaining film when it has 3x;
 *  - a "head" window ([headStarts]) so the opening fragments download before
 *    the container has told us the duration;
 *  - fragment shrinking ([fragmentBytesFor]) for CDNs that choke on 2 MiB
 *    ranges: the same fragment is retried in smaller pieces instead of failing.
 */
enum class PreloadMode(val label: String) {
    OFF("Preload off"),
    ON("Preload on"),
    MULTI("Multi preload");

    /** The player button cycles Off → Preload → Multi-thread → Off. */
    fun next(): PreloadMode = entries[(ordinal + 1) % entries.size]

    val workers: IntRange
        get() = when (this) {
            OFF -> 0..0
            ON -> 1..1
            MULTI -> 2..FragmentPlan.MAX_WORKERS
        }
}

object FragmentPlan {
    const val FRAGMENT_BYTES = 2L * 1024 * 1024

    /** Base lookahead: ten minutes, from mpv's default network cache. */
    const val AHEAD_MS = 600_000L

    const val MAX_WORKERS = 6

    /** Fragments fetched before the duration is known (~8 MiB). */
    const val HEAD_FRAGMENTS = 4

    /** Below this much free lookahead the depth is not worth extending. */
    private const val FILL_RATIO = 3.0

    /** Fragment sizes to fall back on when a host keeps dropping ranges. */
    private val FRAGMENT_SIZES = longArrayOf(
        2L * 1024 * 1024,
        1024L * 1024,
        512L * 1024,
        256L * 1024
    )

    /** Bytes per millisecond of video, from the file size and duration. */
    fun bytesPerMs(totalBytes: Long, durationMs: Long): Double =
        if (totalBytes <= 0 || durationMs <= 0) 0.0 else totalBytes.toDouble() / durationMs

    /** Byte offset of a playback position. */
    fun byteAt(positionMs: Long, totalBytes: Long, durationMs: Long): Long =
        (positionMs.coerceAtLeast(0) * bytesPerMs(totalBytes, durationMs)).toLong().coerceIn(0, maxOf(0, totalBytes - 1))

    /** The fragment boundary at or before [byte]. */
    fun fragmentStart(byte: Long, fragmentBytes: Long = FRAGMENT_BYTES): Long =
        if (fragmentBytes <= 0) 0 else byte.coerceAtLeast(0) / fragmentBytes * fragmentBytes

    /**
     * How far ahead to keep downloaded, given what the link is actually doing.
     * A 1x link only gets the base window; spare bandwidth buys a deeper one
     * (mpv's cache-secs, scaled by headroom), and a link that is three times
     * faster than the film simply stores everything that is left.
     */
    fun depthMs(
        positionMs: Long,
        durationMs: Long,
        totalBytes: Long,
        bytesPerSecond: Long,
        baseMs: Long = AHEAD_MS
    ): Long {
        val remaining = (durationMs - positionMs).coerceAtLeast(0)
        if (remaining <= 0) return 0
        val rate = bytesPerMs(totalBytes, durationMs)
        if (bytesPerSecond <= 0 || rate <= 0) return minOf(baseMs, remaining)
        val ratio = bytesPerSecond / (rate * 1000.0)
        val scaled = when {
            ratio >= FILL_RATIO -> remaining
            ratio >= 2.0 -> baseMs * 3
            ratio >= 1.5 -> baseMs * 2
            else -> baseMs
        }
        return scaled.coerceIn(0, remaining)
    }

    /**
     * Fragment start offsets from the playhead to [aheadMs] ahead, in play
     * order. The fragment containing the playhead comes first: that is the one
     * a stall would be waiting on.
     */
    fun window(
        positionMs: Long,
        durationMs: Long,
        totalBytes: Long,
        aheadMs: Long = AHEAD_MS,
        fragmentBytes: Long = FRAGMENT_BYTES,
        /** Cap on offsets returned; the preloader re-plans from the playhead anyway. */
        limit: Int = Int.MAX_VALUE
    ): List<Long> {
        if (totalBytes <= 0 || durationMs <= 0 || fragmentBytes <= 0 || limit <= 0) return emptyList()
        val from = fragmentStart(byteAt(positionMs, totalBytes, durationMs), fragmentBytes)
        val until = minOf(totalBytes, byteAt(positionMs + aheadMs, totalBytes, durationMs) + 1)
        if (from >= until) return emptyList()
        return generateSequence(from) { it + fragmentBytes }.takeWhile { it < until }.take(limit).toList()
    }

    /**
     * The opening fragments, for the window before the duration is known.
     * Playback always starts at the beginning, so byte order is play order.
     */
    fun headStarts(
        fromByte: Long,
        totalBytes: Long,
        count: Int = HEAD_FRAGMENTS,
        fragmentBytes: Long = FRAGMENT_BYTES
    ): List<Long> {
        if (totalBytes <= 0 || count <= 0 || fragmentBytes <= 0) return emptyList()
        val from = fragmentStart(fromByte, fragmentBytes).coerceAtMost(maxOf(0, totalBytes - 1))
        return generateSequence(from) { it + fragmentBytes }
            .take(count)
            .takeWhile { it < totalBytes }
            .toList()
    }

    fun fragmentLength(start: Long, totalBytes: Long, fragmentBytes: Long = FRAGMENT_BYTES): Long =
        minOf(fragmentBytes, totalBytes - start).coerceAtLeast(0)

    /** How much playback time [bytesAhead] contiguous bytes cover. */
    fun aheadMs(bytesAhead: Long, totalBytes: Long, durationMs: Long): Long {
        val rate = bytesPerMs(totalBytes, durationMs)
        return if (rate <= 0) 0 else (bytesAhead / rate).toLong()
    }

    /** How much of the target depth is already on disk, 0..100. */
    fun percentAhead(aheadMs: Long, depthMs: Long): Int =
        if (depthMs <= 0) 0 else ((aheadMs.toDouble() / depthMs) * 100).toInt().coerceIn(0, 100)

    /** Fragment size to use after [failures] consecutive range failures. */
    fun fragmentBytesFor(failures: Int): Long =
        FRAGMENT_SIZES[failures.coerceIn(0, FRAGMENT_SIZES.lastIndex)]
}

/**
 * FastStream-style connection governor. Every completed round (each worker
 * finished one fragment) gives one aggregate speed sample; after
 * [SAMPLES_PER_TEST] samples the average is compared with the last test. Faster
 * means one more connection helps, so add one; not faster means the link (or
 * the host) is saturated, so stop testing and keep the count.
 */
class WorkerGovernor(private val range: IntRange) {
    var workers: Int = range.first.coerceAtLeast(if (range.last > 0) 1 else 0)
        private set
    var testing: Boolean = range.last > range.first
        private set
    private var lastAverage = 0.0
    private val samples = ArrayList<Double>()

    /** Record one round's aggregate bytes/second; returns the new worker count. */
    fun onRound(bytesPerSecond: Double): Int {
        if (!testing || bytesPerSecond <= 0) return workers
        samples += bytesPerSecond
        if (samples.size < SAMPLES_PER_TEST) return workers
        val average = samples.average()
        samples.clear()
        if (average > lastAverage * (1 + MIN_GAIN) && workers < range.last) {
            lastAverage = average
            workers++
        } else {
            testing = false
        }
        return workers
    }

    /** A connection failed: drop one and test again (FastStream removes the failed downloader). */
    fun onFailure(): Int {
        if (workers > maxOf(1, range.first)) workers--
        testing = range.last > range.first
        samples.clear()
        lastAverage = 0.0
        return workers
    }

    companion object {
        const val SAMPLES_PER_TEST = 3
        /** Ignore noise: a new connection must add at least 5%. */
        const val MIN_GAIN = 0.05
    }
}
```

### `app/src/main/java/dev/nova/tv/player/preload/FragmentPreloader.kt`

```kotlin
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.nova.tv.player.preload

import android.content.Context
import android.net.Uri
import android.os.StatFs
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Collections

/**
 * One disk cache for the whole process. The player reads through it always;
 * the preloader fills it ahead of the playhead when switched on. Least
 * recently used fragments go first, so watched parts make room for new ones.
 */
object PreloadCache {
    @Volatile private var instance: SimpleCache? = null

    fun get(context: Context): Cache = instance ?: synchronized(this) {
        instance ?: run {
            val dir = File(context.cacheDir, "nova-preload").apply { mkdirs() }
            SimpleCache(dir, LeastRecentlyUsedCacheEvictor(budgetBytes(dir)), StandaloneDatabaseProvider(context))
                .also { instance = it }
        }
    }

    /** 2 GiB, but never more than a third of the free space; at least 256 MiB. */
    internal fun budgetBytes(dir: File): Long {
        val free = runCatching { StatFs(dir.path).availableBytes }.getOrDefault(0L)
        return budgetFor(free)
    }

    internal fun budgetFor(freeBytes: Long): Long =
        (freeBytes / 3).coerceIn(MIN_BYTES, MAX_BYTES)

    private const val MAX_BYTES = 2L * 1024 * 1024 * 1024
    private const val MIN_BYTES = 256L * 1024 * 1024
}

/**
 * Pre-downloads the next minutes of a direct file into [PreloadCache], one
 * connection ([PreloadMode.ON]) or several ([PreloadMode.MULTI], governed by
 * [WorkerGovernor]). The player reads the same cache, so a network dip is
 * absorbed by minutes of video on disk instead of ExoPlayer's in-memory buffer.
 *
 * Four things make this the "maximum" preload:
 *
 *  - it starts the moment a source is prepared, not when playback reaches
 *    READY, so the opening seconds are already on disk before ExoPlayer asks;
 *  - before the container reports a duration it fetches the head fragments
 *    ([FragmentPlan.headStarts]) instead of waiting;
 *  - the lookahead depth grows with spare bandwidth ([FragmentPlan.depthMs]):
 *    up to the whole remaining film on a fast link;
 *  - when a host refuses byte ranges, it falls back to VLC/mpv-style
 *    sequential caching of the file from the start([startSequential]).
 *
 * HLS and DASH are left to ExoPlayer: their segments are separate files the
 * player already fetches ahead, and the cache data source still serves them.
 */
class FragmentPreloader(
    private val cache: Cache,
    client: OkHttpClient,
    private val userAgent: String
) {
    data class Status(
        val mode: PreloadMode = PreloadMode.OFF,
        val active: Boolean = false,
        val aheadMs: Long = 0,
        val targetAheadMs: Long = FragmentPlan.AHEAD_MS,
        val workers: Int = 0,
        val bytesPerSecond: Long = 0,
        /** How much of [targetAheadMs] is already on disk, 0..100. */
        val percent: Int = 0,
        /** True when the host has no byte ranges and the whole file is streamed instead. */
        val sequential: Boolean = false,
        /** The stream cannot be preloaded (not a direct file, no byte ranges, or the host refused). */
        val unavailable: Boolean = false
    )

    private val upstreamClient = client
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Updated by the player from the main thread; read by the workers. */
    @Volatile var playheadMs: Long = 0
    @Volatile var durationMs: Long = 0

    private val inflight = Collections.synchronizedSet(HashSet<Long>())

    /** Show [mode] as chosen but not possible for this stream. */
    fun unavailable(mode: PreloadMode) {
        stop()
        _status.value = Status(mode = mode, unavailable = mode != PreloadMode.OFF)
    }

    /** Show [mode] as chosen, waiting for playback to start. */
    fun waiting(mode: PreloadMode) {
        stop()
        _status.value = Status(mode = mode)
    }

    fun start(mode: PreloadMode, url: String, headers: Map<String, String>, knownTotalBytes: Long) {
        stop()
        _status.value = Status(mode = mode)
        if (mode == PreloadMode.OFF) return
        val factory = OkHttpDataSource.Factory(upstreamClient).setUserAgent(userAgent).setDefaultRequestProperties(headers)
        job = scope.launch {
            // Fragments need byte ranges; a host that ignores Range would resend the whole file each time.
            val probed = rangeTotal(url, headers)
            if (probed == null) {
                // Fallback: stream the file into the cache the way VLC's network
                // cache and mpv's --cache do, one connection, from byte zero.
                startSequential(factory, url, mode)
                return@launch
            }
            var total = knownTotalBytes.takeIf { it > 0 } ?: probed
            if (total <= 0) total = ContentMetadata.getContentLength(cache.getContentMetadata(url)).coerceAtLeast(0)
            if (total <= 0) {
                _status.value = Status(mode = mode, unavailable = true)
                return@launch
            }
            // A fresh governor each run so a source switch starts from one connection.
            val governor = WorkerGovernor(mode.workers)
            // Report the connections actually opened: multi mode starts two at
            // once, and the overlay said "1 connection" while two were running.
            _status.value = _status.value.copy(active = true, workers = governor.workers)

            val running = ArrayList<Job>()
            var roundBytes = 0L
            var roundStarted = System.nanoTime()
            var roundDone = 0
            var failures = 0
            var fragmentBytes = FragmentPlan.FRAGMENT_BYTES
            var headCursor = FragmentPlan.fragmentStart(FragmentPlan.byteAt(playheadMs, total, ASSUMED_DURATION_MS), fragmentBytes)
            var giveUp = false
            val lock = Any()
            while (isActive && !synchronized(lock) { giveUp }) {
                running.removeAll { !it.isActive }
                val depth = FragmentPlan.depthMs(playheadMs, durationMs, total, _status.value.bytesPerSecond)
                while (running.size < governor.workers) {
                    val next = nextFragment(url, total, depth, fragmentBytes, headCursor) ?: break
                    val start = next
                    val len = FragmentPlan.fragmentLength(start, total, fragmentBytes)
                    running += launch {
                        val ok = download(factory, url, start, len)
                        inflight.remove(start)
                        synchronized(lock) {
                            if (!ok) {
                                governor.onFailure()
                                // A CDN that chokes on 2 MiB ranges usually serves
                                // 512 KiB ones; retry smaller before giving up.
                                failures++
                                fragmentBytes = FragmentPlan.fragmentBytesFor(failures)
                                if (failures >= MAX_FAILURES) {
                                    _status.value = _status.value.copy(mode = mode, active = false, unavailable = true)
                                    giveUp = true
                                }
                                return@synchronized
                            }
                            failures = 0
                            if (durationMs <= 0) headCursor = maxOf(headCursor, start + len)
                            roundBytes += len
                            roundDone++
                            if (roundDone >= governor.workers) {
                                val seconds = (System.nanoTime() - roundStarted) / 1e9
                                val speed = if (seconds > 0) roundBytes / seconds else 0.0
                                governor.onRound(speed)
                                _status.value = _status.value.copy(
                                    workers = governor.workers,
                                    bytesPerSecond = speed.toLong()
                                )
                                roundBytes = 0; roundDone = 0; roundStarted = System.nanoTime()
                            }
                        }
                    }
                }
                if (synchronized(lock) { giveUp }) break
                publishProgress(url, total, mode)
                delay(if (running.isEmpty()) IDLE_MS else TICK_MS)
            }
            running.forEach { it.cancel() }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        inflight.clear()
        _status.value = _status.value.copy(active = false, workers = 0, bytesPerSecond = 0, percent = 0)
    }

    fun release() {
        stop()
        scope.coroutineContext[Job]?.cancel()
    }

    /**
     * Non-range hosts: one sequential connection into the cache. The player
     * reads the same key, so anything stored is a head start. Only worth doing
     * near the beginning — a sequential reader cannot skip ahead.
     */
    private suspend fun startSequential(factory: OkHttpDataSource.Factory, url: String, mode: PreloadMode) {
        if (playheadMs > SEQUENTIAL_MAX_START_MS) {
            _status.value = Status(mode = mode, unavailable = true)
            return
        }
        val spec = DataSpec.Builder().setUri(Uri.parse(url)).setKey(url).build()
        val source = CacheDataSource(cache, factory.createDataSource())
        val writer = CacheWriter(source, spec, null, null)
        val progress = scope.launch {
            while (isActive) {
                val total = ContentMetadata.getContentLength(cache.getContentMetadata(url))
                if (total > 0) {
                    val cached = cache.getCachedLength(url, 0L, total).coerceAtLeast(0)
                    _status.value = _status.value.copy(
                        active = true,
                        sequential = true,
                        workers = 1,
                        aheadMs = FragmentPlan.aheadMs(cached, total, durationMs),
                        targetAheadMs = durationMs,
                        percent = ((cached.toDouble() / total) * 100).toInt().coerceIn(0, 100)
                    )
                }
                delay(TICK_MS)
            }
        }
        _status.value = _status.value.copy(active = true, sequential = true, workers = 1)
        try {
            runInterruptible { writer.cache() }
            _status.value = _status.value.copy(active = false, percent = 100)
        } catch (e: CancellationException) {
            writer.cancel()
            throw e
        } catch (_: Exception) {
            _status.value = _status.value.copy(active = false)
        } finally {
            progress.cancel()
        }
    }

    private fun publishProgress(url: String, total: Long, mode: PreloadMode) {
        val depth = FragmentPlan.depthMs(playheadMs, durationMs, total, _status.value.bytesPerSecond)
        val ahead = aheadOf(url, total)
        _status.value = _status.value.copy(
            mode = mode,
            active = true,
            aheadMs = ahead,
            targetAheadMs = depth,
            percent = FragmentPlan.percentAhead(ahead, depth)
        )
    }

    /** First fragment in the window that is neither on disk nor being fetched. */
    private fun nextFragment(
        url: String,
        total: Long,
        depthMs: Long,
        fragmentBytes: Long,
        headCursor: Long
    ): Long? {
        val starts = if (durationMs > 0) {
            // Bounded: a whole-film depth is thousands of offsets, and this runs
            // several times a second on a TV. Cached fragments are skipped, so
            // the next plan picks up where this one stopped.
            FragmentPlan.window(playheadMs, durationMs, total, depthMs, fragmentBytes, PLAN_LIMIT)
        } else {
            FragmentPlan.headStarts(headCursor, total, FragmentPlan.HEAD_FRAGMENTS, fragmentBytes)
        }
        for (start in starts) {
            val len = FragmentPlan.fragmentLength(start, total, fragmentBytes)
            if (len <= 0) continue
            if (start in inflight) continue
            if (cache.isCached(url, start, len)) continue
            if (inflight.add(start)) return start
        }
        return null
    }

    private fun aheadOf(url: String, total: Long): Long {
        val from = FragmentPlan.byteAt(playheadMs, total, durationMs)
        val cached = cache.getCachedLength(url, from, total - from).coerceAtLeast(0)
        return FragmentPlan.aheadMs(cached, total, durationMs)
    }

    /**
     * `Range: bytes=0-0` must come back 206 with a total in Content-Range.
     * Returns the total, 0 when ranges work but the total is not stated, or
     * null when ranges are not supported.
     */
    private suspend fun rangeTotal(url: String, headers: Map<String, String>): Long? = runInterruptible {
        val request = Request.Builder().url(url).header("Range", "bytes=0-0").header("User-Agent", userAgent)
            .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        runCatching {
            upstreamClient.newCall(request).execute().use { response ->
                if (response.code != 206) return@use null
                parseContentRangeTotal(response.header("Content-Range")) ?: 0L
            }
        }.getOrNull()
    }

    private suspend fun download(factory: OkHttpDataSource.Factory, url: String, start: Long, length: Long): Boolean {
        val spec = DataSpec.Builder().setUri(Uri.parse(url)).setPosition(start).setLength(length).setKey(url).build()
        val source = CacheDataSource(cache, factory.createDataSource())
        val writer = CacheWriter(source, spec, null, null)
        return try {
            runInterruptible { writer.cache() }
            true
        } catch (e: CancellationException) {
            writer.cancel()
            throw e
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val TICK_MS = 250L
        private const val IDLE_MS = 1_000L
        private const val MAX_FAILURES = 8

        /** Offsets planned per pass (~192 MiB at the default fragment size). */
        private const val PLAN_LIMIT = 96
        private const val SEQUENTIAL_MAX_START_MS = 90_000L

        /** Only used to place a head fragment before the container reports a duration. */
        private const val ASSUMED_DURATION_MS = 3_600_000L

        /** "bytes 0-0/123456" gives 123456; an unknown total ("bytes 0-0/" + "*") gives null. */
        internal fun parseContentRangeTotal(header: String?): Long? =
            header?.substringAfterLast('/', "")?.trim()?.toLongOrNull()?.takeIf { it > 0 }
    }
}
```

### `app/src/main/java/dev/nova/tv/ui/components/NovaComponents.kt`

```kotlin
package dev.nova.tv.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaShape
import dev.nova.tv.ui.theme.NovaType

/**
 * Shared UI parts.
 *
 * Two rules hold for everything in this file:
 *
 *  1. Nothing is decorative. If a thing looks pressable it is pressable, and if
 *     it cannot be pressed it does not look like it can.
 *  2. Every focusable element has a focused state. On a TV with no cursor, an
 *     element that does not show focus is an element the viewer cannot use.
 */

private val CardShape = RoundedCornerShape(NovaShape.card)
private val SheetShape = RoundedCornerShape(NovaShape.sheet)
private val PillShape = RoundedCornerShape(percent = NovaShape.pillPercent)

// ---------------------------------------------------------------------------
// Focus
// ---------------------------------------------------------------------------

/** The focus ring every focusable element uses: 3dp, high contrast, never colour alone. */
val FocusRingWidth = 3.dp

/**
 * Which card should take focus back when an overlay closes.
 *
 * Without this, closing the detail overlay removed the focused node and left
 * focus nowhere; the next D-pad press landed on whatever Compose found first,
 * usually the rail, and the viewer lost their place in the row.
 */
data class FocusRestore(val id: String?, val consume: () -> Unit)

val LocalFocusRestore = staticCompositionLocalOf { FocusRestore(null) {} }

/**
 * Bridges the shell's rail to whichever screen is showing.
 *
 * The rail sits beside the content, so pressing Right on it used to rely on
 * geometric search: focus went to whichever row happened to sit at the same
 * height as the icon, which on Settings meant landing on "DNS" instead of the
 * first row. The screen registers its first control and the rail hands focus
 * straight to it.
 */
class ContentEntry {
    private var owner: Any? = null
    private var request: (() -> Boolean)? = null

    fun register(owner: Any, request: () -> Boolean) {
        this.owner = owner
        this.request = request
    }

    fun unregister(owner: Any) {
        if (this.owner === owner) {
            this.owner = null
            this.request = null
        }
    }

    /** True when something on screen took focus. */
    fun focusFirst(): Boolean = request?.invoke() == true
}

val LocalContentEntry = staticCompositionLocalOf { ContentEntry() }

/** Register [requester] as "the first thing on this screen" for the rail. */
@Composable
fun RegisterContentEntry(requester: FocusRequester) {
    val entry = LocalContentEntry.current
    DisposableEffect(entry, requester) {
        entry.register(requester) { runCatching { requester.requestFocus() }.isSuccess }
        onDispose { entry.unregister(requester) }
    }
}

/**
 * One requester per row of a vertical list, for [focusColumnRow].
 */
@Composable
fun rememberFocusColumn(count: Int): List<FocusRequester> = remember(count) {
    List(count) { FocusRequester() }
}

/**
 * Deterministic Up/Down movement inside a settings-style list.
 *
 * Geometric D-pad search treats every focusable on screen as a candidate, so
 * with rows of different heights and the rail directly to the left, one press
 * could skip a row or leave the list sideways. Wiring the neighbours by index
 * makes each press move exactly one row; Right is cancelled because there is
 * nothing to the right of a full-width row.
 */
fun Modifier.focusColumnRow(index: Int, order: List<FocusRequester>): Modifier {
    if (index !in order.indices) return this
    return this
        .focusRequester(order[index])
        .focusProperties {
            up = order.getOrNull(index - 1) ?: FocusRequester.Cancel
            down = order.getOrNull(index + 1) ?: FocusRequester.Cancel
            right = FocusRequester.Cancel
        }
}

/** Request focus on [requester] when [id] is the one being restored. */
@Composable
fun RestoreFocusFor(id: String, requester: FocusRequester) {
    val restore = LocalFocusRestore.current
    LaunchedEffect(restore.id) {
        if (restore.id != null && restore.id == id) {
            // One frame so the node is attached after the overlay leaves.
            withFrameNanos { }
            if (runCatching { requester.requestFocus() }.isSuccess) restore.consume()
        }
    }
}

// ---------------------------------------------------------------------------
// Cards
// ---------------------------------------------------------------------------

/** Poster size used by every row, so rows and placeholders line up exactly. */
val PosterWidth = 172.dp
val LandscapeWidth = 336.dp
val CardGap = 24.dp

/**
 * Poster only, no caption: the artwork carries the title. A caption under
 * every poster doubled the visual noise of a row and made scrolling feel like
 * reading a list. The name appears only when there is no artwork to show.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PosterCard(
    title: MetaPreview,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** 0 fills the parent (grid cells). */
    width: Dp = PosterWidth,
    onFocused: () -> Unit = {}
) {
    val requester = remember { FocusRequester() }
    RestoreFocusFor(title.id, requester)
    NovaCard(
        onClick = onClick,
        modifier = (if (width > 0.dp) modifier.width(width) else modifier.fillMaxWidth())
            .aspectRatio(2f / 3f)
            .focusRequester(requester)
            .onFocusChanged { if (it.isFocused) onFocused() }
    ) {
        Artwork(url = title.poster, fallback = title.name)
    }
}

/** Continue Watching: a wide still with a thin progress bar. */
@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LandscapeCard(
    title: MetaPreview,
    progress: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = LandscapeWidth,
    onFocused: () -> Unit = {},
    onLongClick: (() -> Unit)? = null
) {
    val requester = remember { FocusRequester() }
    RestoreFocusFor(title.id, requester)
    NovaCard(
        onClick = onClick,
        modifier = modifier
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                } else Modifier
            )
            .width(width)
            .aspectRatio(16f / 9f)
            .focusRequester(requester)
            .onFocusChanged { if (it.isFocused) onFocused() }
    ) {
        Box(Modifier.fillMaxSize()) {
            Artwork(url = title.background ?: title.poster, fallback = title.name)
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.85f)))
            )
            Text(
                text = title.name,
                style = NovaType.cardTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 14.dp, end = 14.dp, bottom = 16.dp)
            )
            ProgressLine(progress, Modifier.align(Alignment.BottomCenter))
        }
    }
}

/** An episode: still, number, name, progress if started. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun EpisodeCard(
    number: Int,
    name: String,
    thumbnail: String?,
    selected: Boolean,
    progress: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier.width(260.dp)) {
        NovaCard(onClick = onClick, modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            Box(Modifier.fillMaxSize()) {
                Artwork(url = thumbnail, fallback = "$number")
                if (selected) {
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                            .clip(PillShape)
                            .background(NovaPalette.accent)
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    ) { Text("Up next", style = NovaType.meta, color = NovaPalette.background) }
                }
                if (progress > 0f) ProgressLine(progress, Modifier.align(Alignment.BottomCenter))
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "$number. $name",
            style = NovaType.meta,
            color = if (selected) NovaPalette.textPrimary else NovaPalette.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ProgressLine(progress: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.18f))) {
        Box(Modifier.fillMaxWidth(progress.coerceIn(0.02f, 1f)).fillMaxHeight().background(NovaPalette.accent))
    }
}

/** The one card treatment: spring scale, 3dp ring, soft glow. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun NovaCard(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val reduced = LocalReduceMotion.current
    Card(
        onClick = onClick,
        modifier = modifier,
        shape = CardDefaults.shape(CardShape),
        colors = CardDefaults.colors(containerColor = NovaPalette.surface, focusedContainerColor = NovaPalette.surfaceHigh),
        scale = CardDefaults.scale(focusedScale = if (reduced) 1f else 1.08f),
        border = CardDefaults.border(
            focusedBorder = Border(border = BorderStroke(FocusRingWidth, NovaPalette.textPrimary), shape = CardShape)
        ),
        glow = CardDefaults.glow(focusedGlow = Glow(elevationColor = NovaPalette.accent.copy(alpha = 0.35f), elevation = 16.dp))
    ) { content() }
}

/** Artwork over a shimmer; the name shows only when there is no image. */
@Composable
fun Artwork(url: String?, fallback: String, modifier: Modifier = Modifier) {
    var state by remember(url) { mutableStateOf(if (url.isNullOrBlank()) ArtState.FAILED else ArtState.LOADING) }
    Box(modifier.fillMaxSize().clip(CardShape), contentAlignment = Alignment.Center) {
        when (state) {
            ArtState.LOADING -> Box(Modifier.fillMaxSize().background(shimmerBrush()))
            ArtState.FAILED -> Box(
                Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(NovaPalette.surfaceHigh, NovaPalette.surface))),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = fallback,
                    style = NovaType.cardTitle,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(12.dp)
                )
            }
            ArtState.READY -> Unit
        }
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = url,
                contentDescription = fallback,
                contentScale = ContentScale.Crop,
                onSuccess = { state = ArtState.READY },
                onError = { state = ArtState.FAILED },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

private enum class ArtState { LOADING, READY, FAILED }

/** "The Bear" -> "TB"; "Dune" -> "D". Two letters maximum so it never wraps. */
internal fun initials(name: String): String {
    val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(1).uppercase()
        else -> (words[0].take(1) + words[1].take(1)).uppercase()
    }
}

// ---------------------------------------------------------------------------
// Buttons
// ---------------------------------------------------------------------------

/**
 * One primary action per surface. Filled, because a primary action that is not
 * visually dominant is not a primary action.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PrimaryButton(
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(PillShape),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = NovaPalette.accent,
            contentColor = NovaPalette.background,
            focusedContainerColor = NovaPalette.textPrimary,
            focusedContentColor = NovaPalette.background
        ),
        scale = focusScale(),
        border = focusBorder(PillShape)
    ) {
        ButtonContent(label, icon, NovaType.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
    }
}

/** Secondary actions are outlined so they never compete with the primary. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SecondaryButton(
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    /** A switched-on toggle (Preload): tinted fill and accent outline. */
    active: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(PillShape),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = if (active) NovaPalette.accent.copy(alpha = 0.22f) else Color.Transparent,
            contentColor = if (active) NovaPalette.accent else NovaPalette.textPrimary,
            focusedContainerColor = NovaPalette.surfaceHigh,
            focusedContentColor = NovaPalette.textPrimary
        ),
        scale = focusScale(),
        // Outlined at rest so it reads as a button; the ring thickens on focus.
        border = androidx.tv.material3.ClickableSurfaceDefaults.border(
            border = Border(
                BorderStroke(1.dp, if (active) NovaPalette.accent else NovaPalette.textMuted.copy(alpha = 0.5f)),
                shape = PillShape
            ),
            focusedBorder = Border(BorderStroke(FocusRingWidth, NovaPalette.accent), shape = PillShape)
        )
    ) {
        ButtonContent(label, icon, NovaType.body)
    }
}

@Composable
private fun ButtonContent(label: String, icon: ImageVector?, style: androidx.compose.ui.text.TextStyle) {
    Row(
        Modifier.padding(start = if (icon != null) 24.dp else 32.dp, end = 32.dp, top = 16.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            androidx.tv.material3.Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(text = label, style = style, maxLines = 1)
    }
}

/** A filter chip. Selected is a state, not a decoration: it reflects a real filter. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun FilterChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(PillShape),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = if (selected) NovaPalette.accent.copy(alpha = 0.18f) else NovaPalette.surface,
            contentColor = if (selected) NovaPalette.accent else NovaPalette.textMuted,
            focusedContainerColor = NovaPalette.surfaceHigh,
            focusedContentColor = NovaPalette.textPrimary
        ),
        scale = focusScale(),
        border = focusBorder(PillShape)
    ) {
        Text(
            text = label,
            style = NovaType.meta,
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp)
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun focusScale() = androidx.tv.material3.ClickableSurfaceDefaults.scale(
    focusedScale = if (LocalReduceMotion.current) 1f else 1.05f
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun focusBorder(shape: androidx.compose.ui.graphics.Shape) = androidx.tv.material3.ClickableSurfaceDefaults.border(
    focusedBorder = Border(BorderStroke(FocusRingWidth, NovaPalette.accent), shape = shape)
)

/**
 * A whole row as one focus target.
 *
 * Settings and Addons rows used to be plain Rows with a small button at the
 * far right, so focus jumped between tiny pills and the row itself never
 * showed where the viewer was. The row is now the target, and [trailing]
 * shows the value or action it triggers.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun FocusableRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
    content: @Composable () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(CardShape),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = NovaPalette.surface,
            contentColor = NovaPalette.textPrimary,
            focusedContainerColor = NovaPalette.surfaceHigh,
            focusedContentColor = NovaPalette.textPrimary
        ),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(
            focusedScale = if (LocalReduceMotion.current) 1f else 1.02f
        ),
        border = focusBorder(CardShape)
    ) {
        Row(
            Modifier.padding(horizontal = 26.dp, vertical = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(Modifier.weight(1f)) { content() }
            trailing()
        }
    }
}

// ---------------------------------------------------------------------------
// States
// ---------------------------------------------------------------------------

/**
 * Loading, drawn in the shape of the content that is coming.
 *
 * A centred spinner admits the layout was not planned, and content that jumps
 * when it arrives reads as a bug at three metres.
 */
@Composable
fun SkeletonRow(cardCount: Int = 7, modifier: Modifier = Modifier) = ShimmerPosterRow(cardCount, modifier = modifier)

/**
 * The empty state.
 *
 * Three parts, always: what is missing, why, and one thing to do about it. A
 * blank grid tells the viewer the app is broken; this tells them the truth.
 */
@Composable
fun EmptyState(
    title: String,
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(title, style = NovaType.sectionTitle)
            Text(
                message,
                style = NovaType.meta,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(520.dp)
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(4.dp))
                PrimaryButton(actionLabel, onClick = onAction)
            }
        }
    }
}

/**
 * The error state.
 *
 * It names the source that failed, because "something went wrong" costs the
 * viewer a support round-trip and a named source costs them nothing.
 */
@Composable
fun ErrorState(
    title: String,
    detail: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(title, style = NovaType.sectionTitle, color = NovaPalette.danger)
            Text(
                detail,
                style = NovaType.meta,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(560.dp)
            )
            Spacer(Modifier.height(4.dp))
            PrimaryButton("Try again", onClick = onRetry)
        }
    }
}

/** A small legend dot: filled = answered, hollow = nothing, so the viewer is never lied to. */
@Composable
fun StatusDot(active: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier
            .width(8.dp)
            .height(8.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(if (active) NovaPalette.accent else NovaPalette.surfaceHigh)
    )
}

/** Section heading used above every shelf row. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = NovaType.sectionTitle,
        modifier = modifier.padding(bottom = 12.dp)
    )
}
```

### `app/src/main/java/dev/nova/tv/ui/components/Shimmer.kt`

```kotlin
// Shimmer animation after ARVIO's ShimmerState / SkeletonBox
// (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7,
// app/src/main/kotlin/com/arflix/tv/ui/components/SkeletonLoader.kt),
// Apache License 2.0. Changes for Nova: Nova palette, reduce-motion support,
// and only the poster/landscape/hero shapes Nova draws.
package dev.nova.tv.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaShape

/** One shared sweep for every placeholder on screen (ARVIO ShimmerState). */
@Composable
fun shimmerBrush(): Brush {
    if (LocalReduceMotion.current) return SolidColor(NovaPalette.surface)
    val transition = rememberInfiniteTransition(label = "shimmer")
    val x by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1400f,
        animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart),
        label = "shimmerX"
    )
    return Brush.linearGradient(
        colors = listOf(NovaPalette.surface, NovaPalette.surfaceHigh, NovaPalette.surface),
        start = Offset(x - 600f, 0f),
        end = Offset(x, 0f)
    )
}

@Composable
fun ShimmerBox(modifier: Modifier, radius: Dp = NovaShape.card) {
    Box(modifier.clip(RoundedCornerShape(radius)).background(shimmerBrush()))
}

/** A row of poster placeholders in the exact size of the real cards. */
@Composable
fun ShimmerPosterRow(count: Int = 7, cardWidth: Dp = PosterWidth, modifier: Modifier = Modifier) {
    Column(modifier) {
        ShimmerBox(Modifier.width(180.dp).height(22.dp))
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(CardGap)) {
            repeat(count) { ShimmerBox(Modifier.width(cardWidth).aspectRatio(2f / 3f)) }
        }
    }
}

@Composable
fun ShimmerHero(modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ShimmerBox(Modifier.width(420.dp).height(44.dp))
        ShimmerBox(Modifier.width(260.dp).height(20.dp))
        ShimmerBox(Modifier.fillMaxWidth(0.42f).height(56.dp))
        Spacer(Modifier.height(4.dp))
        ShimmerBox(Modifier.width(150.dp).height(52.dp), radius = NovaShape.pill)
    }
}
```

### `app/src/main/java/dev/nova/tv/ui/focus/ArvioDpadFocus.kt`

```kotlin
// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original path:
//   app/src/main/kotlin/com/arflix/tv/ui/focus/ArvioDpadFocus.kt
// Changes for Nova: package name; the unused manual bring-into-view boundary
// (deprecated BringIntoViewResponder API) was dropped. See THIRD_PARTY_NOTICES.md.
package dev.nova.tv.ui.focus

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.Key

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
fun Modifier.arvioDpadFocusGroup(
    enableFocusRestorer: Boolean = true
): Modifier {
    // Compose's focusRestorer(onRestoreFailed = { restoreFocusRequester }) captures the
    // requester at modifier-application time and, on a focus enter whose automatic restore
    // fails, calls requestFocus() ITSELF — deep inside the modifier, without a try/catch.
    // When the restore target lives in a LazyColumn row that is not yet composed/attached
    // (the case right after categories finish loading on a fresh TV entry), that internal
    // requestFocus() throws IllegalStateException: FocusRequester is not initialized and
    // crashes the app, unreachable by the runCatching guards wrapping direct calls.
    //
    // Keep focus restoration limited to Compose's own saved focus history. Callers that
    // need an initial focus target should request it after the target is attached instead
    // of supplying a fallback that Compose can invoke before a lazy item is composed.
    val restorer = if (enableFocusRestorer) Modifier.focusRestorer() else Modifier
    return this.then(restorer).focusGroup()
}

fun isArvioDpadNavigationKey(key: Key): Boolean {
    return key == Key.DirectionLeft ||
        key == Key.DirectionRight ||
        key == Key.DirectionUp ||
        key == Key.DirectionDown
}

/**
 * Mirrors a horizontal D-pad key when the layout direction is RTL.
 *
 * In an RTL locale the IPTV screen's visuals are mirrored by Compose, but its
 * navigation code is written against an LTR mental model (Left = toward the
 * sidebar / earlier, Right = deeper / later). Feeding the mirrored key into that
 * code keeps focus movement pointing the same way the eye expects. Vertical and
 * non-directional keys pass through untouched.
 */
fun Key.mirrorHorizontalForRtl(isRtl: Boolean): Key {
    if (!isRtl) return this
    return when (this) {
        Key.DirectionLeft -> Key.DirectionRight
        Key.DirectionRight -> Key.DirectionLeft
        else -> this
    }
}

@Stable
class ArvioDpadRepeatGate(
    private val horizontalMinRepeatIntervalMs: Long,
    private val verticalMinRepeatIntervalMs: Long = horizontalMinRepeatIntervalMs
) {
    private var lastKeyCode: Int = Int.MIN_VALUE
    private var lastHandledAtMs: Long = 0L

    fun shouldSkip(keyCode: Int, repeatCount: Int, nowMs: Long): Boolean {
        if (repeatCount <= 0) {
            lastKeyCode = keyCode
            lastHandledAtMs = nowMs
            return false
        }

        val minRepeatIntervalMs = when (keyCode) {
            AndroidKeyEvent.KEYCODE_DPAD_UP,
            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> verticalMinRepeatIntervalMs
            else -> horizontalMinRepeatIntervalMs
        }
        val skip = keyCode == lastKeyCode && nowMs - lastHandledAtMs < minRepeatIntervalMs
        if (!skip) {
            lastKeyCode = keyCode
            lastHandledAtMs = nowMs
        }
        return skip
    }

    fun reset() {
        lastKeyCode = Int.MIN_VALUE
        lastHandledAtMs = 0L
    }
}

@Composable
fun rememberArvioDpadRepeatGate(
    minRepeatIntervalMs: Long = 82L,
    horizontalMinRepeatIntervalMs: Long = minRepeatIntervalMs,
    verticalMinRepeatIntervalMs: Long = minRepeatIntervalMs
): ArvioDpadRepeatGate {
    return remember(horizontalMinRepeatIntervalMs, verticalMinRepeatIntervalMs) {
        ArvioDpadRepeatGate(
            horizontalMinRepeatIntervalMs = horizontalMinRepeatIntervalMs,
            verticalMinRepeatIntervalMs = verticalMinRepeatIntervalMs
        )
    }
}
```

### `app/src/main/java/dev/nova/tv/ui/focus/NovaDpad.kt`

```kotlin
// Key-repeat gating follows ARVIO (https://github.com/ProdigyV21/ARVIO, commit
// 31ce7d7, Apache License 2.0): HomeScreen.kt / DetailsScreen.kt /
// SettingsScreen.kt gate held D-pad keys at 80 ms horizontally and 112 ms
// vertically. See THIRD_PARTY_NOTICES.md.
package dev.nova.tv.ui.focus

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/** ARVIO's intervals for held D-pad keys. */
const val DPAD_REPEAT_HORIZONTAL_MS = 80L
const val DPAD_REPEAT_VERTICAL_MS = 112L

/**
 * Drop held-key repeats that arrive faster than focus can settle. Without it a
 * held Right on a remote that repeats every 30 ms outruns LazyRow composition:
 * focus lands on a card that is not laid out yet and jumps to another row.
 * First presses always pass, so tapping stays instant.
 */
@Composable
fun Modifier.dpadRepeatGate(): Modifier {
    val gate = rememberArvioDpadRepeatGate(
        horizontalMinRepeatIntervalMs = DPAD_REPEAT_HORIZONTAL_MS,
        verticalMinRepeatIntervalMs = DPAD_REPEAT_VERTICAL_MS
    )
    return onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || !isArvioDpadNavigationKey(event.key)) return@onPreviewKeyEvent false
        gate.shouldSkip(
            keyCode = event.nativeKeyEvent.keyCode,
            repeatCount = event.nativeKeyEvent.repeatCount,
            nowMs = SystemClock.elapsedRealtime()
        )
    }
}

/**
 * Stop focus leaving a row sideways at its last card. Without it Right on the
 * last loaded poster (while the next page is still loading) moves focus to
 * whichever card in a neighbouring row happens to be nearest.
 */
fun Modifier.holdRowEnd(isLast: Boolean): Modifier =
    if (!isLast) this else onPreviewKeyEvent { event ->
        event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight
    }
```

### `app/src/main/java/dev/nova/tv/ui/focus/PivotScroll.kt`

```kotlin
package dev.nova.tv.ui.focus

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember

/**
 * Pivot scrolling, the Google TV / ARVIO row behaviour: the focused item is
 * held at a fixed fraction of the viewport instead of the list scrolling only
 * when focus hits the edge. Rows glide and focus stays where the eye is.
 *
 * Formula after the Android TV "Scroll with focus" guide
 * (developer.android.com/training/tv/playback/compose/scroll).
 */
@OptIn(ExperimentalFoundationApi::class)
private class PivotSpec(private val parentFraction: Float, private val childFraction: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val leading = parentFraction * containerSize - childFraction * size
        val target = if (size <= containerSize && containerSize - leading < size) containerSize - size else leading
        return offset - target
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PivotScroll(parentFraction: Float, childFraction: Float = 0f, content: @Composable () -> Unit) {
    val spec = remember(parentFraction, childFraction) { PivotSpec(parentFraction, childFraction) }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}
```

### `app/src/main/java/dev/nova/tv/ui/nav/NovaNav.kt`

```kotlin
package dev.nova.tv.ui.nav

/**
 * One navigation engine for the whole app.
 *
 * Before this file Nova had two BACK handlers that disagreed: the shell's
 * `BackHandler` called `viewModel.back()`, which stopped playback on the first
 * press, and `PlayerSurface` intercepted KEYCODE_BACK in `onPreviewKeyEvent`
 * with its own two-press rule and its own `chromeVisible` flag. Which one won
 * depended on focus, so BACK sometimes ended a film instantly and sometimes
 * needed two presses, and an unused `leaveArmed` flag recorded the intent of a
 * third design.
 *
 * Now every surface is a layer on one stack, BACK is resolved here from a
 * snapshot of that stack, and the shell's BackHandler is the only key path
 * that acts on it. The function is pure so the order is unit-tested
 * (`NovaNavTest`), not just described.
 */
enum class Layer {
    /** Rail destination (Home, Movies, ...). Always at the bottom. */
    ROUTE,
    /** A title's detail overlay. */
    DETAIL,
    /** Fullscreen playback. */
    PLAYER,
    /** Sources / Audio / Subtitles panel over the player. */
    PLAYER_PANEL,
    /** A sheet over a screen: the detail's source list or the add-website keyboard. */
    SHEET
}

enum class BackAction {
    CLOSE_PLAYER_PANEL,
    /** First BACK while watching only reveals the controls. */
    SHOW_PLAYER_CHROME,
    STOP_PLAYBACK,
    CLOSE_SHEET,
    CLOSE_DETAIL,
    CLEAR_QUERY,
    GO_HOME,
    /** Nothing left to close; let the system leave the app. */
    EXIT
}

data class NavSnapshot(
    val atHome: Boolean,
    val detailOpen: Boolean,
    val playing: Boolean,
    val panelOpen: Boolean,
    val chromeVisible: Boolean,
    val queryNotEmpty: Boolean,
    val sheetOpen: Boolean = false
) {
    /** The stack, bottom first, as the UI draws it. */
    val stack: List<Layer>
        get() = buildList {
            add(Layer.ROUTE)
            if (detailOpen) add(Layer.DETAIL)
            if (sheetOpen && !playing) add(Layer.SHEET)
            if (playing) add(Layer.PLAYER)
            if (playing && panelOpen) add(Layer.PLAYER_PANEL)
        }
}

fun resolveBack(s: NavSnapshot): BackAction = when (s.stack.last()) {
    Layer.PLAYER_PANEL -> BackAction.CLOSE_PLAYER_PANEL
    Layer.PLAYER -> if (s.chromeVisible) BackAction.STOP_PLAYBACK else BackAction.SHOW_PLAYER_CHROME
    Layer.SHEET -> BackAction.CLOSE_SHEET
    Layer.DETAIL -> BackAction.CLOSE_DETAIL
    Layer.ROUTE -> when {
        s.queryNotEmpty -> BackAction.CLEAR_QUERY
        !s.atHome -> BackAction.GO_HOME
        else -> BackAction.EXIT
    }
}
```

### `app/src/main/java/dev/nova/tv/ui/player/BufferingOverlay.kt`

```kotlin
package dev.nova.tv.ui.player

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nova.tv.player.BufferingStatus
import dev.nova.tv.ui.theme.NovaPalette
import kotlin.math.roundToInt

/**
 * The one buffering indicator, shared by the remote and the touch player.
 *
 * A spinner says "something is happening"; a counted ring says how far along
 * it is, which is the difference between waiting and wondering. The arc fills
 * as the buffer or the cold-start ramp advances, and the label names the
 * reason when there is one ("Switching to a faster source").
 */
@Composable
fun BufferingOverlay(
    status: BufferingStatus,
    modifier: Modifier = Modifier,
    ringSize: Dp = 104.dp
) {
    val target = (status.percent / 100f).coerceIn(0f, 1f)
    val progress by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(durationMillis = 360, easing = LinearEasing),
        label = "buffer-percent"
    )

    Column(
        modifier
            .background(NovaPalette.background.copy(alpha = 0.55f), RoundedCornerShape(22.dp))
            .padding(horizontal = 22.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(ringSize)) {
                val stroke = 5.dp.toPx()
                val inset = stroke / 2f
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(
                    color = NovaPalette.textPrimary.copy(alpha = 0.18f),
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round)
                )
                if (progress > 0f) {
                    drawArc(
                        color = NovaPalette.accent,
                        startAngle = -90f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(stroke, cap = StrokeCap.Round)
                    )
                }
            }
            Text(
                text = "${(progress * 100).roundToInt()}%",
                color = NovaPalette.textPrimary,
                fontSize = (ringSize.value * 0.24f).sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = status.label,
            color = NovaPalette.textPrimary.copy(alpha = 0.85f),
            fontSize = 13.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
```

### `app/src/main/java/dev/nova/tv/ui/player/PanelOption.kt`

```kotlin
package dev.nova.tv.ui.player

/**
 * One option in a player panel.
 *
 * The TV and mobile players draw the same Sources / Audio / Subtitles panels,
 * so the row model lives here once rather than as two file-private copies that
 * drift apart.
 */
internal data class PanelOption(
    val label: String,
    val detail: String?,
    val selected: Boolean,
    val onPick: () -> Unit
)
```

### `app/src/main/java/dev/nova/tv/ui/player/PlayerSurface.kt`

```kotlin
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.nova.tv.ui.player

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.PlayerView
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import dev.nova.tv.ui.screens.UpNext
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.tv.material3.Text
import dev.nova.tv.player.NovaPlayer
import dev.nova.tv.player.SkipSeconds
import dev.nova.tv.player.SubtitleStyle
import dev.nova.tv.player.formatPlaybackRate
import dev.nova.tv.player.nextPlaybackRate
import dev.nova.tv.player.applySubtitleStyle
import dev.nova.tv.ui.components.FocusableRow
import dev.nova.tv.ui.components.PrimaryButton
import dev.nova.tv.ui.components.SecondaryButton
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.PlayerPanel
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaSpace
import dev.nova.tv.ui.theme.NovaType

/**
 * The single player every source plays through.
 *
 * `PlayerView` owns the Surface (the one thing Compose cannot); the chrome is
 * built for a remote. Changes from the previous surface:
 *
 *  - BACK is no longer intercepted here. It goes through the shell's one
 *    BackHandler and `NovaNav.resolveBack`: panel, then reveal chrome, then
 *    stop. This surface used to keep its own `chromeVisible` flag and a
 *    two-press rule that fought the shell's handler.
 *  - Chrome visibility is `ChromeController` (the video.js rule), fed from the
 *    ARVIO engine's state: paused, buffering, ended or failed keep it up.
 *  - With chrome hidden, LEFT/RIGHT seek and OK/UP/DOWN reveal the controls;
 *    with chrome showing, the D-pad moves between real buttons. Previously OK
 *    always toggled play, so the on-screen buttons could never be pressed.
 *  - Sources, Audio and Subtitles panels: every stream the detail screen
 *    found is in one queue, and the viewer can switch without leaving.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PlayerSurface(
    player: NovaPlayer,
    title: String,
    viewModel: NovaViewModel,
    modifier: Modifier = Modifier
) {
    val engine by player.engineState.collectAsStateWithLifecycle()
    val session by player.session.collectAsStateWithLifecycle()
    val chrome by viewModel.chromeState.collectAsStateWithLifecycle()
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val buffering by player.buffering.collectAsStateWithLifecycle()
    val panel = ui.playerPanel
    val failure = session.failure

    LaunchedEffect(engine.isPlaying, engine.isBuffering, session.ended, failure) {
        viewModel.chrome.update {
            it.copy(
                playing = engine.isPlaying,
                buffering = engine.isBuffering,
                ended = session.ended,
                error = failure?.message
            )
        }
    }

    val rootFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val failureFocus = remember { FocusRequester() }
    val showChrome = chrome.chromeVisible && failure == null && panel == null && ui.upNext == null

    // Focus follows what is on screen. Without this, hiding the chrome removed
    // the focused button and the next key press went nowhere.
    LaunchedEffect(showChrome, failure != null, panel) {
        withFrameNanos { }
        runCatching {
            when {
                panel != null -> Unit // the panel focuses its own first row
                failure != null -> failureFocus.requestFocus()
                showChrome -> playFocus.requestFocus()
                else -> rootFocus.requestFocus()
            }
        }
    }

    Box(
        modifier
            .fillMaxSize()
            .background(NovaPalette.background)
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val code = event.nativeKeyEvent.keyCode
                if (code != AndroidKeyEvent.KEYCODE_BACK) viewModel.chrome.onUserActive()
                when (code) {
                    // Media keys work whatever has focus.
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { player.togglePlay(); true }
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY -> { player.play(); true }
                    AndroidKeyEvent.KEYCODE_MEDIA_PAUSE -> { player.pause(); true }
                    AndroidKeyEvent.KEYCODE_MEDIA_REWIND -> { player.seekBy(-SkipSeconds.HOLD); true }
                    AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { player.seekBy(SkipSeconds.HOLD); true }
                    AndroidKeyEvent.KEYCODE_CAPTIONS -> { viewModel.openPlayerPanel(PlayerPanel.SUBTITLES); true }
                    else -> if (showChrome || failure != null || panel != null || ui.upNext != null) {
                        false // the focus system moves between buttons
                    } else when (code) {
                        AndroidKeyEvent.KEYCODE_DPAD_LEFT -> { player.seekBy(-SkipSeconds.TAP); true }
                        AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> { player.seekBy(SkipSeconds.TAP); true }
                        AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                        AndroidKeyEvent.KEYCODE_ENTER,
                        AndroidKeyEvent.KEYCODE_DPAD_UP,
                        AndroidKeyEvent.KEYCODE_DPAD_DOWN -> true // onUserActive above revealed the chrome
                        else -> false
                    }
                }
            }
    ) {
        val exo = player.player
        // Held so caption styling can be applied to the same view after it is
        // created; PlayerView owns the Surface and the subtitle view.
        var playerView by remember { mutableStateOf<PlayerView?>(null) }
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    keepScreenOn = true
                    // The percentage ring below replaces PlayerView's spinner.
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    this.player = exo
                }.also { playerView = it }
            },
            modifier = Modifier.fillMaxSize()
        )
        LaunchedEffect(playerView, ui.subtitleStyle) {
            playerView?.applySubtitleStyle(ui.subtitleStyle)
        }

        // Counted, not just spinning: the ring shows how far the buffer is.
        // Only while the player is really waiting to play — a paused player can
        // sit in STATE_BUFFERING, and a ring over a paused film reads as broken.
        // `isPlaying` is real playback, so at the very start of a stream the
        // play intent (`playWhenReady`) is what keeps the ring up.
        if (failure == null && panel == null && engine.isBuffering && (engine.isPlaying || exo.playWhenReady)) {
            buffering?.let { status ->
                BufferingOverlay(status, Modifier.align(Alignment.Center))
            }
        }

        // Failover is never silent: say which source died and what is next.
        session.notice?.let { notice ->
            Text(
                text = notice,
                style = NovaType.meta,
                color = NovaPalette.textPrimary,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = NovaSpace.safeVertical)
                    .background(NovaPalette.surface.copy(alpha = 0.9f), RoundedCornerShape(50))
                    .padding(horizontal = 24.dp, vertical = 10.dp)
            )
        }

        if (session.stallPrompt && failure == null && panel == null) {
            // Keep-or-change: buffering escalated past the cheap fixes.
            // Keep locks this source for the title; the countdown changes
            // source at the same spot if the viewer does nothing.
            var left by remember { mutableIntStateOf(STALL_PROMPT_SECONDS) }
            val keepFocus = remember { FocusRequester() }
            LaunchedEffect(session.stallPrompt) {
                withFrameNanos { }
                runCatching { keepFocus.requestFocus() }
                left = STALL_PROMPT_SECONDS
                while (left > 0) {
                    delay(1_000)
                    left--
                }
                player.changeSourceAfterStall()
            }
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 176.dp)
                    .background(NovaPalette.surface.copy(alpha = 0.97f), RoundedCornerShape(18.dp))
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Still buffering", style = NovaType.sectionTitle, color = NovaPalette.textPrimary)
                Text(
                    "Keep this source, or switch? Switching resumes at the same spot.",
                    style = NovaType.meta,
                    color = NovaPalette.textMuted
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PrimaryButton("Keep source", modifier = Modifier.focusRequester(keepFocus)) { player.keepCurrentSource() }
                    SecondaryButton("Change source") { player.changeSourceAfterStall() }
                    Text(
                        "$left",
                        style = NovaType.meta,
                        color = NovaPalette.textMuted,
                        modifier = Modifier.align(Alignment.CenterVertically).padding(start = 4.dp)
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = showChrome,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Controls(
                player = player,
                title = title,
                position = engine.currentPositionMs,
                duration = engine.durationMs,
                playing = engine.isPlaying,
                buffering = engine.isBuffering,
                rate = engine.playbackSpeed,
                sourceLabel = session.current?.label,
                sourceIndex = session.index,
                sourceCount = session.sources.size,
                playFocus = playFocus,
                viewModel = viewModel
            )
        }

        failure?.let { problem ->
            Column(
                Modifier
                    .fillMaxSize()
                    .background(NovaPalette.background.copy(alpha = 0.92f))
                    .padding(48.dp)
                    .focusGroup(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("This one won't play right now", style = NovaType.sectionTitle)
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (problem.retryable) {
                        PrimaryButton("Try again", modifier = Modifier.focusRequester(failureFocus)) { player.retry() }
                        SecondaryButton("Other sources") { viewModel.openPlayerPanel(PlayerPanel.SOURCES) }
                    } else {
                        PrimaryButton("Other sources", modifier = Modifier.focusRequester(failureFocus)) {
                            viewModel.openPlayerPanel(PlayerPanel.SOURCES)
                        }
                    }
                    SecondaryButton("Close", onClick = viewModel::stopPlayback)
                }
            }
        }

        ui.upNext?.let { next ->
            UpNextCard(next, viewModel, Modifier.align(Alignment.BottomEnd))
        }

        if (panel != null) {
            Panel(
                panel = panel,
                player = player,
                viewModel = viewModel,
                subtitleStyle = ui.subtitleStyle,
                modifier = Modifier.align(Alignment.CenterEnd)
            )
        }
    }
}

@Composable
private fun Controls(
    player: NovaPlayer,
    title: String,
    position: Long,
    duration: Long,
    playing: Boolean,
    buffering: Boolean,
    rate: Float,
    sourceLabel: String?,
    sourceIndex: Int,
    sourceCount: Int,
    playFocus: FocusRequester,
    viewModel: NovaViewModel
) {
    val preload by player.preloadStatus.collectAsStateWithLifecycle()
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(androidx.compose.ui.graphics.Color.Transparent, NovaPalette.background.copy(alpha = 0.92f))
                )
            )
            .padding(horizontal = NovaSpace.safeHorizontal, vertical = NovaSpace.safeVertical)
            .focusGroup()
    ) {
        Text(title, style = NovaType.sectionTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (sourceLabel != null) {
            Text(
                text = if (sourceCount > 1) "$sourceLabel · ${sourceIndex + 1}/$sourceCount" else sourceLabel,
                style = NovaType.meta,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(14.dp))
        ProgressBar(position, duration, preloadedMs = if (preload.active) preload.aheadMs else 0L)
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Text(
                text = formatTime(position),
                style = NovaType.meta,
                color = NovaPalette.textPrimary
            )
            Spacer(Modifier.weight(1f))
            Text(if (duration > 0) formatTime(duration) else "--:--", style = NovaType.meta)
        }
        Spacer(Modifier.height(14.dp))
        // Scrolls with focus: eight pills do not fit 960 dp, and none may be cut off.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PrimaryButton(
                if (playing) "Pause" else "Play",
                modifier = Modifier.focusRequester(playFocus)
            ) { player.togglePlay() }
            SecondaryButton("−${SkipSeconds.TAP / 1000}s") { player.seekBy(-SkipSeconds.TAP) }
            SecondaryButton("+${SkipSeconds.TAP / 1000}s") { player.seekBy(SkipSeconds.TAP) }
            // FastStream-style anti-buffering: Off → Preload → Multi-thread.
            SecondaryButton(
                label = if (preload.unavailable) "No preload" else preload.mode.label,
                icon = Icons.Filled.Refresh,
                active = preload.mode != dev.nova.tv.player.preload.PreloadMode.OFF && !preload.unavailable
            ) {
                val next = player.preloadMode().next()
                player.setPreload(next)
                viewModel.setPreload(next)
            }
            // Speed is the persisted player rate, shared with the phone surface.
            SecondaryButton(
                label = formatPlaybackRate(rate),
                active = rate != 1f
            ) {
                val next = nextPlaybackRate(rate)
                player.setRate(next)
                viewModel.setPlaybackRate(next)
            }
            if (sourceCount > 1) SecondaryButton("Sources") { viewModel.openPlayerPanel(PlayerPanel.SOURCES) }
            SecondaryButton("Quality") { viewModel.openPlayerPanel(PlayerPanel.QUALITY) }
            SecondaryButton("Audio") { viewModel.openPlayerPanel(PlayerPanel.AUDIO) }
            SecondaryButton("Subtitles") { viewModel.openPlayerPanel(PlayerPanel.SUBTITLES) }
            SecondaryButton("Close", onClick = viewModel::stopPlayback)
        }
    }
}

@Composable
private fun ProgressBar(position: Long, duration: Long, preloadedMs: Long = 0L) {
    val fraction = if (duration <= 0) 0f else (position.toFloat() / duration).coerceIn(0f, 1f)
    val preloaded = if (duration <= 0) 0f else ((position + preloadedMs).toFloat() / duration).coerceIn(0f, 1f)
    Box(
        Modifier
            .fillMaxWidth()
            .height(6.dp)
            .background(NovaPalette.surfaceHigh, RoundedCornerShape(3.dp))
    ) {
        // What is already on disk ahead of the playhead.
        if (preloaded > fraction) {
            Box(
                Modifier
                    .fillMaxWidth(preloaded)
                    .fillMaxHeight()
                    .background(NovaPalette.textPrimary.copy(alpha = 0.35f), RoundedCornerShape(3.dp))
            )
        }
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .fillMaxHeight()
                .background(NovaPalette.accent, RoundedCornerShape(3.dp))
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Panel(
    panel: PlayerPanel,
    player: NovaPlayer,
    viewModel: NovaViewModel,
    subtitleStyle: SubtitleStyle,
    modifier: Modifier
) {
    val engine by player.engineState.collectAsStateWithLifecycle()
    val session by player.session.collectAsStateWithLifecycle()

    val options: List<PanelOption> = when (panel) {
        PlayerPanel.SOURCES -> session.sources.mapIndexed { i, stream ->
            val tried = i in session.tried && i != session.index
            PanelOption(
                label = stream.label,
                detail = listOfNotNull(
                    when {
                        i == session.index -> "Playing"
                        tried -> "Failed"
                        else -> null
                    },
                    "Server".takeIf { stream.isWebsiteServer }
                ).joinToString(" · ").ifBlank { null },
                selected = i == session.index
            ) {
                player.selectSource(i)
                viewModel.closePlayerPanel()
            }
        }
        PlayerPanel.QUALITY -> listOf(
            PanelOption("Auto", null, engine.selectedVideoIndex < 0) {
                player.engine.selectVideoTrack(-1)
                viewModel.closePlayerPanel()
            }
        ) + engine.videoTracks.map { track ->
            PanelOption(track.displayLabel(), null, track.index == engine.selectedVideoIndex) {
                player.engine.selectVideoTrack(track.index)
                viewModel.closePlayerPanel()
            }
        }
        PlayerPanel.AUDIO -> engine.audioTracks.map { track ->
            val detail = listOfNotNull(
                track.language?.uppercase(),
                track.channelCount.takeIf { it > 0 }?.let { "${it}ch" },
                track.mimeType?.substringAfter('/')
            ).joinToString("  ·  ").ifBlank { null }
            PanelOption(track.displayLabel(), detail, track.index == engine.selectedAudioIndex) {
                player.engine.selectAudioTrack(track.index)
                viewModel.closePlayerPanel()
            }
        }
        PlayerPanel.SUBTITLES -> listOf(
            PanelOption("Off", null, engine.selectedSubtitleTrack == null) {
                player.engine.selectSubtitleTrack(null)
                viewModel.closePlayerPanel()
            }
        ) + listOf(
            // Style stays on screen while it is adjusted, unlike a track pick.
            PanelOption("Caption font", subtitleStyle.font.label, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextFont())
            },
            PanelOption("Text colour", subtitleStyle.textColor.label, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextTextColor())
            },
            PanelOption("Border", subtitleStyle.border.label, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextBorder())
            },
            PanelOption("Caption size", subtitleStyle.sizeLabel, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextSize())
            },
            PanelOption("Caption box", subtitleStyle.backgroundLabel, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextBackground())
            },
            PanelOption("Caption height", subtitleStyle.bottomLabel, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextBottom())
            }
        ) + engine.subtitleTracks.map { track ->
            PanelOption(
                track.displayLabel(),
                null,
                track.id == engine.selectedSubtitleTrack?.id
            ) {
                player.engine.selectSubtitleTrack(track)
                viewModel.closePlayerPanel()
            }
        }
    }

    val first = remember(panel) { FocusRequester() }
    LaunchedEffect(panel, options.isNotEmpty()) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }

    Column(
        modifier
            .width(420.dp)
            .fillMaxHeight()
            .background(NovaPalette.surface.copy(alpha = 0.97f))
            .padding(horizontal = 28.dp, vertical = NovaSpace.safeVertical)
            .focusGroup()
            // The panel is modal: D-pad cannot wander into the hidden chrome.
            .focusProperties { onExit = { cancelFocusChange() } }
    ) {
        Text(panel.label, style = NovaType.sectionTitle)
        Spacer(Modifier.height(16.dp))
        if (options.isEmpty()) {
            Text(
                text = when (panel) {
                    PlayerPanel.AUDIO -> "One audio track"
                    else -> "None available"
                },
                style = NovaType.meta
            )
            Spacer(Modifier.height(16.dp))
            PrimaryButton("Close", modifier = Modifier.focusRequester(first), onClick = viewModel::closePlayerPanel)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(options) { i, option ->
                    FocusableRow(
                        onClick = option.onPick,
                        modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                        trailing = {
                            option.detail?.let {
                                Text(
                                    it,
                                    style = NovaType.meta,
                                    color = if (option.selected) NovaPalette.accent else NovaPalette.textMuted
                                )
                            }
                        }
                    ) {
                        Text(
                            text = option.label,
                            color = if (option.selected) NovaPalette.accent else NovaPalette.textPrimary,
                            style = NovaType.body,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

internal fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/**
 * Up next (ARVIO NextEpisodeOverlay): a card in the corner with a countdown.
 * OK plays now, BACK or Cancel stays on the finished episode.
 */
@Composable
private fun UpNextCard(next: UpNext, viewModel: NovaViewModel, modifier: Modifier) {
    var left by androidx.compose.runtime.remember(next) { mutableIntStateOf(UP_NEXT_SECONDS) }
    val focus = remember(next) { FocusRequester() }
    LaunchedEffect(next) {
        withFrameNanos { }
        runCatching { focus.requestFocus() }
        while (left > 0) {
            delay(1_000)
            left--
        }
        viewModel.playNext()
    }
    Column(
        modifier
            .padding(NovaSpace.safeHorizontal)
            .width(380.dp)
            .background(NovaPalette.surface.copy(alpha = 0.96f), RoundedCornerShape(18.dp))
            .padding(18.dp)
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!next.thumbnail.isNullOrBlank()) {
            AsyncImage(
                model = next.thumbnail,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))
            )
        }
        Text(next.label, style = NovaType.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton("Play in $left", modifier = Modifier.focusRequester(focus), onClick = viewModel::playNext)
            SecondaryButton("Cancel", onClick = viewModel::cancelUpNext)
        }
    }
}

private const val UP_NEXT_SECONDS = 8
private const val STALL_PROMPT_SECONDS = 6
```

### `app/src/main/java/dev/nova/tv/ui/screens/NovaApp.kt`

```kotlin
package dev.nova.tv.ui.screens

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.nova.tv.ui.focus.dpadRepeatGate
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.nova.tv.ui.components.ContentEntry
import dev.nova.tv.ui.components.FocusRestore
import dev.nova.tv.ui.components.LocalContentEntry
import dev.nova.tv.ui.components.LocalFocusRestore
import dev.nova.tv.ui.focus.arvioDpadFocusGroup
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaShape
import dev.nova.tv.ui.theme.NovaSpace
import dev.nova.tv.ui.theme.NovaTheme
import dev.nova.tv.ui.theme.NovaType

/**
 * The shell: an icon rail over full-bleed screens.
 *
 *  - Screens draw edge to edge (backdrops run behind the rail) and inset their
 *    own content by [ContentStart], so nothing reflows when the rail opens.
 *  - The rail is icons only until it takes focus, then slides open with labels
 *    over the content.
 *  - BACK is handled once, here, through `ui/nav/NovaNav.resolveBack`.
 *  - Route changes crossfade; the detail rises in; the player fades over all.
 */
@Composable
fun NovaApp(viewModel: NovaViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalContext.current as? Activity

    NovaTheme(reduceMotion = state.reduceMotion) {
        BackHandler(enabled = true) {
            if (!viewModel.back()) activity?.finish()
        }
        val reduced = LocalReduceMotion.current

        val restoreId = if (state.detail == null && state.playback == null) state.restoreFocusId else null
        val contentEntry = remember { ContentEntry() }
        CompositionLocalProvider(
            LocalFocusRestore provides FocusRestore(restoreId, viewModel::consumeFocusRestore),
            LocalContentEntry provides contentEntry
        ) {
            Box(Modifier.fillMaxSize().dpadRepeatGate().background(NovaPalette.background)) {
                val covered = state.detail != null || state.playback != null

                AnimatedContent(
                    targetState = state.route,
                    transitionSpec = {
                        if (reduced) EnterTransition.None togetherWith ExitTransition.None
                        else (fadeIn(tween(260, delayMillis = 60)) + slideInVertically(tween(320)) { it / 24 }) togetherWith fadeOut(tween(160))
                    },
                    label = "route",
                    modifier = Modifier.fillMaxSize()
                ) { route ->
                    // One branch per destination: a Route without a screen fails to compile.
                    when (route) {
                        Route.HOME -> HomeScreen(state, viewModel)
                        Route.MOVIES -> BrowseScreen(Route.MOVIES, state, viewModel)
                        Route.SERIES -> BrowseScreen(Route.SERIES, state, viewModel)
                        Route.DUAL_AUDIO -> DualAudioScreen(state, viewModel)
                        Route.SEARCH -> SearchScreen(state, viewModel)
                        Route.MY_LIST -> MyListScreen(state, viewModel)
                        Route.DOWNLOADS -> DownloadsScreen(state, viewModel)
                        Route.SOURCES -> SourcesScreen(state, viewModel)
                        Route.SETTINGS -> SettingsScreen(state, viewModel)
                    }
                }

                if (!covered) {
                    SideRail(current = state.route, onSelect = viewModel::navigate, modifier = Modifier.zIndex(1f))
                }

                AnimatedVisibility(
                    visible = state.detail != null && state.playback == null,
                    enter = if (reduced) EnterTransition.None else fadeIn(tween(240)) + scaleIn(tween(320), initialScale = 1.04f),
                    exit = if (reduced) ExitTransition.None else fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 1.02f),
                    modifier = Modifier.zIndex(2f)
                ) {
                    DetailScreen(state, viewModel)
                }

                state.playback?.let { request ->
                    Box(Modifier.zIndex(3f)) { NovaPlayerHost(request = request, viewModel = viewModel) }
                }

                Toast(state.toast, Modifier.align(Alignment.BottomCenter).zIndex(4f))
            }
        }
    }
}

/** Where screen content starts, clear of the collapsed rail. */
internal val ContentStart = 124.dp
private val RailCollapsed = 96.dp
private val RailExpanded = 264.dp

@Composable
private fun Toast(message: String?, modifier: Modifier = Modifier) {
    var last by remember { mutableStateOf("") }
    if (message != null) last = message
    AnimatedVisibility(
        visible = message != null,
        enter = fadeIn() + slideInVertically { it },
        exit = fadeOut() + slideOutVertically { it },
        modifier = modifier.padding(bottom = NovaSpace.safeVertical)
    ) {
        Text(
            text = last,
            style = NovaType.body,
            modifier = Modifier
                .background(NovaPalette.surfaceHigh.copy(alpha = 0.96f), RoundedCornerShape(50))
                .padding(horizontal = 28.dp, vertical = 12.dp)
        )
    }
}

// ---------------------------------------------------------------------------
// Rail
// ---------------------------------------------------------------------------

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SideRail(current: Route, onSelect: (Route) -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val reduced = LocalReduceMotion.current
    val contentEntry = LocalContentEntry.current
    val width by animateDpAsState(
        targetValue = if (expanded) RailExpanded else RailCollapsed,
        animationSpec = if (reduced) snap() else tween(200),
        label = "rail"
    )
    val requesters = remember { Route.entries.associateWith { FocusRequester() } }

    Column(
        modifier
            .width(width)
            .fillMaxHeight()
            .background(
                if (expanded) {
                    Brush.horizontalGradient(listOf(NovaPalette.background, NovaPalette.background.copy(alpha = 0.94f), Color.Transparent))
                } else {
                    Brush.horizontalGradient(listOf(NovaPalette.background.copy(alpha = 0.85f), Color.Transparent))
                }
            )
            .onFocusChanged { expanded = it.hasFocus }
            // Right hands focus to the screen's first control instead of whatever
            // row happens to line up with the icon.
            .onPreviewKeyEvent { event ->
                event.type == KeyEventType.KeyDown &&
                    event.key == Key.DirectionRight &&
                    contentEntry.focusFirst()
            }
            // Compose's own focus history: re-entering lands on the last item.
            .arvioDpadFocusGroup()
            .padding(vertical = NovaSpace.safeVertical, horizontal = 16.dp),
        // 8 destinations × 48 dp + gaps fit under the NOVA mark on a 540 dp-high TV screen.
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
    ) {
        Route.entries.forEach { entry ->
            RailItem(
                route = entry,
                selected = entry == current,
                expanded = expanded,
                requester = requesters.getValue(entry),
                onClick = { onSelect(entry) }
            )
        }
    }
    Text(
        text = "NOVA",
        style = NovaType.sectionTitle.copy(fontSize = 18.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp),
        color = NovaPalette.accent,
        modifier = Modifier.padding(start = 28.dp, top = NovaSpace.safeVertical).zIndex(1f)
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun RailItem(
    route: Route,
    selected: Boolean,
    expanded: Boolean,
    requester: FocusRequester,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .focusRequester(requester),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(percent = NovaShape.pillPercent)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = if (selected) NovaPalette.textPrimary else NovaPalette.textMuted,
            focusedContainerColor = NovaPalette.textPrimary,
            focusedContentColor = NovaPalette.background
        ),
        scale = androidx.tv.material3.ClickableSurfaceDefaults.scale(focusedScale = if (LocalReduceMotion.current) 1f else 1.04f)
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon(route), contentDescription = route.label, modifier = Modifier.size(26.dp))
            if (expanded) {
                Spacer(Modifier.width(16.dp))
                Text(route.label, style = NovaType.body.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else if (selected) {
                Spacer(Modifier.width(6.dp))
                Box(Modifier.size(5.dp).background(NovaPalette.accent, RoundedCornerShape(50)))
            }
        }
    }
}

internal fun icon(route: Route): ImageVector = when (route) {
    Route.HOME -> Icons.Filled.Home
    Route.MOVIES -> Icons.Filled.PlayArrow
    Route.SERIES -> Icons.AutoMirrored.Filled.List
    Route.DUAL_AUDIO -> Icons.Filled.Star
    Route.SEARCH -> Icons.Filled.Search
    Route.MY_LIST -> Icons.Filled.Favorite
    Route.DOWNLOADS -> Icons.Filled.Download
    Route.SOURCES -> Icons.Filled.Build
    Route.SETTINGS -> Icons.Filled.Settings
}
```

### `app/src/main/java/dev/nova/tv/ui/screens/NovaBrowse.kt`

```kotlin
package dev.nova.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.ui.components.CardGap
import dev.nova.tv.download.DownloadJob
import dev.nova.tv.download.DownloadStatus
import dev.nova.tv.ui.components.EmptyState
import dev.nova.tv.ui.components.FilterChip
import dev.nova.tv.ui.components.PosterCard
import dev.nova.tv.ui.components.SecondaryButton
import dev.nova.tv.ui.components.RegisterContentEntry
import dev.nova.tv.ui.components.ShimmerBox
import dev.nova.tv.ui.focus.PivotScroll
import dev.nova.tv.ui.focus.arvioDpadFocusGroup
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaSpace
import dev.nova.tv.ui.theme.NovaType

private const val GRID_COLUMNS = 6

/** Movies / Series: a genre strip over an endless poster grid. */
@Composable
fun BrowseScreen(route: Route, state: NovaState, viewModel: NovaViewModel) {
    val type = if (route == Route.SERIES) "series" else "movie"
    val browse = state.browse[route] ?: BrowseState(loading = true)
    val genres = state.genres[type].orEmpty()

    // Entering the catalogue puts focus on the genre strip, and the rail's Right
    // lands here too, so the grid is always one Down away.
    val entry = remember { FocusRequester() }
    RegisterContentEntry(entry)
    LaunchedEffect(route) {
        withFrameNanos { }
        runCatching { entry.requestFocus() }
    }

    Column(Modifier.fillMaxSize().padding(top = NovaSpace.safeVertical)) {
        Text(route.label, style = NovaType.display, modifier = Modifier.padding(start = ContentStart))
        Spacer(Modifier.height(24.dp))
        PivotScroll(parentFraction = 0.05f) {
            LazyRow(
                modifier = Modifier.arvioDpadFocusGroup(),
                contentPadding = PaddingValues(start = ContentStart, end = 140.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "all") {
                    FilterChip("All", selected = browse.genre == null, modifier = Modifier.focusRequester(entry)) {
                        viewModel.selectGenre(route, null)
                    }
                }
                items(genres, key = { it }) { g -> FilterChip(g, selected = browse.genre == g) { viewModel.selectGenre(route, g) } }
            }
        }
        Spacer(Modifier.height(24.dp))
        PosterGrid(
            items = browse.items,
            loading = browse.loading,
            onOpen = viewModel::openTitle,
            onNearEnd = { viewModel.loadBrowse(route) },
            focusFirst = false
        )
    }
}

/** Search: the query, a keyboard, results. Popular titles fill the empty state. */
@Composable
fun SearchScreen(state: NovaState, viewModel: NovaViewModel) {
    val firstKey = remember { FocusRequester() }
    RegisterContentEntry(firstKey)
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstKey.requestFocus() }
    }
    val popular = state.shelves.firstOrNull { it.style == ShelfStyle.POSTER }?.items.orEmpty()
    val showing = if (state.query.isBlank()) popular else state.results

    Row(Modifier.fillMaxSize().padding(top = NovaSpace.safeVertical)) {
        Column(Modifier.padding(start = ContentStart).width(420.dp)) {
            QueryField(state.query.ifEmpty { "Search" }, placeholder = state.query.isEmpty())
            Spacer(Modifier.height(20.dp))
            OnScreenKeyboard(
                layout = KeyboardLayout.SEARCH,
                onKey = viewModel::appendQuery,
                onBackspace = viewModel::backspaceQuery,
                onClear = { viewModel.setQuery("") },
                firstKey = firstKey
            )
        }
        Spacer(Modifier.width(36.dp))
        Box(Modifier.weight(1f)) {
            when {
                state.query.isNotBlank() && !state.searching && state.results.isEmpty() && state.query.trim().length >= 2 ->
                    EmptyState(title = "No results", message = "Try a different spelling.")
                else -> PosterGrid(
                    items = showing,
                    loading = state.searching && state.results.isEmpty(),
                    onOpen = viewModel::openTitle,
                    columns = 5,
                    startPadding = 0.dp,
                    header = if (state.query.isBlank() && popular.isNotEmpty()) "Popular" else null
                )
            }
        }
    }
}

@Composable
internal fun QueryField(text: String, placeholder: Boolean) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(60.dp)
            .background(NovaPalette.surface, RoundedCornerShape(14.dp))
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            text = if (placeholder) text else "$text|",
            style = NovaType.sectionTitle,
            color = if (placeholder) NovaPalette.textMuted else NovaPalette.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.StartEllipsis
        )
    }
}

/** My List: everything saved, newest first. */
@Composable
fun MyListScreen(state: NovaState, viewModel: NovaViewModel) {
    Column(Modifier.fillMaxSize().padding(top = NovaSpace.safeVertical)) {
        Text("My List", style = NovaType.display, modifier = Modifier.padding(start = ContentStart))
        Spacer(Modifier.height(28.dp))
        if (state.myList.isEmpty()) {
            EmptyState(title = "Nothing here yet", message = "Add titles from their page and they will wait for you here.")
        } else {
            PosterGrid(items = state.myList, loading = false, onOpen = viewModel::openTitle, focusFirst = true)
        }
    }
}

/** Downloads: pause, resume and remove everything saving offline. */
@Composable
fun DownloadsScreen(state: NovaState, viewModel: NovaViewModel) {
    Column(Modifier.fillMaxSize().padding(top = NovaSpace.safeVertical)) {
        Text("Downloads", style = NovaType.display, modifier = Modifier.padding(start = ContentStart))
        Spacer(Modifier.height(28.dp))
        if (state.downloads.isEmpty()) {
            EmptyState(
                title = "No downloads yet",
                message = "Start one from a title's page and it will save here for offline watching."
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().arvioDpadFocusGroup(),
                contentPadding = PaddingValues(start = ContentStart, end = ContentStart, bottom = 140.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(state.downloads.asReversed(), key = { it.id }) { job ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(job.title, style = NovaType.body, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                            Text(
                                downloadStatusLabel(job) + if (job.subtitle.isNotBlank()) "  ·  ${job.subtitle}" else "",
                                style = NovaType.meta, maxLines = 1
                            )
                            if (job.error.isNotBlank()) {
                                Text(job.error, style = NovaType.meta, color = NovaPalette.accent, maxLines = 1)
                            }
                        }
                        when (job.status) {
                            DownloadStatus.RUNNING, DownloadStatus.QUEUED ->
                                SecondaryButton("Pause") { viewModel.pauseDownload(job.id) }
                            DownloadStatus.PAUSED, DownloadStatus.FAILED ->
                                SecondaryButton("Resume") { viewModel.resumeDownload(job.id) }
                            DownloadStatus.DONE -> Unit
                        }
                        SecondaryButton("Remove") { viewModel.removeDownload(job.id) }
                    }
                }
            }
        }
    }
}

private fun downloadStatusLabel(job: DownloadJob): String = when (job.status) {
    DownloadStatus.QUEUED -> "Queued"
    DownloadStatus.RUNNING -> "${(job.progress * 100).toInt()}%  ·  ${job.connections} connections"
    DownloadStatus.PAUSED -> "Paused"
    DownloadStatus.DONE -> "Downloaded"
    DownloadStatus.FAILED -> "Failed"
}

/** The shared endless grid. [onNearEnd] fires two rows before the end. */
@Composable
internal fun PosterGrid(
    items: List<MetaPreview>,
    loading: Boolean,
    onOpen: (MetaPreview) -> Unit,
    onNearEnd: () -> Unit = {},
    columns: Int = GRID_COLUMNS,
    startPadding: androidx.compose.ui.unit.Dp = ContentStart,
    focusFirst: Boolean = false,
    header: String? = null
) {
    val first = remember { FocusRequester() }
    if (focusFirst) {
        LaunchedEffect(items.isNotEmpty()) {
            if (items.isEmpty()) return@LaunchedEffect
            withFrameNanos { }
            runCatching { first.requestFocus() }
        }
    }
    PivotScroll(parentFraction = 0.12f) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = Modifier.fillMaxSize().arvioDpadFocusGroup(),
            contentPadding = PaddingValues(start = startPadding, end = NovaSpace.safeHorizontal, top = 16.dp, bottom = 140.dp),
            horizontalArrangement = Arrangement.spacedBy(CardGap),
            verticalArrangement = Arrangement.spacedBy(CardGap + 12.dp)
        ) {
            if (header != null) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "header") { Text(header, style = NovaType.sectionTitle) }
            }
            itemsIndexed(items, key = { _, m -> m.id }) { i, meta ->
                if (i >= items.size - columns * 2) LaunchedEffect(items.size) { onNearEnd() }
                PosterCard(
                    title = meta,
                    onClick = { onOpen(meta) },
                    width = 0.dp,
                    modifier = if (i == 0) Modifier.focusRequester(first) else Modifier
                )
            }
            if (loading) placeholders(columns * 2)
        }
    }
}

private fun LazyGridScope.placeholders(count: Int) {
    items(count) { ShimmerBox(Modifier.fillMaxWidth().aspectRatio(2f / 3f)) }
}
```

### `app/src/main/java/dev/nova/tv/ui/screens/NovaDetail.kt`

```kotlin
package dev.nova.tv.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import dev.nova.tv.data.model.Stream
import dev.nova.tv.ui.components.EpisodeCard
import dev.nova.tv.ui.components.FilterChip
import dev.nova.tv.ui.components.FocusableRow
import dev.nova.tv.ui.components.PrimaryButton
import dev.nova.tv.ui.components.SecondaryButton
import dev.nova.tv.ui.focus.PivotScroll
import dev.nova.tv.ui.focus.arvioDpadFocusGroup
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaSpace
import dev.nova.tv.ui.theme.NovaType

/**
 * A title's page.
 *
 * Sources are found in the background the moment it opens; the viewer sees
 * one Play button that becomes live as soon as anything playable is ranked.
 * The source list exists but stays behind a button, because most people
 * just want to press Play. Series get season chips and an episode row.
 */
@Composable
fun DetailScreen(state: NovaState, viewModel: NovaViewModel) {
    val detail = state.detail ?: return
    val title = detail.title
    val primary = remember(title.id) { FocusRequester() }
    val reduced = LocalReduceMotion.current

    LaunchedEffect(title.id) {
        withFrameNanos { }
        runCatching { primary.requestFocus() }
    }
    // The sheet held focus; when it closes, give it back to Play so the remote never goes dead.
    var sheetWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(detail.showSources) {
        if (sheetWasOpen && !detail.showSources) {
            withFrameNanos { }
            runCatching { primary.requestFocus() }
        }
        sheetWasOpen = detail.showSources
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(NovaPalette.background)
            .focusProperties { onExit = { cancelFocusChange() } }
            .arvioDpadFocusGroup(enableFocusRestorer = false)
    ) {
        // Slow push-in on the backdrop: the page feels alive without moving anything you read.
        val zoom = if (reduced) 1f else {
            val t = rememberInfiniteTransition(label = "kenburns")
            val z by t.animateFloat(1f, 1.08f, infiniteRepeatable(tween(24_000, easing = LinearEasing), RepeatMode.Reverse), label = "zoom")
            z
        }
        val art = title.background ?: title.poster
        if (!art.isNullOrBlank()) {
            AsyncImage(
                model = art,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom }
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(0f to NovaPalette.background, 0.45f to NovaPalette.background.copy(alpha = 0.82f), 0.85f to Color.Transparent)
            )
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0.45f to Color.Transparent, 1f to NovaPalette.background)
            )
        )

        Column(
            Modifier
                .fillMaxSize()
                .padding(start = NovaSpace.safeHorizontal + 24.dp, top = NovaSpace.safeVertical + 36.dp)
        ) {
            Column(Modifier.fillMaxWidth(0.55f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TitleArt(title, maxHeight = 120.dp)
                InfoLine(detail)
                val overview = detail.currentVideo?.overview?.takeIf { it.isNotBlank() } ?: title.description
                if (overview.isNotBlank()) {
                    Text(overview, style = NovaType.body.copy(color = NovaPalette.textPrimary.copy(alpha = 0.85f)), maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(26.dp))
            Actions(detail, viewModel, primary)

            if (detail.isSeries && title.videos.isNotEmpty()) {
                Spacer(Modifier.weight(1f))
                Episodes(detail, viewModel)
                Spacer(Modifier.height(NovaSpace.safeVertical))
            }
        }

        AnimatedVisibility(
            visible = detail.showSources,
            enter = if (reduced) fadeIn(tween(0)) else slideInHorizontally(tween(260)) { it } + fadeIn(),
            exit = if (reduced) fadeOut(tween(0)) else slideOutHorizontally(tween(200)) { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            SourceSheet(detail.sources.streams, detail.resolving, detail.fromDualAudio, viewModel)
        }
    }
}

@Composable
private fun InfoLine(detail: DetailState) {
    val title = detail.title
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (detail.isSeries) {
            Text("S${detail.season} E${detail.episode}", style = NovaType.body, color = NovaPalette.textPrimary)
            detail.currentVideo?.let { Text(it.label, style = NovaType.body, color = NovaPalette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (title.shortInfo.isNotBlank()) Text(title.shortInfo, style = NovaType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        detail.sources.streams.firstOrNull()?.quality?.takeIf { it.isNotBlank() }?.let { Badge(it) }
    }
}

@Composable
private fun Badge(text: String) {
    Text(
        text,
        style = NovaType.meta.copy(color = NovaPalette.textPrimary),
        modifier = Modifier
            .background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    )
}

@Composable
private fun Actions(detail: DetailState, viewModel: NovaViewModel, primary: FocusRequester) {
    val streams = detail.sources.streams
    val ready = streams.isNotEmpty()
    val resume = detail.resume
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        val label = when {
            ready && resume != null -> "Resume"
            ready -> "Play"
            detail.resolving -> "Finding sources" + dots()
            else -> "Not available yet"
        }
        PrimaryButton(
            label = label,
            icon = if (ready) Icons.Filled.PlayArrow else null,
            modifier = Modifier.focusRequester(primary)
        ) {
            if (ready) viewModel.play(0) else if (!detail.resolving) viewModel.retrySources()
        }
        if (ready && resume != null) SecondaryButton("From start") { viewModel.play(0, fromStart = true) }
        if (!ready && !detail.resolving) SecondaryButton("Try again", icon = Icons.Filled.Refresh, onClick = viewModel::retrySources)
        SecondaryButton(
            if (detail.inList) "In My List" else "My List",
            icon = if (detail.inList) Icons.Filled.Check else Icons.Filled.Add,
            onClick = viewModel::toggleMyList
        )
        if (streams.size > 1) SecondaryButton("Sources  ${streams.size}", onClick = viewModel::toggleSourcesSheet)
        if (ready) SecondaryButton("Download", onClick = viewModel::downloadBest)
    }
    if (resume != null && ready) {
        Box(Modifier.padding(top = 12.dp).width(160.dp).height(3.dp).background(Color.White.copy(alpha = 0.2f))) {
            Box(Modifier.fillMaxWidth(resume.fraction.coerceIn(0.02f, 1f)).fillMaxHeight().background(NovaPalette.accent))
        }
    }
}

/** Three animated dots for the one thing that waits. */
@Composable
private fun dots(): String {
    if (LocalReduceMotion.current) return "…"
    val t = rememberInfiniteTransition(label = "dots")
    val n by t.animateFloat(0f, 3.99f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "n")
    return ".".repeat(n.toInt()).padEnd(3, ' ')
}

@Composable
private fun Episodes(detail: DetailState, viewModel: NovaViewModel) {
    val title = detail.title
    val seasons = title.seasons.filter { it > 0 }.ifEmpty { title.seasons }
    val episodes = title.episodes(detail.season)
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (seasons.size > 1) {
            LazyRow(modifier = Modifier.arvioDpadFocusGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(seasons, key = { it }) { s ->
                    FilterChip("Season $s", selected = s == detail.season) { viewModel.selectSeason(s) }
                }
            }
        }
        PivotScroll(parentFraction = 0.02f) {
            LazyRow(
                modifier = Modifier.arvioDpadFocusGroup(),
                contentPadding = PaddingValues(end = 120.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                items(episodes, key = { "${it.season}:${it.episode}" }) { v ->
                    EpisodeCard(
                        number = v.episode,
                        name = v.label,
                        thumbnail = v.thumbnail,
                        selected = v.episode == detail.episode,
                        progress = if (v.episode == detail.episode) detail.resume?.fraction ?: 0f else 0f,
                        onClick = {
                            if (v.episode == detail.episode && detail.sources.streams.isNotEmpty()) viewModel.play(0)
                            else viewModel.selectEpisode(v.season, v.episode)
                        }
                    )
                }
            }
        }
    }
}

/** Every ranked source, best first. Hidden until asked for. */
@Composable
private fun SourceSheet(
    streams: List<Stream>,
    resolving: Boolean,
    fromDualAudio: Boolean,
    viewModel: NovaViewModel
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    // Presentation lanes (dual/multi first); ranking inside a lane and
    // failover order are unchanged — entries keep their ranked index.
    val grouped = remember(streams) { dev.nova.tv.finder.DualAudio.groupByLane(streams) }
    val listState = rememberLazyListState()
    LaunchedEffect(fromDualAudio, grouped) {
        if (fromDualAudio) {
            var pos = 0
            for ((lane, entries) in grouped) {
                if (lane == dev.nova.tv.finder.DualAudio.AudioLane.DUAL) {
                    listState.scrollToItem(pos)
                    break
                }
                pos += 1 + entries.size
            }
        }
    }
    val firstIndex = grouped.firstOrNull()?.second?.firstOrNull()?.first ?: -1
    Column(
        Modifier
            .width(560.dp)
            .fillMaxHeight()
            .background(NovaPalette.surface.copy(alpha = 0.98f))
            .padding(horizontal = 24.dp, vertical = NovaSpace.safeVertical)
            .focusGroup()
            // Modal: D-pad stays in the sheet until Back closes it.
            .focusProperties { onExit = { cancelFocusChange() } }
    ) {
        Text("Sources", style = NovaType.sectionTitle)
        Spacer(Modifier.height(14.dp))
        if (resolving) {
            Text("Finding sources" + dots(), style = NovaType.meta, color = NovaPalette.accent)
            Spacer(Modifier.height(10.dp))
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.arvioDpadFocusGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            grouped.forEach { (lane, entries) ->
                item(key = "lane:$lane") {
                    Text(
                        lane.label,
                        style = NovaType.meta,
                        color = NovaPalette.accent,
                        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
                    )
                }
                itemsIndexed(entries, key = { _, e -> e.second.url ?: "s${e.first}" }) { _, entry ->
                    val i = entry.first
                    val stream = entry.second
                FocusableRow(
                    onClick = { viewModel.play(i) },
                    modifier = if (i == firstIndex) Modifier.focusRequester(first) else Modifier,
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (stream.isWebsiteServer) Badge("Server")
                            if (dev.nova.tv.finder.DualAudio.hasEnglishPlusOther(stream)) Badge("Dual")
                            stream.quality.takeIf { it.isNotBlank() }?.let { Badge(it) }
                        }
                    }
                ) {
                    Column {
                        Text(stream.sourceName.ifBlank { stream.name ?: "Source ${i + 1}" }, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val size = stream.sizeBytes.takeIf { it > 0 }?.let { dev.nova.tv.finder.FinderRules.formatSize(it) }
                        if (size != null) Text(size, style = NovaType.meta)
                    }
                }
                }
            }
        }
    }
}
```

### `app/src/main/java/dev/nova/tv/ui/screens/NovaHome.kt`

```kotlin
package dev.nova.tv.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.ui.components.CardGap
import dev.nova.tv.ui.components.ErrorState
import dev.nova.tv.ui.components.LandscapeCard
import dev.nova.tv.ui.components.PosterCard
import dev.nova.tv.ui.components.RegisterContentEntry
import dev.nova.tv.ui.components.ShimmerHero
import dev.nova.tv.ui.components.ShimmerPosterRow
import dev.nova.tv.ui.focus.PivotScroll
import dev.nova.tv.ui.focus.arvioDpadFocusGroup
import dev.nova.tv.ui.focus.holdRowEnd
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaSpace
import dev.nova.tv.ui.theme.NovaType
import kotlinx.coroutines.delay

/**
 * Home: a spotlight that follows focus over endless rows.
 *
 * The backdrop and title at the top always describe the focused card, so the
 * viewer never needs a caption under a poster. Before anything is focused it
 * rotates through the featured titles. Rows load as the viewer scrolls down,
 * and every row pages in more titles as focus nears its end.
 */
@Composable
fun HomeScreen(state: NovaState, viewModel: NovaViewModel) = SpotlightShelves(
    shelves = state.shelves,
    hero = state.hero,
    loading = state.homeLoading,
    error = state.homeError,
    viewModel = viewModel,
    onRetry = viewModel::refresh,
    onMoreShelves = viewModel::loadMoreShelves
)

/**
 * Dual Audio: the same spotlight and endless rows, filled with titles made
 * outside the English-speaking world. Their sources rank English-plus-original
 * releases first, and the player starts on the English track.
 */
@Composable
fun DualAudioScreen(state: NovaState, viewModel: NovaViewModel) = SpotlightShelves(
    shelves = state.dualShelves,
    hero = state.dualShelves.firstOrNull()?.items.orEmpty().filter { !it.background.isNullOrBlank() }.take(6),
    loading = state.dualLoading || (state.dualShelves.isEmpty() && state.homeLoading),
    error = null,
    viewModel = viewModel,
    onRetry = viewModel::loadDualAudio,
    onMoreShelves = viewModel::loadMoreDualShelves
)

@Composable
private fun SpotlightShelves(
    shelves: List<Shelf>,
    hero: List<MetaPreview>,
    loading: Boolean,
    error: String?,
    viewModel: NovaViewModel,
    onRetry: () -> Unit,
    onMoreShelves: () -> Unit
) {
    var focused by remember { mutableStateOf<MetaPreview?>(null) }
    var spotlight by remember { mutableStateOf<MetaPreview?>(null) }
    var rotation by remember { mutableIntStateOf(0) }
    val reduced = LocalReduceMotion.current

    // Settle before swapping artwork, so a fast scroll does not flash images.
    LaunchedEffect(focused) {
        if (focused != null) {
            delay(SPOTLIGHT_SETTLE_MS)
            spotlight = focused
        }
    }
    // Nothing focused yet: rotate the featured titles.
    LaunchedEffect(hero, focused == null) {
        if (focused != null || hero.isEmpty()) return@LaunchedEffect
        while (true) {
            spotlight = hero[rotation % hero.size]
            if (reduced) break
            delay(HERO_ROTATE_MS)
            rotation++
        }
    }

    Box(Modifier.fillMaxSize()) {
        Backdrop(spotlight)

        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .padding(start = ContentStart, top = NovaSpace.safeVertical + 40.dp, end = NovaSpace.safeHorizontal)
                    .height(SPOTLIGHT_HEIGHT)
            ) {
                if (loading && spotlight == null) ShimmerHero() else Spotlight(spotlight)
            }

            when {
                loading && shelves.isEmpty() -> Column(
                    Modifier.padding(start = ContentStart, top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(36.dp)
                ) {
                    repeat(2) { ShimmerPosterRow() }
                }
                shelves.isEmpty() -> ErrorState(
                    title = "Can't load right now",
                    detail = error ?: "Check the connection and try again.",
                    onRetry = onRetry
                )
                else -> Shelves(shelves, viewModel, onMoreShelves, onFocused = { focused = it })
            }
        }
    }
}

@Composable
private fun Shelves(shelves: List<Shelf>, viewModel: NovaViewModel, onMoreShelves: () -> Unit, onFocused: (MetaPreview) -> Unit) {
    val first = remember { FocusRequester() }
    RegisterContentEntry(first)
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    PivotScroll(parentFraction = 0f) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 16.dp, bottom = 180.dp),
            verticalArrangement = Arrangement.spacedBy(NovaSpace.rowGap)
        ) {
            itemsIndexed(shelves, key = { _, s -> s.key }) { index, shelf ->
                if (index >= shelves.size - 3) LaunchedEffect(shelves.size) { onMoreShelves() }
                ShelfRow(
                    shelf = shelf,
                    firstFocus = if (index == 0) first else null,
                    onOpen = viewModel::openTitle,
                    onFocused = onFocused,
                    onNearEnd = { viewModel.loadMoreInShelf(shelf.key) },
                    onRemove = viewModel::removeFromContinueWatching,
                    modifier = Modifier.animateItem()
                )
            }
        }
    }
}

@Composable
internal fun ShelfRow(
    shelf: Shelf,
    firstFocus: FocusRequester?,
    onOpen: (MetaPreview) -> Unit,
    onFocused: (MetaPreview) -> Unit,
    onNearEnd: () -> Unit,
    modifier: Modifier = Modifier,
    onRemove: (String) -> Unit = {}
) {
    Column(modifier) {
        Text(
            shelf.title,
            style = NovaType.sectionTitle,
            modifier = Modifier.padding(start = ContentStart, bottom = 18.dp)
        )
        PivotScroll(parentFraction = 0.05f) {
            LazyRow(
                modifier = Modifier.fillMaxWidth().arvioDpadFocusGroup(),
                contentPadding = PaddingValues(start = ContentStart, end = 220.dp, top = 16.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(CardGap)
            ) {
                itemsIndexed(shelf.items, key = { _, m -> m.id }) { i, meta ->
                    if (i >= shelf.items.size - PAGE_AHEAD) LaunchedEffect(shelf.items.size) { onNearEnd() }
                    val mod = (if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier)
                        .holdRowEnd(isLast = i == shelf.items.lastIndex && !shelf.exhausted)
                    when (shelf.style) {
                        ShelfStyle.POSTER -> PosterCard(meta, onClick = { onOpen(meta) }, modifier = mod, onFocused = { onFocused(meta) })
                        ShelfStyle.LANDSCAPE -> LandscapeCard(
                            meta, progress = shelf.progress[meta.id] ?: 0f,
                            onClick = { onOpen(meta) }, modifier = mod, onFocused = { onFocused(meta) },
                            onLongClick = if (shelf.key == NovaViewModel.KEY_CONTINUE) ({ onRemove(meta.id) }) else null
                        )
                    }
                }
            }
        }
    }
}

/** Full-bleed artwork for the spotlight, faded into the page on two sides. */
@Composable
private fun Backdrop(meta: MetaPreview?) {
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
        Crossfade(targetState = meta?.background ?: meta?.poster, animationSpec = tween(600), label = "backdrop") { url ->
            if (!url.isNullOrBlank()) {
                AsyncImage(
                    model = url,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopEnd,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    0f to NovaPalette.background,
                    0.35f to NovaPalette.background.copy(alpha = 0.85f),
                    0.7f to Color.Transparent
                )
            )
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0.3f to Color.Transparent, 0.62f to NovaPalette.background.copy(alpha = 0.9f), 0.8f to NovaPalette.background)
            )
        )
    }
}

@Composable
private fun Spotlight(meta: MetaPreview?) {
    AnimatedContent(
        targetState = meta,
        transitionSpec = { fadeIn(tween(420)) togetherWith fadeOut(tween(220)) },
        contentKey = { it?.id },
        label = "spotlight"
    ) { m ->
        if (m == null) return@AnimatedContent
        Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TitleArt(m)
            if (m.shortInfo.isNotBlank()) Text(m.shortInfo, style = NovaType.meta, color = NovaPalette.textPrimary.copy(alpha = 0.8f))
            if (m.description.isNotBlank()) {
                Text(m.description, style = NovaType.meta, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The clear logo when there is one; the name in the hero style otherwise. */
@Composable
internal fun TitleArt(meta: MetaPreview, maxHeight: androidx.compose.ui.unit.Dp = 96.dp) {
    var logoFailed by remember(meta.id) { mutableStateOf(meta.logo.isNullOrBlank()) }
    if (!logoFailed) {
        AsyncImage(
            model = meta.logo,
            contentDescription = meta.name,
            contentScale = ContentScale.Fit,
            alignment = Alignment.CenterStart,
            onError = { logoFailed = true },
            modifier = Modifier.heightIn(max = maxHeight).widthIn(max = 420.dp)
        )
    } else {
        Text(meta.name, style = NovaType.hero, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Spacer(Modifier.height(2.dp))
}

private val SPOTLIGHT_HEIGHT = 250.dp
private const val SPOTLIGHT_SETTLE_MS = 220L
private const val HERO_ROTATE_MS = 8_000L
private const val PAGE_AHEAD = 8
```

### `app/src/main/java/dev/nova/tv/ui/screens/NovaKeyboard.kt`

```kotlin
package dev.nova.tv.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.nova.tv.ui.focus.arvioDpadFocusGroup
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaShape
import dev.nova.tv.ui.theme.NovaType

/** The two on-screen keyboards: titles, and website addresses. */
enum class KeyboardLayout(val rows: List<String>) {
    SEARCH(listOf("ABCDEFG", "HIJKLMN", "OPQRSTU", "VWXYZ12", "3456789", "0")),
    URL(listOf("abcdefghij", "klmnopqrst", "uvwxyz.-/:", "1234567890"))
}

/**
 * A D-pad keyboard. Typing on a remote is slow, so keys are large, wrap at
 * the edges of the focus group, and the special keys sit on the last row
 * where the thumb ends up.
 */
@Composable
fun OnScreenKeyboard(
    layout: KeyboardLayout,
    onKey: (Char) -> Unit,
    onBackspace: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    firstKey: FocusRequester? = null,
    extra: List<Pair<String, () -> Unit>> = emptyList()
) {
    val keyWidth = if (layout == KeyboardLayout.SEARCH) 52 else 46
    Column(modifier.arvioDpadFocusGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        layout.rows.forEachIndexed { r, letters ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                letters.forEachIndexed { c, ch ->
                    val mod = if (r == 0 && c == 0 && firstKey != null) Modifier.focusRequester(firstKey) else Modifier
                    Key(ch.toString(), keyWidth, mod) { onKey(ch) }
                }
                if (r == layout.rows.lastIndex) {
                    if (layout == KeyboardLayout.SEARCH) Key("Space", keyWidth * 2 + 8) { onKey(' ') }
                    Key("Delete", keyWidth * 2 + 8) { onBackspace() }
                    Key("Clear", keyWidth * 2 + 8) { onClear() }
                    extra.forEach { (label, action) -> Key(label, keyWidth * 2 + 8) { action() } }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Key(label: String, width: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.width(width.dp).height(48.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(NovaShape.card)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = NovaPalette.surface,
            contentColor = NovaPalette.textPrimary,
            focusedContainerColor = NovaPalette.textPrimary,
            focusedContentColor = NovaPalette.background
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = if (LocalReduceMotion.current) 1f else 1.1f)
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(label, style = if (label.length > 1) NovaType.meta.copy(color = androidx.compose.ui.graphics.Color.Unspecified) else NovaType.body)
        }
    }
}
```

### `app/src/main/java/dev/nova/tv/ui/screens/NovaPlayerHost.kt`

```kotlin
package dev.nova.tv.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nova.tv.NovaApplication
import dev.nova.tv.player.NovaPlayer
import dev.nova.tv.ui.player.PlayerSurface
import kotlinx.coroutines.delay

/**
 * Owns the player for one playback request.
 *
 * Every ranked source goes into one [NovaPlayer] as a failover queue, and
 * sources that keep arriving from the finders are appended while it plays.
 * The player is seeded with the bandwidth the probe measured, so the first
 * segment is fetched at the right quality instead of the 1 Mbit/s default.
 *
 * Progress is saved every few seconds and on exit, which is what Continue
 * Watching and Resume read.
 */
@Composable
fun NovaPlayerHost(
    request: PlaybackRequest,
    viewModel: NovaViewModel,
    /** The chrome drawn over the video: D-pad on TV, touch on phones. */
    surface: @Composable (player: NovaPlayer, title: String) -> Unit = { player, title ->
        PlayerSurface(player = player, title = title, viewModel = viewModel)
    }
) {
    val context = LocalContext.current
    val app = context.applicationContext as NovaApplication
    val state by viewModel.state.collectAsStateWithLifecycle()

    val player = remember(request.token) {
        NovaPlayer(
            context, app.http, request.bandwidthEstimate,
            preferredAudioLanguage = if (state.preferEnglishAudio) "en" else null,
            initialPreload = state.preload
        )
    }

    LaunchedEffect(request.token) {
        player.load(request.streams, request.startIndex, request.startPositionMs, request.subtitles)
        // The saved speed applies to this title, not only to the one it was set on.
        player.setRate(state.playbackRate)
    }

    LaunchedEffect(request.token, state.qualityCeiling) {
        player.setQualityCeiling(state.qualityCeiling)
    }

    // Subtitles arrive after playback starts (a separate addon call).
    LaunchedEffect(request.token, request.subtitles) {
        player.setSubtitles(request.subtitles)
    }

    // Late sources join the failover queue.
    val live = state.detail?.takeIf { it.meta.id == request.meta.id && it.season == request.season && it.episode == request.episode }
        ?.sources?.streams
    LaunchedEffect(request.token, live) {
        if (!live.isNullOrEmpty()) player.appendSources(live)
    }

    LaunchedEffect(request.token) {
        while (true) {
            delay(PROGRESS_EVERY_MS)
            if (player.session.value.started) {
                viewModel.saveProgress(request, player.resumePosition(), player.durationMs(), player.session.value.current)
            }
        }
    }

    val session by player.session.collectAsStateWithLifecycle()
    LaunchedEffect(session.ended) {
        if (session.ended) {
            viewModel.saveProgress(request, player.durationMs(), player.durationMs(), session.current)
            viewModel.onPlaybackEnded()
        }
    }

    DisposableEffect(request.token) {
        onDispose {
            if (player.session.value.started && !player.session.value.ended) {
                viewModel.saveProgress(request, player.resumePosition(), player.durationMs(), player.session.value.current)
            }
            player.release()
        }
    }

    surface(player, request.title)
}

private const val PROGRESS_EVERY_MS = 10_000L
```

### `app/src/main/java/dev/nova/tv/ui/screens/NovaSources.kt`

```kotlin
package dev.nova.tv.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import dev.nova.tv.BuildConfig
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.ui.components.FocusableRow
import dev.nova.tv.ui.components.PrimaryButton
import dev.nova.tv.ui.components.RegisterContentEntry
import dev.nova.tv.ui.components.focusColumnRow
import dev.nova.tv.ui.components.rememberFocusColumn
import dev.nova.tv.ui.components.SecondaryButton
import dev.nova.tv.ui.components.StatusDot
import dev.nova.tv.ui.focus.arvioDpadFocusGroup
import dev.nova.tv.ui.theme.NovaPalette
import dev.nova.tv.ui.theme.NovaSpace
import dev.nova.tv.ui.theme.NovaType

/**
 * Sources: the three finders, the viewer's websites, and installed addons.
 * Everything works with no setup; this screen exists to switch things off
 * or add a favourite website.
 */
@Composable
fun SourcesScreen(state: NovaState, viewModel: NovaViewModel) {
    // The website sheet held focus; when it closes, hand focus back to its button.
    val addSite = remember { FocusRequester() }
    var sheetWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.addingWebsite) {
        if (sheetWasOpen && !state.addingWebsite) {
            withFrameNanos { }
            runCatching { addSite.requestFocus() }
        }
        sheetWasOpen = state.addingWebsite
    }
    // The rail hands focus to the first finder (see RegisterContentEntry), and the
    // screen takes focus on its own when the route is clicked in the rail.
    val firstRow = remember { FocusRequester() }
    RegisterContentEntry(firstRow)
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstRow.requestFocus() }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().arvioDpadFocusGroup(),
            contentPadding = PaddingValues(start = ContentStart, end = NovaSpace.safeHorizontal, top = NovaSpace.safeVertical, bottom = 140.dp),
            verticalArrangement = Arrangement.spacedBy(NovaSpace.listGap)
        ) {
            item { Text("Sources", style = NovaType.display) }
            item { SectionLabel("Finders") }
            items(FinderKind.entries, key = { it.name }) { kind ->
                val on = kind in state.finders
                val running = kind in state.finderRunning
                val found = state.finderReports[kind]?.candidates?.size
                FocusableRow(
                    onClick = { viewModel.toggleFinder(kind) },
                    modifier = if (kind == FinderKind.entries.first()) Modifier.focusRequester(firstRow) else Modifier,
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (running) Text("Searching", style = NovaType.meta, color = NovaPalette.accent)
                            else if (found != null) Text("$found found", style = NovaType.meta)
                            Toggle(on)
                        }
                    }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(on)
                        Spacer(Modifier.width(14.dp))
                        Text(kind.label, style = NovaType.body)
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 6.dp)) {
                    FinderKind.entries.filter { it in state.finders }.forEach { kind ->
                        SecondaryButton("Run ${kind.label.substringBefore(' ')}", icon = Icons.Filled.Refresh) { viewModel.runFinder(kind) }
                    }
                }
            }

            item { SectionLabel("Servers") }
            item {
                FocusableRow(
                    onClick = viewModel::fillServers,
                    trailing = {
                        Text(
                            if (state.poolBusy) "Updating" else "${state.workingServers.size} working",
                            style = NovaType.meta,
                            color = if (state.poolBusy) NovaPalette.accent else NovaPalette.textMuted
                        )
                    }
                ) {
                    Column {
                        Text("Working servers", style = NovaType.body)
                        // The finders share this pool; whatever is switched on
                        // keeps filling it until every slot is used.
                        Text(
                            "${state.pool.size} / ${state.pool.capacity} slots · filled by the finders that are on",
                            style = NovaType.meta
                        )
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 6.dp)) {
                    SecondaryButton("Scramble servers", icon = Icons.Filled.Refresh, onClick = viewModel::scrambleServers)
                    if (state.pool.canRevert) SecondaryButton("Revert", onClick = viewModel::revertServers)
                }
            }

            item { SectionLabel("Websites") }
            item { PrimaryButton("Add website", icon = Icons.Filled.Add, modifier = Modifier.focusRequester(addSite), onClick = viewModel::startAddWebsite) }
            items(state.websites, key = { it.url }) { site ->
                FocusableRow(onClick = { viewModel.removeWebsite(site.url) }, trailing = { Text("Remove", style = NovaType.meta) }) {
                    Column {
                        Text(site.name, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(site.url, style = NovaType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            item { SectionLabel("Paste a link") }
            item {
                Column {
                    PrimaryButton("Paste link\u2026", icon = Icons.Filled.Add, onClick = viewModel::startPaste)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Paste a watch or embed link and Nova extracts its servers.",
                        style = NovaType.meta
                    )
                }
            }

            item { SectionLabel("Installed") }
            items(state.addons, key = { it.baseUrl }) { addon ->
                if (addon.isBuiltIn) {
                    // Built-ins cannot be removed, so they are not a focus stop.
                    Row(
                        Modifier.fillMaxWidth().background(NovaPalette.surface, RoundedCornerShape(dev.nova.tv.ui.theme.NovaShape.card)).padding(horizontal = 24.dp, vertical = 18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(addon.name, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text("Built in", style = NovaType.meta)
                    }
                } else {
                    FocusableRow(
                        onClick = { viewModel.removeAddon(addon.baseUrl) },
                        trailing = { Text("Remove", style = NovaType.meta) }
                    ) {
                        Text(addon.name, style = NovaType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        AnimatedVisibility(visible = state.addingWebsite, enter = fadeIn(), exit = fadeOut()) {
            AddWebsiteSheet(state, viewModel)
        }
        AnimatedVisibility(visible = state.showPaste, enter = fadeIn(), exit = fadeOut()) {
            PasteLinkSheet(state, viewModel)
        }
    }
}

@Composable
private fun AddWebsiteSheet(state: NovaState, viewModel: NovaViewModel) {
    val firstKey = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstKey.requestFocus() }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(NovaPalette.background.copy(alpha = 0.94f))
            .focusProperties { onExit = { cancelFocusChange() } }
            .arvioDpadFocusGroup(enableFocusRestorer = false),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.width(600.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text("Add website", style = NovaType.display)
            QueryField(state.websiteDraft.ifEmpty { "example.com" }, placeholder = state.websiteDraft.isEmpty())
            OnScreenKeyboard(
                layout = KeyboardLayout.URL,
                onKey = viewModel::typeWebsite,
                onBackspace = viewModel::backspaceWebsite,
                onClear = { repeat(state.websiteDraft.length) { viewModel.backspaceWebsite() } },
                firstKey = firstKey,
                extra = listOf(".com" to { ".com".forEach(viewModel::typeWebsite) })
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryButton("Save", onClick = viewModel::saveWebsite)
                SecondaryButton("Cancel", onClick = viewModel::cancelAddWebsite)
            }
        }
    }
}

/**
 * Paste-a-link sheet (TV twin of the mobile dialog): type or pick a URL,
 * extract its servers, then play one — the rest stay as failover sources.
 * Written to mirror [AddWebsiteSheet]; the ViewModel side (startPaste /
 * typePaste / backspacePaste / submitPaste / playPasted) was already
 * complete, only this composable was missing.
 */
@Composable
private fun PasteLinkSheet(state: NovaState, viewModel: NovaViewModel) {
    val firstKey = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstKey.requestFocus() }
    }
    val error = state.pasteError
    Box(
        Modifier
            .fillMaxSize()
            .background(NovaPalette.background.copy(alpha = 0.94f))
            .focusProperties { onExit = { cancelFocusChange() } }
            .arvioDpadFocusGroup(enableFocusRestorer = false),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.width(600.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text("Paste a link", style = NovaType.display)
            QueryField(state.pasteDraft.ifEmpty { "https://…" }, placeholder = state.pasteDraft.isEmpty())
            when {
                state.pasting -> Text(
                    "Extracting servers…",
                    style = NovaType.meta,
                    color = NovaPalette.accent
                )
                state.pastedResults.isNotEmpty() -> {
                    Text(
                        "${state.pastedResults.size} server(s) found — pick one to play",
                        style = NovaType.meta,
                        color = NovaPalette.accent
                    )
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 264.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(state.pastedResults, key = { index, _ -> index }) { index, media ->
                            FocusableRow(
                                onClick = { viewModel.playPasted(index) },
                                trailing = { Text("Play", style = NovaType.meta, color = NovaPalette.accent) }
                            ) {
                                // Host label, never the raw (signed, tokenised) URL.
                                Text(
                                    runCatching { java.net.URL(media.url).host }.getOrDefault("").ifBlank { "server" },
                                    style = NovaType.body,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                else -> {
                    if (error != null) {
                        Text(error, style = NovaType.meta, color = NovaPalette.accent)
                    }
                    OnScreenKeyboard(
                        layout = KeyboardLayout.URL,
                        onKey = viewModel::typePaste,
                        onBackspace = viewModel::backspacePaste,
                        onClear = { repeat(state.pasteDraft.length) { viewModel.backspacePaste() } },
                        firstKey = firstKey,
                        extra = listOf(
                            "https://" to { "https://".forEach(viewModel::typePaste) },
                            ".com" to { ".com".forEach(viewModel::typePaste) }
                        )
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryButton("Find servers", onClick = viewModel::submitPaste)
                SecondaryButton("Cancel", onClick = viewModel::cancelPaste)
            }
        }
    }
}

/** Settings: only what a viewer would actually change. */
@Composable
fun SettingsScreen(state: NovaState, viewModel: NovaViewModel) {
    // Nine rows, wired in order: Up/Down always move exactly one row and the
    // rail's Right lands on Autoplay rather than the row level with its icon.
    val rows = rememberFocusColumn(SETTINGS_ROWS)
    RegisterContentEntry(rows.first())
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { rows.first().requestFocus() }
    }
    Column(
        Modifier
            .fillMaxSize()
            .padding(start = ContentStart, end = NovaSpace.safeHorizontal, top = NovaSpace.safeVertical)
            .arvioDpadFocusGroup(),
        verticalArrangement = Arrangement.spacedBy(NovaSpace.listGap)
    ) {
        Text("Settings", style = NovaType.display)
        Spacer(Modifier.height(NovaSpace.rowGap - NovaSpace.listGap))
        FocusableRow(
            onClick = viewModel::toggleAutoplay,
            modifier = Modifier.focusColumnRow(0, rows),
            trailing = { Toggle(state.autoplayNext) }
        ) { Text("Autoplay next episode", style = NovaType.body) }
        FocusableRow(
            onClick = { viewModel.setReduceMotion(!state.reduceMotion) },
            modifier = Modifier.focusColumnRow(1, rows),
            trailing = { Toggle(state.reduceMotion) }
        ) { Text("Reduce motion", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::cyclePreload,
            modifier = Modifier.focusColumnRow(2, rows),
            trailing = { Text(state.preload.label, style = NovaType.meta) }
        ) { Text("Anti-buffering", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::cycleQuality,
            modifier = Modifier.focusColumnRow(3, rows),
            trailing = { Text(if (state.preferredQuality == "auto") "Best available" else state.preferredQuality, style = NovaType.meta) }
        ) { Text("Video quality", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::cycleQualityCeiling,
            modifier = Modifier.focusColumnRow(4, rows),
            trailing = { Text(state.qualityCeiling, style = NovaType.meta) }
        ) { Text("Quality ceiling", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::cycleDns,
            modifier = Modifier.focusColumnRow(5, rows),
            trailing = { Text(state.dns.label, style = NovaType.meta) }
        ) { Text("DNS", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::togglePreferEnglishAudio,
            modifier = Modifier.focusColumnRow(6, rows),
            trailing = { Toggle(state.preferEnglishAudio) }
        ) { Text("Prefer English audio", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::clearHistory,
            modifier = Modifier.focusColumnRow(7, rows)
        ) { Text("Clear watch history", style = NovaType.body) }
        FocusableRow(
            onClick = viewModel::refresh,
            modifier = Modifier.focusColumnRow(8, rows),
            trailing = { Text("Nova ${BuildConfig.VERSION_NAME}", style = NovaType.meta) }
        ) { Text("Reload catalogue", style = NovaType.body) }
    }
}

private const val SETTINGS_ROWS = 9

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = NovaType.sectionTitle, modifier = Modifier.padding(top = 26.dp, bottom = 4.dp))
}

/** A switch drawn to match the rest of the app. */
@Composable
internal fun Toggle(on: Boolean) {
    Box(
        Modifier
            .width(52.dp)
            .height(30.dp)
            .background(if (on) NovaPalette.accent else NovaPalette.surfaceHigh, RoundedCornerShape(50))
            .padding(4.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(Modifier.size(22.dp).background(NovaPalette.textPrimary, RoundedCornerShape(50)))
    }
}
```

### `app/src/main/java/dev/nova/tv/ui/screens/NovaViewModel.kt`

```kotlin
package dev.nova.tv.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.nova.tv.NovaApplication
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.NovaAddon
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.data.model.Video
import dev.nova.tv.data.repo.WatchProgress
import dev.nova.tv.download.DownloadJob
import dev.nova.tv.data.remote.DnsProvider
import dev.nova.tv.data.remote.NovaDns
import dev.nova.tv.finder.DualAudio
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.finder.pool.PoolState
import dev.nova.tv.player.preload.PreloadMode
import dev.nova.tv.finder.FinderReport
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.SourceSnapshot
import dev.nova.tv.finder.TitleRequest
import dev.nova.tv.finder.website.ResolvedMedia
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.WebsiteFinder
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.player.ChromeController
import dev.nova.tv.player.HoldReason
import dev.nova.tv.player.PlayerUiState
import dev.nova.tv.player.SubtitleStyle
import dev.nova.tv.ui.nav.BackAction
import dev.nova.tv.ui.nav.NavSnapshot
import dev.nova.tv.ui.nav.resolveBack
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
    val cursor: Int = 0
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
    /** Opened from the Dual Audio row: the source sheet starts at that lane. */
    val fromDualAudio: Boolean = false
) {
    val title: MetaPreview get() = full ?: meta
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
    val finders: Set<FinderKind> = FinderKind.entries.toSet(),
    val finderReports: Map<FinderKind, FinderReport> = emptyMap(),
    val finderRunning: Set<FinderKind> = emptySet(),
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
    /** Caption size, box and tone; applied live by both player surfaces. */
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    /** Standard play target; 720p unless changed in Settings. */
    val preferredQuality: String = "720p",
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
    private var autoPlayJob: Job? = null
    private var searchJob: Job? = null
    private var toastJob: Job? = null
    private val shelfJobs = HashMap<String, Job>()
    private var shelfPlan: List<Shelf> = emptyList()
    private var dualPlan: List<Shelf> = emptyList()
    private val dualEmpty = HashSet<String>()

    init {
        val saved = settings.settings.value
        _state.value = _state.value.copy(
            reduceMotion = saved.reduceMotion,
            autoplayNext = saved.autoplayNext,
            finders = saved.finders,
            preload = saved.preload,
            dns = saved.dns,
            preferEnglishAudio = saved.preferEnglishAudio,
            subtitleStyle = saved.subtitleStyle,
            preferredQuality = saved.preferredQuality,
            qualityCeiling = saved.qualityCeiling,
            playbackRate = saved.playbackRate,
            pool = engine.pool?.state?.value ?: PoolState(),
            workingServers = engine.pool?.working()?.map { it.name.ifBlank { it.baseUrl } }.orEmpty(),
            websites = library.websites.value,
            myList = library.myList.value.map { it.toMeta() }
        )
        refresh()
        engine.pool?.let { pool ->
            viewModelScope.launch {
                pool.state.collect { p ->
                    _state.update {
                        it.copy(pool = p, workingServers = pool.working().map { entry -> entry.name.ifBlank { entry.baseUrl } })
                    }
                }
            }
        }
        viewModelScope.launch {
            app.downloads.jobs.collect { jobs -> _state.update { it.copy(downloads = jobs) } }
        }
    }

    // -- navigation -----------------------------------------------------------

    fun navigate(route: Route) {
        val s = _state.value
        if (s.route == route && s.detail == null) return
        closeTitle()
        _state.update { it.copy(route = route, addingWebsite = false, showPaste = false) }
        when (route) {
            Route.MOVIES, Route.SERIES -> if (_state.value.browse[route]?.items.isNullOrEmpty()) loadBrowse(route, reset = true)
            Route.DUAL_AUDIO -> if (_state.value.dualShelves.isEmpty()) loadDualAudio()
            Route.MY_LIST -> _state.update { it.copy(myList = library.myList.value.map { t -> t.toMeta() }) }
            Route.SOURCES -> _state.update { it.copy(addons = repository.addons.value, websites = library.websites.value) }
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
            // Dead-addon prune: drop addons whose manifest stopped answering,
            // unless everything is unreachable (that is an outage, not rot).
            viewModelScope.launch {
                val dead = runCatching { repository.deadAddons() }.getOrDefault(emptyList())
                val enabled = repository.addons.value.count { it.enabled }
                if (dead.isNotEmpty() && dead.size < enabled) {
                    dead.forEach { repository.remove(it.baseUrl) }
                    _state.update { it.copy(addons = repository.addons.value) }
                    toast(if (dead.size == 1) "Removed 1 unavailable addon" else "Removed ${dead.size} unavailable addons")
                }
            }
            engine.warmUp(_state.value.finders)
            engine.syncPoolFill(_state.value.finders)
            shelfPlan = planShelves()
            val first = shelfPlan.take(INITIAL_SHELVES)
            val loaded = first.map { shelf -> async { shelf.copy(items = repository.loadPage(shelf.type, shelf.catalog, shelf.genre)) } }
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
        return base + genreShelves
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
            val loaded = next.map { shelf -> async { shelf.copy(items = repository.loadPage(shelf.type, shelf.catalog, shelf.genre)) } }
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
            val page = repository.loadPage(shelf.type, shelf.catalog, shelf.genre, skip = shelf.items.size)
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
            val page = runCatching { repository.loadPage(shelf.type, shelf.catalog, shelf.genre, skip = cursor) }.getOrDefault(emptyList())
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
        if (current.loading || (current.exhausted && !reset)) return
        val key = "browse:$route"
        if (shelfJobs.containsKey(key)) return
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
        resolveJob?.cancel()
        autoPlayJob?.cancel()
        val resume = library.progress.value.firstOrNull { it.id == title.id }
        val season = if (title.isSeries) resume?.season?.takeIf { it > 0 } ?: 1 else 0
        val episode = if (title.isSeries) resume?.episode?.takeIf { it > 0 } ?: 1 else 0
        _state.update {
            it.copy(
                detail = DetailState(
                    meta = title, season = season, episode = episode,
                    inList = library.inList(title.id),
                    fromDualAudio = it.route == Route.DUAL_AUDIO,
                    resume = resume?.takeIf { r -> !r.finished && r.season == season && r.episode == episode }
                ),
                restoreFocusId = title.id
            )
        }
        var movedToRealEpisode = false
        viewModelScope.launch {
            val full = repository.loadMeta(title.type, title.id) ?: return@launch
            _state.update { s ->
                val d = s.detail ?: return@update s
                if (d.meta.id != title.id) return@update s
                // A series with a known list starts on its first real episode.
                val firstSeason = full.seasons.firstOrNull { it > 0 } ?: d.season
                val keep = full.videos.any { it.season == d.season && it.episode == d.episode }
                val season = if (keep) d.season else firstSeason
                val episode = if (keep) d.episode else (full.episodes(firstSeason).firstOrNull()?.episode ?: 1)
                // Only this case needs a second resolve; re-running it for the
                // common path fetched every finder's sources twice per title.
                movedToRealEpisode = season != d.season || episode != d.episode
                s.copy(detail = d.copy(full = full, season = season, episode = episode))
            }
            if (movedToRealEpisode) resolve()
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
            val ready = withTimeoutOrNull(NEXT_WAIT_MS) {
                state.first { s ->
                    val d = s.detail
                    d == null || d.meta.id != title.id || s.playback != null ||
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
        _state.update { it.copy(detail = d.copy(season = season, episode = episode, resume = resume, sources = SourceSnapshot(), resolving = true)) }
        resolve()
    }

    fun selectSeason(season: Int) {
        val d = _state.value.detail ?: return
        val first = d.title.episodes(season).firstOrNull()?.episode ?: 1
        selectEpisode(season, first)
    }

    /** Start (or restart) the source engine for whatever the detail shows. */
    private fun resolve() {
        val d = _state.value.detail ?: return
        resolveJob?.cancel()
        val st = _state.value
        val dual = st.preferEnglishAudio && (st.route == Route.DUAL_AUDIO || DualAudio.isInternational(d.title))
        val request = TitleRequest(
            d.title, d.season, d.episode, st.finders,
            preferDualAudio = dual, preferredQuality = st.preferredQuality
        )
        val id = d.streamId
        _state.update { s -> s.copy(detail = s.detail?.copy(sources = SourceSnapshot(), resolving = true)) }
        resolveJob = viewModelScope.launch {
            engine.resolve(request).collect { snap ->
                _state.update { s ->
                    val cur = s.detail ?: return@update s
                    if (cur.streamId != id) return@update s
                    s.copy(detail = cur.copy(sources = snap, resolving = !snap.done))
                }
                if (snap.installed.isNotEmpty()) _state.update { it.copy(addons = repository.addons.value) }
            }
        }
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

    fun closeTitle() {
        resolveJob?.cancel()
        autoPlayJob?.cancel()
        _state.update { it.copy(detail = null) }
    }

    // -- playback -------------------------------------------------------------------

    /** Play the best source (or [index]); the player keeps the rest as failover. */
    fun play(index: Int = 0, fromStart: Boolean = false) {
        val s = _state.value
        val d = s.detail ?: return
        val streams = d.sources.streams
        if (streams.isEmpty()) return
        val label = if (d.isSeries) "${d.title.name}  ·  S${d.season} E${d.episode}" else d.title.name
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
            val subs = runCatching { repository.loadSubtitles(type, d.streamId) }.getOrDefault(emptyList())
            _state.update { st -> st.playback?.let { pb -> st.copy(playback = pb.copy(subtitles = subs)) } ?: st }
        }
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
        _state.update { it.copy(query = query, results = if (query.isBlank()) emptyList() else it.results) }
        searchJob?.cancel()
        if (query.trim().length < 2) {
            _state.update { it.copy(searching = false) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            _state.update { it.copy(searching = true) }
            val found = runCatching { repository.search(query) }.getOrDefault(emptyList())
                .filter { it.name.isNotBlank() }
                .sortedByDescending { if (it.name.equals(query.trim(), true)) 100.0 else it.rating }
            if (_state.value.query == query) _state.update { it.copy(results = found, searching = false) }
        }
    }

    fun appendQuery(character: Char) = setQuery(_state.value.query + character)
    fun backspaceQuery() = setQuery(_state.value.query.dropLast(1))

    // -- sources: finders, websites, addons ----------------------------------------

    fun toggleFinder(kind: FinderKind) {
        val set = _state.value.finders
        val next = if (kind in set) set - kind else set + kind
        settings.setFinders(next)
        _state.update { it.copy(finders = next) }
        // The finders share one 3000-slot pool: whichever are on keep filling
        // it, so switching one off leaves the others to close the gap.
        engine.syncPoolFill(next)
    }

    /** Run one finder now and install whatever plays the top title. */
    fun runFinder(kind: FinderKind) {
        if (kind in _state.value.finderRunning) return
        _state.update { it.copy(finderRunning = it.finderRunning + kind) }
        viewModelScope.launch {
            val report = if (kind == FinderKind.TITLE) null else runCatching { engine.discover(kind, force = true) }.getOrNull()
            val probe = _state.value.shelves.firstOrNull { it.type == "movie" && it.style == ShelfStyle.POSTER }?.items?.firstOrNull()
            var installed = 0
            var found = 0
            var noServers = false
            if (probe != null) {
                val candidates = report?.candidates ?: engine.cachedCandidates()
                val snap = engine.resolve(TitleRequest(probe, finders = setOf(kind))).let { flow ->
                    var last = SourceSnapshot()
                    flow.collect { last = it }
                    last
                }
                installed = snap.installed.size
                found = snap.streams.size
                if (candidates.isEmpty() && (engine.pool?.state?.value?.size ?: 0) == 0 && kind == FinderKind.TITLE) noServers = true
            }
            _state.update {
                it.copy(
                    finderRunning = it.finderRunning - kind,
                    finderReports = if (report != null) it.finderReports + (kind to report) else it.finderReports,
                    addons = repository.addons.value
                )
            }
            toast(
                when {
                    installed > 0 -> "Added $installed new source${if (installed == 1) "" else "s"}"
                    noServers -> "No servers yet: run the ZeroPlay or Stremio finder"
                    probe == null -> "Catalogue not loaded yet"
                    found > 0 -> "${kind.label}: sources ready"
                    else -> "${kind.label}: nothing new found"
                }
            )
        }
    }

    fun removeAddon(baseUrl: String) {
        repository.remove(baseUrl)
        _state.update { it.copy(addons = repository.addons.value) }
    }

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
            val site = runCatching { app.websiteFinder.profile(draft) }.getOrNull()
            if (site == null) {
                toast("Couldn't open that website")
            } else {
                library.addWebsite(site)
                _state.update { it.copy(websites = library.websites.value) }
                toast("Added ${site.name}")
            }
        }
    }

    fun removeWebsite(url: String) {
        library.removeWebsite(url)
        _state.update { it.copy(websites = library.websites.value) }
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
        viewModelScope.launch {
            val target = WebsiteFinder.normaliseInput(draft)
            val results = withTimeoutOrNull(90_000L) {
                runCatching { app.websiteFinder.resolveMedia(target, collectAll = true) }.getOrDefault(emptyList())
            }.orEmpty()
            _state.update {
                it.copy(
                    pasting = false,
                    pastedResults = results,
                    pasteError = if (results.isEmpty()) {
                        "No servers found in that link. Try the watch page or the embed URL."
                    } else null
                )
            }
            if (results.isNotEmpty()) {
                // A pasted link that yielded servers is kept: profile the site
                // (host + search templates) and save it like a manually added
                // website, so its servers stay available for every future
                // title — across relaunches — until the viewer removes it in
                // Sources. Only on success: a dead link must not clutter the list.
                viewModelScope.launch {
                    val site = runCatching { app.websiteFinder.profile(target) }.getOrNull()
                        ?: SavedWebsite(
                            url = target,
                            name = runCatching { URL(target).host }.getOrDefault("").removePrefix("www."),
                            templates = emptyList()
                        )
                    library.addWebsite(site)
                    _state.update { it.copy(websites = library.websites.value) }
                }
            }
        }
    }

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

    /** 720p is the standard; this cycles the target for anyone who wants more. */
    fun cycleQuality() {
        val options = listOf("720p", "1080p", "2160p", "auto")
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

    // -- server pool ------------------------------------------------------------------

    fun scrambleServers() {
        if (_state.value.poolBusy) return
        _state.update { it.copy(poolBusy = true) }
        viewModelScope.launch {
            val added = runCatching { engine.scramblePool() }.getOrDefault(0)
            _state.update { it.copy(poolBusy = false) }
            toast(if (added > 0) "$added new servers" else "No new servers right now")
        }
    }

    fun fillServers() {
        if (_state.value.poolBusy) return
        _state.update { it.copy(poolBusy = true) }
        viewModelScope.launch {
            val added = runCatching { engine.fillPool() }.getOrDefault(0)
            _state.update { it.copy(poolBusy = false) }
            toast(if (added > 0) "$added servers added" else "Pool is up to date")
        }
    }

    fun revertServers() {
        toast(if (engine.revertPool()) "Previous servers restored" else "Nothing to restore")
    }

    fun clearHistory() {
        library.progress.value.forEach { library.removeProgress(it.id) }
        refreshLibraryShelves()
        toast("Watch history cleared")
    }

    fun consumeFocusRestore() = _state.update { it.copy(restoreFocusId = null) }

    private fun toast(message: String) {
        toastJob?.cancel()
        _state.update { it.copy(toast = message) }
        toastJob = viewModelScope.launch {
            delay(TOAST_MS)
            _state.update { it.copy(toast = null) }
        }
    }

    companion object {
        const val SEARCH_DEBOUNCE_MS = 400L
        const val TOAST_MS = 2_600L
        const val INITIAL_SHELVES = 6
        const val MORE_SHELVES = 4
        const val HERO_COUNT = 6
        const val NEXT_WAIT_MS = 20_000L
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
```

### `app/src/main/java/dev/nova/tv/ui/theme/NovaTheme.kt`

```kotlin
package dev.nova.tv.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The visual system, in one place.
 *
 * Every value here is either measured or justified in `docs/UI-REFERENCE.md`.
 * The doc used to describe a palette the code did not use -- `#4C8DFF` in the
 * plan, `#5B8DEF` in the theme, close enough to look deliberate and wrong
 * enough that nobody noticed. Tokens now have one home and one value.
 *
 * ## Why these colours
 *
 * `background` is near-black but not black (#0B0E14). Pure #000 clips on cheap
 * panels and makes posters look like they float; a hair of blue keeps the
 * surface from going flat grey. Text is #F5F7FA rather than #FFF because pure
 * white haloes on LCD at three metres.
 *
 * Blue is a *signal*, not decoration: it means "you are here" or "this is the
 * action". If it appears anywhere else it stops meaning anything, so the only
 * other uses are the focus ring and the selected pill.
 */
object NovaPalette {
    val background = Color(0xFF0B0E14)
    val backgroundBottom = Color(0xFF111827)
    val surface = Color(0xFF151A24)
    val surfaceHigh = Color(0xFF1C2230)

    /** Focus ring and primary action. Measured 5.44:1 on surface. */
    val accent = Color(0xFF4C8DFF)

    /** Near-white, not white. 16.2:1 on surface. */
    val textPrimary = Color(0xFFF5F7FA)

    /**
     * Metadata only — year, runtime, rating.
     *
     * The plan said `#98A2B3` and claimed 7:1. Measured, it is 6.77:1 on surface
     * and 7.50:1 on background, so it failed its own claim on the surface it is
     * mostly used on. `#A6B0C0` measures 7.96:1 and keeps the same hue, which is
     * the difference between "looks right" and "is legible in a lit room".
     */
    val textMuted = Color(0xFFA6B0C0)

    val danger = Color(0xFFFF5A5F)

    /** Focus glow. Alpha is applied at draw time so it can animate. */
    val accentSoft = accent
}

/**
 * Type scale.
 *
 * Floors come from the 10-foot test: 18sp is the smallest thing that survives
 * being read from a sofa, so nothing in the UI is smaller than that except
 * numeric metadata inside a card.
 */
object NovaType {
    /** The screen name. It is the anchor that says where you are. */
    val display = TextStyle(
        fontSize = 34.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
        color = NovaPalette.textPrimary
    )

    /** Hero title on the home screen. */
    val hero = TextStyle(
        fontSize = 32.sp,
        lineHeight = 38.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
        color = NovaPalette.textPrimary
    )

    /** Shelf heading — "Continue watching", "Movies". */
    val sectionTitle = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        color = NovaPalette.textPrimary
    )

    /** The title under a poster. Two lines maximum. */
    val cardTitle = TextStyle(
        fontSize = 18.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
        color = NovaPalette.textPrimary
    )

    val body = TextStyle(
        fontSize = 18.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Normal,
        color = NovaPalette.textPrimary
    )

    /** Metadata. The only place 16sp is allowed, and only for numbers. */
    val meta = TextStyle(
        fontSize = 16.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        color = NovaPalette.textMuted
    )
}

/**
 * Three radii, and only three.
 *
 * The "engineered look" is not one bad decision, it is six small ones: a card
 * at 10dp next to a sheet at 14dp next to a chip at 24dp, none of them chosen.
 * Collapsing to three is the whole fix.
 */
object NovaShape {
    val card = 12.dp
    val sheet = 18.dp

    /** Passed to RoundedCornerShape as a percentage so it stays a pill at any size. */
    const val pillPercent = 50

    /** dp form, for places that need a concrete radius (focus rings, strokes). */
    val pill = 999.dp
}

object NovaSpace {
    /** Overscan safe margin. Some panels still crop 5%; at 1920x1080 that is 96px. */
    val safeHorizontal = 48.dp
    val safeVertical = 36.dp

    val gutter = 20.dp

    /** Between two shelves, and between the screen title and its content. */
    val rowGap = 44.dp

    /** Between two rows in a settings-style list. */
    val listGap = 14.dp
}

@Composable
fun novaBackgroundBrush() = androidx.compose.ui.graphics.Brush.verticalGradient(
    colors = listOf(NovaPalette.background, NovaPalette.backgroundBottom)
)

/**
 * When true, every animation duration is zero and scaling is disabled.
 *
 * Not "shorter" -- zero. A viewer who enables this is saying motion makes the
 * app unusable, and a token 50ms is still unusable.
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

private val NovaColors = darkColorScheme(
    primary = NovaPalette.accent,
    onPrimary = NovaPalette.background,
    background = NovaPalette.background,
    onBackground = NovaPalette.textPrimary,
    surface = NovaPalette.surface,
    onSurface = NovaPalette.textPrimary,
    surfaceVariant = NovaPalette.surfaceHigh,
    onSurfaceVariant = NovaPalette.textMuted,
    error = NovaPalette.danger
)

@Composable
fun NovaTheme(
    reduceMotion: Boolean = false,
    content: @Composable () -> Unit
) {
    // TV is always dark in practice; honouring light mode would look broken on a
    // living-room screen, so the dark scheme is fixed.
    androidx.compose.runtime.CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
        MaterialTheme(colorScheme = NovaColors, content = content)
    }
}

/** Wall-clock duration for an animation, zero when motion is reduced. */
@Composable
fun novaDuration(ms: Int): Int = if (LocalReduceMotion.current) 0 else ms

/** Focus scale, disabled entirely when motion is reduced. */
@Composable
fun novaFocusScale(focused: Boolean, scale: Float = 1.04f): Float = when {
    LocalReduceMotion.current -> 1f
    focused -> scale
    else -> 1f
}
```

### `app/src/main/AndroidManifest.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <!-- Playback needs the network; there is no other reason for it. -->
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />

    <!--
      Shared by both builds. The launcher activity lives in the flavour
      manifests: src/tv (leanback, D-pad shell) and src/mobile (touch shell).
    -->
    <application
        android:name=".NovaApplication"
        android:allowBackup="true"
        android:icon="@mipmap/ic_launcher"
        android:label="@string/app_name"
        android:supportsRtl="true"
        android:usesCleartextTraffic="true"
        android:networkSecurityConfig="@xml/network_security_config"
        android:theme="@style/Theme.Nova" />
</manifest>
```

### `app/src/main/res/values/colors.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="nova_background">#FF0B0E11</color>
    <color name="nova_surface">#FF161A1F</color>
    <color name="nova_primary">#FF5B8DEF</color>
    <color name="nova_text">#FFE8ECF1</color>
    <color name="nova_text_muted">#FF9AA6B2</color>
</resources>
```

### `app/src/main/res/values/strings.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">Nova TV</string>
    <string name="home">Home</string>
    <string name="movies">Movies</string>
    <string name="series">Series</string>
    <string name="settings">Settings</string>
    <string name="search">Search</string>
    <string name="addons">Addons</string>
    <string name="play">Play</string>
    <string name="resume">Resume</string>
    <string name="loading">Loading</string>
    <string name="empty">Nothing here yet</string>
    <string name="error_generic">Something went wrong</string>
    <string name="retry">Retry</string>
    <string name="now_playing">Now playing</string>
    <string name="back">Back</string>
</resources>
```

### `app/src/main/res/values/themes.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <style name="Theme.Nova" parent="@android:style/Theme.Material.NoActionBar">
        <item name="android:windowBackground">@color/nova_background</item>
        <item name="android:statusBarColor">@color/nova_background</item>
        <item name="android:navigationBarColor">@color/nova_background</item>
    </style>
</resources>
```

### `app/src/main/res/values-v27/themes.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <!-- API 27+ only: draw behind display cutouts. Base theme lives in values/themes.xml. -->
    <style name="Theme.Nova" parent="@android:style/Theme.Material.NoActionBar">
        <item name="android:windowBackground">@color/nova_background</item>
        <item name="android:statusBarColor">@color/nova_background</item>
        <item name="android:navigationBarColor">@color/nova_background</item>
        <item name="android:windowLayoutInDisplayCutoutMode">shortEdges</item>
    </style>
</resources>
```

### `app/src/main/res/xml/network_security_config.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<!--
  Many direct video hosts and user-added websites still serve plain http, and
  refusing them cost Nova a large share of playable sources. Cleartext is
  allowed; the guarded HttpClient still refuses private and loopback hosts,
  so an addon cannot point the app at the local network.
-->
<network-security-config>
    <base-config cleartextTrafficPermitted="true">
        <trust-anchors>
            <certificates src="system" />
        </trust-anchors>
    </base-config>
</network-security-config>
```

## 2 · TV flavour — `src/tv`

### `app/src/tv/java/dev/nova/tv/ui/NovaActivity.kt`

```kotlin
package dev.nova.tv.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.nova.tv.ui.screens.NovaApp

/**
 * The single activity. Compose owns everything above it.
 *
 * The theme is applied inside [NovaApp] rather than here, because the
 * `reduceMotion` setting has to be read before the theme can honour it, and that
 * value lives in the view model. Wrapping the app in a theme here meant the
 * setting existed but could never reach the animations it controls -- one of the
 * write-only properties the audit script reports.
 */
class NovaActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            NovaApp()
        }
    }
}
```

### `app/src/tv/AndroidManifest.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <!-- Android TV: the launcher entry and the leanback feature. -->
    <uses-feature
        android:name="android.software.leanback"
        android:required="true" />
    <uses-feature
        android:name="android.hardware.touchscreen"
        android:required="false" />

    <application android:banner="@drawable/app_banner">
        <activity
            android:name=".ui.NovaActivity"
            android:exported="true"
            android:configChanges="keyboard|keyboardHidden|navigation|orientation|screenSize|screenLayout|smallestScreenSize|uiMode"
            android:launchMode="singleTask"
            android:screenOrientation="landscape"
            android:theme="@style/Theme.Nova">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
                <category android:name="android.intent.category.LEANBACK_LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
```

## 3 · Mobile flavour — `src/mobile`

### `app/src/mobile/java/dev/nova/tv/mobile/MobileActivity.kt`

```kotlin
package dev.nova.tv.mobile

import android.app.PictureInPictureParams
import android.os.Build
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The phone and tablet entry point. Same view model, finders and player as
 * the TV build; only the shell is touch-first.
 *
 * Picture-in-picture: leaving the app while a film plays shrinks it into a
 * floating window instead of stopping it.
 */
class MobileActivity : ComponentActivity() {

    private var inPip by mutableStateOf(false)
    private val pipListener: (Boolean) -> Unit = { onPlaybackChanged(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        MobilePlayback.listener = pipListener
        setContent {
            CompositionLocalProvider(LocalPip provides PipState(inPip, ::enterPip)) {
                MobileApp()
            }
        }
    }

    override fun onDestroy() {
        if (MobilePlayback.listener === pipListener) MobilePlayback.listener = null
        super.onDestroy()
    }

    private fun pipParams(autoEnter: Boolean): PictureInPictureParams =
        PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).apply {
            // Android 12+: the system animates straight into PiP on Home.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(autoEnter).setSeamlessResizeEnabled(true)
        }.build()

    private fun onPlaybackChanged(active: Boolean) {
        runCatching { setPictureInPictureParams(pipParams(active)) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Older versions have no auto-enter, so enter by hand.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && MobilePlayback.active) enterPip()
    }

    /** Float the player over other apps. Returns false when the device refuses. */
    fun enterPip(): Boolean = runCatching {
        enterPictureInPictureMode(pipParams(MobilePlayback.active))
    }.getOrDefault(false)

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }
}

/** Set by the player while a film is on screen; read when the user leaves the app. */
object MobilePlayback {
    /** The activity listens so Android 12+ can auto-enter PiP only while playing. */
    var listener: ((Boolean) -> Unit)? = null

    var active: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            listener?.invoke(value)
        }
}

data class PipState(val active: Boolean = false, val enter: () -> Boolean = { false })

val LocalPip = staticCompositionLocalOf { PipState() }
```

### `app/src/mobile/java/dev/nova/tv/mobile/MobileApp.kt`

```kotlin
package dev.nova.tv.mobile

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.nova.tv.ui.screens.NovaPlayerHost
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.Route
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette

/** Bottom tabs. Five is the most a phone bar holds; the rest live under More. */
enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Filled.Home),
    MOVIES("Movies", Icons.Filled.PlayArrow),
    SERIES("Series", Icons.AutoMirrored.Filled.List),
    SEARCH("Search", Icons.Filled.Search),
    MORE("More", Icons.Filled.Menu)
}

/** Destinations reached from the More tab. */
internal val MoreRoutes = setOf(Route.DUAL_AUDIO, Route.MY_LIST, Route.SOURCES, Route.SETTINGS)

internal fun tabFor(route: Route): Tab = when (route) {
    Route.HOME -> Tab.HOME
    Route.MOVIES -> Tab.MOVIES
    Route.SERIES -> Tab.SERIES
    Route.SEARCH -> Tab.SEARCH
    Route.DUAL_AUDIO, Route.MY_LIST, Route.SOURCES, Route.SETTINGS, Route.DOWNLOADS -> Tab.MORE
}

internal fun routeFor(tab: Tab): Route? = when (tab) {
    Tab.HOME -> Route.HOME
    Tab.MOVIES -> Route.MOVIES
    Tab.SERIES -> Route.SERIES
    Tab.SEARCH -> Route.SEARCH
    Tab.MORE -> null
}

/**
 * The phone shell: bottom tabs over full-bleed screens, a detail page that
 * rises over them, and the player over everything.
 *
 * Back on a phone peels one layer: player panel, player, source sheet,
 * detail, More page (back to the More menu), then the Home tab, then exit.
 */
@Composable
fun MobileApp(viewModel: NovaViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalContext.current as? Activity
    var moreMenu by rememberSaveable { mutableStateOf(false) }
    var downloadsOpen by rememberSaveable { mutableStateOf(false) }

    MobileTheme(reduceMotion = state.reduceMotion) {
        val reduced = LocalReduceMotion.current
        BackHandler(enabled = true) {
            when {
                state.playback != null -> if (state.playerPanel != null) viewModel.closePlayerPanel() else viewModel.stopPlayback()
                state.detail != null || state.addingWebsite -> viewModel.back()
                downloadsOpen -> downloadsOpen = false
                moreMenu -> moreMenu = false
                state.route in MoreRoutes -> moreMenu = true
                else -> if (!viewModel.back()) activity?.finish()
            }
        }

        Box(Modifier.fillMaxSize().background(NovaPalette.background)) {
            Scaffold(
                containerColor = NovaPalette.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    BottomBar(
                        selected = if (moreMenu) Tab.MORE else tabFor(state.route),
                        onSelect = { tab ->
                            val route = routeFor(tab)
                            if (route == null) {
                                moreMenu = true
                            } else {
                                moreMenu = false
                                downloadsOpen = false
                                viewModel.navigate(route)
                            }
                        }
                    )
                }
            ) { pad ->
                val screen = if (moreMenu) null else state.route
                AnimatedContent(
                    targetState = screen,
                    transitionSpec = {
                        if (reduced) EnterTransition.None togetherWith ExitTransition.None
                        else fadeIn(tween(220, delayMillis = 40)) togetherWith fadeOut(tween(120))
                    },
                    label = "screen",
                    modifier = Modifier.fillMaxSize().padding(bottom = pad.calculateBottomPadding())
                ) { target ->
                    val backToMore = { moreMenu = true }
                    when (target) {
                        null -> MoreScreen(
                            onOpen = { route -> moreMenu = false; viewModel.navigate(route) },
                            onDownloads = { downloadsOpen = true }
                        )
                        Route.HOME -> MobileHome(state, viewModel, onDualAudio = { moreMenu = false; viewModel.navigate(Route.DUAL_AUDIO) })
                        Route.MOVIES -> MobileBrowse(Route.MOVIES, state, viewModel)
                        Route.SERIES -> MobileBrowse(Route.SERIES, state, viewModel)
                        Route.DUAL_AUDIO -> MobileDualAudio(state, viewModel, onBack = backToMore)
                        Route.SEARCH -> MobileSearch(state, viewModel)
                        Route.MY_LIST -> MobileMyList(state, viewModel, onBack = backToMore)
                        Route.SOURCES -> MobileSources(state, viewModel, onBack = backToMore)
                        Route.SETTINGS -> MobileSettings(state, viewModel, onBack = backToMore)
                        Route.DOWNLOADS -> MobileDownloads(state, viewModel, onBack = backToMore)
                    }
                }
            }

            AnimatedVisibility(
                visible = state.detail != null && state.playback == null,
                enter = if (reduced) EnterTransition.None else fadeIn(tween(200)) + slideInVertically(tween(300)) { it / 8 },
                exit = if (reduced) ExitTransition.None else fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 10 },
                modifier = Modifier.zIndex(2f)
            ) {
                MobileDetail(state, viewModel)
            }

            AnimatedVisibility(
                visible = downloadsOpen && state.detail == null && state.playback == null,
                enter = if (reduced) EnterTransition.None else fadeIn(tween(200)) + slideInVertically(tween(260)) { it / 10 },
                exit = if (reduced) ExitTransition.None else fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 12 },
                modifier = Modifier.zIndex(2f)
            ) {
                Box(Modifier.fillMaxSize().background(NovaPalette.background)) {
                    MobileDownloads(state, viewModel, onBack = { downloadsOpen = false })
                }
            }

            state.playback?.let { request ->
                Box(Modifier.zIndex(3f)) {
                    NovaPlayerHost(request = request, viewModel = viewModel) { player, title ->
                        MobilePlayerSurface(player = player, title = title, viewModel = viewModel)
                    }
                }
            }

            MobileToast(
                message = state.toast,
                raised = state.playback == null && state.detail == null,
                modifier = Modifier.align(Alignment.BottomCenter).zIndex(4f)
            )
        }
    }
}

@Composable
private fun BottomBar(selected: Tab, onSelect: (Tab) -> Unit) {
    NavigationBar(containerColor = NovaPalette.background.copy(alpha = 0.97f), tonalElevation = 0.dp) {
        Tab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = { Icon(tab.icon, contentDescription = tab.label) },
                label = { Text(tab.label, style = MType.label) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = NovaPalette.textPrimary,
                    selectedTextColor = NovaPalette.textPrimary,
                    indicatorColor = NovaPalette.accent.copy(alpha = 0.28f),
                    unselectedIconColor = NovaPalette.textMuted,
                    unselectedTextColor = NovaPalette.textMuted
                )
            )
        }
    }
}

@Composable
private fun MobileToast(message: String?, raised: Boolean, modifier: Modifier = Modifier) {
    var last by remember { mutableStateOf("") }
    if (message != null) last = message
    AnimatedVisibility(
        visible = message != null,
        enter = fadeIn() + slideInVertically { it },
        exit = fadeOut() + slideOutVertically { it },
        modifier = modifier.navigationBarsPadding().padding(bottom = if (raised) 92.dp else 28.dp)
    ) {
        Text(
            text = last,
            style = MType.body,
            modifier = Modifier
                .background(NovaPalette.surfaceHigh.copy(alpha = 0.97f), RoundedCornerShape(50))
                .padding(horizontal = 20.dp, vertical = 10.dp)
        )
    }
}
```

### `app/src/mobile/java/dev/nova/tv/mobile/MobileBrowse.kt`

```kotlin
package dev.nova.tv.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.Route
import dev.nova.tv.ui.theme.NovaPalette

/** Movies or Series: genre chips over an endless grid. */
@Composable
fun MobileBrowse(route: Route, state: NovaState, viewModel: NovaViewModel) {
    val type = if (route == Route.SERIES) "series" else "movie"
    val browse = state.browse[route]
    val genres = state.genres[type].orEmpty()
    val grid = rememberLazyGridState()
    LaunchedEffect(route) {
        // Arriving from a deep link or a cold start: make sure the grid has something.
        if (browse == null || (browse.items.isEmpty() && !browse.loading)) viewModel.loadBrowse(route, reset = true)
    }
    LaunchedEffect(browse?.genre) { grid.scrollToItem(0) }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(route.label)
        if (genres.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = ScreenPadding),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 10.dp)
            ) {
                item(key = "all") { GenreChip("All", browse?.genre == null) { viewModel.selectGenre(route, null) } }
                items(genres, key = { it }) { g -> GenreChip(g, browse?.genre == g) { viewModel.selectGenre(route, g) } }
            }
        }
        PosterGrid(
            items = browse?.items.orEmpty(),
            loading = browse?.loading ?: true,
            exhausted = browse?.exhausted ?: false,
            onOpen = viewModel::openTitle,
            onNearEnd = { viewModel.loadBrowse(route) },
            state = grid,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun GenreChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MType.label) },
        shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = NovaPalette.textPrimary,
            selectedLabelColor = NovaPalette.background,
            labelColor = NovaPalette.textPrimary
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = NovaPalette.textMuted.copy(alpha = 0.35f)
        )
    )
}

/** Search as you type. With an empty box, the first home row fills the grid. */
@Composable
fun MobileSearch(state: NovaState, viewModel: NovaViewModel) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        if (state.query.isEmpty()) runCatching { focus.requestFocus() }
    }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = state.query,
            onValueChange = viewModel::setQuery,
            placeholder = { Text("Films and series", style = MType.body.copy(color = NovaPalette.textMuted)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (state.query.isNotEmpty()) {
                    IconButton(onClick = { viewModel.setQuery("") }) { Icon(Icons.Filled.Clear, contentDescription = "Clear") }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            textStyle = MType.body,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = NovaPalette.accent,
                unfocusedBorderColor = NovaPalette.textMuted.copy(alpha = 0.3f),
                focusedContainerColor = NovaPalette.surface,
                unfocusedContainerColor = NovaPalette.surface
            ),
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = ScreenPadding, vertical = 10.dp)
                .focusRequester(focus)
        )
        if (state.searching) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding).height(2.dp), color = NovaPalette.accent)
        } else {
            Spacer(Modifier.height(2.dp))
        }
        Spacer(Modifier.height(8.dp))
        val idle = state.query.trim().length < 2
        val items = if (idle) state.shelves.firstOrNull { it.items.isNotEmpty() && it.style == dev.nova.tv.ui.screens.ShelfStyle.POSTER }?.items.orEmpty() else state.results
        if (!idle && !state.searching && items.isEmpty()) {
            EmptyNote("No matches")
        } else {
            PosterGrid(
                items = items,
                loading = !idle && state.searching && items.isEmpty(),
                exhausted = true,
                onOpen = { keyboard?.hide(); viewModel.openTitle(it) },
                onNearEnd = {},
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun MobileMyList(state: NovaState, viewModel: NovaViewModel, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("My List", onBack = onBack)
        if (state.myList.isEmpty()) {
            EmptyNote("Nothing saved yet")
        } else {
            PosterGrid(
                items = state.myList,
                loading = false,
                exhausted = true,
                onOpen = viewModel::openTitle,
                onNearEnd = {},
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
```

### `app/src/mobile/java/dev/nova/tv/mobile/MobileCards.kt`

```kotlin
package dev.nova.tv.mobile

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.ui.components.ShimmerBox
import dev.nova.tv.ui.screens.Shelf
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.ShelfStyle
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import kotlinx.coroutines.flow.distinctUntilChanged

internal val PosterWidth = 112.dp
internal val LandscapeWidth = 228.dp
internal val ScreenPadding = 16.dp
private val CardShape = RoundedCornerShape(10.dp)

/** Touch feedback: cards sink a little under the finger. */
@Composable
internal fun Modifier.pressable(onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val reduced = LocalReduceMotion.current
    val scale by animateFloatAsState(if (pressed && !reduced) 0.95f else 1f, spring(stiffness = 900f), label = "press")
    return this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(interactionSource = source, indication = null, onClick = onClick)
}

@Composable
internal fun PosterCard(meta: MetaPreview, onClick: () -> Unit, modifier: Modifier = Modifier.width(PosterWidth)) {
    Box(
        modifier
            .aspectRatio(2f / 3f)
            .clip(CardShape)
            .background(NovaPalette.surface)
            .pressable(onClick)
    ) {
        if (!meta.poster.isNullOrBlank()) {
            AsyncImage(
                model = meta.poster,
                contentDescription = meta.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // No art: the name is the only way to tell titles apart.
            Text(
                meta.name,
                style = MType.label,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(10.dp)
            )
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun LandscapeCard(
    meta: MetaPreview,
    progress: Float,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
) {
    Column(
        Modifier.width(LandscapeWidth).then(
            if (onLongClick != null) {
                Modifier.combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                    onLongClick = onLongClick
                )
            } else {
                Modifier.pressable(onClick)
            }
        )
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(CardShape)
                .background(NovaPalette.surface)
        ) {
            val art = meta.background ?: meta.poster
            if (!art.isNullOrBlank()) {
                AsyncImage(model = art, contentDescription = meta.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            if (progress > 0f) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.White.copy(alpha = 0.22f))
                ) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0.03f, 1f)).fillMaxHeight().background(NovaPalette.accent))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(meta.name, style = MType.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One endless row. Pages in more when the last few cards come into view. */
@Composable
internal fun ShelfRow(
    shelf: Shelf,
    onOpen: (MetaPreview) -> Unit,
    onNearEnd: () -> Unit,
    onRemove: (String) -> Unit = {}
) {
    val rowState = rememberLazyListState()
    val landscape = shelf.style == ShelfStyle.LANDSCAPE
    LaunchedEffect(shelf.key, shelf.items.size, shelf.exhausted) {
        snapshotFlow { rowState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (!shelf.exhausted && shelf.items.isNotEmpty() && last >= shelf.items.size - 5) onNearEnd() }
    }
    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
        Text(shelf.title, style = MType.section, modifier = Modifier.padding(horizontal = ScreenPadding))
        Spacer(Modifier.height(10.dp))
        LazyRow(
            state = rowState,
            contentPadding = PaddingValues(horizontal = ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(shelf.items, key = { "${shelf.key}:${it.id}" }) { meta ->
                if (landscape) {
                    LandscapeCard(
                        meta, shelf.progress[meta.id] ?: 0f,
                        onClick = { onOpen(meta) },
                        onLongClick = if (shelf.key == NovaViewModel.KEY_CONTINUE) ({ onRemove(meta.id) }) else null
                    )
                }
                else PosterCard(meta, onClick = { onOpen(meta) })
            }
            if (shelf.loading || (shelf.items.isEmpty() && !shelf.exhausted)) {
                items(if (shelf.items.isEmpty()) 5 else 1) {
                    ShimmerBox(
                        if (landscape) Modifier.width(LandscapeWidth).aspectRatio(16f / 9f)
                        else Modifier.width(PosterWidth).aspectRatio(2f / 3f),
                        radius = 10.dp
                    )
                }
            }
        }
    }
}

@Composable
internal fun ShimmerShelf(landscape: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
        ShimmerBox(Modifier.padding(horizontal = ScreenPadding).width(140.dp).height(18.dp), radius = 6.dp)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.padding(horizontal = ScreenPadding), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(5) {
                ShimmerBox(
                    if (landscape) Modifier.width(LandscapeWidth).aspectRatio(16f / 9f) else Modifier.width(PosterWidth).aspectRatio(2f / 3f),
                    radius = 10.dp
                )
            }
        }
    }
}

/** An endless poster grid, three or more columns depending on width. */
@Composable
internal fun PosterGrid(
    items: List<MetaPreview>,
    loading: Boolean,
    exhausted: Boolean,
    onOpen: (MetaPreview) -> Unit,
    onNearEnd: () -> Unit,
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    header: (@Composable () -> Unit)? = null
) {
    LaunchedEffect(items.size, exhausted) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (!exhausted && !loading && items.isNotEmpty() && last >= items.size - 9) onNearEnd() }
    }
    LazyVerticalGrid(
        state = state,
        columns = GridCells.Adaptive(minSize = 104.dp),
        contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
    ) {
        if (header != null) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { header() }
        }
        items(items, key = { it.id }) { meta ->
            PosterCard(meta, onClick = { onOpen(meta) }, modifier = Modifier.fillMaxWidth())
        }
        if (loading) {
            items(if (items.isEmpty()) 12 else 3) {
                ShimmerBox(Modifier.fillMaxWidth().aspectRatio(2f / 3f), radius = 10.dp)
            }
        }
    }
}

/** A screen title, with a back arrow for pages reached from More. */
@Composable
internal fun ScreenHeader(title: String, onBack: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = if (onBack != null) 4.dp else ScreenPadding, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        }
        Text(title, style = MType.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing?.invoke()
    }
}

@Composable
internal fun Badge(text: String, accent: Boolean = false) {
    Text(
        text,
        style = MType.label,
        modifier = Modifier
            .background(if (accent) NovaPalette.accent.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    )
}

@Composable
internal fun EmptyNote(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MType.meta)
    }
}
```

### `app/src/mobile/java/dev/nova/tv/mobile/MobileDetail.kt`

```kotlin
package dev.nova.tv.mobile

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.Video
import dev.nova.tv.finder.DualAudio
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.ui.screens.DetailState
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette

/**
 * A title's page. Sources are found in the background from the moment it
 * opens; Play goes live as soon as one is ranked. The full list is one tap
 * away in a bottom sheet for anyone who wants to choose.
 */
@Composable
fun MobileDetail(state: NovaState, viewModel: NovaViewModel) {
    val detail = state.detail ?: return
    val title = detail.title
    val reduced = LocalReduceMotion.current
    val headerHeight = (LocalConfiguration.current.screenHeightDp * 0.48f).dp.coerceIn(260.dp, 460.dp)

    Box(Modifier.fillMaxSize().background(NovaPalette.background)) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item(key = "header") {
                Box(Modifier.fillMaxWidth().height(headerHeight)) {
                    val zoom = if (reduced) 1f else {
                        val t = rememberInfiniteTransition(label = "kenburns")
                        val z by t.animateFloat(1f, 1.07f, infiniteRepeatable(tween(22_000, easing = LinearEasing), RepeatMode.Reverse), label = "zoom")
                        z
                    }
                    val art = title.background ?: title.poster
                    if (!art.isNullOrBlank()) {
                        AsyncImage(
                            model = art,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom }
                        )
                    }
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.verticalGradient(0f to NovaPalette.background.copy(alpha = 0.55f), 0.25f to Color.Transparent, 0.6f to Color.Transparent, 1f to NovaPalette.background)
                        )
                    )
                    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = ScreenPadding)) {
                        if (!title.logo.isNullOrBlank()) {
                            AsyncImage(
                                model = title.logo,
                                contentDescription = title.name,
                                contentScale = ContentScale.Fit,
                                alignment = Alignment.BottomStart,
                                modifier = Modifier.fillMaxWidth(0.7f).height(90.dp)
                            )
                        } else {
                            Text(title.name, style = MType.hero, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            item(key = "info") { InfoLine(detail) }
            item(key = "actions") { Actions(detail, viewModel) }
            item(key = "overview") { Overview(detail) }
            if (detail.isSeries && title.videos.isNotEmpty()) {
                item(key = "seasons") { Seasons(detail, viewModel) }
                items(title.episodes(detail.season), key = { "ep:${it.season}:${it.episode}" }) { v ->
                    EpisodeRow(v, detail, viewModel)
                }
            }
        }

        IconButton(
            onClick = viewModel::closeTitle,
            colors = IconButtonDefaults.iconButtonColors(containerColor = NovaPalette.background.copy(alpha = 0.55f)),
            modifier = Modifier.statusBarsPadding().padding(8.dp)
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }

        if (detail.showSources) {
            SourcesSheet(detail.sources.streams, detail.resolving, detail.fromDualAudio, viewModel)
        }
    }
}

@Composable
private fun InfoLine(detail: DetailState) {
    val title = detail.title
    Row(
        Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (title.rating > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Star, contentDescription = null, tint = Color(0xFFFFC94D), modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(3.dp))
                Text("%.1f".format(title.rating), style = MType.label)
            }
        }
        if (title.shortInfo.isNotBlank()) Text(title.shortInfo, style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        detail.sources.streams.firstOrNull()?.quality?.takeIf { it.isNotBlank() }?.let { Badge(it) }
        if (detail.sources.streams.any { DualAudio.hasEnglishPlusOther(it) }) Badge("Dual", accent = true)
    }
}

@Composable
private fun Actions(detail: DetailState, viewModel: NovaViewModel) {
    val streams = detail.sources.streams
    val ready = streams.isNotEmpty()
    val resume = detail.resume
    Column(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val label = when {
            ready && resume != null -> "Resume"
            ready && detail.isSeries -> "Play  S${detail.season} E${detail.episode}"
            ready -> "Play"
            detail.resolving -> "Finding sources"
            else -> "Not available yet"
        }
        Button(
            onClick = { if (ready) viewModel.play(0) else if (!detail.resolving) viewModel.retrySources() },
            enabled = ready || !detail.resolving,
            colors = ButtonDefaults.buttonColors(
                containerColor = NovaPalette.textPrimary,
                contentColor = NovaPalette.background,
                disabledContainerColor = NovaPalette.surfaceHigh,
                disabledContentColor = NovaPalette.textPrimary
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(50.dp)
        ) {
            when {
                ready -> Icon(Icons.Filled.PlayArrow, contentDescription = null)
                detail.resolving -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = NovaPalette.accent)
                else -> Icon(Icons.Filled.Refresh, contentDescription = null)
            }
            Spacer(Modifier.width(8.dp))
            Text(if (!ready && !detail.resolving) "Try again" else label, style = MType.section.copy(color = if (ready || !detail.resolving) NovaPalette.background else NovaPalette.textPrimary))
        }
        if (resume != null && ready) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f).height(3.dp).background(Color.White.copy(alpha = 0.18f), RoundedCornerShape(2.dp))) {
                    Box(Modifier.fillMaxWidth(resume.fraction.coerceIn(0.02f, 1f)).fillMaxHeight().background(NovaPalette.accent, RoundedCornerShape(2.dp)))
                }
                TextButton(onClick = { viewModel.play(0, fromStart = true) }) { Text("From start", style = MType.label) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            ActionIcon(
                label = if (detail.inList) "In My List" else "My List",
                icon = if (detail.inList) Icons.Filled.Check else Icons.Filled.Add,
                onClick = viewModel::toggleMyList
            )
            ActionIcon(
                label = if (streams.isEmpty()) "Sources" else "Sources  ${streams.size}",
                icon = Icons.AutoMirrored.Filled.List,
                onClick = viewModel::toggleSourcesSheet
            )
            ActionIcon(label = "Download", icon = Icons.Filled.KeyboardArrowDown, onClick = viewModel::downloadBest)
            ActionIcon(label = "Search again", icon = Icons.Filled.Refresh, onClick = viewModel::retrySources)
        }
    }
}

@Composable
private fun ActionIcon(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, style = MType.label.copy(color = NovaPalette.textMuted))
    }
}

@Composable
private fun Overview(detail: DetailState) {
    val text = detail.currentVideo?.overview?.takeIf { it.isNotBlank() } ?: detail.title.description
    if (text.isBlank()) return
    var expanded by remember(detail.streamId) { mutableStateOf(false) }
    Text(
        text,
        style = MType.body.copy(color = NovaPalette.textPrimary.copy(alpha = 0.86f)),
        maxLines = if (expanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable { expanded = !expanded }
            .padding(horizontal = ScreenPadding, vertical = 12.dp)
    )
}

@Composable
private fun Seasons(detail: DetailState, viewModel: NovaViewModel) {
    val seasons = detail.title.seasons.filter { it > 0 }.ifEmpty { detail.title.seasons }
    if (seasons.size <= 1) {
        Text("Episodes", style = MType.section, modifier = Modifier.padding(start = ScreenPadding, top = 14.dp, bottom = 6.dp))
        return
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = ScreenPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp)
    ) {
        items(seasons, key = { it }) { s ->
            FilterChip(
                selected = s == detail.season,
                onClick = { viewModel.selectSeason(s) },
                label = { Text(if (s == 0) "Specials" else "Season $s", style = MType.label) },
                shape = RoundedCornerShape(50),
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = NovaPalette.textPrimary,
                    selectedLabelColor = NovaPalette.background
                )
            )
        }
    }
}

@Composable
private fun EpisodeRow(v: Video, detail: DetailState, viewModel: NovaViewModel) {
    val selected = v.episode == detail.episode && v.season == detail.season
    Row(
        Modifier
            .fillMaxWidth()
            .clickable {
                if (selected && detail.sources.streams.isNotEmpty()) viewModel.play(0)
                else viewModel.selectEpisode(v.season, v.episode)
            }
            .background(if (selected) NovaPalette.surface else Color.Transparent)
            .padding(horizontal = ScreenPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.width(132.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(NovaPalette.surfaceHigh),
            contentAlignment = Alignment.Center
        ) {
            if (!v.thumbnail.isNullOrBlank()) {
                AsyncImage(model = v.thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            if (selected) {
                Box(Modifier.size(34.dp).background(NovaPalette.background.copy(alpha = 0.6f), CircleShape), contentAlignment = Alignment.Center) {
                    if (detail.sources.streams.isEmpty() && detail.resolving) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = NovaPalette.textPrimary)
                    } else {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Play", modifier = Modifier.size(20.dp))
                    }
                }
            }
            val progress = if (selected) detail.resume?.fraction ?: 0f else 0f
            if (progress > 0f) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.2f))) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0.03f, 1f)).fillMaxHeight().background(NovaPalette.accent))
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${v.episode}.  ${v.label}",
                style = MType.body.copy(color = if (selected) NovaPalette.textPrimary else NovaPalette.textPrimary.copy(alpha = 0.9f)),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            v.overview?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(2.dp))
                Text(it, style = MType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Every ranked source, best first. Tap one to play it; the rest stay as failover. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourcesSheet(
    streams: List<Stream>,
    resolving: Boolean,
    fromDualAudio: Boolean,
    viewModel: NovaViewModel
) {
    // Presentation lanes (dual/multi first); ranking inside a lane and
    // failover order are unchanged — entries keep their ranked index.
    val grouped = remember(streams) { DualAudio.groupByLane(streams) }
    val listState = rememberLazyListState()
    LaunchedEffect(fromDualAudio, grouped) {
        if (fromDualAudio) {
            var pos = 0
            for ((lane, entries) in grouped) {
                if (lane == DualAudio.AudioLane.DUAL) {
                    listState.scrollToItem(pos)
                    break
                }
                pos += 1 + entries.size
            }
        }
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    ModalBottomSheet(
        onDismissRequest = viewModel::toggleSourcesSheet,
        sheetState = sheet,
        containerColor = NovaPalette.surface
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Sources", style = MType.title, modifier = Modifier.weight(1f))
            if (resolving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = NovaPalette.accent)
        }
        if (streams.isEmpty()) {
            EmptyNote(if (resolving) "Searching" else "None found yet")
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                grouped.forEach { (lane, entries) ->
                    item(key = "lane:$lane") {
                        Text(
                            lane.label,
                            style = MType.meta.copy(color = NovaPalette.accent),
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                        )
                    }
                    itemsIndexed(entries, key = { _, e -> e.second.url ?: "s${e.first}" }) { _, entry ->
                        val i = entry.first
                        val stream = entry.second
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.play(i) }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stream.sourceName.ifBlank { stream.name?.lineSequence()?.firstOrNull() ?: "Source ${i + 1}" },
                                style = MType.body,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            stream.sizeBytes.takeIf { it > 0 }?.let { Text(FinderRules.formatSize(it), style = MType.meta) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (i == 0) Badge("Best", accent = true)
                            if (stream.isWebsiteServer) Badge("Server")
                            if (DualAudio.hasEnglishPlusOther(stream)) Badge("Dual")
                            stream.quality.takeIf { it.isNotBlank() }?.let { Badge(it) }
                        }
                    }
                    if (i < streams.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = Color.White.copy(alpha = 0.06f))
                    }
                }
            }
        }
    }
}
```

### `app/src/mobile/java/dev/nova/tv/mobile/MobileDownloads.kt`

```kotlin
package dev.nova.tv.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nova.tv.download.DownloadJob
import dev.nova.tv.download.DownloadStatus
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.theme.NovaPalette

/** Offline downloads: progress, pause/resume, delete. */
@Composable
fun MobileDownloads(state: NovaState, viewModel: NovaViewModel, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Downloads", onBack = onBack)
        if (state.downloads.isEmpty()) {
            EmptyNote("Downloads you start appear here.\nOpen a title and tap Download.")
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.downloads, key = { it.id }) { job -> DownloadRow(job, viewModel) }
                item { Spacer(Modifier.padding(bottom = 24.dp)) }
            }
        }
    }
}

@Composable
private fun DownloadRow(job: DownloadJob, viewModel: NovaViewModel) {
    Column(Modifier.fillMaxWidth().background(NovaPalette.surface, RoundedCornerShape(14.dp)).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(job.title, style = MType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (job.subtitle.isNotBlank()) {
                    Text(job.subtitle, style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(statusLabel(job), style = MType.meta.copy(color = if (job.status == DownloadStatus.FAILED) NovaPalette.accent else NovaPalette.textMuted))
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { job.progress },
            modifier = Modifier.fillMaxWidth().height(4.dp),
            color = NovaPalette.accent,
            trackColor = Color.White.copy(alpha = 0.14f)
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(sizeText(job), style = MType.meta, modifier = Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                when (job.status) {
                    DownloadStatus.RUNNING, DownloadStatus.QUEUED ->
                        TextButton(onClick = { viewModel.pauseDownload(job.id) }) { Text("Pause", style = MType.label) }
                    DownloadStatus.PAUSED, DownloadStatus.FAILED ->
                        TextButton(onClick = { viewModel.resumeDownload(job.id) }) { Text("Resume", style = MType.label) }
                    DownloadStatus.DONE -> Unit
                }
                TextButton(onClick = { viewModel.removeDownload(job.id) }) { Text("Delete", style = MType.label) }
            }
        }
        if (job.status == DownloadStatus.FAILED && job.error.isNotBlank()) {
            Text(job.error, style = MType.meta.copy(color = NovaPalette.accent), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun statusLabel(job: DownloadJob): String = when (job.status) {
    DownloadStatus.QUEUED -> "Queued"
    DownloadStatus.RUNNING -> "${(job.progress * 100).toInt()}%  ·  ${job.connections} connections"
    DownloadStatus.PAUSED -> "Paused"
    DownloadStatus.DONE -> "Downloaded"
    DownloadStatus.FAILED -> "Failed"
}

private fun sizeText(job: DownloadJob): String {
    val done = FinderRules.formatSize(job.bytes).ifBlank { "0 MB" }
    return if (job.totalBytes > 0) "$done / ${FinderRules.formatSize(job.totalBytes)}" else done
}
```

### `app/src/mobile/java/dev/nova/tv/mobile/MobileHome.kt`

```kotlin
package dev.nova.tv.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import coil.compose.AsyncImage
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.ui.components.ShimmerBox
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.Shelf
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.absoluteValue

@Composable
fun MobileHome(state: NovaState, viewModel: NovaViewModel, onDualAudio: () -> Unit) = SpotlightFeed(
    shelves = state.shelves,
    hero = state.hero,
    loading = state.homeLoading,
    error = state.homeError,
    viewModel = viewModel,
    onRefresh = viewModel::refresh,
    onMoreShelves = viewModel::loadMoreShelves,
    topBar = {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = ScreenPadding, end = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("NOVA", style = MType.wordmark)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onDualAudio) { Icon(Icons.Filled.Star, contentDescription = "Dual Audio") }
        }
    }
)

/** Dual Audio: international titles; their sources rank English plus the original first. */
@Composable
fun MobileDualAudio(state: NovaState, viewModel: NovaViewModel, onBack: () -> Unit) = SpotlightFeed(
    shelves = state.dualShelves,
    hero = state.dualShelves.firstOrNull()?.items.orEmpty().filter { !it.background.isNullOrBlank() }.take(6),
    loading = state.dualLoading || (state.dualShelves.isEmpty() && state.homeLoading),
    error = null,
    viewModel = viewModel,
    onRefresh = viewModel::loadDualAudio,
    onMoreShelves = viewModel::loadMoreDualShelves,
    topBar = { ScreenHeader("Dual Audio", onBack = onBack) }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpotlightFeed(
    shelves: List<Shelf>,
    hero: List<MetaPreview>,
    loading: Boolean,
    error: String?,
    viewModel: NovaViewModel,
    onRefresh: () -> Unit,
    onMoreShelves: () -> Unit,
    topBar: @Composable () -> Unit
) {
    val listState = rememberLazyListState()
    LaunchedEffect(shelves.size) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (shelves.isNotEmpty() && last >= listState.layoutInfo.totalItemsCount - 3) onMoreShelves() }
    }
    PullToRefreshBox(
        isRefreshing = loading && shelves.isNotEmpty(),
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            item(key = "hero") {
                if (hero.isNotEmpty()) Spotlight(hero, onOpen = viewModel::openTitle, onPlay = viewModel::openAndPlay)
                else if (loading) ShimmerBox(Modifier.fillMaxWidth().height(heroHeight()), radius = 0.dp)
                else Spacer(Modifier.statusBarsPadding().height(56.dp))
            }
            if (error != null && shelves.isEmpty()) {
                item(key = "error") {
                    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Can't reach the catalogue", style = MType.section)
                        Spacer(Modifier.height(14.dp))
                        Button(onClick = onRefresh) { Text("Try again") }
                    }
                }
            }
            if (loading && shelves.isEmpty()) {
                items(4, key = { "shimmer$it" }) { ShimmerShelf(landscape = it == 0) }
            }
            items(shelves, key = { it.key }) { shelf ->
                if (shelf.items.isNotEmpty() || shelf.loading) {
                    ShelfRow(
                        shelf,
                        onOpen = viewModel::openTitle,
                        onNearEnd = { viewModel.loadMoreInShelf(shelf.key) },
                        onRemove = viewModel::removeFromContinueWatching
                    )
                }
            }
            item(key = "end") { Spacer(Modifier.height(28.dp)) }
        }
        // Over the art, not part of the scroll: the wordmark stays put.
        Box(
            Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(NovaPalette.background.copy(alpha = 0.75f), Color.Transparent)))
        ) { topBar() }
    }
}

@Composable
private fun heroHeight() = (LocalConfiguration.current.screenHeightDp * 0.62f).dp.coerceIn(360.dp, 560.dp)

/** Swipeable spotlight that advances on its own; pages parallax as they move. */
@Composable
private fun Spotlight(items: List<MetaPreview>, onOpen: (MetaPreview) -> Unit, onPlay: (MetaPreview) -> Unit) {
    val pager = rememberPagerState { items.size }
    val reduced = LocalReduceMotion.current
    LaunchedEffect(pager.currentPage, items.size, pager.isScrollInProgress) {
        if (reduced || items.size < 2 || pager.isScrollInProgress) return@LaunchedEffect
        delay(6_500)
        pager.animateScrollToPage((pager.currentPage + 1) % items.size)
    }
    Box(Modifier.fillMaxWidth().height(heroHeight())) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), key = { items[it].id }) { page ->
            val meta = items[page]
            Box(Modifier.fillMaxSize().pressable { onOpen(meta) }) {
                AsyncImage(
                    model = meta.background ?: meta.poster,
                    contentDescription = meta.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            if (!reduced) {
                                // Read the pager inside the layer so a swipe redraws, not recomposes.
                                val offset = pager.currentPage - page + pager.currentPageOffsetFraction
                                translationX = offset * size.width * 0.35f
                                val s = lerp(1.08f, 1f, 1f - offset.absoluteValue.coerceIn(0f, 1f))
                                scaleX = s; scaleY = s
                            }
                        }
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color.Transparent, 1f to NovaPalette.background)
                    )
                )
                Column(
                    Modifier.align(Alignment.BottomStart).padding(horizontal = ScreenPadding, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!meta.logo.isNullOrBlank()) {
                        AsyncImage(
                            model = meta.logo,
                            contentDescription = meta.name,
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.BottomStart,
                            modifier = Modifier.fillMaxWidth(0.66f).height(84.dp)
                        )
                    } else {
                        Text(meta.name, style = MType.hero, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    val info = listOfNotNull(meta.genres.take(2).joinToString("  ·  ").ifBlank { null }, meta.shortInfo.ifBlank { null })
                    if (info.isNotEmpty()) Text(info.joinToString("  ·  "), style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { onPlay(meta) },
                            colors = ButtonDefaults.buttonColors(containerColor = NovaPalette.textPrimary, contentColor = NovaPalette.background)
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Play", style = MType.body.copy(color = NovaPalette.background))
                        }
                        FilledTonalButton(onClick = { onOpen(meta) }) {
                            Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Details", style = MType.body)
                        }
                    }
                }
            }
        }
        if (items.size > 1) {
            Row(
                Modifier.align(Alignment.BottomEnd).padding(end = ScreenPadding, bottom = 30.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                repeat(items.size) { i ->
                    val selected = i == pager.currentPage
                    Box(
                        Modifier
                            .height(5.dp)
                            .width(if (selected) 16.dp else 5.dp)
                            .background(if (selected) NovaPalette.textPrimary else NovaPalette.textMuted.copy(alpha = 0.5f), RoundedCornerShape(50))
                    )
                }
            }
        }
    }
}
```

### `app/src/mobile/java/dev/nova/tv/mobile/MobilePlayer.kt`

```kotlin
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.nova.tv.mobile

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import dev.nova.tv.player.NovaPlayer
import dev.nova.tv.player.SkipSeconds
import dev.nova.tv.player.formatPlaybackRate
import dev.nova.tv.player.nextPlaybackRate
import dev.nova.tv.player.SubtitleStyle
import dev.nova.tv.player.applySubtitleStyle
import dev.nova.tv.player.preload.PreloadMode
import dev.nova.tv.ui.player.BufferingOverlay
import dev.nova.tv.ui.player.PanelOption
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.PlayerPanel
import dev.nova.tv.ui.screens.UpNext
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette
import kotlinx.coroutines.delay

private const val DOUBLE_TAP_MS = 10_000L

/**
 * The touch chrome over the one shared player (the same NovaPlayer, failover
 * queue, preloader and DNS the TV build uses).
 *
 *  - Tap shows or hides the controls; double-tap the left or right third to
 *    skip 10 s; drag up/down on the left for brightness, on the right for
 *    volume.
 *  - Landscape and full screen while playing; both are handed back on exit.
 *  - Leaving the app floats the video in picture-in-picture.
 */
@Composable
fun MobilePlayerSurface(player: NovaPlayer, title: String, viewModel: NovaViewModel) {
    val engine by player.engineState.collectAsStateWithLifecycle()
    val session by player.session.collectAsStateWithLifecycle()
    val chrome by viewModel.chromeState.collectAsStateWithLifecycle()
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val buffering by player.buffering.collectAsStateWithLifecycle()
    val pip = LocalPip.current
    val panel = ui.playerPanel
    val failure = session.failure

    FullscreenLandscape()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    DisposableEffect(Unit) {
        MobilePlayback.active = true
        onDispose { MobilePlayback.active = false }
    }

    LaunchedEffect(engine.isPlaying, engine.isBuffering, session.ended, failure) {
        viewModel.chrome.update {
            it.copy(playing = engine.isPlaying, buffering = engine.isBuffering, ended = session.ended, error = failure?.message)
        }
    }

    val showChrome = chrome.chromeVisible && failure == null && panel == null && ui.upNext == null && !pip.active
    val chromeShown by rememberUpdatedState(showChrome)

    var seekFlash by remember { mutableStateOf<SeekFlash?>(null) }
    var level by remember { mutableStateOf<Level?>(null) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val exo = player.player
        var playerView by remember { mutableStateOf<PlayerView?>(null) }
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    keepScreenOn = true
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    this.player = exo
                }.also { playerView = it }
            },
            modifier = Modifier.fillMaxSize()
        )
        LaunchedEffect(playerView, ui.subtitleStyle) {
            playerView?.applySubtitleStyle(ui.subtitleStyle)
        }

        if (!pip.active) {
            GestureLayer(
                onTap = { if (chromeShown) viewModel.chrome.hideNow() else viewModel.chrome.onUserActive() },
                onDoubleTap = { side ->
                    when (side) {
                        Side.LEFT -> { player.seekBy(-DOUBLE_TAP_MS); seekFlash = SeekFlash(Side.LEFT, System.nanoTime()) }
                        Side.RIGHT -> { player.seekBy(DOUBLE_TAP_MS); seekFlash = SeekFlash(Side.RIGHT, System.nanoTime()) }
                        Side.CENTER -> player.togglePlay()
                    }
                },
                onLevel = { level = it }
            )
        }

        // Buffering is shown once, in the middle, with its percentage, and
        // only while playback is actually waiting (never over a paused film).
        if (!showChrome && failure == null && !pip.active && engine.isBuffering) {
            buffering?.let { status ->
                BufferingOverlay(status, Modifier.align(Alignment.Center), ringSize = 88.dp)
            }
        }

        seekFlash?.let { flash ->
            LaunchedEffect(flash.at) { delay(650); seekFlash = null }
            Text(
                if (flash.side == Side.LEFT) "−10s" else "+10s",
                style = MType.section,
                modifier = Modifier
                    .align(if (flash.side == Side.LEFT) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 56.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(50))
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            )
        }

        level?.let { l ->
            LevelPill(l, Modifier.align(Alignment.TopCenter).padding(top = 40.dp))
        }

        if (!pip.active) {
            session.notice?.let { notice ->
                Text(
                    notice,
                    style = MType.meta.copy(color = NovaPalette.textPrimary),
                    maxLines = 2,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .safeDrawingPadding()
                        .padding(top = 12.dp)
                        .background(NovaPalette.surface.copy(alpha = 0.92f), RoundedCornerShape(50))
                        .padding(horizontal = 18.dp, vertical = 8.dp)
                )
            }
        }

        if (session.stallPrompt && failure == null && panel == null && !pip.active) {
            // Keep-or-change (mobile twin of the TV card): Keep locks this
            // source for the title; the countdown switches at the same spot.
            var left by remember { mutableIntStateOf(STALL_PROMPT_SECONDS) }
            LaunchedEffect(session.stallPrompt) {
                left = STALL_PROMPT_SECONDS
                while (left > 0) {
                    delay(1_000)
                    left--
                }
                player.changeSourceAfterStall()
            }
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .background(NovaPalette.surface.copy(alpha = 0.97f), RoundedCornerShape(18.dp))
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Still buffering", style = MType.title)
                Text("Keep this source, or switch? Switching resumes at the same spot.", style = MType.meta)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { player.keepCurrentSource() }) { Text("Keep source") }
                    FilledTonalButton(onClick = { player.changeSourceAfterStall() }) { Text("Change source") }
                    Text("$left", style = MType.meta)
                }
            }
        }

        AnimatedVisibility(visible = showChrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Controls(player, title, viewModel, onPip = { pip.enter() })
        }

        failure?.let { problem ->
            if (!pip.active) {
                Column(
                    Modifier.fillMaxSize().background(NovaPalette.background.copy(alpha = 0.92f)).padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("This one won't play right now", style = MType.title)
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (problem.retryable) {
                            Button(onClick = player::retry) { Text("Try again") }
                        }
                        FilledTonalButton(onClick = { viewModel.openPlayerPanel(PlayerPanel.SOURCES) }) { Text("Other sources") }
                        FilledTonalButton(onClick = viewModel::stopPlayback) { Text("Close") }
                    }
                }
            }
        }

        if (!pip.active) {
            ui.upNext?.let { next -> UpNextCard(next, viewModel, Modifier.align(Alignment.BottomEnd)) }
        }

        AnimatedVisibility(
            visible = panel != null && !pip.active,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = viewModel::closePlayerPanel)
            )
        }
        AnimatedVisibility(
            visible = panel != null && !pip.active,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            var last by remember { mutableStateOf(PlayerPanel.SOURCES) }
            if (panel != null) last = panel
            Panel(last, player, viewModel, ui.subtitleStyle)
        }
    }
}

/** Landscape, edge to edge, bars hidden; everything handed back on exit. */
@Composable
private fun FullscreenLandscape() {
    val activity = LocalContext.current as? Activity ?: return
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = activity.window
        val before = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = before
            // Brightness set by the swipe gesture belongs to playback only.
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
    }
}

private enum class Side { LEFT, CENTER, RIGHT }
private data class SeekFlash(val side: Side, val at: Long)
private data class Level(val brightness: Boolean, val value: Float)

@Composable
private fun GestureLayer(onTap: () -> Unit, onDoubleTap: (Side) -> Unit, onLevel: (Level?) -> Unit) {
    val context = LocalContext.current
    val activity = context as? Activity
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val tap by rememberUpdatedState(onTap)
    val double by rememberUpdatedState(onDoubleTap)
    val report by rememberUpdatedState(onLevel)
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { tap() },
                    onDoubleTap = { o ->
                        val third = size.width / 3f
                        double(if (o.x < third) Side.LEFT else if (o.x > third * 2) Side.RIGHT else Side.CENTER)
                    }
                )
            }
            .pointerInput(Unit) {
                var brightness = true
                var value = 0f
                val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                detectVerticalDragGestures(
                    onDragStart = { start ->
                        brightness = start.x < size.width / 2f
                        value = if (brightness) {
                            activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0f } ?: 0.5f
                        } else {
                            audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume
                        }
                        report(Level(brightness, value))
                    },
                    onDragEnd = { report(null) },
                    onDragCancel = { report(null) },
                    onVerticalDrag = { change, dy ->
                        change.consume()
                        value = (value - dy / (size.height * 0.8f)).coerceIn(0f, 1f)
                        if (brightness) {
                            activity?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = value.coerceAtLeast(0.02f) } }
                        } else {
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (value * maxVolume).toInt(), 0)
                        }
                        report(Level(brightness, value))
                    }
                )
            }
    )
}

@Composable
private fun LevelPill(level: Level, modifier: Modifier) {
    Row(
        modifier
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(50))
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(if (level.brightness) "Brightness" else "Volume", style = MType.label)
        Spacer(Modifier.width(12.dp))
        LinearProgressIndicator(
            progress = { level.value },
            modifier = Modifier.width(120.dp).height(4.dp),
            color = NovaPalette.textPrimary,
            trackColor = Color.White.copy(alpha = 0.25f),
            drawStopIndicator = {}
        )
    }
}

@Composable
private fun Controls(player: NovaPlayer, title: String, viewModel: NovaViewModel, onPip: () -> Unit) {
    val engine by player.engineState.collectAsStateWithLifecycle()
    val session by player.session.collectAsStateWithLifecycle()
    val preload by player.preloadStatus.collectAsStateWithLifecycle()
    val buffering by player.buffering.collectAsStateWithLifecycle()
    val upNext = remember(title) { viewModel.nextEpisode() }

    Box(Modifier.fillMaxSize()) {
        // Scrims top and bottom so white text reads over any frame.
        Box(Modifier.fillMaxWidth().height(120.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent))))
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(170.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
        )

        Row(
            Modifier.fillMaxWidth().safeDrawingPadding().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = viewModel::stopPlayback) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close") }
            Column(Modifier.weight(1f)) {
                Text(title, style = MType.section, maxLines = 1, overflow = TextOverflow.Ellipsis)
                session.current?.label?.let {
                    Text(
                        if (session.sources.size > 1) "$it · ${session.index + 1}/${session.sources.size}" else it,
                        style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            TextButtonPill("PiP", onClick = onPip)
        }

        Row(
            Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(44.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SkipButton(back = true) { player.seekBy(-SkipSeconds.TAP); viewModel.chrome.onUserActive() }
            Box(
                Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.35f))
                    .clickable { player.togglePlay(); viewModel.chrome.onUserActive() },
                contentAlignment = Alignment.Center
            ) {
                when {
                    engine.isBuffering -> Text("${buffering?.percent ?: 0}%", style = MType.section)
                    engine.isPlaying -> Icon(PauseIcon, contentDescription = "Pause", modifier = Modifier.size(40.dp))
                    else -> Icon(Icons.Filled.PlayArrow, contentDescription = "Play", modifier = Modifier.size(44.dp))
                }
            }
            SkipButton(back = false) { player.seekBy(SkipSeconds.TAP); viewModel.chrome.onUserActive() }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            SeekBar(
                position = engine.currentPositionMs,
                duration = engine.durationMs,
                buffered = engine.bufferedPositionMs,
                preloadedAhead = if (preload.active) preload.aheadMs else 0L,
                onScrub = { viewModel.chrome.onUserActive() },
                onSeek = { player.engine.seekTo(it) }
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "${dev.nova.tv.ui.player.formatTime(engine.currentPositionMs)} / ${if (engine.durationMs > 0) dev.nova.tv.ui.player.formatTime(engine.durationMs) else "--:--"}",
                    style = MType.label,
                    modifier = Modifier.padding(end = 8.dp)
                )
                // FastStream-style anti-buffering: Off → Preload → Multi preload.
                TextButtonPill(
                    if (preload.unavailable) "No preload" else preload.mode.label,
                    active = preload.mode != PreloadMode.OFF && !preload.unavailable
                ) {
                    val next = player.preloadMode().next()
                    player.setPreload(next)
                    viewModel.setPreload(next)
                    viewModel.chrome.onUserActive()
                }
                if (session.sources.size > 1) TextButtonPill("Sources  ${session.sources.size}") { viewModel.openPlayerPanel(PlayerPanel.SOURCES) }
                TextButtonPill("Quality") { viewModel.openPlayerPanel(PlayerPanel.QUALITY) }
                TextButtonPill("Audio") { viewModel.openPlayerPanel(PlayerPanel.AUDIO) }
                TextButtonPill("Subtitles") { viewModel.openPlayerPanel(PlayerPanel.SUBTITLES) }
                // Speed reads the live engine rate and persists it, so the TV
                // surface and the next title start at the same speed.
                TextButtonPill(
                    if (engine.playbackSpeed == 1f) "Speed" else formatPlaybackRate(engine.playbackSpeed),
                    active = engine.playbackSpeed != 1f
                ) {
                    val next = nextPlaybackRate(engine.playbackSpeed)
                    player.setRate(next)
                    viewModel.setPlaybackRate(next)
                    viewModel.chrome.onUserActive()
                }
                if (upNext != null) TextButtonPill("Next episode", onClick = viewModel::playNext)
            }
        }
    }
}

@Composable
private fun TextButtonPill(label: String, active: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        style = MType.label.copy(color = if (active) Color.White else NovaPalette.textPrimary),
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) NovaPalette.accent else Color.White.copy(alpha = 0.14f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp)
    )
}

@Composable
private fun SkipButton(back: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(52.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Filled.Refresh,
            contentDescription = if (back) "Back 10 seconds" else "Forward 10 seconds",
            modifier = Modifier.size(40.dp).graphicsLayer { if (back) scaleX = -1f }
        )
        Text("${SkipSeconds.TAP / 1000}", style = MType.label)
    }
}

/**
 * Seek bar that shows what is safe to watch: the player's own buffer and,
 * when preload is on, how far ahead the preloader has stored the file.
 */
@Composable
private fun SeekBar(
    position: Long,
    duration: Long,
    buffered: Long,
    preloadedAhead: Long,
    onScrub: () -> Unit,
    onSeek: (Long) -> Unit
) {
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val scrub by rememberUpdatedState(onScrub)
    val seek by rememberUpdatedState(onSeek)
    val total by rememberUpdatedState(duration)
    fun frac(ms: Long) = if (duration <= 0) 0f else (ms.toFloat() / duration).coerceIn(0f, 1f)
    val played = if (dragging) dragFraction else frac(position)

    BoxWithConstraints(Modifier.fillMaxWidth().height(30.dp)) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { o ->
                        if (total > 0) seek(((o.x / widthPx).coerceIn(0f, 1f) * total).toLong())
                        scrub()
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { o -> dragging = true; dragFraction = (o.x / widthPx).coerceIn(0f, 1f); scrub() },
                        onDragEnd = {
                            if (total > 0) seek((dragFraction * total).toLong())
                            dragging = false
                        },
                        onDragCancel = { dragging = false },
                        onHorizontalDrag = { change, dx ->
                            change.consume()
                            dragFraction = (dragFraction + dx / widthPx).coerceIn(0f, 1f)
                            scrub()
                        }
                    )
                }
        ) {
            val h = if (dragging) 6.dp.toPx() else 4.dp.toPx()
            val y = size.height / 2f - h / 2f
            val r = CornerRadius(h / 2f)
            drawRoundRect(Color.White.copy(alpha = 0.22f), Offset(0f, y), Size(size.width, h), r)
            val ahead = frac(maxOf(buffered, position + preloadedAhead))
            if (ahead > 0f) drawRoundRect(Color.White.copy(alpha = 0.42f), Offset(0f, y), Size(size.width * ahead, h), r)
            drawRoundRect(NovaPalette.accent, Offset(0f, y), Size(size.width * played, h), r)
            drawCircle(NovaPalette.accent, radius = if (dragging) 9.dp.toPx() else 6.dp.toPx(), center = Offset(size.width * played, size.height / 2f))
        }
        if (dragging && duration > 0) {
            Text(
                dev.nova.tv.ui.player.formatTime((dragFraction * duration).toLong()),
                style = MType.label,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = ((maxWidth - 56.dp) * dragFraction).coerceAtLeast(0.dp))
                    .graphicsLayer { translationY = -36.dp.toPx() }
                    .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
    }
}

@Composable
private fun Panel(
    panel: PlayerPanel,
    player: NovaPlayer,
    viewModel: NovaViewModel,
    subtitleStyle: SubtitleStyle
) {
    val engine by player.engineState.collectAsStateWithLifecycle()
    val session by player.session.collectAsStateWithLifecycle()
    val options: List<PanelOption> = when (panel) {
        PlayerPanel.SOURCES -> session.sources.mapIndexed { i, stream ->
            val tried = i in session.tried && i != session.index
            PanelOption(
                stream.label,
                listOfNotNull(
                    if (i == session.index) "Playing" else if (tried) "Failed" else null,
                    "Server".takeIf { stream.isWebsiteServer }
                ).joinToString(" · ").ifBlank { null },
                i == session.index
            ) {
                player.selectSource(i)
                viewModel.closePlayerPanel()
            }
        }
        PlayerPanel.QUALITY -> listOf(
            PanelOption("Auto", null, engine.selectedVideoIndex < 0) {
                player.engine.selectVideoTrack(-1)
                viewModel.closePlayerPanel()
            }
        ) + engine.videoTracks.map { track ->
            PanelOption(track.displayLabel(), null, track.index == engine.selectedVideoIndex) {
                player.engine.selectVideoTrack(track.index)
                viewModel.closePlayerPanel()
            }
        }
        PlayerPanel.AUDIO -> engine.audioTracks.map { track ->
            val detail = listOfNotNull(
                track.language?.uppercase(),
                track.channelCount.takeIf { it > 0 }?.let { "${it}ch" }
            ).joinToString("  ·  ").ifBlank { null }
            PanelOption(track.displayLabel(), detail, track.index == engine.selectedAudioIndex) {
                player.engine.selectAudioTrack(track.index)
                viewModel.closePlayerPanel()
            }
        }
        PlayerPanel.SUBTITLES -> listOf(
            PanelOption("Off", null, engine.selectedSubtitleTrack == null) {
                player.engine.selectSubtitleTrack(null)
                viewModel.closePlayerPanel()
            }
        ) + listOf(
            // Style rows stay open so the change is visible over the picture.
            PanelOption("Caption font", subtitleStyle.font.label, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextFont())
            },
            PanelOption("Text colour", subtitleStyle.textColor.label, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextTextColor())
            },
            PanelOption("Border", subtitleStyle.border.label, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextBorder())
            },
            PanelOption("Caption size", subtitleStyle.sizeLabel, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextSize())
            },
            PanelOption("Caption box", subtitleStyle.backgroundLabel, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextBackground())
            },
            PanelOption("Caption height", subtitleStyle.bottomLabel, false) {
                viewModel.setSubtitleStyle(subtitleStyle.nextBottom())
            }
        ) + engine.subtitleTracks.map { track ->
            PanelOption(track.displayLabel(), null, track.id == engine.selectedSubtitleTrack?.id) {
                player.engine.selectSubtitleTrack(track)
                viewModel.closePlayerPanel()
            }
        }
    }
    Column(
        Modifier
            .width(340.dp)
            .fillMaxHeight()
            .background(NovaPalette.surface.copy(alpha = 0.98f))
            .safeDrawingPadding()
            .padding(vertical = 12.dp)
    ) {
        Text(panel.label, style = MType.title, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        if (options.isEmpty()) {
            Text(if (panel == PlayerPanel.AUDIO) "One audio track" else "None available", style = MType.meta, modifier = Modifier.padding(20.dp))
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
                itemsIndexed(options) { _, option ->
                    Row(
                        Modifier.fillMaxWidth().clickable(onClick = option.onPick).padding(horizontal = 20.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            option.label,
                            style = MType.body.copy(color = if (option.selected) NovaPalette.accent else NovaPalette.textPrimary),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        option.detail?.let { Text(it, style = MType.meta, modifier = Modifier.padding(start = 8.dp)) }
                        if (option.selected) {
                            Icon(Icons.Filled.Check, contentDescription = null, tint = NovaPalette.accent, modifier = Modifier.padding(start = 8.dp).size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

/** Up next with a countdown; Cancel stays on the finished episode. */
@Composable
private fun UpNextCard(next: UpNext, viewModel: NovaViewModel, modifier: Modifier) {
    var left by remember(next) { mutableIntStateOf(UP_NEXT_SECONDS) }
    val reduced = LocalReduceMotion.current
    LaunchedEffect(next) {
        while (left > 0) {
            delay(1_000)
            left--
        }
        viewModel.playNext()
    }
    Column(
        modifier
            .safeDrawingPadding()
            .padding(16.dp)
            .width(300.dp)
            .background(NovaPalette.surface.copy(alpha = 0.97f), RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!next.thumbnail.isNullOrBlank()) {
            AsyncImage(
                model = next.thumbnail,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp))
            )
        }
        Text(next.label, style = MType.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!reduced) {
            LinearProgressIndicator(
                progress = { 1f - left / UP_NEXT_SECONDS.toFloat() },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = NovaPalette.accent,
                trackColor = Color.White.copy(alpha = 0.15f),
                drawStopIndicator = {}
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = viewModel::playNext,
                colors = ButtonDefaults.buttonColors(containerColor = NovaPalette.textPrimary, contentColor = NovaPalette.background)
            ) { Text("Play in $left", style = MType.label.copy(color = NovaPalette.background)) }
            FilledTonalButton(onClick = viewModel::cancelUpNext) { Text("Cancel", style = MType.label) }
        }
    }
}

private const val UP_NEXT_SECONDS = 8
private const val STALL_PROMPT_SECONDS = 6

/** Material "pause" (two bars). material-icons-core does not ship it. */
private val PauseIcon: ImageVector by lazy {
    ImageVector.Builder("Pause", 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes("M6,19h4V5H6v14zM14,5v14h4V5h-4z"), fill = SolidColor(Color.White))
        .build()
}
```

### `app/src/mobile/java/dev/nova/tv/mobile/MobileSources.kt`

```kotlin
package dev.nova.tv.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nova.tv.BuildConfig
import dev.nova.tv.finder.FinderKind
import dev.nova.tv.ui.screens.NovaState
import dev.nova.tv.ui.screens.NovaViewModel
import dev.nova.tv.ui.screens.Route
import dev.nova.tv.ui.theme.NovaPalette

/** The More tab: the pages that do not need a tab of their own. */
@Composable
fun MoreScreen(onOpen: (Route) -> Unit, onDownloads: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = 12.dp)) {
        Text("NOVA", style = MType.wordmark, modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 12.dp))
        MoreRow("Downloads", Icons.Filled.KeyboardArrowDown, onDownloads)
        MoreRow("My List", Icons.Filled.Favorite) { onOpen(Route.MY_LIST) }
        MoreRow("Dual Audio", Icons.Filled.Star) { onOpen(Route.DUAL_AUDIO) }
        MoreRow("Sources", Icons.Filled.Search) { onOpen(Route.SOURCES) }
        MoreRow("Settings", Icons.Filled.Settings) { onOpen(Route.SETTINGS) }
    }
}

@Composable
private fun MoreRow(label: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = ScreenPadding, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = NovaPalette.textMuted, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, style = MType.body, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = NovaPalette.textMuted)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MobileSources(state: NovaState, viewModel: NovaViewModel, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Sources", onBack = onBack)
        LazyColumn(contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Section("Finders") }
            items(FinderKind.entries, key = { it.name }) { kind ->
                val running = kind in state.finderRunning
                val found = state.finderReports[kind]?.candidates?.size
                SettingRow(kind.label, onClick = { viewModel.toggleFinder(kind) }) {
                    when {
                        running -> Text("Searching", style = MType.meta.copy(color = NovaPalette.accent))
                        found != null -> Text("$found found", style = MType.meta)
                    }
                    Spacer(Modifier.width(10.dp))
                    NovaSwitch(kind in state.finders) { viewModel.toggleFinder(kind) }
                }
            }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FinderKind.entries.filter { it in state.finders }.forEach { kind ->
                        FilledTonalButton(onClick = { viewModel.runFinder(kind) }) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Run ${kind.label.substringBefore(' ')}", style = MType.label)
                        }
                    }
                }
            }

            item { Section("Servers") }
            item {
                // Only servers that have answered for a title are listed; the
                // 3000-slot pool is an internal queue, not a user-facing count.
                SettingRow("Working servers", onClick = viewModel::fillServers) {
                    if (state.poolBusy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = NovaPalette.accent)
                    else Text("${state.workingServers.size}", style = MType.meta)
                }
            }
            item {
                // The finders share this pool; whatever is switched on keeps
                // filling it until every slot is used.
                SettingRow("Server slots", onClick = null) {
                    Text("${state.pool.size} / ${state.pool.capacity}", style = MType.meta)
                }
            }
            items(state.workingServers.take(8), key = { "srv:" + it }) { name ->
                SettingRow(name, onClick = null) { Text("Working", style = MType.meta.copy(color = NovaPalette.accent)) }
            }
            if (state.workingServers.isEmpty()) {
                item {
                    Text(
                        "No server has answered yet. Fill or scramble to find new ones.",
                        style = MType.meta,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = viewModel::fillServers, enabled = !state.poolBusy) { Text("Fill", style = MType.label) }
                    FilledTonalButton(onClick = viewModel::scrambleServers, enabled = !state.poolBusy) { Text("Scramble", style = MType.label) }
                    if (state.pool.canRevert) {
                        FilledTonalButton(onClick = viewModel::revertServers, enabled = !state.poolBusy) { Text("Revert", style = MType.label) }
                    }
                }
            }

            item { Section("Websites") }
            item {
                Button(onClick = viewModel::startAddWebsite) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add website", style = MType.label)
                }
            }
            items(state.websites, key = { "w:" + it.url }) { site ->
                ItemRow(site.name, site.url) { viewModel.removeWebsite(site.url) }
            }

            item { Section("Paste a link") }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = viewModel::startPaste) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Paste a link", style = MType.label)
                    }
                    Text(
                        "Paste a watch or embed link and Nova extracts its servers.",
                        style = MType.meta,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }

            item { Section("Installed") }
            items(state.addons, key = { "a:" + it.baseUrl }) { addon ->
                if (addon.isBuiltIn) {
                    SettingRow(addon.name, onClick = null) { Text("Built in", style = MType.meta) }
                } else {
                    ItemRow(addon.name, addon.baseUrl) { viewModel.removeAddon(addon.baseUrl) }
                }
            }
            item { Spacer(Modifier.padding(bottom = 24.dp)) }
        }
    }

    if (state.addingWebsite) {
        AlertDialog(
            onDismissRequest = viewModel::cancelAddWebsite,
            title = { Text("Add website", style = MType.title) },
            text = {
                OutlinedTextField(
                    value = state.websiteDraft,
                    onValueChange = viewModel::setWebsiteDraft,
                    singleLine = true,
                    placeholder = { Text("example.com") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::saveWebsite, enabled = state.websiteDraft.isNotBlank()) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelAddWebsite) { Text("Cancel") } },
            containerColor = NovaPalette.surface
        )
    }

    if (state.showPaste) {
        AlertDialog(
            onDismissRequest = viewModel::cancelPaste,
            title = { Text("Paste a link", style = MType.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.pasteDraft,
                        onValueChange = viewModel::setPasteDraft,
                        singleLine = true,
                        placeholder = { Text("https://… watch or embed page") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth()
                    )
                    when {
                        state.pasting -> Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = NovaPalette.accent)
                            Text("Extracting servers…", style = MType.meta)
                        }
                        state.pasteError != null -> Text(state.pasteError, style = MType.meta)
                        state.pastedResults.isNotEmpty() -> {
                            Text("${state.pastedResults.size} server(s) found — tap to play", style = MType.meta)
                            LazyColumn(
                                Modifier.height(260.dp).fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(state.pastedResults.size) { index ->
                                    val media = state.pastedResults[index]
                                    SettingRow(
                                        runCatching { java.net.URL(media.url).host }.getOrDefault("").ifBlank { "server" },
                                        onClick = { viewModel.playPasted(index) }
                                    ) {
                                        Text("Play", style = MType.meta.copy(color = NovaPalette.accent))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = viewModel::submitPaste,
                    enabled = state.pasteDraft.isNotBlank() && !state.pasting
                ) { Text("Find servers") }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelPaste) { Text("Close") } },
            containerColor = NovaPalette.surface
        )
    }
}

@Composable
fun MobileSettings(state: NovaState, viewModel: NovaViewModel, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Settings", onBack = onBack)
        Column(Modifier.padding(horizontal = ScreenPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingRow("Autoplay next episode", onClick = viewModel::toggleAutoplay) { NovaSwitch(state.autoplayNext) { viewModel.toggleAutoplay() } }
            SettingRow("Reduce motion", onClick = { viewModel.setReduceMotion(!state.reduceMotion) }) {
                NovaSwitch(state.reduceMotion) { viewModel.setReduceMotion(it) }
            }
            SettingRow("Video quality", onClick = viewModel::cycleQuality) { Text(if (state.preferredQuality == "auto") "Best available" else state.preferredQuality, style = MType.meta) }
            SettingRow("Quality ceiling", onClick = viewModel::cycleQualityCeiling) { Text(state.qualityCeiling, style = MType.meta) }
            SettingRow("Anti-buffering", onClick = viewModel::cyclePreload) { Text(state.preload.label, style = MType.meta) }
            SettingRow("DNS", onClick = viewModel::cycleDns) { Text(state.dns.label, style = MType.meta) }
            SettingRow("Prefer English audio", onClick = viewModel::togglePreferEnglishAudio) {
                NovaSwitch(state.preferEnglishAudio) { viewModel.togglePreferEnglishAudio() }
            }
            SettingRow("Clear watch history", onClick = viewModel::clearHistory) {}
            SettingRow("Reload catalogue", onClick = viewModel::refresh) { Text("Nova ${BuildConfig.VERSION_NAME}", style = MType.meta) }
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(text, style = MType.section, modifier = Modifier.padding(top = 18.dp, bottom = 2.dp))
}

@Composable
private fun SettingRow(label: String, onClick: (() -> Unit)?, trailing: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(NovaPalette.surface, RoundedCornerShape(14.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MType.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) { trailing() }
    }
}

@Composable
private fun ItemRow(title: String, subtitle: String, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(NovaPalette.surface, RoundedCornerShape(14.dp)).padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Delete, contentDescription = "Remove $title", tint = NovaPalette.textMuted) }
    }
}

@Composable
private fun NovaSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        colors = SwitchDefaults.colors(checkedTrackColor = NovaPalette.accent, checkedThumbColor = NovaPalette.textPrimary)
    )
}
```

### `app/src/mobile/java/dev/nova/tv/mobile/MobileTheme.kt`

```kotlin
package dev.nova.tv.mobile

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.nova.tv.ui.theme.LocalReduceMotion
import dev.nova.tv.ui.theme.NovaPalette

/**
 * Same palette as the TV build, phone-sized type. The TV scale starts at
 * 18 sp for a sofa three metres away; a phone is read at arm's length.
 */
object MType {
    val hero = TextStyle(fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, color = NovaPalette.textPrimary, letterSpacing = (-0.3).sp)
    val title = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = NovaPalette.textPrimary)
    val section = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = NovaPalette.textPrimary)
    val body = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, color = NovaPalette.textPrimary)
    val meta = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, color = NovaPalette.textMuted)
    val label = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, color = NovaPalette.textPrimary)
    val wordmark = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp, color = NovaPalette.accent)
}

private val Scheme = darkColorScheme(
    primary = NovaPalette.accent,
    onPrimary = Color.White,
    primaryContainer = NovaPalette.accent.copy(alpha = 0.24f),
    onPrimaryContainer = NovaPalette.textPrimary,
    secondaryContainer = NovaPalette.accent.copy(alpha = 0.22f),
    onSecondaryContainer = NovaPalette.textPrimary,
    background = NovaPalette.background,
    onBackground = NovaPalette.textPrimary,
    surface = NovaPalette.background,
    onSurface = NovaPalette.textPrimary,
    surfaceVariant = NovaPalette.surfaceHigh,
    onSurfaceVariant = NovaPalette.textMuted,
    surfaceContainerLowest = NovaPalette.background,
    surfaceContainerLow = NovaPalette.surface,
    surfaceContainer = NovaPalette.surface,
    surfaceContainerHigh = NovaPalette.surfaceHigh,
    surfaceContainerHighest = NovaPalette.surfaceHigh,
    outline = NovaPalette.textMuted.copy(alpha = 0.4f),
    outlineVariant = Color.White.copy(alpha = 0.08f),
    error = NovaPalette.danger
)

@Composable
fun MobileTheme(reduceMotion: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme) {
        CompositionLocalProvider(LocalReduceMotion provides reduceMotion, content = content)
    }
}
```

### `app/src/mobile/AndroidManifest.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <!-- Phones, tablets and Chromebooks. Touch is used when present, never required. -->
    <uses-feature
        android:name="android.hardware.touchscreen"
        android:required="false" />

    <application>
        <!--
          Rotation is handled in Compose (configChanges), so turning the phone
          never restarts playback. The player asks for landscape itself and
          gives the orientation back when it closes. PiP lets a film keep
          playing over other apps.
        -->
        <activity
            android:name=".mobile.MobileActivity"
            android:exported="true"
            android:configChanges="keyboard|keyboardHidden|navigation|orientation|screenSize|screenLayout|smallestScreenSize|uiMode|density"
            android:launchMode="singleTask"
            android:resizeableActivity="true"
            android:supportsPictureInPicture="true"
            android:windowSoftInputMode="adjustResize"
            android:theme="@style/Theme.Nova">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
```

### `app/src/mobile/res/values/strings.xml`

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">Nova</string>
</resources>
```

## 4 · Gradle build files

### `build.gradle.kts`

```kotlin
// Root build file, shaped after Drjacky/MVVMTemplate (MIT).
// Every plugin a module uses is declared here with `apply false`, then applied
// in the module. Upstream also declares ksp, hilt and three analysis plugins;
// nova-tv imports none of them, so none are carried over.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
```

### `settings.gradle.kts`

```kotlin
// Build topology adapted from Drjacky/MVVMTemplate (MIT), whose Android CI passes
// on every run. Upstream splits into :app + six :core modules driven by a
// build-logic convention plugin; nova-tv is deliberately one module, so the
// convention plugin is dropped and its effect is expressed directly here.
pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "NovaTV"

include(":app")
```

### `app/build.gradle.kts`

```kotlin
// Module build file: structure after Drjacky/MVVMTemplate (MIT), dependencies
// chosen from nova-tv's own imports rather than copied wholesale.
//
// The rule applied here: every dependency below is there because some .kt file
// under src/ imports it. Anything nova-tv does not import is absent, which is
// how a build file stays honest instead of accumulating cargo.
import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.nova.tv"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "dev.nova.tv"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    /**
     * Signing.
     *
     * An unsigned release APK cannot be installed, so a build that produces one
     * is not finished. A keystore is never committed -- a private key in a public
     * repository is a permanent leak, and replacing it forces every install to be
     * uninstalled first -- so the key is supplied by the environment, or derived
     * on first use.
     *
     * This is a reproducible development key, not a publishable one. It has a
     * well-known password by design, which is exactly why
     * `docs/BUILD-STATUS.md` lists "replace this before publishing" as an
     * outstanding item.
     *
     * Generating it lazily matters: a signing config is evaluated at
     * *configuration* time, so generating eagerly would create a keystore on
     * every Gradle sync and on every IDE import, for builds that never sign
     * anything.
     */
    val keystoreDir = layout.projectDirectory.dir("../keystore").asFile
    val keystoreFile = File(keystoreDir, "nova-release.jks")
    val keystoreProps = Properties().apply {
        val f = File(keystoreDir, "keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    val storePass = System.getenv("NOVA_KEYSTORE_PASSWORD")
        ?: keystoreProps.getProperty("storePassword")
        ?: "nova-development-key"
    val keyAlias = System.getenv("NOVA_KEY_ALIAS")
        ?: keystoreProps.getProperty("keyAlias")
        ?: "nova"

    signingConfigs {
        create("release") {
            storeFile = keystoreFile
            storePassword = storePass
            this.keyAlias = keyAlias
            keyPassword = storePass
        }
    }

    /**
     * Generate the development key before the artefact that needs it.
     *
     * `doFirst` was the wrong hook: AGP validates and consumes the signing
     * config during task execution setup, so a key created inside `doFirst` on
     * `assembleRelease` can arrive after the packaging step has already decided
     * the file is missing.
     *
     * This task is a hard dependency of packaging instead, and it is a no-op
     * when the key already exists.
     */
    val ensureKeystore = tasks.register("ensureNovaKeystore") {
        description = "Create the reproducible development release keystore if absent."
        onlyIf { !keystoreFile.exists() }
        doLast {
            keystoreDir.mkdirs()
            val keytool = File(System.getProperty("java.home"), "bin/keytool")
            check(keytool.exists()) { "keytool not found at $keytool" }
            providers.exec {
                commandLine(
                    keytool.absolutePath, "-genkeypair",
                    "-keystore", keystoreFile.absolutePath,
                    "-storepass", storePass,
                    "-keypass", storePass,
                    "-alias", keyAlias,
                    "-keyalg", "RSA", "-keysize", "2048",
                    "-validity", "10000",
                    "-dname", "CN=Nova TV, OU=Development, O=nova-tv, C=ZA",
                )
            }.result.get()
            logger.lifecycle("nova: generated development keystore at $keystoreFile")
        }
    }

    // Flavored tasks are named packageTvRelease / validateSigningMobileRelease,
    // so matching the unflavored names never wired the keystore generator and
    // the mobile release failed in CI with "Keystore file not found".
    tasks.matching {
        (it.name.startsWith("package") && it.name.endsWith("Release")) ||
            (it.name.startsWith("validateSigning") && it.name.endsWith("Release"))
    }.configureEach {
        dependsOn(ensureKeystore)
    }

    /**
     * Two form factors, one codebase. Everything under src/main (catalogue,
     * finders, server pool, player engine, view model) is shared; only the
     * shell differs. `tv` keeps the D-pad UI in src/main + src/tv; `mobile`
     * adds a touch UI in src/mobile. Different application ids, so both can
     * be installed on one device.
     */
    flavorDimensions += "device"
    productFlavors {
        create("tv") {
            dimension = "device"
            applicationId = "dev.nova.tv"
        }
        create("mobile") {
            dimension = "device"
            applicationId = "dev.nova.mobile"
            versionNameSuffix = "-mobile"
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            isShrinkResources = false
            isDebuggable = true
        }
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    /**
     * Point lint at app/lint.xml, which currently holds one entry: the crashing
     * `NullSafeMutableLiveData` detector (a known AGP 8.7.x / lifecycle lint-jar
     * mismatch). Without this file `assembleRelease` cannot complete, because
     * `lintVitalRelease` runs as part of it and dies inside that detector.
     */
    lint {
        lintConfig = file("lint.xml")
        // Vital lint must still gate the release build; only the broken detector
        // is exempted, and only in lint.xml where the reason is recorded.
        checkReleaseBuilds = true
        abortOnError = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

// JVM target is set through compileOptions above; on AGP 8.5 the Kotlin compiler
// follows javaTarget automatically. An explicit `kotlin { compilerOptions {} }`
// block is a newer-AGP idiom and is deliberately not used.

// R8 full mode is the default on AGP 8+. The release build has never been
// compiled here, and shrinking is where a schema-based app breaks first: a
// renamed serializer is a runtime crash, not a compile error. That is why
// proguard-rules.pro keeps the serialization plumbing explicitly.

dependencies {
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)

    // Compose — imported by ui/, screens/, player/
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    // Rail and button icons (Home, Search, Play...). Vector paths, no image assets.
    implementation(libs.compose.material.icons)
    implementation(libs.compose.animation)
    implementation(libs.compose.runtime)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    // Android TV — the form factor this app targets
    implementation(libs.tv.material)

    // Activity + lifecycle (collectAsStateWithLifecycle, viewModelScope)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)

    // Media3 — NovaPlayer and the imported ARVIO engine (player/engine).
    // HLS and DASH were missing entirely: every .m3u8 / .mpd stream the
    // detail screen offered failed with "container unsupported".
    implementation(libs.media3.common)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.hls)
    implementation(libs.media3.dash)
    // OkHttp data source: the only way addon request headers reach the server.
    implementation(libs.media3.okhttp)
    // ARVIO's software fallback for audio codecs the TV cannot decode (DTS, TrueHD...)
    // is NOT pulled in: nothing imports the FFmpeg decoder, so the dependency
    // only added resolution risk and APK bulk.

    // Poster and backdrop artwork.
    implementation(libs.coil.compose)

    // Networking + JSON — HttpClient.kt uses OkHttp, Models.kt uses serialization
    implementation(libs.okhttp)
    implementation(libs.okhttp.doh)
    implementation(libs.media3.datasource)
    implementation(libs.media3.database)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    // Unit tests — finder rules, navigation, failover and URL guards on the JVM
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
```

### `gradle.properties`

```text
# From Drjacky/MVVMTemplate (MIT) gradle.properties, minus the daemon setting.
org.gradle.jvmargs=-Xmx3072m -XX:MaxMetaspaceSize=768m -XX:+UseParallelGC
kotlin.code.style=official
android.useAndroidX=true
org.gradle.caching=true
# Parallel is off: R8 on a 2-core runner with 2 workers runs out of heap
# and reports it as an unrelated failure. Build time is not the constraint;
# getting a signed release is.
org.gradle.parallel=false
org.gradle.warning.mode=summary
android.nonTransitiveRClass=true
android.nonFinalResIds=true

# Set by CI to keep heap predictable on a 2-core runner.
org.gradle.workers.max=2
```

### `gradle/libs.versions.toml`

```text
# Toolchain versions.
#
# Every version below was read out of a real, maintained repository and is
# recorded with its source. None was guessed; where a value could not be
# attested, that is noted rather than filled in.
#
# THE SET IS DELIBERATELY ERA-MATCHED, NOT BLEEDING EDGE.
#
# This repository already contains a CI-proven Android TV Gradle project at
# `tv/android-tv` (workflow "ZeroPlay Android TV APK", runs green). Its toolchain
# is Gradle 8.7 + AGP 8.5.0. Kotlin 2.0.21 supports AGP 8.5.2 and pairs with
# Compose BOM 2024.12.01 in shipped projects. Taking that combination means the
# only untested thing here is nova-tv's own code, not the build stack.
#
# Sources, each verified by API on 2026-11-17:
#   agp 8.5.2 / kotlin 2.0.21 / composeBom 2024.12.01 / lifecycle 2.8.7
#     gonzaroman/acornix, MIT  -> gradle/libs.versions.toml
#   media3 1.5.1
#     horsemail/yourtv, Gurupreet/ComposeCookBook -> libs.versions.toml
#   tv-material 1.0.0
#     android/compose-samples (Google's own) -> libs.versions.toml
#   agp 8.5.0 / gradle 8.7
#     this repository, tv/android-tv -> proven green in CI
#
# 2026-11-19: AGP raised 8.7.3 -> 8.13.0 (Gradle 8.13). tv-material 1.1.0 pulls
# Compose 1.10.x, whose lint jars are compiled against a newer Kotlin Analysis
# API than AGP 8.7's lint; RememberInComposition, FrequentlyChangingValue,
# AutoboxingStateCreation and NullSafeMutableLiveData all crashed lint there.
# On 8.13.0 every detector runs and app/lint.xml no longer exempts any.
#
# Rejected for licensing, not quality: damontecres/Wholphin is GPL-2.0 latest,
# NuvioMedia/NuvioMobile could not be licence-checked, and the highest-starred
# "vibe coded android app" repo (DeadWaveWave/demo2apk) ships no licence at all.

[versions]
agp = "8.13.0"
kotlin = "2.0.21"
compileSdk = "35"
minSdk = "26"
targetSdk = "35"

# Compose
composeBom = "2024.12.01"
activityCompose = "1.9.3"
lifecycle = "2.8.7"

# AndroidX TV — nova-tv's target form factor
tvMaterial = "1.1.0"
tvFoundation = "1.0.0-alpha11"

# Media3 / ExoPlayer
# 1.9.0 + Jellyfin's FFmpeg decoder build are the exact pair ARVIO ships
# (ProdigyV21/ARVIO app/build.gradle.kts), which is where the imported player
# engine under player/engine was tuned. Both need compileSdk >= 35 (checked in
# their aar-metadata), which this project already uses.
media3 = "1.9.0"
media3Ffmpeg = "1.9.0+1"

# Artwork. Coil 2.x is the OkHttp 4 line, so it shares Nova's client.
coil = "2.7.0"

# Network + serialization
okhttp = "4.12.0"
kotlinxSerialization = "1.7.3"
coroutines = "1.9.0"

# Test
junit = "4.13.2"

[libraries]
compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
compose-ui = { group = "androidx.compose.ui", name = "ui" }
compose-ui-tooling = { group = "androidx.compose.ui", name = "ui-tooling" }
compose-ui-tooling-preview = { group = "androidx.compose.ui", name = "ui-tooling-preview" }
compose-foundation = { group = "androidx.compose.foundation", name = "foundation" }
compose-material3 = { group = "androidx.compose.material3", name = "material3" }
compose-material-icons = { group = "androidx.compose.material", name = "material-icons-extended" }
compose-animation = { group = "androidx.compose.animation", name = "animation" }
compose-runtime = { group = "androidx.compose.runtime", name = "runtime" }

tv-material = { group = "androidx.tv", name = "tv-material", version.ref = "tvMaterial" }
tv-foundation = { group = "androidx.tv", name = "tv-foundation", version.ref = "tvFoundation" }

activity-compose = { group = "androidx.activity", name = "activity-compose", version.ref = "activityCompose" }
lifecycle-runtime-compose = { group = "androidx.lifecycle", name = "lifecycle-runtime-compose", version.ref = "lifecycle" }
lifecycle-viewmodel-compose = { group = "androidx.lifecycle", name = "lifecycle-viewmodel-compose", version.ref = "lifecycle" }

media3-common = { group = "androidx.media3", name = "media3-common", version.ref = "media3" }
media3-exoplayer = { group = "androidx.media3", name = "media3-exoplayer", version.ref = "media3" }
media3-ui = { group = "androidx.media3", name = "media3-ui", version.ref = "media3" }
media3-hls = { group = "androidx.media3", name = "media3-exoplayer-hls", version.ref = "media3" }
media3-dash = { group = "androidx.media3", name = "media3-exoplayer-dash", version.ref = "media3" }
media3-okhttp = { group = "androidx.media3", name = "media3-datasource-okhttp", version.ref = "media3" }
media3-ffmpeg = { group = "org.jellyfin.media3", name = "media3-ffmpeg-decoder", version.ref = "media3Ffmpeg" }
coil-compose = { group = "io.coil-kt", name = "coil-compose", version.ref = "coil" }

okhttp = { group = "com.squareup.okhttp3", name = "okhttp", version.ref = "okhttp" }
okhttp-doh = { group = "com.squareup.okhttp3", name = "okhttp-dnsoverhttps", version.ref = "okhttp" }
media3-datasource = { group = "androidx.media3", name = "media3-datasource", version.ref = "media3" }
media3-database = { group = "androidx.media3", name = "media3-database", version.ref = "media3" }
kotlinx-serialization-json = { group = "org.jetbrains.kotlinx", name = "kotlinx-serialization-json", version.ref = "kotlinxSerialization" }
kotlinx-coroutines-android = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-android", version.ref = "coroutines" }

junit = { group = "junit", name = "junit", version.ref = "junit" }
kotlinx-coroutines-test = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-test", version.ref = "coroutines" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
kotlin-android = { id = "org.jetbrains.kotlin.android", version.ref = "kotlin" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
```

## 5 · Unit tests — `src/test`

### `app/src/test/java/dev/nova/tv/data/NovaDnsTest.kt`

```kotlin
package dev.nova.tv.data

import dev.nova.tv.data.remote.NovaDns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class NovaDnsTest {
    @Test
    fun `IPv4 answers come first so a broken IPv6 route cannot stall the start`() {
        val v6 = InetAddress.getByName("2606:4700::1111")
        val v4 = InetAddress.getByName("1.1.1.1")
        val sorted = NovaDns.ipv4First(listOf(v6, v4))
        assertTrue(sorted.first() is Inet4Address)
        assertEquals(2, sorted.size)
    }

    @Test
    fun `a public name that resolves to the LAN is refused at connect time`() {
        listOf("127.0.0.1", "10.1.2.3", "192.168.1.10", "172.16.0.5", "169.254.1.1", "100.64.0.7", "0.0.0.0")
            .forEach { assertFalse(it, NovaDns.isPublicAddress(InetAddress.getByName(it))) }
        listOf("::1", "fd00::1", "fe80::1").forEach {
            assertFalse(it, NovaDns.isPublicAddress(InetAddress.getByName(it)))
        }
    }

    @Test
    fun `public addresses are still allowed`() {
        assertTrue(NovaDns.isPublicAddress(InetAddress.getByName("1.1.1.1")))
        assertTrue(NovaDns.isPublicAddress(InetAddress.getByName("93.184.216.34")))
        assertTrue(NovaDns.isPublicAddress(InetAddress.getByName("2606:4700::1111")))
    }
}
```

### `app/src/test/java/dev/nova/tv/data/UrlGuardTest.kt`

```kotlin
package dev.nova.tv.data

import dev.nova.tv.data.remote.HttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Addon feeds are untrusted input. If a feed can point the app at the user's own
 * network, it can read back private services through the UI, so the guard is
 * tested rather than assumed.
 */
class UrlGuardTest {

    @Test
    fun `public https is allowed`() {
        assertTrue(HttpClient.isAllowedUrl("https://v3-cinemeta.strem.io/manifest.json"))
        assertTrue(HttpClient.isAllowedUrl("http://example.com/a.json"))
    }

    @Test
    fun `loopback is refused`() {
        assertFalse(HttpClient.isAllowedUrl("http://127.0.0.1:8080/x"))
        assertFalse(HttpClient.isAllowedUrl("http://localhost/x"))
        assertFalse(HttpClient.isAllowedUrl("http://0.0.0.0/x"))
    }

    @Test
    fun `private ranges are refused`() {
        assertFalse(HttpClient.isAllowedUrl("http://10.0.0.5/x"))
        assertFalse(HttpClient.isAllowedUrl("http://192.168.1.1/x"))
        assertFalse(HttpClient.isAllowedUrl("http://172.16.0.1/x"))
    }

    @Test
    fun `cloud metadata address is refused`() {
        assertFalse(HttpClient.isAllowedUrl("http://169.254.169.254/latest/meta-data/"))
    }

    @Test
    fun `non-http schemes are refused`() {
        assertFalse(HttpClient.isAllowedUrl("file:///etc/passwd"))
        assertFalse(HttpClient.isAllowedUrl("ftp://example.com/x"))
        assertFalse(HttpClient.isAllowedUrl("javascript:alert(1)"))
        assertFalse(HttpClient.isAllowedUrl(""))
    }

    @Test
    fun `mDNS names are refused`() {
        assertFalse(HttpClient.isAllowedUrl("http://router.local/x"))
    }

    @Test
    fun `host aliases for loopback are refused`() {
        // The same host with a trailing dot, and the integer form of 127.0.0.1.
        assertFalse(HttpClient.isAllowedUrl("http://localhost./x"))
        assertFalse(HttpClient.isAllowedUrl("http://127.0.0.1./x"))
        assertFalse(HttpClient.isAllowedUrl("http://2130706433/x"))
        assertFalse(HttpClient.isAllowedUrl("http://0x7f000001/x"))
    }
}
```

### `app/src/test/java/dev/nova/tv/download/DownloadResumeTest.kt`

```kotlin
package dev.nova.tv.download

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadResumeTest {

    @Test
    fun `a slice resumes after the bytes already written`() {
        assertEquals(1000L, DownloadManager.resumeOffset(1000L, 1999L, 0L))
        assertEquals(1250L, DownloadManager.resumeOffset(1000L, 1999L, 250L))
    }

    @Test
    fun `a completed slice restarts past its end`() {
        assertEquals(2000L, DownloadManager.resumeOffset(1000L, 1999L, 1_000L))
    }

    @Test
    fun `offsets outside the slice are clamped`() {
        assertEquals(1000L, DownloadManager.resumeOffset(1000L, 1999L, -5L))
        assertEquals(2000L, DownloadManager.resumeOffset(1000L, 1999L, 99_999L))
    }

    @Test
    fun `jobs and their slice offsets survive a round trip to disk`() {
        val json = Json { ignoreUnknownKeys = true }
        val job = DownloadJob(
            id = "abcd1234",
            title = "Some Film",
            subtitle = "1080p",
            url = "https://example.com/film.mp4",
            headers = mapOf("Referer" to "https://example.com"),
            path = "/tmp/film.mp4.part",
            totalBytes = 10_000L,
            bytes = 4_500L,
            connections = 4,
            status = DownloadStatus.PAUSED,
            slices = listOf(1_500L, 1_000L, 2_000L, 0L)
        )
        val text = json.encodeToString(ListSerializer(DownloadJob.serializer()), listOf(job))
        val back = json.decodeFromString(ListSerializer(DownloadJob.serializer()), text).single()
        assertEquals(job, back)
    }
}
```

### `app/src/test/java/dev/nova/tv/finder/DualAudioTest.kt`

```kotlin
package dev.nova.tv.finder

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualAudioTest {

    @Test
    fun `international means the first production country is not English-speaking`() {
        assertTrue(DualAudio.isInternational(MetaPreview(country = "South Korea")))
        assertTrue(DualAudio.isInternational(MetaPreview(country = "Japan, United States")))
        assertFalse(DualAudio.isInternational(MetaPreview(country = "United States, Japan")))
        assertFalse(DualAudio.isInternational(MetaPreview(country = "UK")))
        assertTrue(DualAudio.isInternational(MetaPreview(language = "Spanish, English")))
        assertFalse(DualAudio.isInternational(MetaPreview()))
    }

    @Test
    fun `languages are read from release names`() {
        assertEquals(setOf("hi", "en"), DualAudio.languagesOf(Stream(title = "Movie 2024 1080p Hindi + English AAC")))
        assertEquals(setOf("ja", "en"), DualAudio.languagesOf(Stream(title = "Show S01E02 [ENG-JPN] 1080p")))
        assertTrue("en" in DualAudio.languagesOf(Stream(title = "Film [EN] 720p")))
        // "Golden" must not read as a language tag.
        assertTrue(DualAudio.languagesOf(Stream(title = "Golden Kamuy 1080p")).isEmpty())
    }

    @Test
    fun `dual means English plus another, or a dual release with no foreign-only tags`() {
        assertTrue(DualAudio.hasEnglishPlusOther(Stream(title = "Movie 1080p Dual Audio")))
        assertTrue(DualAudio.hasEnglishPlusOther(Stream(title = "Movie MULTI ENG FRE 1080p")))
        assertFalse(DualAudio.hasEnglishPlusOther(Stream(title = "Movie 1080p Hindi Tamil")))
        assertFalse(DualAudio.hasEnglishPlusOther(Stream(title = "Movie 1080p WEB-DL")))
    }
}
```

### `app/src/test/java/dev/nova/tv/finder/FinderRulesTest.kt`

```kotlin
package dev.nova.tv.finder

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The finder's rules are a port of ZeroPlay's core.js / sources.js. These pin
 * the behaviour that decides what gets installed and what reaches the player.
 */
class FinderRulesTest {

    private fun json(text: String) = Json.parseToJsonElement(text)

    @Test
    fun `torrent indexes and duplicate vod addons are refused`() {
        org.junit.Assert.assertTrue(FinderRules.isRedundantSource("PenguPlay"))
        org.junit.Assert.assertTrue(FinderRules.isRedundantSource("Torrentio"))
        org.junit.Assert.assertTrue(FinderRules.isRedundantSource(null, "https://torrentio.strem.fun/x"))
        org.junit.Assert.assertFalse(FinderRules.isRedundantSource("Cinemeta"))
        val manifest = json("""{"id":"p","name":"PenguPlay","resources":["stream"],"types":["movie"]}""")
        assertNull(FinderRules.parseManifest(manifest))
    }

    @Test
    fun `publicHttpsUrl refuses http, credentials, ip literals and local names`() {
        assertEquals("https://a.example/manifest.json", FinderRules.publicHttpsUrl("https://a.example/manifest.json"))
        assertEquals("", FinderRules.publicHttpsUrl("http://a.example/manifest.json"))
        assertEquals("", FinderRules.publicHttpsUrl("https://user:pw@a.example/manifest.json"))
        assertEquals("", FinderRules.publicHttpsUrl("https://10.0.0.1/manifest.json"))
        assertEquals("", FinderRules.publicHttpsUrl("https://[::1]/manifest.json"))
        assertEquals("", FinderRules.publicHttpsUrl("https://box.local/manifest.json"))
        assertEquals("", FinderRules.publicHttpsUrl("https://svc.internal/manifest.json"))
        assertEquals("", FinderRules.publicHttpsUrl(null))
    }

    @Test
    fun `parseManifest requires a stream resource and a video type`() {
        assertNull(FinderRules.parseManifest(json("""{"id":"a","resources":["catalog"],"types":["movie"]}""")))
        assertNull(FinderRules.parseManifest(json("""{"id":"a","resources":["stream"],"types":["music"]}""")))
        val info = FinderRules.parseManifest(
            json(
                """{"id":"x","name":"X","resources":[{"name":"stream","idPrefixes":["tt"]}],
                "types":["movie","tv"],"catalogs":[{"extra":[{"name":"search"}]}]}"""
            )
        )
        assertNotNull(info)
        assertEquals(listOf("movie", "series"), info!!.types)
        assertEquals(listOf("tt"), info.idPrefixes)
        assertTrue(info.searchable)
    }

    @Test
    fun `manifest base strips manifest json`() {
        assertEquals("https://a.example/cfg", FinderRules.baseFromManifestUrl("https://a.example/cfg/manifest.json"))
        assertEquals("", FinderRules.baseFromManifestUrl("http://a.example/manifest.json"))
    }

    @Test
    fun `extractManifestUrls keeps public manifest links only`() {
        val text = "Install https://a.example/manifest.json, or http://b.example/manifest.json " +
            "or https://c.example/page and https://d.example/x/manifest.json."
        assertEquals(
            listOf("https://a.example/manifest.json", "https://d.example/x/manifest.json"),
            FinderRules.extractManifestUrls(text)
        )
    }

    @Test
    fun `entryUrl prefers manifestUrl then transport`() {
        val entry = json("""{"transport":{"url":"https://t.example/manifest.json"},"url":"https://u.example"}""") as JsonObject
        assertEquals("https://t.example/manifest.json", FinderRules.entryUrl(entry))
    }

    @Test
    fun `catalogue id and stream segment keep colons`() {
        assertEquals("tt0903747", FinderRules.catalogueId("tt0903747", isSeries = false))
        assertEquals("tt0903747:2:5", FinderRules.catalogueId("tt0903747", isSeries = true, season = 2, episode = 5))
        assertEquals("tt0903747:1:1", FinderRules.catalogueId("tt0903747:9:9", isSeries = true))
        assertEquals("tt1:2:3", FinderRules.streamSegment("tt1:2:3"))
        assertEquals("a%20b", FinderRules.streamSegment("a b"))
    }

    @Test
    fun `classifyStream accepts what ExoPlayer can play`() {
        fun kind(url: String) = (FinderRules.classifyStream(Stream(url = url)) as? FinderRules.Verdict.Playable)?.kind
        assertEquals(FinderRules.StreamKind.HLS, kind("https://cdn.example/a/master.m3u8?t=1"))
        assertEquals(FinderRules.StreamKind.DASH, kind("https://cdn.example/a.mpd"))
        assertEquals(FinderRules.StreamKind.DIRECT, kind("https://cdn.example/film.mkv"))
        // Extensionless CDN links are the common case; the old rule dropped them.
        assertEquals(FinderRules.StreamKind.DIRECT, kind("https://cdn.example/resolve/abc123"))
    }

    @Test
    fun `classifyStream rejects what cannot be decoded here`() {
        fun rejected(stream: Stream) = FinderRules.classifyStream(stream) is FinderRules.Verdict.Rejected
        assertTrue(rejected(Stream(infoHash = "abc")))
        assertTrue(rejected(Stream(url = "magnet:?xt=urn:btih:abc")))
        assertTrue(rejected(Stream(url = "https://x.example/a.torrent")))
        assertTrue(rejected(Stream(url = "https://x.example/embed/123")))
        assertTrue(rejected(Stream(url = "ftp://x.example/a.mp4")))
        assertTrue(rejected(Stream(url = "https://x.example/a.mp4", behaviorHints = StreamHints(notWebReady = true))))
        assertTrue(rejected(Stream(externalUrl = "https://site.example/watch")))
    }

    @Test
    fun `proxy headers are kept on TV`() {
        val stream = Stream(
            url = "https://cdn.example/a.m3u8",
            behaviorHints = StreamHints(proxyHeaders = ProxyHeaders(mapOf("Referer" to "https://site.example")))
        )
        assertTrue(FinderRules.classifyStream(stream) is FinderRules.Verdict.Playable)
        assertEquals("https://site.example", stream.requestHeaders["Referer"])
    }

    @Test
    fun `guessQuality normalises labels`() {
        assertEquals("2160p", FinderRules.guessQuality("Film 4K HDR"))
        assertEquals("1080p", FinderRules.guessQuality("WEB-DL 1080p x265"))
        assertEquals("720p", FinderRules.guessQuality("720P"))
        assertEquals("", FinderRules.guessQuality("CAM"))
        assertTrue(FinderRules.qualityRank("2160p") > FinderRules.qualityRank("1080p"))
    }
}
```

### `app/src/test/java/dev/nova/tv/finder/SizeRulesTest.kt`

```kotlin
package dev.nova.tv.finder

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** No torrents, nothing over 5 GB. */
class SizeRulesTest {

    @Test
    fun `sizes are parsed from the text addons print`() {
        assertEquals((2.5 * 1024 * 1024 * 1024).toLong(), FinderRules.parseSizeBytes("Movie 1080p 💾 2.5 GB"))
        assertEquals(800L * 1024 * 1024, FinderRules.parseSizeBytes("800 MB"))
        assertEquals((5.71 * 1024 * 1024 * 1024).toLong(), FinderRules.parseSizeBytes("5,71 GiB"))
        assertEquals(0L, FinderRules.parseSizeBytes("no size here"))
        assertEquals(0L, FinderRules.parseSizeBytes(null))
    }

    @Test
    fun `files over 5 GB are rejected, smaller ones pass`() {
        val big = Stream(url = "https://cdn.example/a.mkv", title = "Film 2160p 18.2 GB")
        val small = Stream(url = "https://cdn.example/b.mp4", title = "Film 1080p 2.1 GB")
        val hinted = Stream(url = "https://cdn.example/c.mp4", behaviorHints = StreamHints(videoSize = 6L * 1024 * 1024 * 1024))
        assertEquals(FinderRules.Verdict.Rejected("oversize"), FinderRules.classifyStream(big))
        assertTrue(FinderRules.classifyStream(small) is FinderRules.Verdict.Playable)
        assertEquals(FinderRules.Verdict.Rejected("oversize"), FinderRules.classifyStream(hinted))
    }

    @Test
    fun `torrents never play`() {
        val torrent = Stream(infoHash = "abcdef0123456789abcdef0123456789abcdef01", title = "Film 1.2 GB")
        assertTrue(FinderRules.classifyStream(torrent) !is FinderRules.Verdict.Playable)
        val magnet = Stream(url = "magnet:?xt=urn:btih:abc", title = "Film")
        assertTrue(FinderRules.classifyStream(magnet) !is FinderRules.Verdict.Playable)
    }

    @Test
    fun `p2p manifests are not candidates`() {
        val p2p = Json.parseToJsonElement(
            """{"id":"t","name":"T","resources":["stream"],"types":["movie"],"behaviorHints":{"p2p":true}}"""
        )
        assertNull(FinderRules.parseManifest(p2p))
    }

    @Test
    fun `sizes format for the source list`() {
        assertEquals("2.1 GB", FinderRules.formatSize(2_254_857_830))
        assertEquals("700 MB", FinderRules.formatSize(700L * 1024 * 1024))
        assertEquals("", FinderRules.formatSize(0))
    }
}
```

### `app/src/test/java/dev/nova/tv/finder/SourceEngineTierTest.kt`

```kotlin
package dev.nova.tv.finder

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Servers (streams from the user's websites) are PRIMARY; addons secondary. */
class SourceEngineTierTest {

    private fun stream(url: String, group: String?) = Stream(
        url = url,
        behaviorHints = group?.let { StreamHints(bingeGroup = it) }
    )

    @Test
    fun `website streams are marked as the server tier`() {
        assertTrue(stream("https://cdn.example/a.m3u8", "website:example.com").isWebsiteServer)
        assertFalse(stream("https://cdn.example/a.m3u8", "addon-name").isWebsiteServer)
        assertFalse(stream("https://cdn.example/a.m3u8", null).isWebsiteServer)
    }

    @Test
    fun `serverFirstTier puts websites ahead, preserving in-tier order`() {
        val addon1 = stream("https://addon1.example/movie.mp4", "addon-a")
        val web1 = stream("https://cdn1.example/master.m3u8", "website:site-one.com")
        val addon2 = stream("https://addon2.example/movie.mp4", "addon-b")
        val web2 = stream("https://cdn2.example/master.m3u8", "website:site-two.com")
        val tiered = SourceEngine.serverFirstTier(listOf(addon1, web1, addon2, web2))
        assertEquals(listOf(web1, web2, addon1, addon2), tiered)
    }

    @Test
    fun `serverFirstTier leaves addon-only lists untouched`() {
        val a = stream("https://a.example/1.mp4", "addon-a")
        val b = stream("https://b.example/2.mp4", "addon-b")
        assertEquals(listOf(a, b), SourceEngine.serverFirstTier(listOf(a, b)))
    }

    @Test
    fun `shownStreams caps a long server tier but keeps secondaries reachable`() {
        val servers = (0 until 30).map { stream("https://cdn$it.example/master.m3u8", "website:site.com") }
        val addons = (0 until 3).map { stream("https://addon$it.example/movie.mp4", "addon-$it") }
        val tiered = servers + addons
        val shown = SourceEngine.shownStreams(tiered, tiered)
        assertEquals(26, shown.size)
        assertEquals(servers.take(24), shown.take(24))
        assertEquals(addons.take(2), shown.drop(24))
    }

    @Test
    fun `shownStreams without working probes shows the tiered cap`() {
        val tiered = (0 until 30).map { stream("https://cdn$it.example/master.m3u8", "website:site.com") }
        assertEquals(tiered.take(24), SourceEngine.shownStreams(tiered, emptyList()))
    }

    @Test
    fun `shownStreams under the cap returns the working list untouched`() {
        val working = listOf(stream("https://a.example/1.mp4", "addon-a"))
        assertEquals(working, SourceEngine.shownStreams(working, working))
    }
}
```

### `app/src/test/java/dev/nova/tv/finder/StremioFinderTest.kt`

```kotlin
package dev.nova.tv.finder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StremioFinderTest {

    private fun entry(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `addon catalog endpoints come from declared addonCatalogs`() {
        val e = entry(
            """{"transportUrl":"https://cat.example/manifest.json","manifest":{"resources":["addon_catalog"],
               "addonCatalogs":[{"type":"all","id":"community"},{"type":"movie","id":"top"}]}}"""
        )
        assertEquals(
            listOf("https://cat.example/addon_catalog/all/community.json", "https://cat.example/addon_catalog/movie/top.json"),
            StremioFinder.addonCatalogEndpoints(e)
        )
    }

    @Test
    fun `entries without addon_catalog or with odd ids give nothing`() {
        assertTrue(StremioFinder.addonCatalogEndpoints(entry("""{"transportUrl":"https://a.example/manifest.json","manifest":{"resources":["stream"]}}""")).isEmpty())
        val bad = entry(
            """{"transportUrl":"https://a.example/manifest.json","manifest":{"resources":[{"name":"addon_catalog"}],
               "addonCatalogs":[{"type":"../x","id":"y"}]}}"""
        )
        assertTrue(StremioFinder.addonCatalogEndpoints(bad).isEmpty())
    }
}
```

### `app/src/test/java/dev/nova/tv/finder/pool/ServerPoolTest.kt`

```kotlin
package dev.nova.tv.finder.pool

import dev.nova.tv.finder.FinderCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ServerPoolTest {

    private class MemoryStore : PoolStore {
        var text: String? = null
        override fun read() = text
        override fun write(text: String) { this.text = text }
    }

    private fun c(host: String, path: String = "") = FinderCandidate(
        manifestUrl = "https://$host$path/manifest.json", baseUrl = "https://$host$path", name = host,
        description = "", version = "1", types = listOf("movie"), idPrefixes = listOf("tt"),
        searchable = false, stars = 0, from = "test"
    )

    private fun many(n: Int, prefix: String = "s") = (0 until n).map { c("$prefix$it.example") }

    @Test
    fun `only servers that answered are listed as working`() {
        val pool = ServerPool(MemoryStore())
        pool.add(many(3))
        pool.noteResult("https://s1.example", hit = true)
        assertEquals(listOf("https://s1.example"), pool.working().map { it.baseUrl })
        assertEquals(1, pool.state.value.working)
        assertEquals(3, pool.state.value.size)
    }

    @Test
    fun `the same server is never added twice`() {
        val pool = ServerPool(MemoryStore())
        assertEquals(1, pool.add(listOf(c("a.example"))))
        assertEquals(0, pool.add(listOf(c("A.example"), c("a.example"))))
        assertEquals(0, pool.add(listOf(FinderCandidate("https://a.example/manifest.json", "https://a.example/", "a", "", "", emptyList(), emptyList(), false, 0, ""))))
        assertEquals(1, pool.state.value.size)
    }

    @Test
    fun `one host cannot crowd the pool`() {
        val pool = ServerPool(MemoryStore())
        pool.add((0 until 20).map { c("one.example", "/cfg$it") })
        assertEquals(ServerPool.PER_HOST, pool.state.value.size)
    }

    @Test
    fun `holds 3000 and no more`() {
        val pool = ServerPool(MemoryStore())
        pool.add(many(3500))
        assertEquals(ServerPool.CAPACITY, pool.state.value.size)
    }

    @Test
    fun `scramble retires dead servers, keeps proven ones and brings in new ones`() {
        val pool = ServerPool(MemoryStore(), Random(1))
        pool.add(many(10, "old"))
        repeat(ServerPool.RETIRE_AFTER_MISSES) { (1 until 10).forEach { i -> pool.noteResult("https://old$i.example", hit = false) } }
        pool.noteResult("https://old0.example", hit = true)
        val added = pool.scramble(many(10, "old") + many(5, "new"))
        assertEquals(5, added)
        val keys = pool.entries().map { ServerPool.key(it.baseUrl) }.toSet()
        assertTrue("old0.example" in keys)
        assertFalse("old1.example" in keys)
        assertEquals(6, keys.size)
        // A retired server is never re-added.
        assertEquals(0, pool.add(listOf(c("old1.example"))))
    }

    @Test
    fun `a server that missed once survives a scramble`() {
        val pool = ServerPool(MemoryStore(), Random(3))
        pool.add(many(4, "k"))
        pool.noteResult("https://k1.example", hit = false)
        pool.scramble(emptyList())
        val keys = pool.entries().map { ServerPool.key(it.baseUrl) }.toSet()
        // One miss is not evidence of death; retirement needs RETIRE_AFTER_MISSES.
        assertTrue("a single miss dropped the entry", "k1.example" in keys)
        assertEquals(4, keys.size)
    }

    @Test
    fun `revert restores the previous pool exactly`() {
        val pool = ServerPool(MemoryStore(), Random(2))
        pool.add(many(8, "a"))
        val before = pool.entries().map { it.baseUrl }
        repeat(ServerPool.RETIRE_AFTER_MISSES) { before.forEach { pool.noteResult(it, hit = false) } }
        pool.scramble(many(8, "b"))
        assertTrue(pool.state.value.canRevert)
        assertTrue(pool.entries().none { it.baseUrl in before })
        assertTrue(pool.revert())
        assertEquals(before, pool.entries().map { it.baseUrl })
        assertFalse(pool.state.value.canRevert)
        assertFalse(pool.revert())
        // Reverted servers are usable again.
        assertEquals(0, pool.add(listOf(c("a0.example"))))
        assertEquals(8, pool.state.value.size)
    }

    @Test
    fun `batch skips servers already asked and puts proven ones first`() {
        val pool = ServerPool(MemoryStore())
        pool.add(many(5))
        pool.noteResult("https://s3.example", hit = true)
        val batch = pool.batch(3) { it.contains("s0.") }
        assertEquals("https://s3.example", batch.first().baseUrl)
        assertTrue(batch.none { it.baseUrl.contains("s0.") })
        assertEquals(3, batch.size)
    }

    @Test
    fun `the pool survives a restart`() {
        val store = MemoryStore()
        val pool = ServerPool(store)
        pool.add(many(4))
        pool.scramble(many(2, "n"))
        val again = ServerPool(store)
        assertEquals(pool.entries(), again.entries())
        assertTrue(again.state.value.canRevert)
    }

    @Test
    fun `keys ignore scheme, case, manifest and trailing slash`() {
        assertEquals("a.example/x", ServerPool.key("HTTPS://A.example/x/manifest.json?y=1"))
        assertEquals("a.example/x", ServerPool.key("https://a.example/x/"))
    }
}
```

### `app/src/test/java/dev/nova/tv/finder/website/PackerUnpackerTest.kt`

```kotlin
package dev.nova.tv.finder.website

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** p.a.c.k.e.r unpacking is what makes packed FileMoon/StreamWish pages readable. */
class PackerUnpackerTest {

    // eval(function(p,a,c,k,e,d){...}('payload',62,21,'dict'.split('|'),0,{}))
    // Unpacks to: var cfg={file:"https://cdn.filemoon.example.test/hls2/xyz789/master.m3u8?t=tok123",...}
    private val packed =
        """eval(function(p,a,c,k,e,d){while(c--){if(k[c]){p=p.replace(new RegExp('\\b'+c.toString(a)+'\\b','g'),k[c])}}return p}('0 1={2:"3://4.5.6.7/8/9/a.b?c=d",e:"f",g:"h%"};i("j").k(1);',62,21,'var|cfg|file|https|cdn|filemoon|example|test|hls2|xyz789|master|m3u8|t|tok123|type|hls|width|100|jwplayer|vplayer|setup'.split('|'),0,{}))"""

    @Test
    fun `unpacks a packed player config back to readable script`() {
        val out = PackerUnpacker.unpack(packed)
        assertTrue(out.contains("""file:"https://cdn.filemoon.example.test/hls2/xyz789/master.m3u8?t=tok123""""))
        assertTrue(out.contains("jwplayer"))
    }

    @Test
    fun `plain script is returned unchanged and not detected as packed`() {
        val plain = """var cfg={file:"https://cdn.example.test/master.m3u8"};"""
        assertFalse(PackerUnpacker.hasPacked(plain))
        assertEquals(plain, PackerUnpacker.unpack(plain))
    }

    @Test
    fun `packed script surrounded by html still unpacks`() {
        assertTrue(PackerUnpacker.hasPacked("<script>$packed</script>"))
        assertTrue(PackerUnpacker.unpack("<script>$packed</script>").contains("master.m3u8"))
    }
}
```

### `app/src/test/java/dev/nova/tv/finder/website/Tier1ProtocolsTest.kt`

```kotlin
package dev.nova.tv.finder.website

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tier-1 packed-host parsers and the Tier-3 obfuscator.io string-array
 * decoder. Fixtures mirror tools/server-extraction-test cases 10-13.
 */
class Tier1ProtocolsTest {

    // Case 13: real obfuscator.io format (comma operator, hex rotation target).
    // Decodes to player('https://cdn.obfs.example.test/hls/mastervid77.m3u8?tok=zzz')
    // after adjacent-literal joining.
    private val obfuscated = """<!DOCTYPE html><html><head><title>obfuscated player</title></head><body>
<script>
function _0xarr(){var _0xa=['https://cdn.obfs.example.test/hls/','master','vid77','.m3u8?tok=zzz','123','4','5','6','x','y'];return _0xarr=function(){return _0xa;},_0xarr();}
function _0xidx(_0xb,_0xc){var _0xd=_0xarr();return _0xidx=function(_0xe,_0xf){_0xe=_0xe-0x100;return _0xd[_0xe];},_0xidx(_0xb,_0xc);}
(function(_0x1,_0x2){var _0x3=_0x1();while(!![]){try{if(parseInt(_0xidx(0x104))/0x1+parseInt(_0xidx(0x105))/0x1+parseInt(_0xidx(0x106))/0x1+parseInt(_0xidx(0x107))/0x1===parseInt(_0x2))break;else _0x1.push(_0x1.shift());}catch(_0x4){_0x1.push(_0x1.shift());}}})(_0xarr,0x8a);
var src=_0xidx(0x100)+_0xidx(0x101)+_0xidx(0x102)+_0xidx(0x103);
player(src);
</script></body></html>"""

    @Test
    fun `string array lookups decode and join into one url`() {
        val out = StringArrayDeobfuscator.decode(obfuscated)
        assertTrue(out.contains("'https://cdn.obfs.example.test/hls/mastervid77.m3u8?tok=zzz'"))
    }

    @Test
    fun `plain page is returned unchanged`() {
        val plain = "<html><body>nothing obfuscated here</body></html>"
        assertEquals(plain, StringArrayDeobfuscator.decode(plain))
    }

    // Case 10: Streamtape robotlink split.
    private val streamtapePage = """<!DOCTYPE html><html><body>
<div id="robotlink" style="display:none;">//srvtape01.example.net/dl1/abcd1234?token=WRONG</div>
<script>
document.getElementById('robotlink').innerHTML = '<a href="https://streamtape.example.net/get_token?token=tok999-xyz&x=1">Download</a>';
</script></body></html>"""

    @Test
    fun `streamtape robotlink joins hidden div prefix and script token`() {
        assertEquals(
            listOf("https://srvtape01.example.net/dl1/abcd1234?token=tok999-xyz"),
            PackedHosts.streamtape(streamtapePage)
        )
    }

    // Case 11: Mixdrop p.a.c.k.e.r-packed wurl.
    private val mixdropPage = """<!DOCTYPE html><html><body><script>eval(function(p,a,c,k,e,d){while(c--){if(k[c]){p=p.replace(new RegExp('\\b'+c.toString(a)+'\\b','g'),k[c])}}return p}('0 1="//2.3.4/5/6.7";8(1);',62,9,'var|wurl|mixdrop|example|net|f|animelab99|mp4|load'.split('|'),0,{}))</script></body></html>"""

    @Test
    fun `mixdrop wurl is read after unpacking`() {
        assertEquals(
            listOf("https://mixdrop.example.net/f/animelab99.mp4"),
            PackedHosts.mixdrop(mixdropPage, "https://mixdrop.example.net/embed/animelab99")
        )
    }

    // Case 12: Abyss datas blob (AES-CTR, MD5-hex key, sssrr.org part file).
    private val abyssPage = """<!DOCTYPE html><html><body><script>const datas = "eyJzbHVnIjogImFieXNzVmlkNDIiLCAidXNlcl9pZCI6ICJ1c2VyNzciLCAibWQ1X2lkIjogIm1kNTV4IiwgIm1lZGlhIjogIlx1MDA5YVx1MDA5Zlx1MDA5N1x1MDBjYyBPXHUwMDk5XHUwMGM5XHUwMGU3SFx1MDBhOFx1MDAxOFx1MDBmMFx1MDA5NWZcdTAwZTlcdTAwMDBcdFx1MDAxN1xcXHUwMGQ5T1x1MDBlMVx1MDBjM1x1MDBiM19cdTAwYTdmQFx1MDA5MXNXcE06XHUwMDk1XHUwMGEwXHUwMGYwXHUwMGEzcXJ7J1x1MDBlOFx1MDBkNlx1MDAxN1x1MDAxNVx1MDBlMFx1MDBmZVx1MDA5OTFcclx1MDBiZVx1MDBjZFx1MDAwZlEkV1xmXHUwMDg3XHUwMGRjXHUwMGNjXGJWXHUwMGY1XHUwMGVhdFx1MDA4YVx1MDBjNlx1MDBjNVx1MDA4YzRzXHUwMDg0XHUwMGU4W1x1MDA5MCgkXHUwMDkyXHUwMDA2XHUwMGU4TW14XHUwMDEwXHUwMDk4XCJcdTAwOTdcdTAwOWN3JFx1MDBkN1x1MDBiNHNcdTAwODNLXHUwMGIwaWBcdTAwOGZcdTAwMDZcdTAwMGZcdTAwYmQ7YVx1MDBiOFx1MDBkYidcdTAwZWEkXHUwMDAzXHUwMGFmXHUwMDllXHUwMDEzXHUwMDg3XHUwMGVjXHUwMGYzXHUwMGUxMVx1MDAxMlx1MDAxNTZcdTAwYzBcdTAwZmRcdTAwODBcdTAwYWFcdTAwODdcdTAwMDFcdTAwN2ZcdTAwYmM+XHUwMGNlXHUwMGU1XHUwMGNmXHUwMDg2XHUwMGVjLVx1MDA4Ylx1MDA3ZiUlXHUwMGY3XHUwMDFlXHUwMGM2XHUwMGI3XHUwMGIyXHUwMGI2XHUwMGYxXHUwMGFiXHUwMDFlXHUwMDFkV1x1MDA5Nlx1MDBiOVx1MDBjZVx1MDAxY1x1MDBhMVExZlx1MDA5NFdcdTAwOTEtXHUwMDBmYVx1MDAxZD41XHUwMDg5XHUwMDk4XHUwMGQ3XHUwMDkwZFx1MDAwMy9cdTAwMDYpXHUwMDFhIn0=";</script></body></html>"""

    @Test
    fun `abyss datas blob decrypts to the validated part file`() {
        assertEquals(
            listOf("https://srv01.sssrr.org/a/b/c/0123456789abcdef0123456789abc.1048576.7"),
            PackedHosts.abyss(abyssPage, "https://abyss.example.net/embed/abyssVid42")
        )
    }
}
```

### `app/src/test/java/dev/nova/tv/finder/website/WebsiteRulesTest.kt`

```kotlin
package dev.nova.tv.finder.website

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The website finder is a port of ZeroPlay's extract.js; these pin its rules. */
class WebsiteRulesTest {

    @Test
    fun `adjustEpisodeInUrl rewrites the episode and keeps the rest`() {
        assertEquals("https://s.example/watch?id=9&ep=5", WebsiteRules.adjustEpisodeInUrl("https://s.example/watch?id=9&ep=1", 1, 5))
        assertEquals("https://s.example/show/episode-12/", WebsiteRules.adjustEpisodeInUrl("https://s.example/show/episode-3/", 1, 12))
        assertEquals("https://s.example/show-x-ep-7", WebsiteRules.adjustEpisodeInUrl("https://s.example/show-x-ep-1", 1, 7))
        assertEquals("https://s.example/x/season-2/episode-4", WebsiteRules.adjustEpisodeInUrl("https://s.example/x/season-1/episode-1", 2, 4))
        assertEquals("https://s.example/tv/1399/3/9", WebsiteRules.adjustEpisodeInUrl("https://s.example/tv/1399/1/1", 3, 9))
    }

    @Test
    fun `adjustEpisodeInUrl does not read the episode as a group number`() {
        // "$1" followed by "2" must stay group 1 + "2", not group 12.
        assertEquals("https://s.example/a/ep-2", WebsiteRules.adjustEpisodeInUrl("https://s.example/a/ep-1", 1, 2))
        assertEquals("https://s.example/a/ep-10", WebsiteRules.adjustEpisodeInUrl("https://s.example/a/ep-1", 1, 10))
    }

    @Test
    fun `guardUrl refuses private hosts and odd schemes`() {
        assertNull(WebsiteRules.guardUrl("http://127.0.0.1/x"))
        assertNull(WebsiteRules.guardUrl("http://192.168.1.4/x"))
        assertNull(WebsiteRules.guardUrl("file:///etc/passwd"))
        assertNull(WebsiteRules.guardUrl("javascript:alert(1)"))
        assertTrue(WebsiteRules.guardUrl("https://site.example/watch") != null)
    }

    @Test
    fun `explicit episode markers are read from titles and urls`() {
        assertEquals(WebsiteRules.EpisodeInfo(2, 5), WebsiteRules.explicitEpisodeInfo("Show.S02E05.1080p"))
        val none = WebsiteRules.explicitEpisodeInfo("A film (2021)")
        assertNull(none.season)
        assertNull(none.episode)
    }

    @Test
    fun `title score accepts the right film and rejects the wrong episode`() {
        val q = WebsiteRules.Query(titles = listOf("The Bear"), type = "series", season = 1, episode = 2)
        val right = WebsiteRules.Candidate("The Bear", "the bear", "https://s.example/the-bear/season-1/episode-2")
        val wrong = WebsiteRules.Candidate("The Bear S01E05", "the bear", "https://s.example/the-bear-s01e05")
        assertTrue(WebsiteRules.isAccepted(right, q))
        assertEquals(0, WebsiteRules.titleScore(wrong, q))
        val other = WebsiteRules.Candidate("Bear Grylls Survival", "bear grylls", "https://s.example/bear-grylls")
        assertFalse(WebsiteRules.isAccepted(other, q))
    }

    @Test
    fun `search urls encode spaces and fill slugs`() {
        assertEquals("https://s.example/search?q=the%20bear", WebsiteRules.buildSearchUrl("https://s.example/search?q={q}", "the bear"))
        assertTrue(WebsiteRules.buildSearchUrl("https://s.example/search/{slug}", "The Bear").endsWith("/search/the-bear"))
    }

    @Test
    fun `episode urls are recognised`() {
        assertTrue(WebsiteRules.isEpisodeUrl("https://s.example/x/episode-3"))
        assertFalse(WebsiteRules.isEpisodeUrl("https://s.example/movie/dune"))
    }

    @Test
    fun `bingebox style s and e params are episode addressing`() {
        val url = "https://bingebox24.org/watch/tv-breaking-bad-3gpmifjb?s=1&e=1"
        assertTrue(WebsiteRules.isEpisodeUrl(url))
        assertEquals(
            "https://bingebox24.org/watch/tv-breaking-bad-3gpmifjb?s=2&e=5",
            WebsiteRules.adjustEpisodeInUrl(url, 2, 5)
        )
        assertEquals(1, WebsiteRules.explicitSeason(url))
        val page = """<a href="/watch/tv-breaking-bad-3gpmifjb?s=2&e=5">5</a><a href="/watch/tv-breaking-bad-3gpmifjb?s=2&e=6">6</a>"""
        assertEquals(
            "https://bingebox24.org/watch/tv-breaking-bad-3gpmifjb?s=2&e=5",
            WebsiteRules.findEpisodeUrl(page, "https://bingebox24.org/watch/tv-breaking-bad-3gpmifjb", 2, 5)
        )
    }

    @Test
    fun `embedKey collapses rotating player params but keeps identity`() {
        val a = WebsiteRules.embedKey("https://flixcloud.cc/e/abc?v=1&autoPlay=true&project_r_ts=111")
        val b = WebsiteRules.embedKey("https://flixcloud.cc/e/abc?v=1&autoPlay=true&project_r_ts=222")
        assertEquals(a, b)
        val sub = WebsiteRules.embedKey("https://vidtube.site/stream/s-2/2142/sub?autostart=true")
        val dub = WebsiteRules.embedKey("https://vidtube.site/stream/s-2/2142/dub?autostart=true")
        assertFalse(a == sub)
        assertFalse(sub == dub)
        assertEquals(
            sub,
            WebsiteRules.embedKey("https://vidtube.site/stream/s-2/2142/sub?autostart=true&token=xyz")
        )
    }
}
```

### `app/src/test/java/dev/nova/tv/player/BufferingMeterTest.kt`

```kotlin
package dev.nova.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BufferingMeterTest {

    @Test
    fun `a full start buffer reads as (almost) complete`() {
        val percent = BufferingMeter.percent(
            bufferedAheadMs = BufferingMeter.START_TARGET_MS,
            elapsedMs = 0
        )
        assertEquals(97, percent)
    }

    @Test
    fun `half a start buffer reads as half`() {
        val percent = BufferingMeter.percent(
            bufferedAheadMs = BufferingMeter.START_TARGET_MS / 2,
            elapsedMs = 0
        )
        assertTrue("got $percent", percent in 45..52)
    }

    @Test
    fun `a cold start still moves while nothing is buffered`() {
        val early = BufferingMeter.percent(bufferedAheadMs = 0, elapsedMs = 1_000L)
        val later = BufferingMeter.percent(bufferedAheadMs = 0, elapsedMs = 8_000L)
        assertTrue("early $early", early in 5..15)
        assertTrue("later $later", later > early)
        assertTrue("never reaches 100 while visible", later <= 97)
    }

    @Test
    fun `the number never goes backwards inside one episode`() {
        assertEquals(40, BufferingMeter.monotonic(40, 12))
        assertEquals(41, BufferingMeter.monotonic(40, 41))
        assertEquals(12, BufferingMeter.monotonic(null, 12))
    }
}
```

### `app/src/test/java/dev/nova/tv/player/PlaybackRatesTest.kt`

```kotlin
package dev.nova.tv.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackRatesTest {

    @Test
    fun `the cycle starts at normal speed and returns to it`() {
        assertEquals(1.25f, nextPlaybackRate(1f), 0.001f)
        assertEquals(1f, nextPlaybackRate(0.75f), 0.001f)
    }

    @Test
    fun `an unknown rate restarts the cycle at normal speed`() {
        assertEquals(1f, nextPlaybackRate(1.1f), 0.001f)
    }

    @Test
    fun `the label drops a pointless decimal`() {
        assertEquals("1x", formatPlaybackRate(1f))
        assertEquals("1.5x", formatPlaybackRate(1.5f))
    }
}
```

### `app/src/test/java/dev/nova/tv/player/PlayerStateTest.kt`

```kotlin
package dev.nova.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chrome-visibility rules and the seek maths.
 *
 * These are the invariants copied from video.js `computeVisible()` and the reason
 * a viewer cannot end up with a paused film and no controls. They are pure, so
 * they run as plain JVM tests with no emulator.
 */
class PlayerStateTest {

    @Test
    fun `paused media always shows the chrome`() {
        val state = PlayerUiState(playing = false, userActive = false)
        assertTrue("a paused film must never hide its own controls", state.chromeVisible)
    }

    @Test
    fun `playing and idle hides the chrome`() {
        val state = PlayerUiState(playing = true, userActive = false)
        assertFalse(state.chromeVisible)
    }

    @Test
    fun `playing and active shows the chrome`() {
        assertTrue(PlayerUiState(playing = true, userActive = true).chromeVisible)
    }

    @Test
    fun `any hold outranks idleness`() {
        val state = PlayerUiState(playing = true, userActive = false, holds = setOf(HoldReason.MENU))
        assertTrue(state.chromeVisible)
    }

    @Test
    fun `an error keeps the chrome so the viewer can act`() {
        assertTrue(PlayerUiState(playing = true, userActive = false, error = "boom").chromeVisible)
    }

    @Test
    fun `ended keeps the chrome for the next-episode prompt`() {
        assertTrue(PlayerUiState(playing = false, ended = true, userActive = false).chromeVisible)
    }

    @Test
    fun `buffering while idle hides, buffering while active shows`() {
        assertFalse(PlayerUiState(playing = true, buffering = true, userActive = false).chromeVisible)
        assertTrue(PlayerUiState(playing = true, buffering = true, userActive = true).chromeVisible)
    }

    @Test
    fun `progress is clamped and safe with no duration`() {
        assertEquals(0f, PlayerUiState(positionMs = 5_000, durationMs = 0).progress, 0.001f)
        assertEquals(0.5f, PlayerUiState(positionMs = 50, durationMs = 100).progress, 0.001f)
        assertEquals(1f, PlayerUiState(positionMs = 200, durationMs = 100).progress, 0.001f)
    }

    @Test
    fun `seek forward is exact in the middle`() {
        val result = seekBy(positionMs = 10_000, deltaMs = 10_000, durationMs = 60_000)
        assertEquals(SeekResult.SeekedTo(20_000), result)
    }

    @Test
    fun `seek before zero clamps to the start`() {
        val result = seekBy(positionMs = 2_000, deltaMs = -10_000, durationMs = 60_000)
        assertEquals(SeekResult.Clamped(0, "start"), result)
    }

    @Test
    fun `seek past the end clamps to the duration`() {
        val result = seekBy(positionMs = 58_000, deltaMs = 10_000, durationMs = 60_000)
        assertEquals(SeekResult.Clamped(60_000, "end"), result)
    }

    @Test
    fun `seek with unknown duration is ignored rather than guessed`() {
        val result = seekBy(positionMs = 1_000, deltaMs = 10_000, durationMs = 0)
        assertTrue(result is SeekResult.Ignored)
    }
}
```

### `app/src/test/java/dev/nova/tv/player/SourceFailoverTest.kt`

```kotlin
package dev.nova.tv.player

import dev.nova.tv.data.model.Stream
import dev.nova.tv.player.engine.nextFailoverIndex
import org.junit.Assert.assertEquals
import org.junit.Test

/** One dead source must move to the next distinct one, never loop. */
class SourceFailoverTest {

    private val a = Stream(url = "https://a.example/1.m3u8")
    private val b = Stream(url = "https://b.example/1.m3u8")
    private val c = Stream(url = "https://c.example/1.mp4")

    @Test
    fun `moves to the next untried source`() {
        assertEquals(1, nextFailoverIndex(listOf(a, b, c), 0, setOf(0)))
        assertEquals(2, nextFailoverIndex(listOf(a, b, c), 1, setOf(0, 1)))
    }

    @Test
    fun `wraps around to sources before the start`() {
        assertEquals(0, nextFailoverIndex(listOf(a, b, c), 2, setOf(2)))
    }

    @Test
    fun `stops when everything was tried`() {
        assertEquals(-1, nextFailoverIndex(listOf(a, b, c), 2, setOf(0, 1, 2)))
        assertEquals(-1, nextFailoverIndex(emptyList(), 0, emptySet()))
    }

    @Test
    fun `a mirror of the failed url is not a new attempt`() {
        val mirror = a.copy(name = "Mirror")
        assertEquals(2, nextFailoverIndex(listOf(a, mirror, b), 0, setOf(0)))
    }
}
```

### `app/src/test/java/dev/nova/tv/player/StallTrackerTest.kt`

```kotlin
package dev.nova.tv.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StallTrackerTest {

    @Test
    fun `three stalls inside a minute abandon the source`() {
        val t = StallTracker()
        assertFalse(t.note(0))
        assertFalse(t.note(10_000))
        assertTrue(t.note(20_000))
    }

    @Test
    fun `stalls spread over time are tolerated`() {
        val t = StallTracker()
        assertFalse(t.note(0))
        assertFalse(t.note(40_000))
        assertFalse(t.note(110_000))
        t.reset()
        assertFalse(t.note(111_000))
    }
}
```

### `app/src/test/java/dev/nova/tv/player/StreamRankerTest.kt`

```kotlin
package dev.nova.tv.player

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Anti-buffering: rank by whether the host can keep up, not just by resolution. */
class StreamRankerTest {

    private fun s(url: String, title: String, group: String? = null) =
        Stream(url = url, title = title, behaviorHints = group?.let { StreamHints(bingeGroup = it) })

    @Test
    fun `a host that cannot keep up drops below a slower-looking one that can`() {
        val fast = s("https://a.example/720.mp4", "720p 1.0 GB")
        val slow = s("https://b.example/1080.mp4", "1080p 4.0 GB")
        val probes = mapOf(
            fast.url!! to ProbeResult(ok = true, ttfbMs = 200, bytesPerSecond = 2_000_000),
            // 4 GB over 2 h needs ~555 KB/s; this host gives 400 KB/s.
            slow.url!! to ProbeResult(ok = true, ttfbMs = 200, bytesPerSecond = 400_000)
        )
        val ranked = StreamRanker.rank(listOf(slow, fast), StreamRanker.Context(probes = probes, runtimeSeconds = 7200))
        assertEquals(fast.url, ranked.first().url)
    }

    @Test
    fun `failed probes and oversize files are removed`() {
        val dead = s("https://a.example/x.mp4", "1080p")
        val huge = s("https://b.example/y.mp4", "1080p")
        val ok = s("https://c.example/z.mp4", "1080p")
        val probes = mapOf(
            dead.url!! to ProbeResult(ok = false, status = 404),
            huge.url!! to ProbeResult(ok = true, totalBytes = 7L * 1024 * 1024 * 1024)
        )
        val ranked = StreamRanker.rank(listOf(dead, huge, ok), StreamRanker.Context(probes = probes))
        assertEquals(listOf(ok.url), ranked.map { it.url })
    }

    @Test
    fun `the last source's binge group is preferred for the next episode`() {
        val a = s("https://a.example/1.mp4", "1080p", group = "addon-a|1080p")
        val b = s("https://b.example/1.mp4", "1080p", group = "addon-b|1080p")
        val ranked = StreamRanker.rank(listOf(a, b), StreamRanker.Context(preferredGroup = "addon-b|1080p"))
        assertEquals(b.url, ranked.first().url)
    }

    @Test
    fun `headroom and bandwidth seed`() {
        assertNull(StreamRanker.headroom(0, 100, 100))
        assertEquals(2.0, StreamRanker.headroom(1_000, 10, 200)!!, 0.001)
        assertEquals(16_000_000L, StreamRanker.bandwidthEstimate(ProbeResult(ok = true, bytesPerSecond = 2_000_000)))
        assertEquals(0L, StreamRanker.bandwidthEstimate(null))
    }

    @Test
    fun `standard play prefers 720p over 1080p`() {
        val hd = s("https://a.example/1080.mp4", "1080p")
        val standard = s("https://b.example/720.mp4", "720p")
        val ranked = StreamRanker.rank(listOf(hd, standard), StreamRanker.Context())
        assertEquals(standard.url, ranked.first().url)
        assertEquals(70, StreamRanker.qualityPreference("720p", "720p"))
        // An explicit 1080p setting flips the order back.
        val hdPreferred = StreamRanker.rank(
            listOf(hd, standard),
            StreamRanker.Context(preferredQuality = "1080p")
        )
        assertEquals(hd.url, hdPreferred.first().url)
    }

    @Test
    fun `1080p is the sweet spot`() {
        assertTrue(StreamRanker.qualityScore("1080p") > StreamRanker.qualityScore("2160p"))
        assertTrue(StreamRanker.qualityScore("2160p") > StreamRanker.qualityScore("480p"))
    }

    @Test
    fun `content range gives the full size`() {
        assertEquals(123_456_789L, StreamProbe.totalFrom("bytes 0-262143/123456789", 262_144))
        assertEquals(500L, StreamProbe.totalFrom(null, 500))
        assertEquals(0L, StreamProbe.totalFrom("bytes 0-1/*", -1))
    }
}
```

### `app/src/test/java/dev/nova/tv/player/SubtitleStyleTest.kt`

```kotlin
package dev.nova.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleStyleTest {

    @Test
    fun `size, box and height all cycle and wrap`() {
        val style = SubtitleStyle()
        assertEquals(115, style.nextSize().sizePercent)
        assertEquals(75, style.nextBackground().backgroundPercent)
        assertEquals(12, style.nextBottom().bottomPercent)

        val big = SubtitleStyle(sizePercent = SubtitleStyle.SIZES.last())
        assertEquals(SubtitleStyle.SIZES.first(), big.nextSize().sizePercent)
        val seeThrough = SubtitleStyle(backgroundPercent = SubtitleStyle.BACKGROUNDS.last())
        assertEquals(SubtitleStyle.BACKGROUNDS.first(), seeThrough.nextBackground().backgroundPercent)
    }

    @Test
    fun `tones cycle through every preset`() {
        var tone = CaptionTone.CINEMA
        val seen = mutableSetOf(tone)
        repeat(CaptionTone.entries.size - 1) {
            tone = tone.next()
            seen += tone
        }
        assertEquals(CaptionTone.entries.toSet(), seen)
        assertEquals(CaptionTone.CINEMA, tone.next())
    }

    @Test
    fun `labels say what the setting is`() {
        val style = SubtitleStyle(sizePercent = 130, backgroundPercent = 0, bottomPercent = 12)
        assertEquals("130%", style.sizeLabel)
        assertEquals("No box", style.backgroundLabel)
        assertEquals("12% up", style.bottomLabel)
    }

    @Test
    fun `unknown saved tone falls back to cinema`() {
        assertEquals(CaptionTone.CINEMA, CaptionTone.fromString("nonsense"))
        assertTrue(SubtitleStyle.from(100, 55, 8, "OUTLINE").tone == CaptionTone.OUTLINE)
        assertEquals(SubtitleStyle(), SubtitleStyle.from(100, 55, 8, null))
    }
}
```

### `app/src/test/java/dev/nova/tv/player/engine/ServerEngineTest.kt`

```kotlin
package dev.nova.tv.player.engine

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ServerEngine decision rules: decayed request health, lock, stall blame, seekability. */
class ServerEngineTest {

    private val t0 = 1_000_000L
    private val half = ServerEngine.HALF_LIFE_MS

    private fun stream(url: String = "https://cdn.example/movie/master.m3u8") = Stream(url = url)

    // -- health ---------------------------------------------------------------

    @Test
    fun `success adds ten and a network failure subtracts twenty five`() {
        val engine = ServerEngine()
        val s = stream()
        engine.noteSuccess(s, t0)
        assertEquals(10, engine.score(s, t0))
        engine.noteNetworkFailure(s, t0)
        assertEquals(-15, engine.score(s, t0))
    }

    @Test
    fun `one network failure makes a request known bad`() {
        val engine = ServerEngine()
        val s = stream()
        assertFalse(engine.isKnownBad(s, t0))
        engine.noteNetworkFailure(s, t0)
        assertEquals(ServerEngine.KNOWN_BAD_SCORE, engine.score(s, t0))
        assertTrue(engine.isKnownBad(s, t0))
    }

    @Test
    fun `stalls count, but less than failures`() {
        val engine = ServerEngine()
        val s = stream()
        engine.noteStall(s, t0)
        assertEquals(-15, engine.score(s, t0))
        assertFalse(engine.isKnownBad(s, t0))
    }

    @Test
    fun `health decays with a ten minute half life and then expires`() {
        val engine = ServerEngine()
        val s = stream()
        engine.noteNetworkFailure(s, t0)
        engine.noteNetworkFailure(s, t0)
        assertEquals(-50, engine.score(s, t0))
        assertEquals(-25, engine.score(s, t0 + half))
        assertEquals(-12, engine.score(s, t0 + half * 2))
        assertEquals(0, engine.score(s, t0 + half * 5))
        assertFalse(engine.isKnownBad(s, t0 + half * 5))
    }

    @Test
    fun `headers are part of the request identity`() {
        val engine = ServerEngine()
        val url = "https://cdn.example/movie/master.m3u8"
        val bare = Stream(url = url)
        val headed = Stream(
            url = url,
            behaviorHints = StreamHints(proxyHeaders = ProxyHeaders(mapOf("Referer" to "https://site.example/")))
        )
        engine.noteNetworkFailure(bare, t0)
        assertTrue(engine.isKnownBad(bare, t0))
        assertFalse(engine.isKnownBad(headed, t0))
        assertEquals(0, engine.score(headed, t0))
    }

    @Test
    fun `null and blank streams score zero`() {
        val engine = ServerEngine()
        assertEquals(0, engine.score(null, t0))
        assertEquals(0, engine.score(Stream(url = ""), t0))
        assertEquals(0, engine.score(Stream(), t0))
    }

    // -- batch acceptance -------------------------------------------------------

    @Test
    fun `a batch needs one playable not known bad source`() {
        val engine = ServerEngine()
        val good = stream()
        val bad = stream("https://cdn.example/other/master.m3u8")
        engine.noteNetworkFailure(bad, t0)

        assertFalse(engine.acceptBatch(emptyList(), t0))
        assertFalse(engine.acceptBatch(listOf(bad), t0))
        assertTrue(engine.acceptBatch(listOf(bad, good), t0))
        assertTrue(engine.acceptBatch(listOf(good), t0))
    }

    // -- lock -------------------------------------------------------------------

    @Test
    fun `lock holds for the exact request only`() {
        val engine = ServerEngine()
        val chosen = stream()
        val other = stream("https://cdn.example/other/master.m3u8")

        assertFalse(engine.hasLock)
        assertFalse(engine.isLocked(chosen))

        engine.lock(chosen)
        assertTrue(engine.hasLock)
        assertTrue(engine.isLocked(chosen))
        assertFalse(engine.isLocked(other))
        assertFalse(engine.isLocked(null))

        engine.unlock()
        assertFalse(engine.hasLock)
        assertFalse(engine.isLocked(chosen))
    }

    @Test
    fun `reset for a new title drops the lock but keeps health`() {
        val engine = ServerEngine()
        val s = stream()
        engine.lock(s)
        engine.noteNetworkFailure(s, t0)
        engine.resetForTitle()
        assertFalse(engine.hasLock)
        assertTrue(engine.isKnownBad(s, t0))
    }

    // -- stall adjudication -----------------------------------------------------

    @Test
    fun `stall blame needs a link that could have carried the stream`() {
        val engine = ServerEngine()
        // Unknown measurement keeps the blame-path (probed source, no evidence).
        assertTrue(engine.blameStall(0L, 8_000_000L))
        assertTrue(engine.blameStall(10_000_000L, 0L))
        // Measured link at/above 75% of the stream's need: the source is blamed.
        assertTrue(engine.blameStall(8_000_000L, 8_000_000L))
        assertTrue(engine.blameStall(6_000_000L, 8_000_000L))
        // Link too slow to carry it: not the source's fault.
        assertFalse(engine.blameStall(5_900_000L, 8_000_000L))
        assertFalse(engine.blameStall(1_000_000L, 8_000_000L))
    }

    @Test
    fun `only network reasons count as failures`() {
        val engine = ServerEngine()
        assertTrue(engine.isNetworkFailure(ServerEngine.REASON_NETWORK))
        assertTrue(engine.isNetworkFailure(ServerEngine.REASON_TIMEOUT))
        assertTrue(engine.isNetworkFailure(ServerEngine.REASON_BAD_HTTP))
        assertFalse(engine.isNetworkFailure("decode"))
        assertFalse(engine.isNetworkFailure(""))
    }

    // -- seekability ------------------------------------------------------------

    @Test
    fun `seekability is remembered per host and shared across signed urls`() {
        val engine = ServerEngine()
        val first = stream("https://cdn.example/movie/master.m3u8?token=aaa")
        val second = stream("https://cdn.example/movie/master.m3u8?token=bbb")
        assertNull(engine.seekable(first))

        engine.noteSeek(first, honoured = true)
        assertEquals(true, engine.seekable(second))
    }

    @Test
    fun `seekability ignores the www prefix`() {
        val engine = ServerEngine()
        engine.noteSeek(stream("https://www.cdn.example/x.m3u8"), honoured = false)
        assertEquals(false, engine.seekable(stream("https://cdn.example/x.m3u8")))
    }
}
```

### `app/src/test/java/dev/nova/tv/player/preload/ContentRangeTest.kt`

```kotlin
package dev.nova.tv.player.preload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContentRangeTest {
    @Test
    fun `reads the total from a 206 content range`() {
        assertEquals(4_294_967_296L, FragmentPreloader.parseContentRangeTotal("bytes 0-0/4294967296"))
    }

    @Test
    fun `unknown or missing totals are rejected`() {
        assertNull(FragmentPreloader.parseContentRangeTotal("bytes 0-0/*"))
        assertNull(FragmentPreloader.parseContentRangeTotal(null))
        assertNull(FragmentPreloader.parseContentRangeTotal("garbage"))
        assertNull(FragmentPreloader.parseContentRangeTotal("bytes 0-0/0"))
    }
}
```

### `app/src/test/java/dev/nova/tv/player/preload/FragmentPlanTest.kt`

```kotlin
package dev.nova.tv.player.preload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FragmentPlanTest {

    private val gb = 1024L * 1024 * 1024
    private val hour = 3_600_000L

    @Test
    fun `window starts at the fragment holding the playhead and covers the default ten minutes`() {
        val w = FragmentPlan.window(positionMs = 30 * 60_000L, durationMs = 2 * hour, totalBytes = 4 * gb)
        val first = FragmentPlan.byteAt(30 * 60_000L, 4 * gb, 2 * hour)
        assertTrue(w.first() <= first && first < w.first() + FragmentPlan.FRAGMENT_BYTES)
        val covered = FragmentPlan.aheadMs(w.size * FragmentPlan.FRAGMENT_BYTES, 4 * gb, 2 * hour)
        assertTrue("covers ~600 s, got $covered", covered in 600_000L..610_000L)
        assertEquals(0, w.first() % FragmentPlan.FRAGMENT_BYTES)
        // An explicit depth is still honoured.
        val five = FragmentPlan.window(30 * 60_000L, 2 * hour, 4 * gb, aheadMs = 300_000L)
        val fiveCovered = FragmentPlan.aheadMs(five.size * FragmentPlan.FRAGMENT_BYTES, 4 * gb, 2 * hour)
        assertTrue("covers ~300 s, got $fiveCovered", fiveCovered in 300_000L..310_000L)
    }

    @Test
    fun `window stops at the end of the file`() {
        val total = 10L * FragmentPlan.FRAGMENT_BYTES + 5
        val w = FragmentPlan.window(positionMs = 99_000, durationMs = 100_000, totalBytes = total)
        assertTrue(w.last() < total)
        assertEquals(5, FragmentPlan.fragmentLength(w.last(), total))
    }

    @Test
    fun `unknown size or duration means no plan`() {
        assertTrue(FragmentPlan.window(0, 0, gb).isEmpty())
        assertTrue(FragmentPlan.window(0, hour, 0).isEmpty())
    }

    @Test
    fun `modes cycle off, preload, multi`() {
        assertEquals(PreloadMode.ON, PreloadMode.OFF.next())
        assertEquals(PreloadMode.MULTI, PreloadMode.ON.next())
        assertEquals(PreloadMode.OFF, PreloadMode.MULTI.next())
        assertEquals(1..1, PreloadMode.ON.workers)
        assertEquals(FragmentPlan.MAX_WORKERS, PreloadMode.MULTI.workers.last)
    }

    @Test
    fun `governor adds connections while speed rises and stops when it does not`() {
        val g = WorkerGovernor(PreloadMode.MULTI.workers)
        val start = g.workers
        repeat(WorkerGovernor.SAMPLES_PER_TEST) { g.onRound(1_000_000.0) }
        assertEquals(start + 1, g.workers)
        repeat(WorkerGovernor.SAMPLES_PER_TEST) { g.onRound(2_000_000.0) }
        assertEquals(start + 2, g.workers)
        repeat(WorkerGovernor.SAMPLES_PER_TEST) { g.onRound(2_010_000.0) }
        assertEquals(start + 2, g.workers)
        assertFalse(g.testing)
    }

    @Test
    fun `governor never exceeds six and drops one on failure`() {
        val g = WorkerGovernor(PreloadMode.MULTI.workers)
        var speed = 1.0
        repeat(40) { speed *= 2; g.onRound(speed) }
        assertEquals(FragmentPlan.MAX_WORKERS, g.workers)
        assertEquals(FragmentPlan.MAX_WORKERS - 1, g.onFailure())
        assertTrue(g.testing)
    }

    @Test
    fun `single preload keeps one connection`() {
        val g = WorkerGovernor(PreloadMode.ON.workers)
        repeat(9) { g.onRound(1e6 * (it + 1)) }
        assertEquals(1, g.workers)
    }

    @Test
    fun `depth grows with spare bandwidth and fills the rest on a fast link`() {
        val total = 4 * gb
        val duration = 2 * hour
        val bitrate = FragmentPlan.bytesPerMs(total, duration) * 1000
        // No measurement yet: the base ten minutes.
        assertEquals(FragmentPlan.AHEAD_MS, FragmentPlan.depthMs(0, duration, total, 0))
        // A link that only just keeps up gets the base window.
        assertEquals(FragmentPlan.AHEAD_MS, FragmentPlan.depthMs(0, duration, total, bitrate.toLong()))
        // A little spare bandwidth doubles the depth.
        assertEquals(FragmentPlan.AHEAD_MS * 2, FragmentPlan.depthMs(0, duration, total, (bitrate * 1.6).toLong()))
        // Twice the bitrate gets three times the depth.
        assertEquals(FragmentPlan.AHEAD_MS * 3, FragmentPlan.depthMs(0, duration, total, (bitrate * 2.1).toLong()))
        // Three times the bitrate stores everything ahead.
        assertEquals(duration, FragmentPlan.depthMs(0, duration, total, (bitrate * 3.2).toLong()))
        // Never past the end of the film.
        assertEquals(600_000L, FragmentPlan.depthMs(duration - 600_000L, duration, total, (bitrate * 3.2).toLong()))
    }

    @Test
    fun `head window fills the opening fragments before duration is known`() {
        val total = 100L * FragmentPlan.FRAGMENT_BYTES
        val head = FragmentPlan.headStarts(0, total)
        assertEquals(FragmentPlan.HEAD_FRAGMENTS, head.size)
        assertEquals(0L, head.first())
        assertEquals(FragmentPlan.FRAGMENT_BYTES, head[1])
        // Advanced cursor skips what is already on disk.
        assertEquals(FragmentPlan.FRAGMENT_BYTES * 2, FragmentPlan.headStarts(FragmentPlan.FRAGMENT_BYTES * 2, total).first())
        // And it stops at the end of a short file.
        assertTrue(FragmentPlan.headStarts(0, FragmentPlan.FRAGMENT_BYTES + 10).size == 2)
    }

    @Test
    fun `fragments shrink after repeated range failures`() {
        assertEquals(2L * 1024 * 1024, FragmentPlan.fragmentBytesFor(0))
        assertEquals(1024L * 1024, FragmentPlan.fragmentBytesFor(1))
        assertEquals(512L * 1024, FragmentPlan.fragmentBytesFor(2))
        assertEquals(256L * 1024, FragmentPlan.fragmentBytesFor(99))
    }

    @Test
    fun `preload percent reflects the stored part of the target depth`() {
        assertEquals(50, FragmentPlan.percentAhead(300_000, 600_000))
        assertEquals(100, FragmentPlan.percentAhead(600_000, 600_000))
        assertEquals(0, FragmentPlan.percentAhead(0, 0))
        assertEquals(100, FragmentPlan.percentAhead(900_000, 600_000))
    }

    @Test
    fun `cache budget is a third of free space within limits`() {
        assertEquals(256L * 1024 * 1024, PreloadCache.budgetFor(100L * 1024 * 1024))
        assertEquals(1L * gb, PreloadCache.budgetFor(3 * gb))
        assertEquals(2L * gb, PreloadCache.budgetFor(60 * gb))
    }
}
```

### `app/src/test/java/dev/nova/tv/ui/nav/NovaNavTest.kt`

```kotlin
package dev.nova.tv.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Test

/** BACK peels exactly one layer, top of the stack first. */
class NovaNavTest {

    private fun snap(
        atHome: Boolean = true,
        detail: Boolean = false,
        playing: Boolean = false,
        panel: Boolean = false,
        chrome: Boolean = false,
        query: Boolean = false
    ) = NavSnapshot(atHome, detail, playing, panel, chrome, query)

    @Test
    fun `panel closes before the player`() {
        assertEquals(BackAction.CLOSE_PLAYER_PANEL, resolveBack(snap(detail = true, playing = true, panel = true, chrome = true)))
    }

    @Test
    fun `first back while watching only reveals the controls`() {
        assertEquals(BackAction.SHOW_PLAYER_CHROME, resolveBack(snap(detail = true, playing = true, chrome = false)))
        assertEquals(BackAction.STOP_PLAYBACK, resolveBack(snap(detail = true, playing = true, chrome = true)))
    }

    @Test
    fun `detail closes before the route changes`() {
        assertEquals(BackAction.CLOSE_DETAIL, resolveBack(snap(atHome = false, detail = true, query = true)))
    }

    @Test
    fun `route level clears the query, then goes home, then exits`() {
        assertEquals(BackAction.CLEAR_QUERY, resolveBack(snap(atHome = false, query = true)))
        assertEquals(BackAction.GO_HOME, resolveBack(snap(atHome = false)))
        assertEquals(BackAction.EXIT, resolveBack(snap()))
    }

    @Test
    fun `a panel flag without playback is ignored`() {
        assertEquals(listOf(Layer.ROUTE), snap(panel = true).stack)
    }
}
```
