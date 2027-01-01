package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/**
 * Nova addition (§57 protocol, §58 registry): MovieSrc's player is a
 * standard JS HLS app with no stable HTTP protocol — Nova's WebView
 * media-sniff (EmbedWebProtocols.sniffMedia) is the mechanism, wired
 * in as the registry's webSniff hook. Playback headers carry the
 * embed origin so the CDN accepts the stream.
 */
class MovieSrcExtractor(
    http: HttpClient,
    webSniff: (suspend (String) -> List<Pair<String, String>>)? = null
) : Extractor(http, webSniff) {
    override val name = "MovieSrc"
    override val mainUrl = "https://movie-src.xyz"

    override suspend fun extract(link: String): Video {
        val sniff = webSniff ?: throw Exception("MovieSrc: no WebView sniff available")
        val media = sniff.invoke(link).firstOrNull { (u, _) ->
            dev.nova.tv.finder.website.SniffMediaFilter.isCandidateStream(u)
        } ?: throw Exception("MovieSrc: sniff found no media request")
        return Video(
            source = media.first,
            headers = mapOf("Referer" to media.second.ifBlank { mainUrl })
        )
    }
}
