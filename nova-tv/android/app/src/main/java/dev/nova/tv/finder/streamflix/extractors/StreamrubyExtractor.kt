package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker

/** Port of Streamflix `StreamrubyExtractor` (§58): packed JS -> file: scrape. */
class StreamrubyExtractor(http: HttpClient) : Extractor(http) {
    override val name = "Streamruby"
    override val mainUrl = "https://streamruby.com"
    override val aliasUrls = listOf("https://stmruby.com", "https://rubystm.com", "https://rubyvid.com", "https://moflix-stream.fans")

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
    }

    override suspend fun extract(link: String): Video {
        val unPacked = unpackPage(link)

        val finalUrl = Regex("""file\s*:\s*["']([^"']+)["']""")
            .find(unPacked)?.groupValues?.get(1)
            ?: throw Exception("No file link found in unpacked JS")

        return Video(source = finalUrl)
    }

    private suspend fun unpackPage(link: String): String {
        val source = http.doc(link, mapOf("User-Agent" to DEFAULT_USER_AGENT))

        val packedJS = Regex("(eval\\(function\\(p,a,c,k,e,d\\)(.|\\n)*?)</script>")
            .find(source.toString())?.let { it.groupValues[1] }
            ?: throw Exception("Packed JS not found")

        val unPacked = PackerUnpacker.unpack(packedJS)
        if (unPacked == packedJS) throw Exception("Unpacked is null")
        return unPacked
    }
}
