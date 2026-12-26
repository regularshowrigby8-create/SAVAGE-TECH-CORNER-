package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/**
 * Port of Streamflix `VidflixExtractor` (§58): JSON {video_url,
 * subtitles} -> delegate to RpmvidExtractor, carrying the subtitles
 * over. Retrofit+Gson -> [HttpClient] + org.json.
 */
class VidflixExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Vidflix"
    override val mainUrl = "https://vidflix.club"

    fun server(videoType: Video.Type): Video.Server {
        return Video.Server(
            id = name,
            name = name,
            src = when (videoType) {
                is Video.Type.Episode -> "$mainUrl/api/tv/${videoType.tvShow.id}/${videoType.season.number}/${videoType.number}"
                is Video.Type.Movie -> "$mainUrl/api/movie/${videoType.id}"
            },
        )
    }

    override suspend fun extract(link: String): Video {
        val referer = link.replace("/api/", "/")

        val body = http.get(link, mapOf("Referer" to referer))
        val response = JSONObject(body)
        val videoUrl = response.optString("video_url")
        if (videoUrl.isBlank()) throw Exception("Vidflix: missing video_url")

        val subtitles = mutableListOf<Video.Subtitle>()
        val subsArray = response.optJSONArray("subtitles")
        if (subsArray != null) {
            for (i in 0 until subsArray.length()) {
                val sub = subsArray.optJSONObject(i) ?: continue
                subtitles.add(
                    Video.Subtitle(
                        label = sub.optString("label"),
                        file = sub.optString("url"),
                        default = sub.optBoolean("default", false)
                    )
                )
            }
        }

        // Delegate to RpmvidExtractor as upstream does.
        return RpmvidExtractor(http).extract(videoUrl).copy(
            subtitles = subtitles
        )
    }
}
