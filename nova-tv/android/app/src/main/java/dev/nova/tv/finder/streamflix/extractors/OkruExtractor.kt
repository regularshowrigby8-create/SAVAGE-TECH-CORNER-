package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `OkruExtractor` (§58): div[data-options] videos array, highest listed first. */
class OkruExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Okru"
    override val mainUrl = "https://ok.ru"

    override suspend fun extract(link: String): Video {
        val document = http.doc(
            link,
            mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/115.0.0.0 Safari/537.36")
        )

        val videoString = document.selectFirst("div[data-options]")
            ?.attr("data-options")
            ?: throw Exception("No se encontró 'data-options' en la página de Ok.ru")

        val arrayData = videoString.substringAfterLast("\\\"videos\\\":[{\\\"name\\\":\\\"").substringBefore("]")
        val videos = arrayData.split("{\\\"name\\\":\\\"").reversed().mapNotNull {
            val videoUrl = it.substringAfter("url\\\":\\\"").substringBefore("\\\"").replace("\\u0026", "&")
            val quality = fixQuality(it.substringBefore("\\\""))

            if (videoUrl.startsWith("https://")) {
                Pair(quality, videoUrl)
            } else {
                null
            }
        }

        if (videos.isEmpty()) {
            throw Exception("No se encontraron videos válidos en el JSON de Ok.ru")
        }

        val bestVideoUrl = videos.first().second

        return Video(
            source = bestVideoUrl,
            headers = mapOf(
                "Referer" to mainUrl,
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/115.0.0.0 Safari/537.36"
            )
        )
    }

    private fun fixQuality(quality: String): String {
        return when (quality) {
            "ultra" -> "2160p"
            "quad" -> "1440p"
            "full" -> "1080p"
            "hd" -> "720p"
            "sd" -> "480p"
            "low" -> "360p"
            "lowest" -> "240p"
            "mobile" -> "144p"
            else -> quality
        }
    }
}
