package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `GxPlayerExtractor` (§58): var video = {...} -> /m3u8/{uid}/{md5}/master.txt. */
class GxPlayerExtractor(http: HttpClient) : Extractor(http) {

    override val name = "GxPlayer"
    override val mainUrl = "https://watch.gxplayer.xyz"

    companion object {
        private const val DEFAULT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }

    override suspend fun extract(link: String): Video {
        val document = http.doc(
            link,
            mapOf(
                "User-Agent" to DEFAULT_USER_AGENT,
                "Referer" to mainUrl
            )
        )

        val scriptContent = document.select("script").find {
            it.html().contains("var video =")
        }?.html() ?: throw Exception("Video script not found")

        val id = Regex("\"id\":\"([^\"]+)\"").find(scriptContent)?.groupValues?.get(1) ?: ""
        val uid = Regex("\"uid\":\"([^\"]+)\"").find(scriptContent)?.groupValues?.get(1) ?: ""
        val md5 = Regex("\"md5\":\"([^\"]+)\"").find(scriptContent)?.groupValues?.get(1) ?: ""
        val status = Regex("\"status\":\"([^\"]+)\"").find(scriptContent)?.groupValues?.get(1) ?: ""

        if (uid.isEmpty() || md5.isEmpty() || id.isEmpty()) {
            throw Exception("Could not extract video parameters")
        }

        val videoUrl = "$mainUrl/m3u8/$uid/$md5/master.txt?s=1&id=$id&cache=$status"

        return Video(
            source = videoUrl,
            headers = mapOf(
                "User-Agent" to DEFAULT_USER_AGENT,
                "Referer" to mainUrl
            ),
            type = "application/vnd.apple.mpegurl"
        )
    }
}
