package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * VidRock extractor updated to the 2026-09+ plaintext-path API with
 * AES-256-GCM lane URL decryption (retired the old encrypted-ID URL path
 * that returned HTTP 404).
 *
 * Flow:
 *   1. GET https://vidrock.net/api/{movie/{tmdbId}|tv/{tmdbId}/{s}/{e}}
 *   2. Each entry `{ "url": "<base64url(12-byte IV || ciphertext+tag)>", "type": "hls"|"mp4" }`
 *      is decrypted with VidRock's public frontend AES-256-GCM key.
 *   3. If the decrypted URL serves a JSON quality array `[{resolution, url}]`,
 *      pick the highest resolution; otherwise return the decrypted stream URL.
 */
class VidrockExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Vidrock"
    override val mainUrl = "https://vidrock.net"

    companion object {
        // Public frontend key shipped in VidRock's browser player bundle (AES-256-GCM).
        private const val KEY_HEX =
            "7f3e9c2a8b5d1f4e6a9c3b7d2e5f8a1c4b6d9e2f5a8c1b4d7e9f2a5c8b1d4e7f"

        private val keyBytes: ByteArray by lazy {
            ByteArray(KEY_HEX.length / 2) { i ->
                KEY_HEX.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }

        internal fun decryptUrl(enc: String): String {
            val raw = sfB64Decode(enc)
            if (raw.size < 28) throw IllegalArgumentException("VidRock ciphertext too short (${raw.size}b)")
            val iv = raw.copyOfRange(0, 12)
            val ct = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
            return String(cipher.doFinal(ct), Charsets.UTF_8)
        }

        internal fun encryptUrlForTest(plain: String, iv: ByteArray = ByteArray(12) { (it + 1).toByte() }): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            return sfB64Encode(iv + ct, urlSafe = true, noPad = true)
        }
    }

    override suspend fun extract(link: String): Video {
        val preferredServer = link.substringAfter("#", "").takeIf { it.isNotEmpty() && it != link }
        val apiUrl = link.substringBefore("#")

        val body = http.get(
            apiUrl,
            mapOf(
                "User-Agent" to SF_BROWSER_UA,
                "Referer" to "$mainUrl/",
                "Origin" to mainUrl,
                "Accept" to "application/json,*/*"
            )
        )
        val root = runCatching { JSONObject(body) }.getOrNull()
            ?: throw Exception("VidRock: invalid JSON response")

        val orderedNames = mutableListOf<String>()
        if (preferredServer != null && root.has(preferredServer)) {
            orderedNames.add(preferredServer)
        }
        val it = root.keys()
        while (it.hasNext()) {
            val name = it.next()
            if (name !in orderedNames) orderedNames.add(name)
        }

        var lastError: String? = null
        val playHeaders = mapOf(
            "User-Agent" to SF_BROWSER_UA,
            "Referer" to "$mainUrl/",
            "Origin" to mainUrl
        )

        for (serverName in orderedNames) {
            val entry = root.optJSONObject(serverName) ?: continue
            val enc = entry.optString("url").trim()
            if (enc.isEmpty()) continue
            val plain = runCatching {
                if (enc.startsWith("http://") || enc.startsWith("https://")) enc else decryptUrl(enc)
            }.getOrElse { e ->
                lastError = "$serverName decrypt: ${e.message}"
                continue
            }
            if (!plain.startsWith("http://") && !plain.startsWith("https://")) continue

            val kind = entry.optString("type").lowercase()
            // Probe for JSON quality list [{resolution, url}] when non-playlist or Atlas.
            if (serverName.equals("Atlas", ignoreCase = true) ||
                (!plain.contains(".m3u8") && !plain.contains(".mp4") && !plain.contains(".mpd"))
            ) {
                val probe = runCatching { http.get(plain, playHeaders) }.getOrNull()
                if (probe != null && probe.trimStart().startsWith("[")) {
                    val best = parseQualityArray(probe)
                    if (best != null) {
                        return Video(
                            source = best,
                            headers = playHeaders,
                            type = if (best.contains(".m3u8")) "application/vnd.apple.mpegurl" else "video/mp4"
                        )
                    }
                }
            }

            val mime = when {
                kind == "hls" || plain.contains(".m3u8") -> "application/vnd.apple.mpegurl"
                kind == "mp4" || plain.contains(".mp4") -> "video/mp4"
                else -> "application/vnd.apple.mpegurl"
            }
            return Video(source = plain, headers = playHeaders, type = mime)
        }

        throw Exception("VidRock: no usable lane (${lastError ?: "empty response"})")
    }

    private fun parseQualityArray(jsonArrayText: String): String? {
        val arr = runCatching { JSONArray(jsonArrayText) }.getOrNull() ?: return null
        return (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = obj.optString("url").takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val res = obj.optInt("resolution", 0)
            res to url
        }.maxByOrNull { it.first }?.second
    }
}
