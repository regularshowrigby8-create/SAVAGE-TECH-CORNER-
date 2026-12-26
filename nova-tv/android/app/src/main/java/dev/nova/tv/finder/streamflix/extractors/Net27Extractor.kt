package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.streamflix.models.Video
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Net27 / MovieBox TMDB REST API extractor (2026 verified via NetMirror).
 *
 * Endpoint:
 *   Movie: GET https://net27.cc/api/embed-tmdb/{tmdbId}
 *   TV:    GET https://net27.cc/api/embed-tmdb/{tmdbId}?type=tv&s={s}&e={e}
 */
class Net27Extractor(http: HttpClient) : Extractor(http) {

    override val name = "Net27"
    override val mainUrl = "https://net27.cc"

    companion object {
        const val PLAYBACK_REFERER = "https://videodownloader.site/"
    }

    override suspend fun extract(link: String): Video {
        val body = http.get(
            link,
            mapOf(
                "User-Agent" to SF_BROWSER_UA,
                "Accept" to "application/json,*/*"
            )
        )
        val url = extractBestUrl(body)
            ?: throw Exception("Net27: no playable URL in response")
        val headers = if (url.lowercase().contains("hakunaymatata.com") && !url.lowercase().contains("bcdnxw")) {
            emptyMap()
        } else {
            mapOf(
                "User-Agent" to SF_BROWSER_UA,
                "Referer" to PLAYBACK_REFERER
            )
        }
        return Video(
            source = url,
            headers = headers,
            bareHeaders = headers.isEmpty(),
            type = when {
                url.contains(".m3u8", ignoreCase = true) -> "application/vnd.apple.mpegurl"
                url.contains(".mpd", ignoreCase = true) -> "application/dash+xml"
                else -> "video/mp4"
            }
        )
    }

    private fun JsonObject.str(key: String): String =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()

    private fun extractBestUrl(body: String): String? {
        val trimmed = body.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed.lineSequence().firstOrNull()?.trim()
        }
        val candidates = mutableListOf<Pair<Int, String>>()
        fun collect(url: String, scoreHint: String = "") {
            val u = url.trim()
            if (!u.startsWith("http://") && !u.startsWith("https://")) return
            val score = Regex("""(\d{3,4})""").find(scoreHint)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""(\d{3,4})p""").find(u)?.groupValues?.get(1)?.toIntOrNull()
                ?: 0
            candidates.add(score to u)
        }
        fun walkArray(el: JsonElement?) {
            val arr = el as? JsonArray ?: return
            for (item in arr) {
                val obj = item as? JsonObject ?: continue
                val u = obj.str("url").ifBlank { obj.str("file") }.ifBlank { obj.str("src") }
                val q = obj.str("quality").ifBlank { obj.str("resolution") }.ifBlank { obj.str("label") }
                collect(u, q)
            }
        }
        val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull() ?: return null
        when (parsed) {
            is JsonObject -> {
                collect(parsed.str("url").ifBlank { parsed.str("stream") }.ifBlank { parsed.str("file") })
                walkArray(parsed["sources"])
                walkArray(parsed["streams"])
                walkArray(parsed["qualities"])
                walkArray(parsed["downloads"])
                (parsed["data"] as? JsonObject)?.let { data ->
                    collect(data.str("url").ifBlank { data.str("stream") })
                    walkArray(data["sources"])
                    walkArray(data["streams"])
                    walkArray(data["qualities"])
                    walkArray(data["downloads"])
                }
            }
            is JsonArray -> walkArray(parsed)
            else -> Unit
        }
        return candidates.maxByOrNull { it.first }?.second
    }
}
