package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/**
 * Port of Streamflix `TwoEmbedExtractor` (§58): embed page -> iframe
 * `data-src` -> id -> uqloads.xyz hop into the StreamWish family.
 * Retrofit Jsoup service -> [HttpClient.doc]; the hop target keeps its
 * (link, referer) overload exactly as upstream.
 */
class TwoEmbedExtractor(http: HttpClient) : Extractor(http) {

    override val name = "2Embed"
    override val mainUrl = "https://www.2embed.cc"
    override val aliasUrls = listOf("https://www.2embed.skin")

    fun server(videoType: Video.Type): Video.Server {
        return Video.Server(
            id = name,
            name = name,
            src = when (videoType) {
                is Video.Type.Episode -> "$mainUrl/embedtv/${videoType.tvShow.id}&s=${videoType.season.number}&e=${videoType.number}"
                is Video.Type.Movie -> "$mainUrl/embed/${videoType.id}"
            },
        )
    }

    override suspend fun extract(link: String): Video {
        val document = http.doc(link)

        val iframeSrc = document.selectFirst("iframe")
            ?.attr("data-src")
            ?.takeIf { it.isNotBlank() }
            ?: throw Exception("Can't retrieve iframe src")

        val referer = getBaseUrl(iframeSrc)
        val id = iframeSrc.substringAfter("id=").substringBefore("&")

        val finalUrl = "https://uqloads.xyz/e/$id"

        return StreamWishExtractor.UqloadsXyz(http).extract(finalUrl, referer)
    }

    private fun getBaseUrl(url: String): String {
        val endIndex = url.indexOf("/", url.indexOf("://") + 3)
        return if (endIndex == -1) url else url.substring(0, endIndex)
    }
}
