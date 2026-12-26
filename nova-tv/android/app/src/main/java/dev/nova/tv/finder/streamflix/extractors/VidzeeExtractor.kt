package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.streamflix.models.Video
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * VidZee extractor updated to the 2026-08+ plaintext streams API.
 *
 * The legacy `player.vidzee.wtf/api/server` and `core.vidzee.wtf/api-key`
 * endpoints now return HTTP 404. The replacement API returns plaintext JSON
 * when `e=0` is requested (skipping WASM decryption altogether):
 *   Movie: GET https://core.vidzee.wtf/streams/movie/{tmdbId}?s={server}&e=0
 *   TV:    GET https://core.vidzee.wtf/streams/tv/{tmdbId}/{s}/{e}?s={server}&e=0
 *
 * Response shape: `{"url":"https://...","language":"English","headers":{...}}`
 * Encrypted `{c: "..."}` blobs are rejected cleanly.
 */
class VidzeeExtractor(
    http: HttpClient,
    private val coreApi: String = "https://core.vidzee.wtf"
) : Extractor(http) {
    override val name = "Vidzee"
    override val mainUrl = "https://player.vidzee.wtf"
    override val aliasUrls = listOf("https://core.vidzee.wtf")

    data class ServerConfig(
        val id: String,
        val name: String,
        val server: String
    )

    companion object {
        /** Verified English / language-neutral VidZee backends (2026-11). */
        val ENGLISH_SERVERS = listOf(
            ServerConfig("vidzee", "Vidzee DCloud", "dcloud"),
            ServerConfig("vidzee-tik", "Vidzee Tik", "tik"),
            ServerConfig("vidzee-v6-en", "Vidzee V6 EN", "v6:English"),
            ServerConfig("vidzee-v4-en", "Vidzee V4 EN", "v4:English")
        )
    }

    fun servers(videoType: Video.Type): List<Video.Server> {
        val path = when (videoType) {
            is Video.Type.Movie -> "movie/${videoType.id}"
            is Video.Type.Episode -> "tv/${videoType.tvShow.id}/${videoType.season.number}/${videoType.number}"
        }
        return ENGLISH_SERVERS.map { config ->
            val encoded = java.net.URLEncoder.encode(config.server, "UTF-8")
            Video.Server(
                id = config.id,
                name = config.name,
                src = "$coreApi/streams/$path?s=$encoded&e=0"
            )
        }
    }

    fun server(videoType: Video.Type): Video.Server = servers(videoType).first()

    override suspend fun extract(link: String): Video {
        val apiUrl = if (link.contains("/streams/")) {
            if (link.contains("e=")) link
            else if (link.contains("?")) "$link&e=0"
            else "$link?e=0"
        } else {
            throw Exception("Vidzee: unsupported legacy URL $link")
        }

        val body = http.get(
            apiUrl,
            mapOf(
                "User-Agent" to SF_BROWSER_UA,
                "Origin" to mainUrl,
                "Referer" to "$mainUrl/",
                "Accept" to "application/json,*/*"
            )
        )
        val json = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: throw Exception("Vidzee: invalid JSON response")
        val streamUrl = json["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (json.containsKey("c") && streamUrl.isBlank()) {
            throw Exception("Vidzee: received encrypted blob instead of e=0 plaintext")
        }
        if (!streamUrl.startsWith("http://") && !streamUrl.startsWith("https://")) {
            throw Exception("Vidzee: no stream URL in response")
        }

        val replyHeaders = json["headers"] as? JsonObject
        val replyReferer = replyHeaders?.get("Referer")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val headers = buildMap {
            put("User-Agent", SF_BROWSER_UA)
            if (replyReferer != null) {
                put("Referer", replyReferer)
            } else {
                put("Referer", "$mainUrl/")
                put("Origin", mainUrl)
            }
            if (replyHeaders != null) {
                for ((k, elem) in replyHeaders) {
                    val v = runCatching { elem.jsonPrimitive.contentOrNull }.getOrNull()
                    if (!v.isNullOrBlank() && !k.equals("Referer", ignoreCase = true) && !k.equals("User-Agent", ignoreCase = true)) {
                        put(k, v)
                    }
                }
            }
        }

        val mimeType = when {
            Regex("""\.(mp4|mkv|webm)(?:\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(streamUrl) -> "video/mp4"
            else -> "application/vnd.apple.mpegurl"
        }
        return Video(
            source = streamUrl,
            headers = headers,
            type = mimeType
        )
    }
}
