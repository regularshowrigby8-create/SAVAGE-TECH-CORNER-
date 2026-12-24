package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONArray
import org.json.JSONObject

/**
 * Net27 / MovieBox TMDB REST API extractor (2026 verified via NetMirror).
 *
 * Endpoint:
 *   Movie: GET https://net27.cc/api/embed-tmdb/{tmdbId}
 *   TV:    GET https://net27.cc/api/embed-tmdb/{tmdbId}?type=tv&s={s}&e={e}
 *
 * Streams served on `bcdnxw.hakunaymatata.com` / MovieBox CDN expect
 * `Referer: https://videodownloader.site/` (falls back cleanly via
 * NovaPlayer's header-strip retry if a specific edge rejects it).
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

    private fun extractBestUrl(body: String): String? {
        val trimmed = body.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed.lineSequence().firstOrNull()?.trim()
        }
        val candidates = mutableListOf<Pair<Int, String>>()
        fun collect(url: String?, scoreHint: String = "") {
            val u = url?.trim().orEmpty()
            if (!u.startsWith("http://") && !u.startsWith("https://")) return
            val score = Regex("""(\d{3,4})""").find(scoreHint)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""(\d{3,4})p""").find(u)?.groupValues?.get(1)?.toIntOrNull()
                ?: 0
            candidates.add(score to u)
        }
        fun walkArray(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                collect(
                    obj.optString("url").ifBlank { obj.optString("file") }.ifBlank { obj.optString("src") },
                    obj.optString("quality").ifBlank { obj.optString("resolution") }.ifBlank { obj.optString("label") }
                )
            }
        }
        val root = runCatching { JSONObject(trimmed) }.getOrNull()
        if (root != null) {
            collect(root.optString("url").ifBlank { root.optString("stream") }.ifBlank { root.optString("file") })
            walkArray(root.optJSONArray("sources"))
            walkArray(root.optJSONArray("streams"))
            walkArray(root.optJSONArray("qualities"))
            walkArray(root.optJSONArray("downloads"))
            root.optJSONObject("data")?.let { data ->
                collect(data.optString("url").ifBlank { data.optString("stream") })
                walkArray(data.optJSONArray("sources"))
                walkArray(data.optJSONArray("streams"))
                walkArray(data.optJSONArray("qualities"))
                walkArray(data.optJSONArray("downloads"))
            }
        } else if (trimmed.startsWith("[")) {
            walkArray(runCatching { JSONArray(trimmed) }.getOrNull())
        }
        return candidates.maxByOrNull { it.first }?.second
    }
}
