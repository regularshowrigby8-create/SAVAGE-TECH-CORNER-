package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `OneuploadExtractor` (§58): jwplayer `file:` scrape. */
class OneuploadExtractor(http: HttpClient) : Extractor(http) {

    override val name = "OneUpload"
    override val mainUrl = "https://oneupload.net"
    override val aliasUrls = listOf("https://tipfly.xyz")

    override suspend fun extract(link: String): Video {
        val document = http.doc(link)
        val scriptTags = document.select("script[type*=javascript]")

        var fileUrl: String? = null

        for (script in scriptTags) {
            val scriptData = script.data()
            if ("jwplayer" in scriptData && "sources" in scriptData && "file" in scriptData) {
                val fileRegex = Regex("""file\s*:\s*["']([^"']+)["']""")
                val match = fileRegex.find(scriptData)
                if (match != null) {
                    fileUrl = match.groupValues[1]
                    break
                }
            }
        }

        return Video(
            source = fileUrl ?: throw Exception("Can't retrieve source")
        )
    }
}
