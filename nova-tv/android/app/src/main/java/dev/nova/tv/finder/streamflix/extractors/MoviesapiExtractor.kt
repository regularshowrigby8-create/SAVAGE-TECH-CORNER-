package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/**
 * Port of Streamflix `MoviesapiExtractor` (§58): page -> first iframe
 * src -> VidoraExtractor. Movie-only server (see TmdbProvider roster).
 */
class MoviesapiExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Moviesapi"
    override val mainUrl = "https://moviesapi.club/"

    fun server(videoType: Video.Type): Video.Server {
        return Video.Server(
            id = name,
            name = name,
            src = when (videoType) {
                is Video.Type.Movie -> "$mainUrl/movie/${videoType.id}"
                is Video.Type.Episode -> ""
            },
        )
    }

    override suspend fun extract(link: String): Video {
        val iframe = http.doc(link, mapOf("Referer" to "https://pressplay.top/"))
            .selectFirst("iframe")
            ?.attr("src")
            ?.takeIf { it.isNotBlank() }
            ?: throw Exception("Can't retrieve iframe")

        return VidoraExtractor(http).extract(iframe)
    }
}
