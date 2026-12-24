package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Port of Streamflix `VidzeeExtractor` (§58): 14 named backends ->
 * /api/server -> AES-GCM master-key fetch (core.vidzee.wtf, key
 * derived from a static passphrase) -> AES-CBC link decrypt ("iv:ct"
 * base64 pair) -> media URL + tracks. Raw OkHttp -> [HttpClient];
 * android.util.Base64 -> [sfB64Decode].
 */
class VidzeeExtractor(http: HttpClient) : Extractor(http) {
    override val name = "Vidzee"
    override val mainUrl = "https://player.vidzee.wtf"
    private val coreApi = "https://core.vidzee.wtf"
    private val staticPass = "4f2a9c7d1e8b3a6f0d5c2e9a7b1f4d8c"

    data class ServerConfig(
        val name: String,
        val index: Int
    )

    private val servers = listOf(
        ServerConfig("Nflix", 0),
        ServerConfig("Duke", 1),
        ServerConfig("Glory", 2),
        ServerConfig("Nazy", 3),
        ServerConfig("Atlas", 4),
        ServerConfig("Drag", 5),
        ServerConfig("Achilles", 6),
        ServerConfig("Viet", 7),
        ServerConfig("Velocità", 8),
        ServerConfig("Hindi", 9),
        ServerConfig("Bengali", 10),
        ServerConfig("Tamil", 11),
        ServerConfig("Telugu", 12),
        ServerConfig("Malayalam", 13)
    )

    fun servers(videoType: Video.Type): List<Video.Server> {
        val baseUrl = when (videoType) {
            is Video.Type.Movie -> "$mainUrl/api/server?id=${videoType.id}"
            is Video.Type.Episode -> "$mainUrl/api/server?id=${videoType.tvShow.id}&ss=${videoType.season.number}&ep=${videoType.number}"
        }

        return servers.map { config ->
            Video.Server(
                id = "${config.name} (Vidzee)",
                name = "${config.name} (Vidzee)",
                src = "$baseUrl&sr=${config.index}"
            )
        }
    }

    fun server(videoType: Video.Type): Video.Server {
        return servers(videoType).first()
    }

    override suspend fun extract(link: String): Video {
        val masterKey = getMasterKeyOrThrow()

        try {
            val body = http.get(
                link,
                mapOf(
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Safari/537.36",
                    "Origin" to mainUrl,
                    "Referer" to "$mainUrl/"
                )
            )
            val json = JSONObject(body)
            val urlArray = json.optJSONArray("url") ?: throw Exception("No URLs found")
            if (urlArray.length() == 0) throw Exception("Empty URL array")

            val content = urlArray.getJSONObject(0)
            val encryptedLink = content.optString("link")
            if (encryptedLink.isEmpty()) throw Exception("Empty encrypted link")

            val decryptedUrl = decryptLink(encryptedLink, masterKey)
                ?: throw Exception("Failed to decrypt link")

            val tracks = json.optJSONArray("tracks")
            val subtitles = mutableListOf<Video.Subtitle>()
            if (tracks != null) {
                for (i in 0 until tracks.length()) {
                    val track = tracks.getJSONObject(i)
                    val subUrl = track.optString("url")
                    if (subUrl.isNotEmpty()) {
                        subtitles.add(Video.Subtitle(
                            label = track.optString("lang", "Unknown"),
                            file = subUrl
                        ))
                    }
                }
            }

            val isDukeServer = link.contains("sr=1")
            val mimeType = if (isDukeServer) "video/mp4" else "application/vnd.apple.mpegurl"

            return Video(
                source = decryptedUrl,
                subtitles = subtitles,
                headers = mapOf(
                    "Referer" to mainUrl,
                    "Origin" to mainUrl,
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Safari/537.36"
                ),
                type = mimeType
            )
        } catch (e: Exception) {
            throw Exception("Failed to extract video: ${e.message}")
        }
    }

    private suspend fun getMasterKeyOrThrow(): String {
        val now = System.currentTimeMillis()
        val cached = cachedMasterKey
        if (cached != null && now - cachedMasterKeyAtMs < KEY_CACHE_MS) {
            return cached
        }
        if (now < keyFailUntilMs) {
            val err = lastKeyError ?: "cooldown active"
            throw Exception("Vidzee master key unavailable ($err)")
        }
        return try {
            val b64Data = http.get(
                "$coreApi/api-key",
                mapOf(
                    "User-Agent" to dev.nova.tv.data.remote.SF_BROWSER_UA,
                    "Accept" to "*/*",
                    "Origin" to mainUrl,
                    "Referer" to "$mainUrl/"
                )
            ).trim()
            val data = sfB64Decode(b64Data)
            if (data.size < 29) {
                throw Exception("key payload too short (${data.size}b)")
            }

            val iv = data.sliceArray(0 until 12)
            val tag = data.sliceArray(12 until 28)
            val ciphertext = data.sliceArray(28 until data.size)

            val key = MessageDigest.getInstance("SHA-256")
                .digest(staticPass.toByteArray(Charsets.UTF_8))

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val spec = GCMParameterSpec(128, iv)
            val secretKey = SecretKeySpec(key, "AES")

            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec)

            // In Java/Android, the tag is expected to be at the end of the ciphertext
            val combined = ciphertext + tag
            val decrypted = cipher.doFinal(combined)

            val masterKey = String(decrypted, Charsets.UTF_8)
            cachedMasterKey = masterKey
            cachedMasterKeyAtMs = now
            keyFailUntilMs = 0L
            lastKeyError = null
            masterKey
        } catch (e: Exception) {
            val reason = "${e.javaClass.simpleName}: ${e.message ?: "unknown"}"
            keyFailUntilMs = now + KEY_FAIL_COOLDOWN_MS
            lastKeyError = reason
            throw Exception("Failed to get Vidzee master key ($reason)")
        }
    }

    companion object {
        private const val KEY_CACHE_MS = 10L * 60 * 1000
        private const val KEY_FAIL_COOLDOWN_MS = 5L * 60 * 1000

        @Volatile private var cachedMasterKey: String? = null
        @Volatile private var cachedMasterKeyAtMs: Long = 0L
        @Volatile private var keyFailUntilMs: Long = 0L
        @Volatile private var lastKeyError: String? = null

        internal fun resetKeyCacheForTests() {
            cachedMasterKey = null
            cachedMasterKeyAtMs = 0L
            keyFailUntilMs = 0L
            lastKeyError = null
        }
    }

    private fun decryptLink(encLink: String, masterKey: String): String? {
        return try {
            val decodedRaw = String(sfB64Decode(encLink), Charsets.UTF_8)
            val parts = decodedRaw.split(":")
            val iv = sfB64Decode(parts[0])
            val ciphertext = sfB64Decode(parts[1])

            val keyBytes = masterKey.toByteArray(Charsets.UTF_8)
            val paddedKey = ByteArray(32) { i -> if (i < keyBytes.size) keyBytes[i] else 0 }

            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            val secretKey = SecretKeySpec(paddedKey, "AES")
            val ivSpec = IvParameterSpec(iv)

            cipher.init(Cipher.DECRYPT_MODE, secretKey, ivSpec)
            val decrypted = cipher.doFinal(ciphertext)

            String(decrypted, Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }
}
