package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/** Port of Streamflix `EinschaltenExtractor` (§58): watch JSON streamUrl -> DoodLa. */
class EinschaltenExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Einschalten"
    override val mainUrl = "https://einschalten.in"

    fun server(videoType: Video.Type): Video.Server {
        return Video.Server(
            id = name,
            name = name,
            src = when (videoType) {
                is Video.Type.Movie -> "$mainUrl/api/movies/${videoType.id}/watch"
                is Video.Type.Episode -> ""
            },
        )
    }

    override suspend fun extract(link: String): Video {
        if (link.isEmpty()) throw Exception("Invalid link")

        val body = http.get(
            link,
            mapOf(
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
                "Content-Type" to "application/json"
            )
        )
        val json = JSONObject(body)
        val streamUrl = json.optString("streamUrl", "").trim()

        if (streamUrl.isBlank()) {
            throw Exception("No stream found")
        }

        return DoodLaExtractor(http).extract(streamUrl)
    }
}
