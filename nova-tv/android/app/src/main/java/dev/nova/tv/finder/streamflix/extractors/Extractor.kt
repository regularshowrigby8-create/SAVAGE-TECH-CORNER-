package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.DiagTrace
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
    webSniff: (suspend (String) -> List<Pair<String, String>>)? = null,
    webSniffRich: (suspend (String) -> List<dev.nova.tv.finder.website.ResolvedMedia>)? = null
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
        VidsrcNetExtractor(http, webSniff),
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
        VidLinkExtractor(http, webSniff),
        VidsrcRuExtractor(http, webSniff),
        VidflixExtractor(http),
        VidrockExtractor(http),
        VideasyExtractor(http),
        VidzeeExtractor(http),
        VidnestExtractor(http, webSniff),
        PrimeSrcExtractor(http),
        VidoraExtractor(http),
        GxPlayerExtractor(http),
        UpZurExtractor(http),
        DailymotionExtractor(http),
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
        // Nova additions (§57 + verified 2026 direct APIs + FMHY English embed roster).
        VidSparkExtractor(http, webSniff),
        ChqExtractor(http),
        Net27Extractor(http),
        VidFastExtractor(http, webSniff),
        MultiEmbedExtractor(http),
        SmashyExtractor(http, webSniff),
        PStreamExtractor(http, webSniff),
        MovieSrcExtractor(http, webSniff),
        FmhyEmbedSniffExtractor(http, webSniff, webSniffRich)
    )

    /** Precomputed normalized host -> extractor entries for deterministic pass 1 matching. */
    private val hostEntries: List<HostEntry>

    private data class HostEntry(val host: String, val pathPrefix: String, val extractor: Extractor)

    init {
        extractors.forEach { it.dispatchRegistry = this }
        val built = ArrayList<HostEntry>(extractors.size * 2)
        val seen = HashMap<String, Extractor>()
        for (ext in extractors) {
            for (raw in listOf(ext.mainUrl) + ext.aliasUrls) {
                val (h, p) = hostAndPath(raw)
                if (h.isEmpty()) continue
                val key = "$h|$p"
                val prior = seen.putIfAbsent(key, ext)
                if (prior != null && prior.name != ext.name) {
                    val sameFamily = prior.javaClass.isAssignableFrom(ext.javaClass) ||
                        ext.javaClass.isAssignableFrom(prior.javaClass) ||
                        (prior.javaClass.enclosingClass != null &&
                            prior.javaClass.enclosingClass == ext.javaClass.enclosingClass)
                    val isFallbackOverlap = prior.name.equals("FMHY Embed", ignoreCase = true) ||
                        ext.name.equals("FMHY Embed", ignoreCase = true)
                    if (!sameFamily && !isFallbackOverlap) {
                        DiagTrace.log("REG", "duplicate host mapping '$h$p' (${prior.name} vs ${ext.name})")
                    }
                }
                built.add(HostEntry(h, p, ext))
            }
        }
        hostEntries = built
    }

    /** URL passes (1-3) only: does any registered extractor claim this URL? */
    fun supports(link: String): Boolean = findByUrl(link) != null

    private fun hostAndPath(raw: String): Pair<String, String> {
        val cleaned = raw.trim().lowercase()
        val withScheme = if ("://" in cleaned) cleaned else "https://$cleaned"
        return runCatching {
            val uri = java.net.URI(withScheme)
            val host = uri.host?.lowercase()?.removePrefix("www.")?.trimEnd('.').orEmpty()
            val path = uri.rawPath.orEmpty().trimEnd('/')
            host to path
        }.getOrElse {
            val stripped = cleaned.replace(Regex("^(https?://)?(www\\.)?"), "")
            val h = stripped.substringBefore('/').substringBefore('?').substringBefore('#').trimEnd('.')
            val rest = stripped.substringAfter('/', "").substringBefore('?').substringBefore('#').trimEnd('/')
            h to (if (rest.isEmpty()) "" else "/$rest")
        }
    }

    private fun findByUrlTraced(link: String): Pair<Extractor, Int>? {
        val urlRegex = Regex("^(https?://)?(www\\.)?")
        val compareUrl = link.lowercase().replace(urlRegex, "")
        val (targetHost, targetPath) = hostAndPath(link)

        // Pass 1: exact normalized host match (respecting non-root path prefix
        // if an extractor declared one). Prevents vidsrc.to.evil.com from
        // matching vidsrc.to via substring prefix.
        if (targetHost.isNotEmpty()) {
            for (entry in hostEntries) {
                if (targetHost == entry.host) {
                    if (entry.pathPrefix.isEmpty() || targetPath.startsWith(entry.pathPrefix)) {
                        return entry.extractor to 1
                    }
                }
            }
        }

        // Pass 2: namespace-only match on a strict label boundary.
        // Skips bare/short names like "uch" or "ninjastream" unless they match
        // a full host label (prevents false matches against unrelated domains).
        if (targetHost.isNotEmpty()) {
            val targetLabel = targetHost.substringBefore('.')
            for (extractor in extractors) {
                val urls = listOf(extractor.mainUrl) + extractor.aliasUrls
                for (raw in urls) {
                    val (extHost, _) = hostAndPath(raw)
                    if (extHost.isEmpty()) continue
                    val extLabel = extHost.substringBefore('.')
                    if (extLabel.length >= 3 && targetLabel == extLabel) {
                        return extractor to 2
                    }
                }
            }
        }

        // Pass 3: rotating-domain regexes.
        for (extractor in extractors) {
            if (extractor.rotatingDomain.any { it.containsMatchIn(compareUrl) }) {
                return extractor to 3
            }
        }

        // Pass 4: dynamically registered live-verified hosts (from nova_verified_100.json / feeds)
        // fall through to FMHY Embed WebView sniff instead of dying instantly with NO_EXTRACTOR.
        if (targetHost.isNotEmpty() && FmhySniffHosts.supportsDynamicHost(targetHost)) {
            val fmhy = extractors.firstOrNull { it is FmhyEmbedSniffExtractor }
            if (fmhy != null) return fmhy to 4
        }
        return null
    }

    private fun findByUrl(link: String): Extractor? = findByUrlTraced(link)?.first

    suspend fun extract(link: String, server: Video.Server? = null): Video {
        DiagTrace.log("REG", "extract in " + DiagTrace.urlPreview(link) + " server=" + (server?.name ?: "-") + "/" + (server?.id ?: "-"))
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
                    DiagTrace.log("REG", "mysync bridge -> " + DiagTrace.urlPreview(finalLink))
                }
            } catch (e: Exception) {
                // Bridge is best-effort; dispatch below will fail cleanly.
            }
        }

        val extractStart = System.nanoTime()
        val traced = findByUrlTraced(finalLink)
        var foundExtractor = traced?.first
        var pass = traced?.second ?: 0

        // Pass 4 (explicit fallback): exact server name match first, then contains.
        if (foundExtractor == null) {
            val serverName = (server?.name?.trim()?.lowercase() ?: "")
            if (serverName.isNotEmpty()) {
                foundExtractor = extractors.firstOrNull {
                    it.name.lowercase() == serverName
                } ?: extractors.firstOrNull {
                    it.name.length >= 4 && serverName.contains(it.name.lowercase())
                }
                if (foundExtractor != null) {
                    pass = 4
                    DiagTrace.log("REG", "pass=4 fallback matched server='$serverName' -> ${foundExtractor.name} for ${DiagTrace.urlPreview(finalLink)}")
                }
            }
        }

        if (foundExtractor == null) {
            val missHost = hostAndPath(finalLink).first.ifEmpty { finalLink }
            DiagTrace.log("REG", "extract " + DiagTrace.urlPreview(finalLink) + " -> NO MATCH host=$missHost server=" + (server?.name ?: "-"))
            throw Exception("No extractors found for host '$missHost' (URL: $finalLink)")
        }
        val extractor = foundExtractor
        DiagTrace.log("REG", "extract " + DiagTrace.urlPreview(link) + " -> " + extractor.name + " (pass=" + pass + ") server=" + (server?.name ?: "-") + " src=" + DiagTrace.urlPreview(server?.src))
        try {
            val video = extractor.extract(finalLink, server)
            val ms = (System.nanoTime() - extractStart) / 1_000_000
            DiagTrace.log("REG", extractor.name + " OK in " + ms + "ms source=" + DiagTrace.urlPreview(video.source) + " subs=" + video.subtitles.size + " headers=" + video.headers?.keys?.joinToString(","))
            return video
        } catch (e: kotlinx.coroutines.CancellationException) {
            DiagTrace.log("REG", extractor.name + " CANCELLED after " + ((System.nanoTime() - extractStart) / 1_000_000) + "ms")
            throw e
        } catch (e: Exception) {
            val ms = (System.nanoTime() - extractStart) / 1_000_000
            val status = (e as? dev.nova.tv.data.remote.HttpClient.HttpFailure)?.status
            DiagTrace.log("REG", extractor.name + " FAILED in " + ms + "ms " + e.javaClass.simpleName + ": " + e.message + (if (status != null) " [HTTP " + status + "]" else ""))
            throw e
        }
    }
}
