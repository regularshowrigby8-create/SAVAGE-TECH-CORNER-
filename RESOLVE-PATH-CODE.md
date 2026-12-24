# Device resolve path - exact source

Verbatim from branch `arena/d8921aa9-savage-tech-corner`, for device-failure inspection.
The check-on-click path: picked server entry -> ServerPlaybackEngine -> ExtractorRegistry dispatch -> extractor.

---

## 1. player/engine/ServerPlaybackEngine.kt

Path: `nova-tv/android/app/src/main/java/dev/nova/tv/player/engine/ServerPlaybackEngine.kt` (123 lines)

```kotlin
package dev.nova.tv.player.engine

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.streamflix.extractors.ExtractorRegistry
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.WebsiteRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Server playback engine (§58): the resolver behind the native-server
 * source entries. Picking an unchecked server entry runs the title
 * check here: does this server carry this title/episode, and what is
 * the media behind its embed?
 *
 * §58 rewiring: the pre-§58 ladder (embed services -> WebView -> the
 * imported MoonGetter engine -> tier-1 host extractors -> tier-2
 * provider protocols -> full website chain) is scrapped. Resolution
 * is now the single Streamflix registry dispatch: the embed URL goes
 * to the extractor that owns its host (4-pass match), and its
 * [Video] — source + subtitles + full playback headers — shapes the
 * returned [Stream]. MoonGetter's 33 file-host protocols survive as
 * registry extractors (StreamWish/VOE/Filemoon/DoodStream/...); its
 * engine, stages and budget splits are gone.
 *
 * Contract unchanged: [resolve] returns the entry reshaped onto the
 * resolved media URL (checked tag, extractor headers), or null when
 * the server does not carry the title (the "does this server have
 * it" title check). It never throws except on cancellation.
 */
class ServerPlaybackEngine(
    private val registry: ExtractorRegistry
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * One extraction per embed URL at a time (§52): the background
     * warm-up and a user pick of the same server join the same
     * in-flight work instead of racing two extractions.
     */
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, Deferred<Stream?>>()

    suspend fun resolve(entry: Stream): Stream? {
        val embed = entry.url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val mine = scope.async { resolveNow(entry) }
        val prior = inFlight.putIfAbsent(embed, mine)
        if (prior != null) {
            mine.cancel()
            return prior.await()
        }
        return try {
            mine.await()
        } finally {
            inFlight.remove(embed, mine)
        }
    }

    private suspend fun resolveNow(entry: Stream): Stream? {
        val embed = entry.url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val video = try {
            withTimeoutOrNull(OVERALL_TIMEOUT_MS) {
                // The entry's display name rides along for registry
                // pass 4 (server-name match) when the URL's host has
                // rotated away from every registered prefix.
                val server = Video.Server(
                    id = entry.behaviorHints?.bingeGroup?.removePrefix("website:native:") ?: embed,
                    name = entry.name.orEmpty(),
                    src = ""
                )
                runCatching { registry.extract(embed, server) }.getOrNull()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        if (video.source.isBlank()) return null
        val headers = buildMap {
            putAll(video.headers.orEmpty())
            if (keys.none { it.equals("Referer", ignoreCase = true) }) {
                put("Referer", originOf(embed))
            }
            if (keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                put("User-Agent", WebsiteRules.BROWSER_UA)
            }
        }
        val shaped = entry.copy(
            url = video.source,
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(request = headers),
                bingeGroup = CHECKED_GROUP
            ),
            videoSubtitles = video.subtitles.map { sub ->
                SubtitleRef(id = sub.label, url = sub.file, lang = sub.label)
            }
        )
        // A "resolved" link that still classifies as a page is not media:
        // the server does not carry the title as far as anyone can tell.
        return shaped.takeUnless { FinderRules.classifyStream(it) is FinderRules.Verdict.Rejected }
    }

    private fun originOf(url: String): String {
        val u = url.toHttpUrlOrNull() ?: return url
        return "${u.scheme}://${u.host}/"
    }

    companion object {
        /** Whole check budget: a click should answer in seconds, not minutes. */
        const val OVERALL_TIMEOUT_MS = 30_000L
        /** Resolved server streams join the primary tier like imports do. */
        const val CHECKED_GROUP = "website:direct:checked"
    }
}
```

---

## 2. finder/streamflix/extractors/Extractor.kt

Path: `nova-tv/android/app/src/main/java/dev/nova/tv/finder/streamflix/extractors/Extractor.kt` (262 lines)

