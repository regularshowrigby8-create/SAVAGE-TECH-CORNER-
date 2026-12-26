package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `StreamtapeExtractor` (§58): botlink innerHTML assembly -> /get_video redirect chase. */
class StreamtapeExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Streamtape"
    override val mainUrl = "https://streamtape.com"
    override val aliasUrls = listOf("https://streamta.site")


    override suspend fun extract(link: String): Video {
        val ua = mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
        val source = http.doc(link, ua)

        // Estrae i parametri dal codice JavaScript
        val scriptRegex = Regex("document\\.getElementById\\('botlink'\\)\\.innerHTML\\s*=\\s*'([^']+)'\\s*\\+\\s*\\('([^']+)'\\)\\.substring\\(([0-9]+)\\)")
        val scriptMatch = scriptRegex.find(source.html())
            ?: throw Exception("botlink JavaScript not found")

        val baseUrl = scriptMatch.groupValues[1]
        val paramString = scriptMatch.groupValues[2]
        val substringIndex = scriptMatch.groupValues[3].toInt() // 4

        // Applica substring per ottenere i parametri corretti
        val cleanParams = paramString.substring(substringIndex)

        // Estrae id, expires, ip e token dai parametri
        val idRegex = Regex("id=([^&]+)")
        val expiresRegex = Regex("expires=([^&]+)")
        val ipRegex = Regex("ip=([^&]+)")
        val tokenRegex = Regex("token=([^&]+)")

        val videoId = idRegex.find(cleanParams)?.groupValues?.get(1) ?: throw Exception("video id not found")
        val expires = expiresRegex.find(cleanParams)?.groupValues?.get(1) ?: throw Exception("expires not found")
        val ip = ipRegex.find(cleanParams)?.groupValues?.get(1) ?: throw Exception("ip not found")
        val token = tokenRegex.find(cleanParams)?.groupValues?.get(1) ?: throw Exception("token not found")

        val finalVideoUrl = "$mainUrl/get_video?id=$videoId&expires=$expires&ip=$ip&token=$token&stream=1"

        // Upstream reads the post-redirect request URL off the streaming
        // response; getMeta gives the same landed URL on Nova's client.
        val sourceUrl = http.getMeta(finalVideoUrl, ua).finalUrl

        val video = Video(
            source = sourceUrl,
            subtitles = listOf()
        )
        return video
    }
}
