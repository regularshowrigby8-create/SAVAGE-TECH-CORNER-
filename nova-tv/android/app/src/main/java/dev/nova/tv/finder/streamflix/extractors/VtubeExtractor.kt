package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import java.net.URI

/** Port of Streamflix `VtubeExtractor` (§58): sources/file m3u8 scrape. */
class VtubeExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Vtube"
    override val mainUrl = "https://vtbe.to"
    override val aliasUrls = listOf("https://vtube.to")

    override suspend fun extract(link: String): Video {
        val document = http.doc(link)
        val html = document.outerHtml()

        val source = Regex("""sources:\s*\[\s*\{file:"([^"]+\.m3u8[^"]*)"""")
            .find(html)
            ?.groupValues
            ?.getOrNull(1)
            ?: Regex("""file:"([^"]+\.m3u8[^"]*)"""")
                .find(html)
                ?.groupValues
                ?.getOrNull(1)
            ?: throw Exception("Unable to extract Vtube source")

        val uri = URI(link)
        val origin = "${uri.scheme}://${uri.host}"

        return Video(
            source = source,
            headers = mapOf(
                "Referer" to "$origin/",
                "Origin" to origin,
                "User-Agent" to USER_AGENT
            )
        )
    }

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
