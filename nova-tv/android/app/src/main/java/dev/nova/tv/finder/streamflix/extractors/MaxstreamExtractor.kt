package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import java.util.regex.Pattern

/**
 * Port of Streamflix `MaxstreamExtractor` (§58, updated from `git.gay/streamflix-reborn2/streamflix`):
 * scrapes `sources:[{src:'...'}]` and automatically falls back to `/castv/$videoId`
 * when the primary embed returns 404 or omits player sources.
 */
class MaxstreamExtractor(http: HttpClient) : Extractor(http) {
    override val name = "Maxstream"
    override val mainUrl = "https://maxstream.video"

    override suspend fun extract(link: String): Video {
        val ua = mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
        val srcRegex = Pattern.compile("sources\\s*:\\s*\\[\\s*\\{\\s*[sS]rc\\s*:\\s*[\"']([^\"']+)[\"']")

        fun parseSrc(html: String): String? {
            val matcher = srcRegex.matcher(html)
            return if (matcher.find()) matcher.group(1)?.takeIf { it.isNotBlank() } else null
        }

        val primaryHtml = runCatching { http.doc(link, ua).toString() }.getOrDefault("")
        parseSrc(primaryHtml)?.let { return Video(source = it, headers = ua) }

        val videoId = link.substringBefore('?').trimEnd('/').substringAfterLast('/').removeSuffix(".html")
        if (videoId.isNotBlank() && !link.contains("/castv/")) {
            val fallbackUrl = "$mainUrl/castv/$videoId"
            val fallbackHtml = http.doc(fallbackUrl, ua + mapOf("Referer" to "$mainUrl/")).toString()
            parseSrc(fallbackHtml)?.let { return Video(source = it, headers = ua + mapOf("Referer" to fallbackUrl)) }
        }

        throw Exception("Maxstream source not found in page")
    }
}
