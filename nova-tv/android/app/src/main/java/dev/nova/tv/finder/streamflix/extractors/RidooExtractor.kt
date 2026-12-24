package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `RidooExtractor` (§58): file:"*.m3u8" scrape with the upstream interceptor headers. */
class RidooExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Ridoo"
    override val mainUrl = "https://ridoo.net"

    override suspend fun extract(link: String): Video {
        val document = http.doc(
            link,
            mapOf(
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/115.0 Safari/537.36",
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Accept-Language" to "en-US,en;q=0.9",
                "Referer" to "https://ridomovies.tv/"
            )
        )

        val regex = Regex("""file\s*:\s*"([^"]+\.m3u8[^"]*)"""")
        val match = regex.find(document.toString())
        val m3u8Url = match?.groups?.get(1)?.value
            ?: throw Exception("Can't extract m3u8 URL from embed page")
        val headers = mapOf(
            "Referer" to "https://ridoo.net/",
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0",
            "Accept" to "*/*",
            "Accept-Language" to "de,en-US;q=0.7,en;q=0.3",
            "Origin" to "https://ridoo.net"
        )
        return Video(
            source = m3u8Url,
            subtitles = listOf(),
            headers = headers
        )
    }
}
