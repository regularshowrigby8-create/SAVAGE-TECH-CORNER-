package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import java.util.regex.Pattern

/** Port of Streamflix `MaxstreamExtractor` (§58): `sources:[{src:'...'}]` scrape. */
class MaxstreamExtractor(http: HttpClient) : Extractor(http) {
    override val name = "Maxstream"
    override val mainUrl = "https://maxstream.video"

    override suspend fun extract(link: String): Video {
        val document = http.doc(
            link,
            mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
        )
        val html = document.toString()

        val srcRegex = Pattern.compile("sources\\s*:\\s*\\[\\s*\\{\\s*[sS]rc\\s*:\\s*[\"']([^\"']+)[\"']")
        val matcher = srcRegex.matcher(html)

        if (matcher.find()) {
            val src = matcher.group(1) ?: throw Exception("Could not extract src from Maxstream player")
            return Video(
                source = src
            )
        }

        throw Exception("Maxstream source not found in page")
    }
}
