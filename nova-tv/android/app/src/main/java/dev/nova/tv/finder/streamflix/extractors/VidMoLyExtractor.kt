package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.jsoup.nodes.Document
import java.util.regex.Pattern

/** Port of Streamflix `VidMoLyExtractor` (§58): .me -> .to redirect host, sources:[{file:"..."}]. */
open class VidMoLyExtractor(http: HttpClient) : Extractor(http) {
    override val name = "VidMoLy"
    override val mainUrl = "https://vidmoly.me/"
    override val aliasUrls = listOf("https://vidmoly.net", "https://vidmoly.org")
    private val redirectUrl = "https://vidmoly.to/"

    override suspend fun extract(link: String): Video {
        val document = http.doc(
            link.replace(".me/", ".to/"),
            mapOf(
                "Referer" to redirectUrl,
                "Accept" to "text/html",
                "User-Agent" to USER_AGENT
            )
        )

        val hlsUrl = extractHlsUrl(document)
            ?: throw Exception("Could not find HLS source in the webpage")

        return Video(
            source = hlsUrl,
            headers = mapOf(
                "Referer" to redirectUrl,
                "User-Agent" to USER_AGENT
            )
        )
    }

    private fun extractHlsUrl(document: Document): String? {
        val pattern = Pattern.compile("sources:\\s*\\[\\{file:\\s*\\\"([^\\\"]+)\\\"\\}]")
        val matcher = pattern.matcher(document.toString())
        return if (matcher.find()) {
            matcher.group(1)
        } else {
            null
        }
    }

    class ToDomain(http: HttpClient) : VidMoLyExtractor(http) {
        override val mainUrl: String = "https://vidmoly.to/"
    }

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.124 Safari/537.36"
    }
}
