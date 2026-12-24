package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker
import java.net.URL

/**
 * Port of Streamflix `GenericPackedSourceExtractor` (§58) and its
 * StreamSB/Mp4Upload/Streamlare/NinjaStream/Uch hosts: follow up to
 * 5 JS/meta redirect hops, then scrape a media URL from the page or
 * any unpacked script block. JsUnpacker -> [PackerUnpacker] (no-op
 * pass-through replaces the null-skip).
 */
abstract class GenericPackedSourceExtractor(http: HttpClient) : Extractor(http) {

    protected open val refererUrl: String
        get() = mainUrl

    override suspend fun extract(link: String): Video {
        var currentUrl = link
        var referer = "$refererUrl/"
        var source: String? = null

        for (attempt in 0 until MAX_REDIRECT_HOPS) {
            val document = http.doc(
                currentUrl,
                mapOf("Referer" to referer, "User-Agent" to USER_AGENT)
            )

            val html = document.html()
            source = findSource(html)
                ?: document.select("script")
                    .asSequence()
                    .map { PackerUnpacker.unpack(it.html()) }
                    .mapNotNull { findSource(it) }
                    .firstOrNull()

            if (source != null) {
                break
            }

            val redirectUrl = findRedirectUrl(html)
                ?: document.select("script")
                    .asSequence()
                    .map { PackerUnpacker.unpack(it.html()) }
                    .mapNotNull { findRedirectUrl(it) }
                    .firstOrNull()

            if (redirectUrl == null) {
                break
            }

            val resolvedUrl = URL(URL(currentUrl), redirectUrl).toString()
            referer = currentUrl
            currentUrl = resolvedUrl
        }

        val videoSource = source ?: throw Exception("Can't extract video source from $name")
        val playbackBaseUrl = URL(currentUrl).let { "${it.protocol}://${it.host}" }

        return Video(
            source = videoSource,
            headers = mapOf(
                "Referer" to "$playbackBaseUrl/",
                "Origin" to playbackBaseUrl,
                "User-Agent" to USER_AGENT
            )
        )
    }

    private fun findRedirectUrl(text: String): String? {
        val decoded = normalize(text)
        return redirectPatterns
            .asSequence()
            .mapNotNull { it.find(decoded)?.groupValues?.getOrNull(1) }
            .firstOrNull { it.isNotBlank() }
    }

    private fun findSource(text: String): String? {
        val decoded = normalize(text)

        return sourcePatterns
            .asSequence()
            .mapNotNull { it.find(decoded)?.groupValues?.getOrNull(1) }
            .firstOrNull { it.startsWith("http") }
    }

    private fun normalize(text: String): String {
        return text
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("&amp;", "&")
    }

    companion object {
        private const val MAX_REDIRECT_HOPS = 5
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        private val redirectPatterns = listOf(
            Regex("""(?is)window\.location(?:\.href)?\.replace\(\s*['"]([^'"]+)['"]\s*\)"""),
            Regex("""(?is)window\.location(?:\.href)?\s*=\s*['"]([^'"]+)['"]"""),
            Regex("""(?is)location\.replace\(\s*['"]([^'"]+)['"]\s*\)"""),
            Regex("""(?is)location\.href\s*=\s*['"]([^'"]+)['"]"""),
            Regex("""(?is)<meta[^>]+http-equiv=["']refresh["'][^>]+content=["'][^"']*url=([^"'>]+)["']"""),
            Regex("""(?is)document\.write\([^)]*?href\s*=\s*["']([^"']+)["']""")
        )

        private val sourcePatterns = listOf(
            Regex("""(?i)(?:file|src)\s*[:=]\s*["'](https?://[^"']+\.(?:m3u8|mp4)(?:\?[^"']*)?)["']"""),
            Regex("""(?i)sources?\s*[:=]\s*\[\s*["'](https?://[^"']+\.(?:m3u8|mp4)(?:\?[^"']*)?)["']"""),
            Regex("""(?i)["'](https?://[^"']+\.(?:m3u8|mp4)(?:\?[^"']*)?)["']""")
        )
    }
}

class StreamSBExtractor(http: HttpClient) : GenericPackedSourceExtractor(http) {
    override val name = "StreamSB"
    override val mainUrl = "https://streamsb.net"
    override val aliasUrls = listOf(
        "https://sbembed.com",
        "https://sbplay.org",
        "https://sbrapid.com",
        "https://sbvideo.net",
        "https://ssbstream.net",
        "https://streamsss.net"
    )

    override suspend fun extract(link: String): Video {
        return runCatching { super.extract(link) }
            .getOrElse { error ->
                throw Exception(
                    "StreamSB did not return a player page. The current domain redirects to parked/ad content.",
                    error
                )
            }
    }
}

class Mp4UploadExtractor(http: HttpClient) : GenericPackedSourceExtractor(http) {
    override val name = "Mp4Upload"
    override val mainUrl = "https://mp4upload.com"
    override val aliasUrls = listOf("https://www.mp4upload.com")
}

class StreamlareExtractor(http: HttpClient) : GenericPackedSourceExtractor(http) {
    override val name = "Streamlare"
    override val mainUrl = "https://streamlare.com"

    override suspend fun extract(link: String): Video {
        return runCatching { super.extract(link) }
            .getOrElse { error ->
                throw Exception(
                    "Streamlare did not return a player page. The current domain is served by ParkLogic parking.",
                    error
                )
            }
    }
}

class NinjaStreamExtractor(http: HttpClient) : GenericPackedSourceExtractor(http) {
    override val name = "NinjaStream"
    override val mainUrl = "https://ninjastream"
    override val rotatingDomain = listOf(Regex("""(^|\.)ninjastream(\.|/)"""))
}

class UchExtractor(http: HttpClient) : GenericPackedSourceExtractor(http) {
    override val name = "Uch"
    override val mainUrl = "https://uch"
    override val rotatingDomain = listOf(Regex("""(^|\.)uch(\.|/)"""))
}
