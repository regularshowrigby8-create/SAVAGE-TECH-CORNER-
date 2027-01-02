package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.streamflix.models.Video
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * VidRock extractor updated to the 2026-09+ plaintext-path API with
 * AES-256-GCM lane URL decryption (retired the old encrypted-ID URL path
 * that returned HTTP 404).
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
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: throw Exception("VidRock: invalid JSON response")

        val orderedNames = mutableListOf<String>()
        if (preferredServer != null && root.containsKey(preferredServer)) {
            orderedNames.add(preferredServer)
        }
        for (name in root.keys) {
            if (name !in orderedNames) orderedNames.add(name)
        }

        var lastError: String? = null
        var populatedLanes = 0
        val emptyLanes = mutableListOf<String>()
        val decryptFailedLanes = mutableListOf<String>()
        val playHeaders = mapOf(
            "User-Agent" to SF_BROWSER_UA,
            "Referer" to "$mainUrl/",
            "Origin" to mainUrl
        )

        for (serverName in orderedNames) {
            val entry = root[serverName] as? JsonObject ?: continue
            val enc = runCatching { entry["url"]?.jsonPrimitive?.contentOrNull }.getOrNull()?.trim().orEmpty()
            if (enc.isEmpty()) {
                emptyLanes += serverName
                continue
            }
            populatedLanes++
            val plain = try {
                if (enc.startsWith("http://") || enc.startsWith("https://")) enc else decryptUrl(enc)
            } catch (e: Exception) {
                decryptFailedLanes += serverName
                lastError = "$serverName decrypt (key rotated?): ${e.message}"
                continue
            }
            if (!plain.startsWith("http://") && !plain.startsWith("https://")) continue

            val kind = runCatching { entry["type"]?.jsonPrimitive?.contentOrNull }.getOrNull()?.lowercase().orEmpty()
            if (serverName.equals("Atlas", ignoreCase = true) ||
                (!plain.contains(".m3u8") && !plain.contains(".mp4") && !plain.contains(".mpd"))
            ) {
                val probe = runCatching { http.get(plain, playHeaders) }.getOrNull()
                if (probe != null && probe.trimStart().startsWith("[")) {
                    val best = parseQualityArray(probe)
                    if (best != null) {
                        dev.nova.tv.data.repo.DiagTrace.logStage(
                            engine = "VIDROCK",
                            target = apiUrl,
                            status = "EXTRACTED",
                            why = "lane=$serverName decrypted quality array -> playable",
                            action = "PLAY"
                        )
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
            dev.nova.tv.data.repo.DiagTrace.logStage(
                engine = "VIDROCK",
                target = apiUrl,
                status = "EXTRACTED",
                why = "lane=$serverName direct/decrypted mime=$mime",
                action = "PLAY"
            )
            return Video(source = plain, headers = playHeaders, type = mime)
        }

        if (populatedLanes == 0) {
            dev.nova.tv.data.repo.DiagTrace.logStage(
                engine = "VIDROCK",
                target = apiUrl,
                status = "TITLE_ABSENT",
                why = "all ${emptyLanes.size} backend lane(s) returned empty url=''",
                action = "SKIP_TITLE_ABSENT"
            )
            throw Exception("VidRock: HTTP 404 title absent (all ${emptyLanes.size} lanes empty)")
        }

        dev.nova.tv.data.repo.DiagTrace.logStage(
            engine = "VIDROCK",
            target = apiUrl,
            status = "DECRYPT_FAILED",
            why = "populated=$populatedLanes empty=${emptyLanes.size} decryptFailed=${decryptFailedLanes.joinToString(",")} (${lastError ?: "unknown"})",
            action = "FALLBACK_NEXT_SERVER"
        )
        throw Exception("VidRock: no usable lane (${lastError ?: "empty response"})")
    }

    private fun parseQualityArray(jsonArrayText: String): String? {
        val arr = runCatching { Json.parseToJsonElement(jsonArrayText) as? JsonArray }.getOrNull() ?: return null
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val url = runCatching { obj["url"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                ?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val res = runCatching { obj["resolution"]?.jsonPrimitive?.intOrNull }.getOrNull() ?: 0
            res to url
        }.maxByOrNull { it.first }?.second
    }
}
