package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker

/** Port of Streamflix `SupervideoExtractor` (§58): packed file: + captions tracks. */
class SupervideoExtractor(http: HttpClient) : Extractor(http) {
    override val name = "Supervideo"
    override val mainUrl = "https://supervideo.cc"

    override suspend fun extract(link: String): Video {
        val pageHtml = try {
            http.get(link, mapOf("User-Agent" to DEFAULT_USER_AGENT))
        } catch (_: Exception) {
            http.get(if (link.startsWith("http")) link else "https:$link", mapOf("User-Agent" to DEFAULT_USER_AGENT))
        }

        val scriptData = pageHtml
            .substringAfter("eval(function(p,a,c,k,e,d)")
            .substringBefore("</script>")
            .let { "eval(function(p,a,c,k,e,d)$it" }

        if (!scriptData.startsWith("eval")) {
            throw Exception("Packed JS not found")
        }

        val unpacked = PackerUnpacker.unpack(scriptData) ?: throw Exception("Unpack failed")

        val fileRegex = Regex("""file\s*:\s*["']([^"']+)["']""")
        val streamUrl = fileRegex.find(unpacked)?.groupValues?.get(1)
            ?: throw Exception("Stream URL not found in file field")

        val tracksBlock = Regex("""tracks\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
            .find(unpacked)
            ?.groupValues?.get(1)
            ?: ""
        val captionMatches = Regex("""file\s*:\s*"(.*?)"\s*,\s*label\s*:\s*"(.*?)"\s*,\s*kind\s*:\s*"captions\"""")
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
            headers = mapOf("Referer" to "mainUrl"),
            extraBuffering = true
        )
    }

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/121.0.0.0 Safari/537.36"
    }
}
