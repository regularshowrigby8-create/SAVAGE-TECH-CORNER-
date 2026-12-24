package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import java.util.regex.Pattern

/** Port of Streamflix `VideoSibNetExtractor` (§58): player.src in script tags. */
class VideoSibNetExtractor(http: HttpClient) : Extractor(http) {
    override val name = "VideoSibNet"
    override val mainUrl = "https://video.sibnet.ru/"

    override suspend fun extract(link: String): Video {
        val document = http.doc(
            link, mapOf(
                "Referer" to mainUrl,
                "Accept" to "text/html",
                "User-Agent" to USER_AGENT
            )
        )

        val relativeVideoUrl = extractRelativeVideoUrl(document.outerHtml())
            ?: throw Exception("Could not find video source in the webpage")

        val absoluteVideoUrl = if (relativeVideoUrl.startsWith("/")) {
            mainUrl.trimEnd('/') + relativeVideoUrl
        } else {
            relativeVideoUrl
        }

        return Video(
            source = absoluteVideoUrl,
            headers = mapOf(
                "Referer" to mainUrl,
                "User-Agent" to USER_AGENT
            )
        )
    }

    private fun extractRelativeVideoUrl(html: String): String? {
        val scriptTags = Regex("<script[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL).findAll(html)
        for (script in scriptTags) {
            val scriptContent = script.groupValues[1]
            if ("player.src" in scriptContent) {
                val pattern = Pattern.compile("src:\\s*\"([^\"]+)\"")
                val matcher = pattern.matcher(scriptContent)
                if (matcher.find()) {
                    return matcher.group(1)
                }
            }
        }
        return null
    }

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.124 Safari/537.36"
    }
}
