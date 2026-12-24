package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker

/** Port of Streamflix `VidzyExtractor` (§58): packed tail -> src: + loadTracks subtitles. */
class VidzyExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Vidzy"
    override val mainUrl = "https://vidzy.org"

    fun extractSubtitles(text: String): List<Video.Subtitle> {
        val loadTracksRegex = Regex("""loadTracks\s*\(\s*\[(.*?)]\s*\)""")
        val tracksContent = loadTracksRegex.find(text)?.groupValues?.get(1) ?: return emptyList()

        val objectRegex = Regex("""\{(.*?)\}""")

        return objectRegex.findAll(tracksContent).mapNotNull { match ->
            val obj = match.groupValues[1]

            val label = Regex("""label:'([^']+)'""").find(obj)?.groupValues?.get(1)
            val file = Regex("""src:'([^']+)'""").find(obj)?.groupValues?.get(1)
            val default = Regex("""default:(true|false)""").find(obj)?.groupValues?.get(1)?.toBoolean() ?: false

            if (label == null || file == null || !file.startsWith("http")) return@mapNotNull null
            Video.Subtitle(
                file = file,
                label = label,
                initialDefault = default,
                default = default
            )
        }.toList()
    }

    override suspend fun extract(link: String): Video {
        val document = http.doc(link)

        val packedJS = Regex("""(\}\s*\('.*?'\.split\('\|'\))""")
            .find(document.html().substringAfter("function(p,a,c,k,e,d){"))
            ?.groupValues?.get(1)
            ?: throw Exception("Packed JS not found")

        val unPacked = PackerUnpacker.unpack("eval(function(p,a,c,k,e,d){$packedJS")
        if (unPacked.startsWith("eval(function(p,a,c,k,e,d){")) throw Exception("Unpacked is null")

        val fileMatch = Regex("""src\s*:\s*["']([^"']+)["']""").find(unPacked)
        val streamUrl = fileMatch?.groupValues?.get(1)
            ?: throw Exception("No src found")

        return Video(
            source = streamUrl ?: throw Exception("Can't retrieve source"),
            headers = mapOf("Referer" to mainUrl),
            subtitles = extractSubtitles(unPacked),
            useServerSubtitleSetting = true
        )
    }
}
