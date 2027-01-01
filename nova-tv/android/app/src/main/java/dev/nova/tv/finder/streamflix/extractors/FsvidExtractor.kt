package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker

/** Port of Streamflix `FsvidExtractor` (§58): packed JS -> src: scrape. */
class FsvidExtractor(http: HttpClient) : Extractor(http) {
    override val name = "FSVid"
    override val mainUrl = "https://fsvid.lol"

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/121.0.0.0 Safari/537.36"
    }

    override suspend fun extract(link: String): Video {
        val html = http.get(link, mapOf("User-Agent" to DEFAULT_USER_AGENT))

        val scriptData = html
            .substringAfter("eval(function(p,a,c,k,e,d)")
            .substringBefore("</script>")
            .let { "eval(function(p,a,c,k,e,d)$it" }

        if (!scriptData.startsWith("eval")) throw Exception("Packed JS not found")
        val unpacked = PackerUnpacker.unpack(scriptData)
        if (unpacked == scriptData) throw Exception("Unpack failed")

        val fileRegex = Regex("""src\s*:\s*["']([^"']+)["']""")
        val m3u8 = fileRegex.find(unpacked)?.groupValues?.get(1)
            ?: throw Exception("Stream URL not found in src field")

        return Video(
            source = m3u8
        )
    }
}
