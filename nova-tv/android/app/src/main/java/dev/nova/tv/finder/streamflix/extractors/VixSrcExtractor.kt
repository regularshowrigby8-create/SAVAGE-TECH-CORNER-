package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * Port of Streamflix `VixSrcExtractor` (§58). Protocol identical:
 * /api/{movie|tv}/... -> embed path -> `window.video`/`masterPlaylist`
 * token scrape -> /playlist/{id} -> manifest fetch, relative URIs
 * absolutized, target-language audio defaulted, and the patched
 * manifest served back as a base64 `data:` playlist (Nova's stream
 * classifier accepts exactly that prefix; see FinderRules).
 * Adaptations: Retrofit service -> [HttpClient]; the DoH client ->
 * Nova's guarded client; UserPreferences language -> "en" (Nova's
 * EN roster); DnsResolver dropped (NovaDns is built into HttpClient).
 */
class VixSrcExtractor(http: HttpClient) : Extractor(http) {

    override val name = "VixSrc"
    override val mainUrl = "https://vixsrc.to"

    fun server(videoType: Video.Type): Video.Server {
        return Video.Server(
            id = name,
            name = name,
            src = when (videoType) {
                is Video.Type.Episode -> "$mainUrl/api/tv/${videoType.tvShow.id}/${videoType.season.number}/${videoType.number}"
                is Video.Type.Movie -> "$mainUrl/api/movie/${videoType.id}"
            },
        )
    }

