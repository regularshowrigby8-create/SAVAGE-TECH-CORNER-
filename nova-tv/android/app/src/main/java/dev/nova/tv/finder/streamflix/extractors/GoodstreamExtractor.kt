package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `GoodstreamExtractor` (§58): jwplayer file: scrape. */
class GoodstreamExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Goodstream"
    override val mainUrl = "https://goodstream.one"

    private val userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    override suspend fun extract(link: String): Video {
        val document = http.doc(link, mapOf("User-Agent" to userAgent))
        val scriptTags = document.select("script[type*=javascript]")

        var m3u8: String? = null

        for (script in scriptTags) {
            val scriptData = script.data()
            if ("jwplayer" in scriptData && "sources" in scriptData && "file" in scriptData) {
                val fileRegex = Regex("""file\s*:\s*["']([^"']+)["']""")
                val match = fileRegex.find(scriptData)
                if (match != null) {
                    m3u8 = match.groupValues[1]
                    break
                }
            }
        }

        return Video(
            source = m3u8 ?: throw Exception("Can't retrieve source"),
            headers = mapOf("User-Agent" to userAgent)
        )
    }
}
