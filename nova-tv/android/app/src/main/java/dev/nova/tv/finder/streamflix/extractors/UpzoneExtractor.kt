package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import java.net.URL

/**
 * Port of Streamflix `UpzoneExtractor` (§58): WebView redirect chase
 * replaced by [HttpClient.getMeta] final-URL resolution; direct m3u8
 * patterns (+ packed-JS fallback), otherwise delegate the first
 * button/iframe/source link through the registry.
 */
class UpzoneExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Upzone"
    override val mainUrl = "https://upzone.cc"
    override val aliasUrls = listOf(
        "https://upzone.to",
        "https://upzone.net",
        "https://upzone.link"
    )

    private val userAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    override suspend fun extract(link: String): Video {
        val resolvedUrl = resolveRedirect(link)
        val pageUrl = if (resolvedUrl.contains("upzone")) resolvedUrl else link
        val referer = buildReferer(link)

        val document = http.doc(
            pageUrl,
            mapOf("Referer" to referer, "User-Agent" to userAgent)
        )

        val directSource = extractDirectSource(document, pageUrl)
        if (directSource != null) {
            return buildVideo(directSource, pageUrl)
        }

        val delegatedLink = extractDelegatedLink(document, pageUrl)
            ?: throw Exception("Upzone source not found")

        return dispatch(delegatedLink)
    }

    private fun extractDirectSource(document: Document, pageUrl: String): String? {
        val html = document.outerHtml()

        val directPatterns = listOf(
            Regex("""["']file["']\s*[:=]\s*["']((?:https?://|/)[^"']+\.m3u8[^"']*)["']"""),
            Regex("""["']src["']\s*[:=]\s*["']((?:https?://|/)[^"']+\.m3u8[^"']*)["']"""),
            Regex("""["']hls\d*["']\s*[:=]\s*["']((?:https?://|/)[^"']+\.m3u8[^"']*)["']"""),
            Regex("""source\s*=\s*["']((?:https?://|/)[^"']+\.m3u8[^"']*)["']"""),
            Regex("""https?://[^"'\\\s]+\.m3u8[^"'\\\s<]*""")
        )

        directPatterns.forEach { pattern ->
            val match = pattern.find(html)?.groupValues?.lastOrNull()
            if (!match.isNullOrBlank()) {
                return absolutize(match, pageUrl)
            }
        }

        val packedScript = Regex("""(eval\(function\(p,a,c,k,e,d\).*?</script>)""", RegexOption.DOT_MATCHES_ALL)
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.substringBefore("</script>")
        if (!packedScript.isNullOrBlank()) {
            val unpacked = PackerUnpacker.unpack(packedScript)
            directPatterns.forEach { pattern ->
                val match = pattern.find(unpacked)?.groupValues?.lastOrNull()
                if (!match.isNullOrBlank()) {
                    return absolutize(match, pageUrl)
                }
            }
        }

        return null
    }

    private fun extractDelegatedLink(document: Document, pageUrl: String): String? {
        val candidates = listOfNotNull(
            document.selectFirst("a.buttonprch[href]")?.attr("href"),
            document.selectFirst("iframe[src]")?.attr("src"),
            document.selectFirst("source[src]")?.attr("src"),
            document.select("script").firstNotNullOfOrNull { script ->
                val data = script.data()
                Regex("""https?://[^"'\\\s<]+""").find(data)?.value
            }
        )

        return candidates
            .asSequence()
            .mapNotNull { it.takeIf(String::isNotBlank) }
            .map { absolutize(it, pageUrl) }
            .firstOrNull()
    }

    private fun buildVideo(source: String, pageUrl: String): Video {
        val parsed = URL(pageUrl)
        return Video(
            source = source,
            headers = mapOf(
                "Referer" to "${parsed.protocol}://${parsed.host}/",
                "Origin" to "${parsed.protocol}://${parsed.host}",
                "User-Agent" to userAgent,
                "Accept" to "*/*"
            )
        )
    }

    private fun buildReferer(link: String): String {
        val url = link.toHttpUrlOrNull()
        val reff = url?.queryParameter("reff")
        return when {
            !reff.isNullOrBlank() && reff.startsWith("http") -> reff
            !reff.isNullOrBlank() -> "https://$reff/"
            url != null -> "${url.scheme}://${url.host}/"
            else -> mainUrl
        }
    }

    private fun absolutize(url: String, pageUrl: String): String {
        return when {
            url.startsWith("http://") || url.startsWith("https://") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> {
                val parsed = URL(pageUrl)
                "${parsed.protocol}://${parsed.host}$url"
            }
            else -> url
        }
    }

    private suspend fun resolveRedirect(url: String): String {
        return try {
            http.getMeta(url, mapOf("Referer" to buildReferer(url), "User-Agent" to userAgent)).finalUrl
        } catch (e: Exception) {
            url
        }
    }
}
