package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/**
 * Port of Streamflix `VidnestExtractor` (§58): jwplayer setup script
 * scrape for `file:` plus the `tracks:` caption list. Retrofit Jsoup
 * service -> [HttpClient.doc]; the auto-subtitles preference -> always
 * honored (default = the track's own default flag).
 */
class VidnestExtractor(
    http: HttpClient,
    webSniff: (suspend (String) -> List<Pair<String, String>>)? = null
) : Extractor(http, webSniff) {

    override val name = "Vidnest"
    override val mainUrl = "https://new.vidnest.fun"
    override val aliasUrls = listOf("https://vidnest.fun", "https://vidnest.io")

    fun extractSubtitles(text: String): List<Video.Subtitle> {
        val tracksBlock = Regex("""tracks\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
            .find(text)?.groupValues?.get(1) ?: return emptyList()

        val objectRegex = Regex("""\{(.*?)\}""", RegexOption.DOT_MATCHES_ALL)

        return objectRegex.findAll(tracksBlock).mapNotNull { match ->
            val obj = match.groupValues[1]

            val kind = Regex(""""kind"\s*:\s*"([^"]+)"""").find(obj)?.groupValues?.get(1)
                ?: Regex("""kind\s*:\s*"([^"]+)"""").find(obj)?.groupValues?.get(1)
            if (kind != "captions") return@mapNotNull null

            val rawFile = Regex(""""file"\s*:\s*"([^"]+)"""").find(obj)?.groupValues?.get(1)
                ?: Regex("""file\s*:\s*"([^"]+)"""").find(obj)?.groupValues?.get(1)
            val label = Regex(""""label"\s*:\s*"([^"]+)"""").find(obj)?.groupValues?.get(1)
                ?: Regex("""label\s*:\s*"([^"]+)"""").find(obj)?.groupValues?.get(1)
            val default = Regex(""""default"\s*:\s*(true|false)""")
                .find(obj)?.groupValues?.get(1)?.toBoolean() ?: false

            if (rawFile == null || label == null) return@mapNotNull null

            val file = Regex("""https://[^\s"']+""")
                .find(rawFile)?.value ?: return@mapNotNull null

            Video.Subtitle(
                file = file,
                label = label,
                initialDefault = default,
                default = default
            )
        }.toList()
    }

    override suspend fun extract(link: String): Video {
        try {
            return extractJw(link)
        } catch (e: Exception) {
            val sniffed = webSniff?.invoke(link).orEmpty()
                .firstOrNull { (u, _) -> dev.nova.tv.finder.website.SniffMediaFilter.isCandidateStream(u) }
            if (sniffed != null) {
                val origin = FmhySniffHosts.originOf(link)
                return Video(
                    source = sniffed.first,
                    headers = mapOf(
                        "Referer" to "${sniffed.second.ifBlank { origin }.trimEnd('/')}/",
                        "Origin" to sniffed.second.ifBlank { origin }.trimEnd('/'),
                        "User-Agent" to dev.nova.tv.data.remote.SF_BROWSER_UA
                    )
                )
            }
            throw e
        }
    }

    private suspend fun extractJw(link: String): Video {
        val doc = http.doc(link)

        val scriptTags = doc.select("script[type=text/javascript]")

        var m3u8: String? = null

        var subtitles: List<Video.Subtitle> = emptyList()

        for (script in scriptTags) {
            val scriptData = script.data()
            if ("jwplayer" in scriptData && "sources" in scriptData && "file" in scriptData) {
                val fileRegex = Regex("""file\s*:\s*["']([^"']+)["']""")
                val match = fileRegex.find(scriptData)
                if (match != null) {
                    m3u8 = match.groupValues[1]
                    subtitles = extractSubtitles(scriptData)
                    break
                }
            }
        }

        if (m3u8 == null) {
            throw Exception("Stream URL not found in script tags")
        }

        return Video(
            source = m3u8,
            subtitles = subtitles,
            useServerSubtitleSetting = true
        )
    }
}
