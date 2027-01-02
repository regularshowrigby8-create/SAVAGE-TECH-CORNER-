package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `LuluVdoExtractor` (§58): sources file + tracks scrape. */
class LuluVdoExtractor(http: HttpClient) : Extractor(http) {

    override val name = "LuluVdo"
    override val mainUrl = "https://luluvdo.com/"
    override val aliasUrls = listOf("https://luluvdoo.com", "https://luluvid.com")
    override suspend fun extract(link: String): Video {
        val document = http.doc(
            link,
            mapOf(
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
                "Accept-Language" to "en-US,en;q=0.9"
            )
        )

        val source = Regex("sources: \\[\\{file:\"(.*?)\"\\}").find(document.toString())
            ?.groupValues?.get(1)
            ?: throw Exception("Can't retrieve source")

        val subtitles = Regex("file: \"(.*?)\", label: \"(.*?)\"").findAll(
            Regex("tracks: \\[(.*?)]").find(document.toString())
                ?.groupValues?.get(1)
                ?: ""
        )
            .map {
                Video.Subtitle(
                    label = it.groupValues[2],
                    file = it.groupValues[1],
                )
            }
            .toList()
            .filter { it.label != "Upload captions" }

        return Video(
            source = source,
            subtitles = subtitles,
            headers = mapOf(
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
                "Accept-Language" to "en-US,en;q=0.9"
            )
        )
    }
}
