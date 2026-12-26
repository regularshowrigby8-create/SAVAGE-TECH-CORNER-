package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/**
 * Port of Streamflix `ApiVoirFilmExtractor` (§58): upstream's extract
 * always throws (its `expand()` feeds a provider-side server list);
 * kept dispatch-visible for URL parity, expansion unused by the EN
 * roster.
 */
class ApiVoirFilmExtractor(http: HttpClient) : Extractor(http) {
    override val name = "ApiVoirFilm"
    override val mainUrl = "https://api.voirfilm.cam"
    override val aliasUrls = listOf("https://api.voirfilm.")

    suspend fun expand(link: String, referer: String = mainUrl, suffix: String = ""): List<Video.Server> {
        val doc = http.doc(
            link,
            mapOf(
                "Referer" to referer,
                "User-agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64)"
            )
        )

        val links = doc.select("div.top ul.content > li").mapIndexedNotNull { idx, item ->
            val url = item.attr("data-url")
            if (url.isEmpty()) return@mapIndexedNotNull null
            val title = suffix + (item.text() ?: "Server$idx")
            Video.Server("${name}_${idx}",
                name = title,
                src = url
            )
        }

        return links
    }

    override suspend fun extract(link: String): Video {
        throw Exception("None")
    }
}
