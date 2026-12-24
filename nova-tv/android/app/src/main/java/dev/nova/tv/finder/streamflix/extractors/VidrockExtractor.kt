package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

// https://github.com/yogesh-hacker/MediaVanced/blob/main/sites/vidrock.py
/**
 * Port of Streamflix `VidrockExtractor` (§58): the TMDB id (or
 * id_season_episode) is AES-CBC encrypted with a static passphrase
 * into the /api/{movie|tv}/ path; the reply maps backend name ->
 * {url}; Atlas backends list qualities separately. The chosen
 * backend rides the link as a #fragment. Gson Map -> org.json;
 * android.util.Base64 URL_SAFE|NO_PADDING -> [sfB64Encode].
 */
class VidrockExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Vidrock"
    override val mainUrl = "https://vidrock.net"

    companion object {
        private const val PASSPHRASE = "x7k9mPqT2rWvY8zA5bC3nF6hJ2lK4mN9"

        /** Deterministic id encryption, shared with the NativeServers
         *  roster templates (§58) so the two encoders cannot drift. */
        fun encodeId(data: String): String {
            val key = PASSPHRASE.toByteArray(Charsets.UTF_8)
            val iv = key.copyOfRange(0, 16)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            val encrypted = cipher.doFinal(data.toByteArray(Charsets.UTF_8))
            return sfB64Encode(encrypted, urlSafe = true, noPad = true)
        }
    }

    private val passphrase = PASSPHRASE

    suspend fun servers(videoType: Video.Type): List<Video.Server> {
        val encoded = when (videoType) {
            is Video.Type.Movie -> encryptAndEncode(videoType.id)
            is Video.Type.Episode -> encryptAndEncode("${videoType.tvShow.id}_${videoType.season.number}_${videoType.number}")
        }

        val apiUrl = when (videoType) {
            is Video.Type.Episode -> "$mainUrl/api/tv/$encoded"
            is Video.Type.Movie -> "$mainUrl/api/movie/$encoded"
        }

        return try {
            val response = getStreams(apiUrl)

            response.mapNotNull { (serverName, data) ->
                val videoUrl = data["url"] ?: return@mapNotNull null
                if (videoUrl.isEmpty()) return@mapNotNull null

                Video.Server(
                    id = "$serverName-$videoUrl (Vidrock)",
                    name = "$serverName (Vidrock)",
                    src = "$apiUrl#$serverName"
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    suspend fun server(videoType: Video.Type): Video.Server? {
        return servers(videoType).firstOrNull()
    }

    override suspend fun extract(link: String): Video {
        val serverName = link.substringAfter("#", "").takeIf { it != link }
        val apiLink = link.substringBefore("#")

        val response = getStreams(apiLink)

        val serverEntry = if (!serverName.isNullOrEmpty()) {
            response.entries.find { it.key.equals(serverName, ignoreCase = true) }
        } else {
            response.entries.find { it.value["url"]?.isNotEmpty() == true }
        } ?: error("No video sources found")

        val actualServerName = serverEntry.key
        var videoUrl = serverEntry.value["url"]!!
        var type = "application/vnd.apple.mpegurl"

        if (actualServerName.equals("Atlas", ignoreCase = true)) {
            val qualities = try {
                getAtlasQualities(videoUrl)
            } catch (e: Exception) {
                emptyList()
            }
            val highest = qualities.maxByOrNull { it.resolution }
            if (highest != null) {
                videoUrl = highest.url
                type = "video/mp4"
            }
        }

        return Video(
            source = videoUrl,
            headers = mapOf(
                "Referer" to "$mainUrl/",
                "Origin" to mainUrl
            ),
            type = type
        )
    }

    private suspend fun getStreams(url: String): Map<String, Map<String, String>> {
        val body = http.get(url)
        val root = JSONObject(body)
        val result = mutableMapOf<String, Map<String, String>>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val serverName = keys.next()
            val entry = root.optJSONObject(serverName) ?: continue
            val fields = mutableMapOf<String, String>()
            val innerKeys = entry.keys()
            while (innerKeys.hasNext()) {
                val field = innerKeys.next()
                fields[field] = entry.optString(field)
            }
            result[serverName] = fields
        }
        return result
    }

    private suspend fun getAtlasQualities(url: String): List<AtlasQuality> {
        val body = http.get(url)
        val arr = org.json.JSONArray(body)
        return (0 until arr.length()).mapNotNull { i ->
            val item = arr.optJSONObject(i) ?: return@mapNotNull null
            AtlasQuality(
                resolution = item.optInt("resolution"),
                url = item.optString("url")
            )
        }
    }

    private fun encryptAndEncode(data: String): String = encodeId(data)

    data class AtlasQuality(
        val resolution: Int,
        val url: String
    )
}
