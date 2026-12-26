package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker

/** Port of Streamflix `LamovieExtractor` (§58): packed JS file: + tracks. */
class LamovieExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Lamovie"
    override val mainUrl = "https://lamovie.link"
    override val aliasUrls = listOf("https://vimeos.net")

    override suspend fun extract(link: String): Video {
        val document = http.doc(
            link,
            mapOf(
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/147.0.0.0 Safari/537.36",
                "Accept-Language" to "en-US,en;q=0.9"
            )
        )
        val packedJS = Regex("(eval\\(function\\(p,a,c,k,e,d\\)(.|\\n)*?)</script>")
            .find(document.toString())?.let { it.groupValues[1] }
            ?: throw Exception("Packed JS not found")

        val unPacked = PackerUnpacker.unpack(packedJS)
        if (unPacked == packedJS) throw Exception("Unpacked is null")

        val fileMatch = Regex("""file\s*:\s*["']([^"']+)["']""").find(unPacked)
        val streamUrl = fileMatch?.groupValues?.get(1)
            ?: throw Exception("No file found")

        val subtitles = Regex("""file\s*:\s*["']([^"']+)["']\s*,\s*label\s*:\s*["']([^"']+)["']""").findAll(
            Regex("""tracks\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL).find(unPacked)
                ?.groupValues?.get(1)
                ?: ""
        ).map {
            Video.Subtitle(
                label = it.groupValues[2],
                file = it.groupValues[1],
            )
        }.filter { it.label != "Upload captions" }
        .toList()

        return Video(
            source = streamUrl,
            subtitles = subtitles,
            headers = mapOf(
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/147.0.0.0 Safari/537.36",
                "Accept-Language" to "en-US,en;q=0.9"
            )
        )
    }
}
