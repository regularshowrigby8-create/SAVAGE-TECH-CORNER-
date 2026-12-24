package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/**
 * Port of Streamflix `PrimeSrcExtractor` (§58): /api/v1/s lists
 * servers (name+key, duplicates numbered), each server's /api/v1/l
 * link then hop-dispatches through the registry to whatever host
 * actually serves it (upstream's companion `Extractor.extract`).
 * Retrofit+Gson -> [SfClient] + org.json.
 */
class PrimeSrcExtractor(http: HttpClient) : Extractor(http) {

    override val name = "PrimeSrc"
    override val mainUrl = "https://primesrc.me"

    suspend fun servers(videoType: Video.Type): List<Video.Server> {
        val apiUrl = when (videoType) {
            is Video.Type.Episode -> "$mainUrl/api/v1/s?tmdb=${videoType.tvShow.id}&season=${videoType.season.number}&episode=${videoType.number}&type=tv"
            is Video.Type.Movie -> "$mainUrl/api/v1/s?tmdb=${videoType.id}&type=movie"
        }

        return try {
            val body = sf.get(apiUrl)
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
        val body = sf.get(link)
        val videoLink = JSONObject(body).optString("link")

        return dispatch(videoLink)
    }
}
