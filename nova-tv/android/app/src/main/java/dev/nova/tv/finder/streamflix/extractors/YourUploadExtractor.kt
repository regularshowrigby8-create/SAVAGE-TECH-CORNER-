package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `YourUploadExtractor` (§58): jwplayerOptions file: scrape. */
class YourUploadExtractor(http: HttpClient) : Extractor(http) {

    override val name = "YourUpload"
    override val mainUrl = "https://www.yourupload.com"
    override val aliasUrls = listOf("https://www.yucache.net")

    override suspend fun extract(link: String): Video {
        val doc = http.doc(link)

        // Extract JWPlayer config script
        val scriptContent = doc.select("script:containsData(jwplayerOptions)").html()

        // Look for .m3u8 first, then fallback to .mp4
        val regex = Regex("""file:\s*'([^']+\.(?:m3u8|mp4))'""")
        val match = regex.find(scriptContent)
        val videoUrl = match?.groupValues?.get(1) ?: ""

        return Video(
            source = videoUrl,
            subtitles = listOf(),
            headers = mapOf(
                "Referer" to mainUrl,
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                        "AppleWebKit/537.36 (KHTML, like Gecko) " +
                        "Chrome/116.0.0.0 Safari/537.36"
            )
        )
    }
}
