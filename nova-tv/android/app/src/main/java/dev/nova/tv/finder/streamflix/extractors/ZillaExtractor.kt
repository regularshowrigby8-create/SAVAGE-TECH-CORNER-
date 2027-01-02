package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `ZillaExtractor` (§58): last path segment -> /m3u8/{id}. */
class ZillaExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Zilla"
    override val mainUrl = "https://player.zilla-networks.com"

    override suspend fun extract(link: String): Video {
        try {
            val id = link.substringAfterLast("/")

            return Video(
                source = "$mainUrl/m3u8/$id",
                type = "application/vnd.apple.mpegurl",
                headers = mapOf(
                    "User-Agent" to "Mozilla/5.0 (X11; Linux x86_64; rv:148.0) Gecko/20100101 Firefox/148.0",
                    "Accept" to "*/*",
                    "Accept-Language" to "es-MX,es-ES;q=0.9,es;q=0.8,en-US;q=0.7,en;q=0.6",
                    "Referer" to link,
                    "Origin" to mainUrl,
                    "Connection" to "keep-alive"
                )
            )

        } catch (e: Exception) {
            throw Exception("ZillaExtractor failed: ${e.message}", e)
        }
    }
}
