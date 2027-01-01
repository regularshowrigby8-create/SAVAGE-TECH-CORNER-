package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `VidozaExtractor` (§58): page -> first <source src>. */
class VidozaExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Vidoza"

    override val mainUrl = "https://vidoza.net"
    override val aliasUrls = listOf<String>("https://videzz.net")

    override suspend fun extract(link: String): Video {
        val source = http.doc(link)
        val videoUrl = source.select("source").attr("src")
        return Video(
            source = videoUrl,
            subtitles = listOf()
        )
    }
}
