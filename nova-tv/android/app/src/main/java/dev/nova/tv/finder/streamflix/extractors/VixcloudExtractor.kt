package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * Port of Streamflix `VixcloudExtractor` (§58): window.video id +
 * masterPlaylist params -> /playlist/{id}?token&expires[&b=1][&h=1]
 * [&language=]. With a preferredLanguage, fetches + patches the
 * manifest (audio/subtitle DEFAULT flags, relative URI absolutize)
 * and returns it as a base64 data: URI — same device as VixSrc.
 * Not in the upstream registry (VixSrcProvider delegates to it).
 */
class VixcloudExtractor(
    http: HttpClient,
    private val preferredLanguage: String? = null,
    private var customReferer: String? = null
) : Extractor(http) {

    override val name = "vixcloud"
    override val mainUrl = "https://vixcloud.co/"

    private fun sanitizeJsonKeysAndQuotes(jsonLikeString: String): String {
        var temp = jsonLikeString
        temp = temp.replace("'", "\"")
        temp = Regex("""(\b(?:id|filename|token|expires|asn)\b)\s*:""").replace(temp) { matchResult ->
            "\"${matchResult.groupValues[1]}\":"
        }
        return temp
    }

    private fun removeTrailingCommaFromJsonObjectString(jsonString: String): String {
        val temp = jsonString.trim()
        val lastBraceIndex = temp.lastIndexOf('}')
        if (lastBraceIndex > 0 && temp.startsWith("{")) {
            var charIndexBeforeBrace = lastBraceIndex - 1
            while (charIndexBeforeBrace >= 0 && temp[charIndexBeforeBrace].isWhitespace()) {
                charIndexBeforeBrace--
            }
            if (charIndexBeforeBrace >= 0 && temp[charIndexBeforeBrace] == ',') {
                return temp.take(charIndexBeforeBrace) + temp.substring(charIndexBeforeBrace + 1)
            }
        }
        return jsonString
    }

    override suspend fun extract(link: String): Video {
        val uri = link.toHttpUrlOrNull() ?: throw Exception("Invalid Vixcloud link")
        val currentMainUrl = "${uri.scheme}://${uri.host}/"
        val referer = customReferer ?: currentMainUrl

        val pageUrl = currentMainUrl + uri.encodedPath.trimStart('/') +
            if (uri.encodedQuery != null) "?" + uri.encodedQuery else ""
        val source = http.doc(
            pageUrl,
            mapOf(
                "Referer" to referer,
                "User-Agent" to SF_BROWSER_UA,
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7",
                "Accept-Language" to "it-IT,it;q=0.9,en-US;q=0.8,en;q=0.7"
            )
        )

        val scriptText = source.body().selectFirst("script")?.data() ?: ""

        var videoJson = scriptText
            .substringAfter("window.video = ", "")
            .substringBefore(";", "")
            .trim()

        // Fallback: window.video without spaces / other variants
        if (videoJson.isEmpty()) {
            videoJson = scriptText
                .substringAfter("window.video=", "")
                .substringBefore(";", "")
                .trim()
        }

        if (videoJson.isNotEmpty()) {
            videoJson = sanitizeJsonKeysAndQuotes(videoJson)
            videoJson = removeTrailingCommaFromJsonObjectString(videoJson)
            if (!videoJson.startsWith("{") && videoJson.contains(":")) videoJson = "{$videoJson"
            if (!videoJson.endsWith("}") && videoJson.contains(":")) videoJson = "$videoJson}"
        }

        val paramsObjectContent = scriptText
            .substringAfter("window.masterPlaylist", "")
            .substringAfter("params: {", "")
            .substringBefore("},", "")
            .trim()

        // Fallback params
        val tokenFallback = scriptText.substringAfter("token: \"", "").substringBefore("\"")
        val expiresFallback = scriptText.substringAfter("expires: \"", "").substringBefore("\"")

        val masterPlaylistJson: String
        if (paramsObjectContent.isNotEmpty()) {
            var processedParams = sanitizeJsonKeysAndQuotes(paramsObjectContent)
            processedParams = processedParams.trim()
            if (processedParams.endsWith(",")) {
                processedParams = processedParams.dropLast(1).trim()
            }
            masterPlaylistJson = "{$processedParams}"
        } else {
            masterPlaylistJson = "{}"
        }

        val hasBParam = scriptText
            .substringAfter("url:", "")
            .substringBefore(",", "")
            .contains("b=1")

        val windowVideo = JSONObject(videoJson)
        val masterPlaylist = JSONObject(masterPlaylistJson)

        data class WindowParams(val token: String?, val expires: String?)
        fun JSONObject.toWindowParams(): WindowParams = WindowParams(
            token = if (isNull("token")) null else optString("token").takeIf { it.isNotEmpty() },
            expires = if (isNull("expires")) null else optString("expires").takeIf { it.isNotEmpty() }
        )
        val masterParamsObj = masterPlaylist.toWindowParams()

        val masterParams = mutableMapOf<String, String>()
        if (masterParamsObj.token != null) {
            masterParams["token"] = masterParamsObj.token
        } else if (tokenFallback.isNotEmpty()) {
            masterParams["token"] = tokenFallback
        }

        if (masterParamsObj.expires != null) {
            masterParams["expires"] = masterParamsObj.expires
        } else if (expiresFallback.isNotEmpty()) {
            masterParams["expires"] = expiresFallback
        }

        val currentParams = link.split("&")
            .map { param -> param.split("=") }
            .filter { it.size == 2 }
            .associate { it[0] to it[1] }

        if (hasBParam) masterParams["b"] = "1"
        if (currentParams.containsKey("canPlayFHD")) masterParams["h"] = "1"

        preferredLanguage?.let { masterParams["language"] = it }

        val baseUrl = "https://${uri.host}/playlist/${windowVideo.optInt("id")}"
        val httpUrlBuilder = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?: throw IllegalArgumentException("Invalid base URL")
        masterParams.forEach { (key, value) -> httpUrlBuilder.addQueryParameter(key, value) }
        val finalUrl = httpUrlBuilder.build().toString()

        val finalHeaders = mutableMapOf(
            "Referer" to currentMainUrl,
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36"
        )

        preferredLanguage?.let { lang ->
            finalHeaders["Accept-Language"] = if (lang == "en") "en-US,en;q=0.9" else "it-IT,it;q=0.9"
            finalHeaders["Cookie"] = "language=$lang"
        }

        var videoSource = finalUrl

        if (preferredLanguage != null) {
            try {
                val meta = http.getMeta(finalUrl, finalHeaders)
                if (meta.body.isNotEmpty()) {
                    val playlistContent = meta.body
                    val langCode = preferredLanguage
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
                                else "URI=\"${baseUri?.resolve(relative)?.toString() ?: relative}\""
                            }
                        } else if (line.isNotBlank() && !line.startsWith("#")) {
                            patchedLine = baseUri?.resolve(line)?.toString() ?: line
                        }

                        if (patchedLine.startsWith("#EXT-X-MEDIA:TYPE=AUDIO")) {
                            patchedLine = patchedLine.replace(Regex("DEFAULT=YES", RegexOption.IGNORE_CASE), "DEFAULT=NO")
                                .replace(Regex("AUTOSELECT=YES", RegexOption.IGNORE_CASE), "AUTOSELECT=NO")

                            val isTargetAudio = patchedLine.contains("LANGUAGE=\"$langCode\"", ignoreCase = true) ||
                                patchedLine.contains("NAME=\"$langCode\"", ignoreCase = true) ||
                                (langCode == "it" && patchedLine.contains("Italian", ignoreCase = true)) ||
                                (langCode == "en" && patchedLine.contains("English", ignoreCase = true))

                            if (isTargetAudio) {
                                patchedLine = patchedLine.replace("DEFAULT=NO", "DEFAULT=YES")
                                    .replace("AUTOSELECT=NO", "AUTOSELECT=YES")
                            }
                            finalLines.add(patchedLine)
                        } else if (patchedLine.startsWith("#EXT-X-MEDIA:TYPE=SUBTITLES")) {
                            val trackName = patchedLine.substringAfter("NAME=\"", "Unknown").substringBefore("\"")
                            val trackLang = patchedLine.substringAfter("LANGUAGE=\"", "").substringBefore("\"")

                            // RESET ALWAYS
                            patchedLine = patchedLine.replace(Regex("DEFAULT=YES", RegexOption.IGNORE_CASE), "DEFAULT=NO")
                                .replace(Regex("AUTOSELECT=YES", RegexOption.IGNORE_CASE), "AUTOSELECT=NO")

                            // Activate only forced tracks in the preferred language
                            val isForced = trackName.contains("forced", ignoreCase = true) || trackLang.contains("forced", ignoreCase = true) || patchedLine.contains("FORCED=YES", ignoreCase = true)
                            val isRightLanguage = trackLang.contains(langCode, ignoreCase = true) ||
                                trackName.contains(langCode, ignoreCase = true) ||
                                (langCode == "it" && trackName.contains("Italian", ignoreCase = true)) ||
                                (langCode == "en" && trackName.contains("English", ignoreCase = true))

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
                }
            } catch (e: Exception) {
                // keep the direct playlist URL
            }
        }

        return Video(
            source = videoSource,
            subtitles = listOf(),
            type = "application/vnd.apple.mpegurl",
            headers = finalHeaders
        )
    }
}
