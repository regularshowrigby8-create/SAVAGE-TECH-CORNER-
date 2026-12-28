package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker

/** Port of Streamflix `HxfileExtractor` (§58): embed- page, packed JS + optional XOR-decoded payload -> sources file. */
class HxfileExtractor(http: HttpClient) : Extractor(http) {
    override val name = "Hxfile"
    override val mainUrl = "https://hxfile.co"
    override val aliasUrls = listOf("https://xshotcok.com")

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
    }

    override suspend fun extract(link: String): Video {
        val fileCode = link.substringAfterLast("/").substringBefore(".html")
        val embedUrl = if (link.contains("/embed-")) link else "$mainUrl/embed-$fileCode.html"

        val source = http.doc(
            embedUrl,
            mapOf(
                "User-Agent" to DEFAULT_USER_AGENT,
                "Referer" to link
            )
        )

        val packedJS = Regex("(eval\\(function\\(p,a,c,k,e,d\\)(.|\\n)*?)</script>")
            .find(source.toString())?.groupValues?.get(1)
            ?: throw Exception("Packed JS not found")

        var unpacked = PackerUnpacker.unpack(packedJS)
        if (unpacked == packedJS) throw Exception("Unpacked is null")

        val xorRegex = """var\s+(_[0-9a-f]{6})\s*=\s*"([^"]+)".*?var\s+(_0x[0-9a-f]{6})\s*=\s*_[0-9a-z]{6}\(\)""".toRegex(RegexOption.DOT_MATCHES_ALL)
        xorRegex.find(unpacked)?.let { match ->
            val payload = match.groupValues[2]
            val key = match.groupValues[3]
            try {
                val data = sfB64Decode(payload)
                val decrypted = StringBuilder()
                for (i in data.indices) {
                    decrypted.append((data[i].toInt() xor key[i % key.length].code).toChar())
                }
                unpacked = decrypted.toString()
            } catch (e: Exception) {}
        }

        val finalUrl = Regex("""sources[\s\S]*?["']?file["']?\s*[:=]\s*["']([^"']+)["']""")
            .find(unpacked)?.groupValues?.get(1)
            ?: throw Exception("No file link found in unpacked JS")

        return Video(source = finalUrl)
    }
}
