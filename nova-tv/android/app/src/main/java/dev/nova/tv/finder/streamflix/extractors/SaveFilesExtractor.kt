package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import java.net.URL

/** Port of Streamflix `SaveFilesExtractor` (§58): /dl?op=embed&file_code= -> jwplayer file. */
class SaveFilesExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Savefiles"
    override val mainUrl = "https://savefiles.com/"
    override val aliasUrls = listOf("https://streamhls.to")

    override suspend fun extract(link: String): Video {
        val parsedUrl = URL(link)
        val pathParts = parsedUrl.path.split("/").filter { it.isNotEmpty() }
        if (pathParts.isEmpty()) {
            throw Exception("File code not found in URL")
        }

        val fileCode = pathParts.last().split("?")[0].trim()
        if (fileCode.isEmpty()) {
            throw Exception("File code not found in URL")
        }

        val baseUrl = parsedUrl.protocol + "://" + parsedUrl.host
        val source = http.doc("$baseUrl/dl?op=embed&file_code=$fileCode&auto=0&referer=")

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

        if (m3u8 == null) {
            throw Exception("Stream URL not found in script tags")
        }

        return Video(
            source = m3u8,
            subtitles = listOf()
        )
    }
}
