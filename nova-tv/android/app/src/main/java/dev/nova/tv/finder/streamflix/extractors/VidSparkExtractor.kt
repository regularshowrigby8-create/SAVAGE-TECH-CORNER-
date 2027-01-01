package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.streamflix.models.Video
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * VidSpark direct HLS JSON API extractor (2026 verified via `x8rr/movies` &
 * `iamrz1/source-packs`).
 *
 * Endpoint:
 *   Movie: GET https://vidspark.to/api/vidora/v1/movie/{tmdbId}
 *   TV:    GET https://vidspark.to/api/vidora/v1/tv/{tmdbId}/{s}/{e}
 *
 * Sends `x-player-key` + matching `Referer`, and falls back to a keyless retry
 * on HTTP 401/403 (in case the frontend rotates the key), then `webSniff`.
 */
class VidSparkExtractor(
    http: HttpClient,
    webSniff: (suspend (String) -> List<Pair<String, String>>)? = null
) : Extractor(http, webSniff) {

    override val name = "VidSpark"
    override val mainUrl = "https://vidspark.to"

    companion object {
        const val PLAYER_KEY =
            "3a67e8866ae1d2bb9e81fe7f73315a56eb3bdf5e3e755c7554c8be6910aa6b13"
    }

    override suspend fun extract(link: String): Video {
        val origin = originOf(link)
        val path = Regex("""/(movie/\d+|tv/\d+/\d+/\d+)""").find(link)?.groupValues?.get(1)
        val apiUrl = when {
            link.contains("/api/vidora/v1/") -> link
            path != null -> "$origin/api/vidora/v1/$path"
            else -> throw Exception("VidSpark: cannot parse TMDB path from $link")
        }
        val refererPath = path?.let { "$origin/$it" } ?: "$origin/"

        val body = try {
            http.get(
                apiUrl,
                mapOf(
                    "User-Agent" to SF_BROWSER_UA,
                    "Referer" to refererPath,
                    "x-player-key" to PLAYER_KEY,
                    "Accept" to "application/json,*/*"
                )
            )
        } catch (e: HttpClient.HttpFailure) {
            if (e.status == 401 || e.status == 403) {
                http.get(
                    apiUrl,
                    mapOf(
                        "User-Agent" to SF_BROWSER_UA,
                        "Referer" to refererPath,
                        "Accept" to "application/json,*/*"
                    )
                )
            } else {
                return fallbackSniff(link, origin, e)
            }
        } catch (e: Exception) {
            if (e is java.net.UnknownHostException || e.cause is java.net.UnknownHostException) {
                throw e
            }
            return fallbackSniff(link, origin, e)
        }

        val json = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return fallbackSniff(link, origin, Exception("VidSpark: invalid JSON"))
        val okFlag = runCatching { json["result"]?.jsonPrimitive?.booleanOrNull }.getOrNull()
        if (okFlag == false) {
            throw Exception("VidSpark: title not available")
        }
        val sources = json["sources"] as? JsonArray
            ?: return fallbackSniff(link, origin, Exception("VidSpark: missing sources"))
        val streamUrl = sources.firstNotNullOfOrNull { el ->
            val obj = el as? JsonObject ?: return@firstNotNullOfOrNull null
            runCatching { obj["url"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                ?.trim()
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        } ?: return fallbackSniff(link, origin, Exception("VidSpark: empty sources"))

        return Video(
            source = streamUrl,
            headers = mapOf(
                "User-Agent" to SF_BROWSER_UA,
                "Referer" to "$origin/",
                "Origin" to origin
            ),
            type = if (streamUrl.contains(".mp4")) "video/mp4" else "application/vnd.apple.mpegurl"
        )
    }

    private suspend fun fallbackSniff(link: String, origin: String, cause: Exception): Video {
        val sniffTarget = if (link.contains("/api/vidora/v1/")) {
            link.replace("/api/vidora/v1/", "/")
        } else {
            link
        }
        val sniffed = webSniff?.invoke(sniffTarget).orEmpty()
        if (sniffed.isNotEmpty()) {
            val hit = sniffed.first()
            val refOrigin = hit.second.ifBlank { origin }.trimEnd('/')
            return Video(
                source = hit.first,
                headers = mapOf(
                    "User-Agent" to SF_BROWSER_UA,
                    "Referer" to "$refOrigin/",
                    "Origin" to refOrigin
                )
            )
        }
        throw cause
    }

    private fun originOf(url: String): String = runCatching {
        val u = java.net.URI(url)
        if (u.scheme != null && u.host != null) "${u.scheme}://${u.host}" else mainUrl
    }.getOrDefault(mainUrl)
}