    override suspend fun extract(link: String): Video {
        val providerLang = "en"

        var apiPath = link.substringAfter(mainUrl).trimStart('/')
        if (!apiPath.startsWith("api/")) {
            apiPath = "api/$apiPath"
        }

        // Add language parameter if not already present
        if (!apiPath.contains("lang=")) {
            val separator = if (apiPath.contains("?")) "&" else "?"
            apiPath += "${separator}lang=$providerLang"
        }

        val apiHeaders = mapOf(
            "Referer" to mainUrl,
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
            "Accept" to "application/json, text/plain, */*",
            "X-Requested-With" to "XMLHttpRequest"
        )
        val apiResponse = http.get("$mainUrl/$apiPath", apiHeaders)
        val apiSrc = JSONObject(apiResponse).optString("src")
        if (apiSrc.isBlank()) throw Exception("VixSrc: missing src in API response")

        var currentEmbedPath = apiSrc.trimStart('/')

        val sourceHeaders = mapOf(
            "Referer" to mainUrl,
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7",
            "Accept-Language" to "it-IT,it;q=0.9,en-US;q=0.8,en;q=0.7",
            "X-Requested-With" to "XMLHttpRequest"
        )
        val scriptText = try {
            http.doc("$mainUrl/$currentEmbedPath", sourceHeaders).body()
                .selectFirst("script")?.data() ?: ""
        } catch (e: Exception) {
            val isGone = (e as? HttpClient.HttpFailure)?.status == 410 ||
                e.message?.contains("410") == true
            if (isGone) {
                // 410 Gone: retrying API call for a fresh embed path.
                val retryApiResponse = http.get("$mainUrl/$apiPath", apiHeaders)
                currentEmbedPath = JSONObject(retryApiResponse).optString("src").trimStart('/')
                http.doc("$mainUrl/$currentEmbedPath", sourceHeaders).body()
                    .selectFirst("script")?.data() ?: ""
            } else throw e
        }

        val videoId = scriptText
            .substringAfter("window.video = {", "")
            .substringAfter("id: '", "")
            .substringBefore("',", "")
            .trim()

        val token = scriptText
            .substringAfter("window.masterPlaylist", "")
            .substringAfter("'token': '", "")
            .substringBefore("',", "")
            .trim()

        val expires = scriptText
            .substringAfter("window.masterPlaylist", "")
            .substringAfter("'expires': '", "")
            .substringBefore("',", "")
            .trim()

        val hasBParam = scriptText
            .substringAfter("url:", "")
            .substringBefore(",", "")
            .contains("b=1")

        val canPlayFHD = scriptText.contains("window.canPlayFHD = true")

        val masterParams = mutableMapOf<String, String>()
        masterParams["token"] = token
        masterParams["expires"] = expires

        if (hasBParam) masterParams["b"] = "1"
        if (canPlayFHD) masterParams["h"] = "1"
        masterParams["lang"] = providerLang

        val baseUrl = "https://vixsrc.to/playlist/${videoId}"
        val httpUrlBuilder = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?: throw IllegalArgumentException("Invalid base URL")
        masterParams.forEach { (key, value) -> httpUrlBuilder.addQueryParameter(key, value) }
        val finalUrl = httpUrlBuilder.build().toString()

        val finalHeaders = mutableMapOf(
            "Referer" to "$mainUrl/$currentEmbedPath",
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        )

        var videoSource = finalUrl

        try {
            val meta = http.getMeta(finalUrl, finalHeaders)
            val playlistContent = meta.body
            val langCode = providerLang
            val baseUri = meta.finalUrl.toHttpUrlOrNull()

            val lines = playlistContent.lines()
            val finalLines = mutableListOf<String>()
            val uriRegex = """URI=["']([^"']+)["']""".toRegex()

            for (line in lines) {
                var patchedLine = line

                if (line.startsWith("#")) {
                    patchedLine = uriRegex.replace(line) { matchResult ->
                        val relative = matchResult.groupValues[1]
                        if (relative.startsWith("http") || relative.startsWith("data:")) matchResult.value
                        else "URI=\"${baseUri?.resolve(relative) ?: relative}\""
                    }
                } else if (line.isNotBlank() && !line.startsWith("#")) {
                    patchedLine = baseUri?.resolve(line)?.toString() ?: line
                }

                if (patchedLine.startsWith("#EXT-X-MEDIA:TYPE=AUDIO")) {
                    patchedLine = patchedLine.replace(Regex("DEFAULT=YES", RegexOption.IGNORE_CASE), "DEFAULT=NO")
                        .replace(Regex("AUTOSELECT=YES", RegexOption.IGNORE_CASE), "AUTOSELECT=NO")

                    val isTargetAudio = patchedLine.contains("LANGUAGE=\"$langCode\"", ignoreCase = true) ||
                        patchedLine.contains("NAME=\"$langCode\"", ignoreCase = true) ||
                        (langCode == "it" && (patchedLine.contains("Italian", true) || patchedLine.contains("ita", true))) ||
                        (langCode == "es" && (patchedLine.contains("Spanish", true) || patchedLine.contains("Español", true) || patchedLine.contains("Castellano", true) || patchedLine.contains("spa", true))) ||
                        (langCode == "en" && (patchedLine.contains("English", true) || patchedLine.contains("eng", true)))

                    if (isTargetAudio) {
                        patchedLine = patchedLine.replace("DEFAULT=NO", "DEFAULT=YES")
                            .replace("AUTOSELECT=NO", "AUTOSELECT=YES")
                    }
                    finalLines.add(patchedLine)
                } else if (patchedLine.startsWith("#EXT-X-MEDIA:TYPE=SUBTITLES")) {
                    val trackName = patchedLine.substringAfter("NAME=\"", "Unknown").substringBefore("\"")
                    val trackLang = patchedLine.substringAfter("LANGUAGE=\"", "").substringBefore("\"")

                    // RESET SEMPRE
                    patchedLine = patchedLine.replace(Regex("DEFAULT=YES", RegexOption.IGNORE_CASE), "DEFAULT=NO")
                        .replace(Regex("AUTOSELECT=YES", RegexOption.IGNORE_CASE), "AUTOSELECT=NO")

                    // LOGICA: Se il nome o la lingua contiene "forced" E la lingua è quella giusta, ATTIVA.
                    val isForced = trackName.contains("forced", ignoreCase = true) || trackLang.contains("forced", ignoreCase = true) || patchedLine.contains("FORCED=YES", ignoreCase = true)
                    val isRightLanguage = trackLang.contains(langCode, ignoreCase = true) ||
                        trackName.contains(langCode, ignoreCase = true) ||
                        (langCode == "es" && (trackName.contains("Spanish", true) || trackName.contains("Español", true) || trackName.contains("Castellano", true) || trackLang.contains("spa", true))) ||
                        (langCode == "it" && (trackName.contains("Italian", true) || trackLang.contains("ita", true))) ||
                        (langCode == "en" && (trackName.contains("English", true) || trackLang.contains("eng", true)))

                    if (isForced && isRightLanguage) {
                        patchedLine = patchedLine.replace("DEFAULT=NO", "DEFAULT=YES")
                            .replace("AUTOSELECT=NO", "AUTOSELECT=YES")
                    }
                    finalLines.add(patchedLine)
                } else {
                    finalLines.add(patchedLine)
                }
            }

            val base64Manifest = sfB64Encode(finalLines.joinToString("\n").toByteArray(Charsets.UTF_8))
            videoSource = "data:application/vnd.apple.mpegurl;base64,$base64Manifest"
        } catch (e: Exception) {
            // Patching is best-effort: the plain playlist URL still plays.
        }

        return Video(
            source = videoSource,
            subtitles = listOf(),
            type = "application/vnd.apple.mpegurl",
            headers = finalHeaders
        )
    }
}
