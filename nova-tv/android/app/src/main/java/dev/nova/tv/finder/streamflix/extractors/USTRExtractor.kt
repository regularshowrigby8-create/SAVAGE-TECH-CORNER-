package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker

/** Port of Streamflix `USTRExtractor` (§58): packed JS -> sources file: list. */
class USTRExtractor(http: HttpClient) : Extractor(http) {
    override val name = "USTR"
    override val mainUrl = "https://ups2up.fun"
    override val aliasUrls = listOf("https://up4stream.com", "https://up4fun.top")

    override suspend fun extract(link: String): Video {
        val document = http.doc(link)
        val packedJS = Regex("(eval\\(function\\(p,a,c,k,e,d\\)(.|\\n)*?)</script>")
            .find(document.toString())?.let { it.groupValues[1] }
            ?: throw Exception("Packed JS not found")
        val unPacked = PackerUnpacker.unpack(packedJS)
        if (unPacked == packedJS) throw Exception("Unpacked is null")
        val sources = Regex("""file:"(.*?)"""")
            .findAll(
                Regex("""sources:\[(.*?)]""")
                    .find(unPacked)?.groupValues?.get(1)
                    ?: throw Exception("No sources found")
            )
            .map { it.groupValues[1] }
            .toList()


        return Video(
            source = sources.firstOrNull() ?: "",
        )
    }
}
