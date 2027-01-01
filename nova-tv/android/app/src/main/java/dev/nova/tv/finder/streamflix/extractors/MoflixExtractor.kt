package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/**
 * Port of Streamflix `MoflixExtractor` (§58): MStreamProvider-backed
 * API — base64 "tmdb|movie|{id}" title lookup -> video list (premium
 * filtered) -> playback resolve. Upstream baseUrl comes from
 * MStreamProvider's domain discovery; the default domain is used.
 * Retrofit+Gson -> [HttpClient] + org.json.
 */
class MoflixExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Moflix"
    override val mainUrl: String = "https://moflix-stream.xyz"
    override val aliasUrls = listOf("https://moflix-stream.xyz")

    private val browserHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:109.0) Gecko/20100101 Firefox/115.0",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.5",
        "Connection" to "keep-alive"
    )

    suspend fun servers(videoType: Video.Type): List<Video.Server> {
        val url = when (videoType) {
            is Video.Type.Episode -> {
                val id = sfB64Encode("tmdb|series|${videoType.tvShow.id}".toByteArray(Charsets.UTF_8))
                val mediaId = try {
                    getResponse(
                        "$mainUrl/api/v1/titles/$id?loader=titlePage",
                        referer = mainUrl
                    ).optJSONObject("title")?.optString("id")?.takeIf { it.isNotEmpty() } ?: id
                } catch (_: Exception) {
                    id
                }
                "$mainUrl/api/v1/titles/$mediaId/seasons/${videoType.season.number}/episodes/${videoType.number}?loader=episodePage"
            }
            is Video.Type.Movie -> {
                val id = sfB64Encode("tmdb|movie|${videoType.id}".toByteArray(Charsets.UTF_8))
                "$mainUrl/api/v1/titles/$id?loader=titlePage"
            }
        }

        return try {
            val response = getResponse(url, referer = mainUrl)
            val videos = response.optJSONArray("videos")
                ?: response.optJSONObject("title")?.optJSONArray("videos")
                ?: response.optJSONObject("episode")?.optJSONArray("videos")
                ?: org.json.JSONArray()

            (0 until videos.length()).mapNotNull { i ->
                val video = videos.optJSONObject(i) ?: return@mapNotNull null
                val src = video.optString("src")
                val resolveUrl = video.optString("playback_resolve_url")
                // Skip entries with no playable URL
                if (src.isBlank() && resolveUrl.isBlank()) return@mapNotNull null
                // Skip entries locked behind a paywall
                if (!video.isNull("premium_locked") && video.optBoolean("premium_locked", false)) return@mapNotNull null

                val finalSrc = if (resolveUrl.isNotBlank()) "$mainUrl/api/v1/$resolveUrl" else src

                Video.Server(
                    id = "Moflix-${video.optInt("id")}",
                    name = "Moflix - ${video.optString("name").ifBlank { "Mirror" }}",
                    src = finalSrc
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    override suspend fun extract(link: String): Video {
        if (link.contains("/playback") || link.contains(".m3u8")) {
            val source = if (link.contains("/playback")) {
                val videoId = link.substringAfter("videos/").substringBefore("/playback")
                try {
                    getPlayback(link, referer = "$mainUrl/watch/$videoId").optString("src")
                } catch (e: Exception) {
                    ""
                }
            } else {
                link
            }

            return Video(
                source = source,
                type = "application/vnd.apple.mpegurl"
            )
        }

        return dispatch(link)
    }

    private suspend fun getResponse(url: String, referer: String): JSONObject {
        val body = http.get(url, browserHeaders + ("Referer" to referer))
        return JSONObject(body)
    }

    private suspend fun getPlayback(url: String, referer: String): JSONObject {
        val body = http.get(
            url,
            mapOf(
                "Referer" to referer,
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:109.0) Gecko/20100101 Firefox/115.0"
            )
        )
        return JSONObject(body)
    }
}
