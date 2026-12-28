package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Port of Streamflix `FilemoonExtractor` (§58): EC keypair attestation
 * handshake (details -> challenge -> attest -> playback), playback
 * payload AES-GCM decrypted from split key parts. Retrofit+Gson ->
 * [HttpClient]/HttpClient JSON posts; the upstream cookie jar is
 * replaced by carrying the challenge Set-Cookie forward manually.
 */
open class FilemoonExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Filemoon"
    override val mainUrl = "https://filemoon.site"
    override val aliasUrls = listOf("https://bf0skv.org","https://bysejikuar.com","https://moflix-stream.link","https://bysezoxexe.com","https://bysebuho.com","https://filemoon.sx","https://bysekoze.com","https://bysesayeveum.com","https://bysezejataos.com")

    private var deviceId = UUID.randomUUID().toString().replace("-", "")

    private companion object {
        const val DEFAULT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/147.0.0.0 Safari/537.36"
    }

    override suspend fun extract(link: String): Video {
        // Regex to match /e/ or /d/ and ID
        val matcher = Regex("""/(e|d)/([a-zA-Z0-9]+)""").find(link)
            ?: throw Exception("Could not extract video ID or type")

        val linkType = matcher.groupValues[1]
        val videoId = matcher.groupValues[2]

        val currentDomain = Regex("""(https?://[^/]+)""").find(link)?.groupValues?.get(1)
            ?: throw Exception("Could not extract Base URL")

        // 1. Details
        val detailsUrl = "$currentDomain/api/videos/$videoId/embed/details"
        val details = JSONObject(http.get(detailsUrl))
        val embedFrameUrl = details.optString("embed_frame_url").takeIf { it.isNotEmpty() }
            ?: throw Exception("embed_frame_url not found")

        val playbackDomain = Regex("""(https?://[^/]+)""").find(embedFrameUrl)?.groupValues?.get(1)
            ?: throw Exception("Could not extract playback domain")

        // 2. Challenge (capture Set-Cookie to carry forward: upstream's client has a cookie jar)
        val challengeUrl = "$playbackDomain/api/videos/access/challenge"
        val challengeMeta = http.postMeta(
            challengeUrl,
            "",
            mapOf(
                "Referer" to embedFrameUrl,
                "Origin" to playbackDomain,
                "User-Agent" to DEFAULT_USER_AGENT
            )
        )
        val challenge = JSONObject(challengeMeta.body)
        val cookie = challengeMeta.headers.entries
            .firstOrNull { it.key.equals("set-cookie", ignoreCase = true) }
            ?.value?.substringBefore(";")
            ?.takeIf { it.isNotBlank() }

        val challengeId = challenge.optString("challenge_id").takeIf { it.isNotEmpty() }
            ?: throw Exception("No challenge_id")
        val nonce = challenge.optString("nonce").takeIf { it.isNotEmpty() }
            ?: throw Exception("No nonce")

        // Always generate a new viewerId
        var viewerId = UUID.randomUUID().toString().replace("-", "")

        // 3. Attestation
        val attestation = generateAttestation(nonce)
        val attestUrl = "$playbackDomain/api/videos/access/attest"

        val clientObj = JSONObject()
        clientObj.put("user_agent", DEFAULT_USER_AGENT)
        clientObj.put("architecture", "x86")
        clientObj.put("bitness", "64")
        clientObj.put("platform", "Windows")
        clientObj.put("platform_version", "10.0.0")
        clientObj.put("pixel_ratio", 1.0)
        clientObj.put("screen_width", 1920)
        clientObj.put("screen_height", 1080)
        clientObj.put("languages", JSONArray().put("en-US"))

        val storageObj = JSONObject()
        storageObj.put("cookie", viewerId)
        storageObj.put("local_storage", viewerId)
        storageObj.put("indexed_db", "$viewerId:$deviceId")
        storageObj.put("cache_storage", "$viewerId:$deviceId")

        val attestPayload = JSONObject()
        attestPayload.put("viewer_id", viewerId)
        attestPayload.put("device_id", deviceId)
        attestPayload.put("challenge_id", challengeId)
        attestPayload.put("nonce", nonce)
        attestPayload.put("signature", attestation.signature)
        attestPayload.put("public_key", attestation.publicKey)
        attestPayload.put("client", clientObj)
        attestPayload.put("storage", storageObj)
        attestPayload.put("attributes", JSONObject().put("entropy", "high"))

        val attestHeaders = mutableMapOf(
            "Referer" to embedFrameUrl,
            "Origin" to playbackDomain,
            "User-Agent" to DEFAULT_USER_AGENT
        )
        cookie?.let { attestHeaders["Cookie"] = it }
        val attestResponse = JSONObject(http.post(attestUrl, attestPayload.toString(), attestHeaders))

        val token = attestResponse.optString("token").takeIf { it.isNotEmpty() }
            ?: throw Exception("No attest token")
        viewerId = attestResponse.optString("viewer_id").takeIf { it.isNotEmpty() } ?: viewerId
        deviceId = attestResponse.optString("device_id").takeIf { it.isNotEmpty() } ?: deviceId
        val confidence = if (attestResponse.isNull("confidence")) null else attestResponse.optDouble("confidence")
            ?: throw Exception("No confidence in response")

        // 4. Playback
        val playbackUrl = "$playbackDomain/api/videos/$videoId/embed/playback"
        val fingerprint = JSONObject()
        fingerprint.put("token", token)
        fingerprint.put("viewer_id", viewerId)
        fingerprint.put("device_id", deviceId)
        fingerprint.put("confidence", confidence)
        val playbackPayload = JSONObject().put("fingerprint", fingerprint)

        val playbackHeaders = mutableMapOf(
            "Referer" to embedFrameUrl,
            "Origin" to playbackDomain,
            "X-Embed-Parent" to (if (linkType == "e") link else ""),
            "User-Agent" to DEFAULT_USER_AGENT
        )
        cookie?.let { playbackHeaders["Cookie"] = it }
        val playbackResponse = JSONObject(http.post(playbackUrl, playbackPayload.toString(), playbackHeaders))

        val playbackData = playbackResponse.optJSONObject("playback")
            ?: throw Exception("No playback data")
        val decryptedJson = decryptPlayback(playbackData)

        val jsonObject = JSONObject(decryptedJson)
        val sources = jsonObject.optJSONArray("sources")
            ?: throw Exception("No sources found")
        val sourceUrl = sources.getJSONObject(0).getString("url")

        return Video(
            source = sourceUrl,
            headers = mapOf(
                "Referer" to embedFrameUrl,
                "User-Agent" to DEFAULT_USER_AGENT,
                "Origin" to playbackDomain
            )
        )
    }

    private fun generateAttestation(nonce: String): Attestation {
        val keyPairGenerator = KeyPairGenerator.getInstance("EC")
        keyPairGenerator.initialize(ECGenParameterSpec("secp256r1"))
        val keyPair = keyPairGenerator.generateKeyPair()
        val privateKey = keyPair.private
        val publicKey = keyPair.public as ECPublicKey

        // JWK coordinates
        val x = sfB64Encode(publicKey.w.affineX.toByteArray().stripLeadingZero(), urlSafe = true, noPad = true)
        val y = sfB64Encode(publicKey.w.affineY.toByteArray().stripLeadingZero(), urlSafe = true, noPad = true)

        val signatureObj = Signature.getInstance("SHA256withECDSA")
        signatureObj.initSign(privateKey)
        signatureObj.update(nonce.toByteArray())
        val derSignature = signatureObj.sign()

        // Convert DER to Raw (r + s)
        val rawSignature = derToRawSignature(derSignature)
        val encodedSignature = sfB64Encode(rawSignature, urlSafe = true, noPad = true)

        val jwk = JSONObject()
        jwk.put("crv", "P-256")
        jwk.put("ext", true)
        jwk.put("key_ops", JSONArray().put("verify"))
        jwk.put("kty", "EC")
        jwk.put("x", x)
        jwk.put("y", y)

        return Attestation(encodedSignature, jwk)
    }

    private fun derToRawSignature(der: ByteArray): ByteArray {
        // Simple DER parser for ECDSA signature (SEQUENCE { r INTEGER, s INTEGER })
        var offset = 2
        val rLen = der[offset + 1].toInt()
        val r = der.copyOfRange(offset + 2, offset + 2 + rLen).stripLeadingZero()
        offset += 2 + rLen
        val sLen = der[offset + 1].toInt()
        val s = der.copyOfRange(offset + 2, offset + 2 + sLen).stripLeadingZero()

        val raw = ByteArray(64)
        System.arraycopy(r, 0, raw, 32 - r.size, r.size)
        System.arraycopy(s, 0, raw, 64 - s.size, s.size)
        return raw
    }

    private fun ByteArray.stripLeadingZero(): ByteArray {
        return if (isNotEmpty() && this[0] == 0.toByte()) {
            copyOfRange(1, size)
        } else {
            this
        }
    }

    data class Attestation(val signature: String, val publicKey: JSONObject)

    private fun decryptPlayback(data: JSONObject): String {
        val iv = sfB64Decode(data.optString("iv"))
        val payload = sfB64Decode(data.optString("payload"))
        val keyParts = data.optJSONArray("key_parts")
            ?: throw Exception("No key_parts in playback data")
        val p1 = sfB64Decode(keyParts.optString(0))
        val p2 = sfB64Decode(keyParts.optString(1))

        val key = ByteArray(p1.size + p2.size)
        System.arraycopy(p1, 0, key, 0, p1.size)
        System.arraycopy(p2, 0, key, p1.size, p2.size)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val spec = GCMParameterSpec(128, iv)
        val secretKey = SecretKeySpec(key, "AES")

        cipher.init(Cipher.DECRYPT_MODE, secretKey, spec)

        val decryptedBytes = cipher.doFinal(payload)
        return String(decryptedBytes, Charsets.UTF_8)
    }

    open class Any(http: HttpClient, hostUrl: String) : FilemoonExtractor(http) {
        override val mainUrl = hostUrl
    }
}
