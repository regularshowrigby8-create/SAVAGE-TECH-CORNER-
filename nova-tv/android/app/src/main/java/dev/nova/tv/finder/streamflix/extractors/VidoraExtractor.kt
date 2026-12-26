package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker

/**
 * Port of Streamflix `VidoraExtractor` (§58): packed-JS page ->
 * unpack -> jwplayer `file:` scrape. JsUnpacker -> Nova's
 * [PackerUnpacker] (same p.a.c.k.e.r algorithm, already vector-tested);
 * Retrofit Jsoup service -> [HttpClient.doc].
 */
open class VidoraExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Vidora"
    override val mainUrl = "https://vidora.stream"

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Safari/537.36"
    }

    override suspend fun extract(link: String): Video {
        val response = http.doc(
            link,
            mapOf(
                "Referer" to mainUrl,
                "User-Agent" to DEFAULT_USER_AGENT
            )
        )

        val packedJS = Regex("(eval\\(function\\(p,a,c,k,e,d\\)(.|\\n)*?)</script>")
            .find(response.toString())?.let { it.groupValues[1] }
            ?: throw Exception("Packed JS not found")

        val unpacked = PackerUnpacker.unpack(packedJS)
        if (unpacked == packedJS) throw Exception("Unpacked is null")

        var source: String? = null
        if ("jwplayer" in unpacked && "sources" in unpacked && "file" in unpacked) {
            val fileRegex = Regex("""file\s*:\s*["']([^"']+)["']""")
            source = fileRegex.find(unpacked)?.groupValues?.get(1)
        }

        if (source == null) throw Exception("No source found")

        return Video(
            source = source,
            headers = mapOf(
                "Referer" to mainUrl,
                "User-Agent" to DEFAULT_USER_AGENT
            )
        )
    }
}
