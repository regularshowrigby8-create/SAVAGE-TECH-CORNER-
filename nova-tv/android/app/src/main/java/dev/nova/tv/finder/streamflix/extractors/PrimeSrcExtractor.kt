package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/**
 * Port of Streamflix `PrimeSrcExtractor` (§58): /api/v1/s lists
 * servers (name+key, duplicates numbered), each server's /api/v1/l
 * link then hop-dispatches through the registry to whatever host
 * actually serves it (upstream's companion `Extractor.extract`).
 * Retrofit+Gson -> [HttpClient] + org.json.
 */
class PrimeSrcExtractor(http: HttpClient) : Extractor(http) {

    override val name = "PrimeSrc"
    override val mainUrl = "https://primesrc.me"

    private fun apiHeaders(): Map<String, String> = mapOf(
        "Referer" to "$mainUrl/",
        "Origin" to mainUrl,
        "Accept" to "application/json, text/plain, */*",
        "User-Agent" to dev.nova.tv.data.remote.SF_BROWSER_UA
    )

    suspend fun servers(videoType: Video.Type): List<Video.Server> {
        val apiUrl = when (videoType) {
            is Video.Type.Episode -> "$mainUrl/api/v1/s?tmdb=${videoType.tvShow.id}&season=${videoType.season.number}&episode=${videoType.number}&type=tv"
            is Video.Type.Movie -> "$mainUrl/api/v1/s?tmdb=${videoType.id}&type=movie"
        }

        return try {
            val body = http.get(apiUrl, apiHeaders())
            val serversArray = JSONObject(body).optJSONArray("servers") ?: return emptyList()

            // Track server name counts to number duplicates
            val nameCount = mutableMapOf<String, Int>()

            (0 until serversArray.length()).map { i ->
                val server = serversArray.getJSONObject(i)
                val serverName = server.optString("name")
                val serverKey = server.optString("key")

                val count = nameCount.getOrDefault(serverName, 0) + 1
                nameCount[serverName] = count

                val suffix = if (count > 1) " $count" else ""
                val displayName = "$serverName$suffix (PrimeSrc)"

                Video.Server(
                    id = "$serverName-$serverKey (PrimeSrc)",
                    name = displayName,
                    src = "$mainUrl/api/v1/l?key=$serverKey"
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    suspend fun server(videoType: Video.Type): Video.Server {
        return servers(videoType).first()
    }

    override suspend fun extract(link: String): Video {
        // §58 roster-shim adaptation: NativeServers templates point at
        // the /api/v1/s list URL (its key is unknowable in advance), so
        // try up to 6 returned servers' /l links instead of failing on #1.
        if (link.contains("/api/v1/s?")) {
            val query = link.substringAfter("?").split("&")
                .mapNotNull { part -> part.split("=", limit = 2).takeIf { it.size == 2 } }
                .associate { it[0] to it[1] }
            val tmdbId = query["tmdb"].orEmpty()
            val videoType: Video.Type = if (query["type"] == "tv") {
                Video.Type.Episode(
                    id = "",
                    number = query["episode"]?.toIntOrNull() ?: 1,
                    tvShow = Video.Type.Episode.TvShow(id = tmdbId, title = "", releaseDate = null, imdbId = null),
                    season = Video.Type.Episode.Season(number = query["season"]?.toIntOrNull() ?: 1)
                )
            } else {
                Video.Type.Movie(id = tmdbId, title = "", releaseDate = "", imdbId = null)
            }
            val listed = servers(videoType)
            if (listed.isEmpty()) {
                throw Exception("PrimeSrc: no servers listed for $tmdbId")
            }
            var lastError: Exception? = null
            for (candidate in listed.take(MAX_CANDIDATES)) {
                try {
                    return dispatch(candidate.src)
                } catch (e: Exception) {
                    lastError = e
                }
            }
            throw lastError ?: Exception("PrimeSrc: all candidate servers failed")
        }
        val body = http.get(link, apiHeaders())
        val videoLink = JSONObject(body).optString("link")
        if (videoLink.isBlank()) throw Exception("PrimeSrc: empty link response")

        return dispatch(videoLink)
    }

    companion object {
        private const val MAX_CANDIDATES = 6
    }
}
