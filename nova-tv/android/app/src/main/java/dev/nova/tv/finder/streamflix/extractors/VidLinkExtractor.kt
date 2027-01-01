package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * VidLink (§58): Streamflix's server shape, Nova's §57 native protocol.
 *
 * Upstream Streamflix intercepts the page's own /api/b/ fetch in a
 * WebView (its hook installs at onPageFinished — after the fetch it
 * wants has already fired; that timing bug is why this server showed
 * "Failed" on device). Nova's §57 port speaks the API directly: the
 * TMDB id is AES-256-CBC encrypted (random IV, "ivHex:ctHex", base64)
 * into the /api/b/ path, and the encrypted reply decrypts with the
 * same key. The WebView sniff remains as fallback when one is wired.
 */
class VidLinkExtractor(
    http: HttpClient,
    webSniff: (suspend (String) -> List<Pair<String, String>>)? = null
) : Extractor(http, webSniff) {

    override val name = "VidLink"
    override val mainUrl = "https://vidlink.pro"

    fun server(videoType: Video.Type): Video.Server {
        return Video.Server(
            id = name,
            name = name,
            src = when (videoType) {
                is Video.Type.Movie -> "$mainUrl/movie/${videoType.id}"
                is Video.Type.Episode -> "$mainUrl/tv/${videoType.tvShow.id}/${videoType.season.number}/${videoType.number}"
            },
        )
    }

    override suspend fun extract(link: String): Video {
        try {
            return extractNative(link)
        } catch (e: Exception) {
            val sniffed = webSniff?.invoke(link).orEmpty()
            if (sniffed.isNotEmpty()) {
                val url = sniffed.first().first
                return buildVideo(url, emptyList())
            }
            throw e
        }
    }

    private fun buildVideo(url: String, subtitles: List<Video.Subtitle>): Video {
        // VidLink's hakunaymatata.com CDN rejects Referer, Origin, and spoofed
        // browser User-Agent headers with HTTP 403. Emit bareHeaders = true so
        // ServerPlaybackEngine and NovaPlayer send clean requests.
        val bare = url.lowercase().contains("hakunaymatata.com")
        return if (bare) {
            Video(
                source = url,
                subtitles = subtitles,
                headers = emptyMap(),
                bareHeaders = true
            )
        } else {
            Video(
                source = url,
                subtitles = subtitles,
                headers = mapOf(
                    "Referer" to "$mainUrl/",
                    "Origin" to mainUrl,
                    "User-Agent" to dev.nova.tv.data.remote.SF_BROWSER_UA
                )
            )
        }
    }

    private suspend fun extractNative(link: String): Video {
        val m = Regex("""/(movie|tv)/(\d+)(?:/(\d+)/(\d+))?""").find(link)
            ?: throw Exception("VidLink: cannot parse tmdb id from $link")
        val type = m.groupValues[1]
        val tmdbId = m.groupValues[2]
        val season = m.groupValues.getOrNull(3).orEmpty()
        val episode = m.groupValues.getOrNull(4).orEmpty()
        if (type == "tv" && (season.isEmpty() || episode.isEmpty())) {
            throw Exception("VidLink: missing season/episode in $link")
        }
        val encoded = vidlinkEncode(tmdbId)
        val api = if (type == "tv") {
            "https://vidlink.pro/api/b/tv/$encoded/$season/$episode?multiLang=0"
        } else {
            "https://vidlink.pro/api/b/movie/$encoded?multiLang=0"
        }
        val body = http.get(
            api,
            mapOf(
                "Referer" to "https://vidlink.pro/",
                "Origin" to "https://vidlink.pro",
                "Accept" to "*/*"
            )
        )
        val parsed = vidlinkParseBody(body)
            ?: throw Exception("VidLink: no playlist in API reply")
        return buildVideo(parsed.playlist, parsed.subtitles)
    }

    private data class VidLinkParsed(
        val playlist: String,
        val subtitles: List<Video.Subtitle>
    )

    /** Decrypts an "ivHex:ctHex" body (passes plain JSON through) and picks
     *  the playlist: stream.playlist, else best quality, else sources[0]. */
    private fun vidlinkParseBody(body: String): VidLinkParsed? {
        val text = body.trim()
        val jsonText = if (Regex("""^[0-9a-fA-F]+:[0-9a-fA-F]+$""").matches(text)) {
            val (ivHex, ctHex) = text.split(":", limit = 2)
            val iv = hexToBytes(ivHex) ?: return null
            val ct = hexToBytes(ctHex) ?: return null
            runCatching {
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(vidlinkKeyBytes(), "AES"),
                    IvParameterSpec(iv)
                )
                String(cipher.doFinal(ct), Charsets.UTF_8)
            }.getOrNull() ?: return null
        } else {
            text
        }
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val stream = root.optJSONObject("stream")
        val fromStream = stream?.optString("playlist")?.takeIf { it.isNotBlank() }
            ?: stream?.optJSONObject("qualities")?.let { quals ->
                quals.keys().asSequence()
                    .maxByOrNull { it.toIntOrNull() ?: -1 }
                    ?.let { quals.optJSONObject(it)?.optString("url") }
            }
        val playlist = fromStream
            ?: root.optString("playlist").takeIf { it.isNotBlank() }
            ?: root.optJSONArray("sources")?.let { arr ->
                (0 until arr.length()).firstNotNullOfOrNull { i ->
                    arr.optJSONObject(i)?.optString("file")
                        ?.takeIf { it.contains(".m3u8") }
                }
            }
            ?: return null
        if (!playlist.startsWith("http")) return null

        val captionsList = mutableListOf<Video.Subtitle>()
        val captions = stream?.optJSONArray("captions")
        if (captions != null) {
            for (i in 0 until captions.length()) {
                val cap = captions.getJSONObject(i)
                val id = cap.optString("id")
                val url = cap.optString("url")
                val lang = cap.optString("language")
                // Streamflix #188: API puts a numeric caption id in "id" and the
                // actual caption file URL in "url". Prefer url when http(s).
                val file = if (url.startsWith("http://", ignoreCase = true) ||
                    url.startsWith("https://", ignoreCase = true)
                ) url else id
                if (file.isNotBlank()) {
                    captionsList.add(Video.Subtitle(lang, file))
                }
            }
        }
        return VidLinkParsed(playlist, captionsList)
    }

    private fun vidlinkEncode(tmdbId: String): String {
        val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(vidlinkKeyBytes(), "AES"),
            IvParameterSpec(iv)
        )
        val ct = cipher.doFinal(tmdbId.toByteArray(Charsets.UTF_8))
        val pair = iv.joinToString("") { "%02x".format(it) } + ":" +
            ct.joinToString("") { "%02x".format(it) }
        return java.util.Base64.getEncoder().encodeToString(pair.toByteArray(Charsets.UTF_8))
    }

    private fun hexToBytes(hex: String): ByteArray? {
        val cleaned = hex.trim()
        if (cleaned.length % 2 != 0) return null
        return runCatching {
            ByteArray(cleaned.length / 2) { i ->
                cleaned.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    }

    private fun vidlinkKeyBytes(): ByteArray = hexToBytes(VIDLINK_KEY_HEX)!!

    private companion object {
        val VIDLINK_KEY_HEX =
            "2de6e6ea13a9df9503b11a6117fd7e51941e04a0c223dfeacfe8a1dbb6c52783"
    }
}
