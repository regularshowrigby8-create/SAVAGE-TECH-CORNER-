package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/**
 * Port of Streamflix `VidsrcRuExtractor` (§58). Upstream is a raw
 * WebView request-sniffer that stops at the first `/file2/*.m3u8`
 * request; Nova routes that through the injected WebView sniff hook
 * (EmbedWebProtocols) and keeps the same acceptance rule.
 */
class VidsrcRuExtractor(
    http: HttpClient,
    webSniff: (suspend (String) -> List<Pair<String, String>>)? = null
) : Extractor(http, webSniff) {

    override val name = "Vidsrc.Ru"
    override val mainUrl = "https://vidsrc.ru"

    fun server(videoType: Video.Type): Video.Server {
        return Video.Server(
            id = name,
            name = name,
            src = when (videoType) {
                is Video.Type.Movie -> "$mainUrl/movie/${videoType.id}"
                is Video.Type.Episode -> "$mainUrl/tv/${videoType.tvShow.id}/${videoType.season.number}/${videoType.number}"
            },
        )
    }

    override suspend fun extract(link: String): Video {
        val sniff = webSniff ?: throw Exception("VidsrcRu: no WebView sniff available")
        val candidates = sniff(link)
        val hit = candidates.firstOrNull { (url, _) ->
            url.contains("/file2/") && url.substringBefore("?").endsWith(".m3u8")
        } ?: candidates.firstOrNull()
            ?: throw Exception("Timeout waiting for VidsrcRu stream")
        return Video(
            source = hit.first,
            subtitles = emptyList(),
            type = "application/vnd.apple.mpegurl",
            headers = mapOf("Referer" to hit.second)
        )
    }
}
