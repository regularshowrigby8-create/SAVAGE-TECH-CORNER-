package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker

/** Port of Streamflix `StreamhubExtractor` (§58): /d/ -> /e/ packed JS sources + track subtitles. */
class StreamhubExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Streamhub"
    override val mainUrl = "https://streamhub.to"

    override suspend fun extract(link: String): Video {
        val source = http.doc(link.replace("streamhub.to/d/", "streamhub.to/e/"))

        val packedJS = Regex("(eval\\(function\\(p,a,c,k,e,d\\)(.|\\n)*?)</script>")
            .find(source.toString())?.let { it.groupValues[1] }
            ?: throw Exception("Packed JS not found")

        val unPacked = PackerUnpacker.unpack(packedJS)
        if (unPacked == packedJS) throw Exception("Unpacked is null")

        val sources = Regex("src:\"(.*?)\"")
            .findAll(Regex("\\{sources:\\[(.*?)]")
                .find(unPacked)?.let { it.groupValues[1] }
                ?: throw Exception("No sources found")
            )
            .map { it.groupValues[1] }.toList()

        val video = Video(
            source = sources.firstOrNull() ?: "",
            subtitles = source.select("video > track")
                .map {
                    Video.Subtitle(
                        label = it.attr("label"),
                        file = it.attr("src"),
                    )
                }
                .filter { it.label != "Upload SRT" }
                .sortedBy { it.label }
        )

        return video
    }
}
