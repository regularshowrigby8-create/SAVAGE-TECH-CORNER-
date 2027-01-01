package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.streamflix.models.Video
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * CHQ direct JSON API extractor (zero scraping, zero auth, zero WebView).
 *
 * Endpoint:
 *   Movie: GET https://chq-api.ddns.me/api/streams/{tmdbId}
 *   TV:    GET https://chq-api.ddns.me/api/streams/{tmdbId}/{s}/{e}
 */
class ChqExtractor(http: HttpClient) : Extractor(http) {

    override val name = "CHQ"
    override val mainUrl = "https://chq-api.ddns.me"

    companion object {
        private val DOWNLOAD_ONLY_TOKENS = listOf(
            "10gbps",
            "pixeldrain",
            "hubcloud.",
            "hubcloud.mov",
            "hubcloud.ist",
            "pixel.hubcloud",
            "gdflix.",
            "fsl.",
            "gofile",
            "1fichier",
            "buzzheavier"
        )

        internal fun isDownloadOnly(url: String): Boolean {
            val low = url.lowercase()
            return DOWNLOAD_ONLY_TOKENS.any { it in low }
        }

        private fun qualityScore(title: String): Int {
            val t = title.lowercase()
            return when {
                "2160" in t || "4k" in t || "uhd" in t -> 2160
                "1080" in t || "fhd" in t -> 1080
                "720" in t || " hd" in t -> 720
                "480" in t || "sd" in t -> 480
                "360" in t -> 360
                else -> 0
            }
        }
    }

    override suspend fun extract(link: String): Video {
        val body = http.get(
            link,
            mapOf(
                "User-Agent" to SF_BROWSER_UA,
                "Accept" to "application/json,*/*"
            )
        )
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: throw Exception("CHQ: invalid JSON response")
        val arr = root["streams"] as? JsonArray
            ?: throw Exception("CHQ: missing streams array")

        val best = arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val url = runCatching { obj["url"]?.jsonPrimitive?.contentOrNull }.getOrNull()?.trim().orEmpty()
            if (!url.startsWith("http://") && !url.startsWith("https://")) return@mapNotNull null
            if (isDownloadOnly(url)) return@mapNotNull null
            val title = runCatching { obj["title"]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()
            val isHls = url.contains(".m3u8", ignoreCase = true)
            Triple(url, qualityScore(title) + (if (isHls) 10 else 0), isHls)
        }.maxByOrNull { it.second }
            ?: throw Exception("CHQ: no direct playable streams")

        return Video(
            source = best.first,
            headers = mapOf("User-Agent" to SF_BROWSER_UA),
            type = if (best.third) "application/vnd.apple.mpegurl" else null
        )
    }
}
