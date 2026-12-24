package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `BigWarpExtractor` (§58): jwplayer file: scrape. */
class BigWarpExtractor(http: HttpClient) : Extractor(http) {

    override val name = "BigWarp (VLC only)"
    override val mainUrl = "https://bigwarp.cc/"
    override val aliasUrls = listOf("https://bigwarp.io", "https://bigwarp.pro")


    override suspend fun extract(link: String): Video {
        val source = http.doc(link)
        val scriptTags = source.select("script[type=text/javascript]")

        var m3u8: String? = null

        for (script in scriptTags) {
            val scriptData = script.data()
            if ("jwplayer" in scriptData && "sources" in scriptData && "file" in scriptData) {
                val fileRegex = Regex("""file\s*:\s*["']([^"']+)["']""")
                val match = fileRegex.find(scriptData)
                if (match != null) {
                    m3u8 = match.groupValues[1]
                    break
                }
            }
        }

        return Video(
            source = m3u8.toString(),
            subtitles = listOf(),
            type = "video/mp4",
            headers = mapOf(
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64)",
                "Referer" to mainUrl
            )
        )

    }
}
