package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `ShareCloudyExtractor` (§58): `file:"..."` scrape. */
class ShareCloudyExtractor(http: HttpClient) : Extractor(http) {

    override val name = "ShareCloudy"
    override val mainUrl = "https://sharecloudy.com"

    override suspend fun extract(link: String): Video {
        val doc = http.get(link, mapOf("Referer" to mainUrl))
        val regex = Regex("""file:\s*"([^"]+)"""")
        val match = regex.find(doc)
        val url = match?.groupValues?.get(1)
        if (url == null) throw Exception("Cannot find video")

        return Video(url, headers = mapOf("Referer" to mainUrl))
    }
}