```kotlin
package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/**
 * Streamflix's extractor contract + registry, ported 1:1 (§58).
 *
 * Upstream (`BLACKBOXandroid/streamflix`, extractors/Extractor.kt):
 * one flat list mixing TMDB embed services and file hosts; dispatch
 * is a 4-pass match — exact mainUrl/alias prefix, namespace-only,
 * rotating-domain regex, finally server-name contains — behind a
 * universal mysync bridge pre-pass. Nova keeps that shape verbatim;
 * the only adaptations are plumbing: instances are built with Nova's
 * guarded [HttpClient] (Streamflix builds per-file Retrofit clients)
 * and Log lines are dropped.
 */
abstract class Extractor(
    val http: HttpClient,
    /** WebView sniff hook for JS-player hosts (VidLink-class); null on JVM/harness. */
    protected val webSniff: (suspend (String) -> List<Pair<String, String>>)? = null
) {
    abstract val name: String
    abstract val mainUrl: String
    open val aliasUrls: List<String> = emptyList()
    open val rotatingDomain: List<Regex> = emptyList()

    /** Nova HTTP adapter (Retrofit/Jsoup-converter replacement). */

    /**
     * The owning registry, wired by [ExtractorRegistry] after
     * construction. Extractors whose protocol ends at an unknown host
     * (PrimeSrc's API link hop) re-dispatch through it — the Nova
     * equivalent of upstream's `Extractor.extract(...)` companion call.
     */
    internal var dispatchRegistry: ExtractorRegistry? = null

    protected suspend fun dispatch(link: String): Video =
        dispatchRegistry?.extract(link)
            ?: throw Exception("No registry wired for extractor $name")

    // THIS is the main method all subclasses must implement
    abstract suspend fun extract(link: String): Video

    // THIS is a convenience helper
    open suspend fun extract(link: String, server: Video.Server? = null): Video {
        return extract(link)
    }
}

/**
 * The registry: Streamflix's 98-entry list in upstream order, then
 * Nova's own additions (§57 protocols Streamflix never carried):
 * VidFast (cloudnestra), MultiEmbed (Hunter), Smashy (marker-strip),
 * PStream + MovieSrc (WebView sniff). Frembed joins as a registered
 * extractor (upstream only wires it through its FR provider).
 */
class ExtractorRegistry(
    private val http: HttpClient,
    webSniff: (suspend (String) -> List<Pair<String, String>>)? = null
) {
    val extractors: List<Extractor> = listOf(
        RabbitstreamExtractor(http),
        RabbitstreamExtractor.MegacloudExtractor(http),
        RabbitstreamExtractor.DokicloudExtractor(http),
        RabbitstreamExtractor.PremiumEmbedingExtractor(http),
        UpzoneExtractor(http),
        StreamhubExtractor(http),
        VtubeExtractor(http),
        NuuploadExtractor(http),
        VoeExtractor(http),
        StreamtapeExtractor(http),
        VidozaExtractor(http),
        VidsrcToExtractor(http),
        VidplayExtractor(http),
        NekostreamExtractor(http),
        FilemoonExtractor(http),
        VidplayExtractor.MyCloud(http),
        VidplayExtractor.VidplayOnline(http),
        MyFileStorageExtractor(http),
        MoflixExtractor(http),
        MStreamDayExtractor(http),
        VidsrcNetExtractor(http),
        StreamWishExtractor(http),
        StreamWishExtractor.UqloadsXyz(http),
        StreamWishExtractor.SwishExtractor(http),
        StreamWishExtractor.HlswishExtractor(http),
        StreamWishExtractor.PlayerwishExtractor(http),
        StreamWishExtractor.SwiftPlayersExtractor(http),
        TwoEmbedExtractor(http),
        ChillxExtractor(http),
        ChillxExtractor.JeanExtractor(http),
        MoviesapiExtractor(http),
        CloseloadExtractor(http),
        LuluVdoExtractor(http),
        DoodLaExtractor(http),
        DoodLaExtractor.DoodLiExtractor(http),
        VidPlyExtractor(http),
        MagaSavorExtractor(http),
        VidMoLyExtractor(http),
        VidMoLyExtractor.ToDomain(http),
        VideoSibNetExtractor(http),
        SaveFilesExtractor(http),
        BigWarpExtractor(http),
        DoodLaExtractor.DoodExtractor(http),
        LoadXExtractor(http),
        VidHideExtractor(http),
        VeevExtractor(http),
        RidooExtractor(http),
        USTRExtractor(http),
        VidGuardExtractor(http),
        OkruExtractor(http),
        StreamSBExtractor(http),
        Mp4UploadExtractor(http),
        StreamlareExtractor(http),
        NinjaStreamExtractor(http),
        UchExtractor(http),
        VixSrcExtractor(http),
        GoodstreamExtractor(http),
        LamovieExtractor(http),
        UqloadExtractor(http),
        MailRuExtractor(http),
        MixDropExtractor(http),
        SupervideoExtractor(http),
        DroploadExtractor(http),
        RpmvidExtractor(http),
        YourUploadExtractor(http),
        PlusPomlaExtractor(http),
        OneuploadExtractor(http),
        FsvidExtractor(http),
        GoogleDriveExtractor(http),
        PcloudExtractor(http),
        AmazonDriveExtractor(http),
        VidzyExtractor(http),
        GuploadExtractor(http),
        StreamUpExtractor(http),
        EinschaltenExtractor(http),
        VidLinkExtractor(http, webSniff),
        VidsrcRuExtractor(http, webSniff),
        VidflixExtractor(http),
        VidrockExtractor(http),
        VideasyExtractor(http),
        VidzeeExtractor(http),
        VidnestExtractor(http),
        PrimeSrcExtractor(http),
        VidoraExtractor(http),
        GxPlayerExtractor(http),
        UpZurExtractor(http),
        DailymotionExtractor(http),
        ApiVoirFilmExtractor(http),
        StreamixExtractor(http),
        ShareCloudyExtractor(http),
        StreamrubyExtractor(http),
        VidaraExtractor(http),
        VidsonicExtractor(http),
        HxfileExtractor(http),
        ZillaExtractor(http),
        PDrainExtractor(http),
        MaxstreamExtractor(http),
        VidxGoExtractor(http),
        // Nova additions (§57): hosts Streamflix has no extractor for.
        FrembedExtractor(http),
        VidFastExtractor(http),
        MultiEmbedExtractor(http),
        SmashyExtractor(http),
        PStreamExtractor(http, webSniff),
        MovieSrcExtractor(http, webSniff)
    )

    init {
        extractors.forEach { it.dispatchRegistry = this }
    }

    /** URL passes (1-3) only: does any registered extractor claim this URL? */
    fun supports(link: String): Boolean = findByUrl(link) != null

    private fun findByUrl(link: String): Extractor? {
        val urlRegex = Regex("^(https?://)?(www\\.)?")
        val compareUrl = link.lowercase().replace(urlRegex, "")

        // Pass 1: exact mainUrl / alias prefix.
        for (extractor in extractors) {
            if (compareUrl.startsWith(extractor.mainUrl.replace(urlRegex, ""))) {
                return extractor
            } else {
                for (aliasUrl in extractor.aliasUrls) {
                    if (compareUrl.startsWith(aliasUrl.lowercase().replace(urlRegex, ""))) {
                        return extractor
                    }
                }
            }
        }

        // Pass 2: namespace-only (scheme/www/TLD stripped).
        val namespaceRegex = Regex("^(https?://)?(www\\.)?(.*?)(\\.[a-z]+)")
        for (extractor in extractors) {
            if (compareUrl.startsWith(extractor.mainUrl.replace(namespaceRegex, "$3"))) {
                return extractor
            } else {
                for (aliasUrl in extractor.aliasUrls) {
                    if (compareUrl.startsWith(aliasUrl.replace(namespaceRegex, "$3"))) {
                        return extractor
                    }
                }
            }
        }

        // Pass 3: rotating-domain regexes.
        for (extractor in extractors) {
            if (extractor.rotatingDomain.any { it.containsMatchIn(compareUrl) }) {
                return extractor
            }
        }
        return null
    }

    suspend fun extract(link: String, server: Video.Server? = null): Video {
        var finalLink = link

        // 1. UNIVERSAL BRIDGE (StreamHG/Sync/Cuevana): resolves BEFORE
        // dispatch because the bridge host belongs to no extractor.
        if (link.contains("mysync.mov/stream/")) {
            try {
                val responseBody = http.get(link)
                val redirectUrl = responseBody.substringAfter("window.location.replace(\"", "")
                    .substringBefore("\"")
                    .ifEmpty {
                        responseBody.substringAfter("window.location.href = \"", "")
                            .substringBefore("\"")
                    }
                    .ifEmpty {
                        responseBody.substringAfter("src=\"", "").substringBefore("\"")
                    }

                if (redirectUrl.isNotEmpty() && redirectUrl.startsWith("http")) {
                    finalLink = redirectUrl
                }
            } catch (e: Exception) {
                // Bridge is best-effort; dispatch below will fail cleanly.
            }
        }

        var foundExtractor = findByUrl(finalLink)

        // Pass 4: server.name contains extractor.name.
        if (foundExtractor == null) {
            val serverName = (server?.name?.lowercase() ?: "")
            if (serverName.isNotEmpty()) {
                foundExtractor = extractors.firstOrNull {
                    serverName.contains(it.name.lowercase())
                }
            }
        }

        foundExtractor?.let { extractor ->
            val video = extractor.extract(finalLink, server)
            return video
        }

        throw Exception("No extractors found for URL: $finalLink")
    }
}
```
