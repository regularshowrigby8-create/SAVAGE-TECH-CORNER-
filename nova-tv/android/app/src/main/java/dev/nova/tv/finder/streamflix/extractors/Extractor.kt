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
    protected val sf: SfClient = SfClient(http)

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
                val responseBody = SfClient(http).get(link)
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
