package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker
import java.net.URI

/** Port of Streamflix `DroploadExtractor` (§58): packed JS file: + caption tracks; referer = landed origin. */
class DroploadExtractor(http: HttpClient) : Extractor(http) {
    override val name = "Dropload"
    override val mainUrl = "https://dropload.tv"
    override val aliasUrls = listOf("https://dropload.io", "https://dropload.pro","https://dr0pstream.com")

    override suspend fun extract(link: String): Video {
        val meta = http.getMeta(link)
        val html = meta.body

        // Use the final URL after redirects as referer
        val finalUrl = meta.finalUrl
        val referer = URI(finalUrl).let { "${it.scheme}://${it.host}" }

        val scriptData = html
            .substringAfter("eval(function(p,a,c,k,e,d)")
            .substringBefore("</script>")
            .let { "eval(function(p,a,c,k,e,d)$it" }

        if (!scriptData.startsWith("eval")) throw Exception("Packed JS not found")

        val unpacked = PackerUnpacker.unpack(scriptData)
        if (unpacked == scriptData) throw Exception("Unpack failed")

        val fileRegex = Regex("""file\s*:\s*["']([^"']+)["']""")
        val streamUrl = fileRegex.find(unpacked)?.groupValues?.get(1)
            ?: throw Exception("Stream URL not found in file field")

        // Parse tracks -> captions (exclude thumbnails)
        val tracksBlock = Regex("""tracks\s*:\s*\[(.*?)\]""", RegexOption.DOT_MATCHES_ALL)
            .find(unpacked)
            ?.groupValues?.get(1)
            ?: ""
        val captionMatches = Regex("""file\s*:\s*"(.*?)"\s*,\s*label\s*:\s*"(.*?)"\s*,\s*kind\s*:\s*"captions"""")
            .findAll(tracksBlock)
        val subtitles = captionMatches.map {
            Video.Subtitle(
                label = it.groupValues[2],
                file = it.groupValues[1]
            )
        }.toList()

        return Video(
            source = streamUrl,
            subtitles = subtitles,
            headers = mapOf(
                "Referer" to referer
            ),
            extraBuffering = true
        )
    }
}
