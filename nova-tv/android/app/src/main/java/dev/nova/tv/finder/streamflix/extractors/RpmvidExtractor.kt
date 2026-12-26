package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject
import java.net.URL
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Port of Streamflix `RpmvidExtractor` (§58): /api/v1/video returns
 * an AES-CBC hex payload (static key/iv) carrying hls /
 * hlsVideoTiktok / cf paths plus a subtitle map. Gson -> org.json;
 * the DoH+UA interceptor client -> [HttpClient] with the same UA.
 */
class RpmvidExtractor(http: HttpClient) : Extractor(http) {
    override val name = "Rpmvid"
    override val mainUrl = "https://rpmvid.com"
    override val aliasUrls = listOf("https://cubeembed.rpmvid.com", "https://bummi.upns.xyz", "https://loadm.cam", "https://anibum.playerp2p.online", "https://pelisplus.upns.pro", "https://pelisplus.rpmstream.live", "https://pelisplus.strp2p.com", "https://flemmix.upns.pro", "https://moflix.rpmplay.xyz", "https://moflix.upns.xyz", "https://flix2day.xyz", "https://primevid.click",
        "https://totocoutouno.rpmlive.online", "https://dismoiceline.uns.bio", "https://doremifasol.ezplayer.me", "https://marcus.p2pstream.vip","https://animeav1.uns.bio")

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/121.0.0.0 Safari/537.36"
        private val KEY = "kiemtienmua911ca".toByteArray()
        private val IV = "1234567890oiuytr".toByteArray()
    }

    override suspend fun extract(link: String): Video {
        val id = extractId(link) ?: throw Exception("Invalid link: missing id after #")
        val mainLink = URL(link).protocol + "://" + URL(link).host
        val apiUrl = "$mainLink/api/v1/video" +
            "?id=${java.net.URLEncoder.encode(id, "UTF-8")}&w=1920&h=1080&r="

        val hexResponse = http.get(
            apiUrl,
            mapOf(
                "Referer" to mainLink,
                "User-Agent" to DEFAULT_USER_AGENT
            )
        )

        val decryptedJson = decryptHexPayload(hexResponse)
        val json = JSONObject(decryptedJson)
        val hlsPath = json.optString("hls").takeIf { it.isNotEmpty() }
        val hlsTiktok = json.optString("hlsVideoTiktok").takeIf { it.isNotEmpty() }
        var cfPath = json.optString("cf").takeIf { it.isNotEmpty() }
        val cfExpire = json.optString("cfExpire").takeIf { it.isNotEmpty() }

        val (finalUrl, headers) = when {
            !hlsPath.isNullOrEmpty() -> {
                "$mainLink$hlsPath" to mapOf("Referer" to mainLink)
            }
            !hlsTiktok.isNullOrEmpty() -> {
                var v = ""
                try {
                    val configStr = json.optString("streamingConfig")
                    if (configStr.isNotEmpty()) {
                        val config = JSONObject(configStr)
                        v = config.optJSONObject("adjust")
                            ?.optJSONObject("Tiktok")
                            ?.optJSONObject("params")
                            ?.optString("v") ?: ""
                    }
                } catch (e: Exception) { }
                val query = if (v.isNotEmpty()) "?v=$v" else ""
                "$mainLink$hlsTiktok$query" to mapOf("Referer" to mainLink)
            }
            !cfPath.isNullOrEmpty() -> {

                var t: String? = null
                var e: String? = null
                val configStr = json.optString("streamingConfig").takeIf { it.isNotEmpty() }

                try {
                    if (configStr != null) {
                        val streamingConfig = JSONObject(configStr)

                        val cloudflare = streamingConfig
                            .optJSONObject("adjust")
                            ?.optJSONObject("Cloudflare")

                        val disabled = if (cloudflare == null || cloudflare.isNull("disabled")) {
                            true
                        } else {
                            cloudflare.optBoolean("disabled", true)
                        }

                        if (!disabled) {
                            val params = cloudflare!!.optJSONObject("params")

                            t = if (params == null || params.isNull("t")) null
                            else params.optString("t").takeIf { it.isNotEmpty() }

                            e = if (params == null || params.isNull("e")) null
                            else params.optString("e").takeIf { it.isNotEmpty() }
                        }
                    }
                } catch (e: Exception) { }

                if (!e.isNullOrEmpty() && !t.isNullOrEmpty()) {
                    cfPath = "$cfPath?t=${t}&e=${e}"
                } else {
                    if (!cfExpire.isNullOrEmpty()) {
                        val parts = cfExpire.split("::")
                        if (parts.size >= 2) {
                            cfPath = "$cfPath?t=${parts[0]}&e=${parts[1]}"
                        }
                    }
                }
                cfPath!! to mapOf("Referer" to mainLink)
            }
            else -> throw Exception("Missing hls, hlsVideoTiktok or cf in response")
        }

        val defaultSub = json.optJSONObject("defaultSubtitle")
            ?.optString("defaultSubtitle") ?: ""
        var alreadySelect = false
        val subtitleObj = json.optJSONObject("subtitle")
        val subtitles = if (subtitleObj == null) {
            emptyList()
        } else {
            val keys = subtitleObj.keys()
            val list = mutableListOf<Video.Subtitle>()
            while (keys.hasNext()) {
                val label = keys.next()
                val file = subtitleObj.optString(label)
                list.add(
                    Video.Subtitle(
                        label = label,
                        file = file,
                        default = if (alreadySelect == false && defaultSub.isNotEmpty() && label.contains(
                                defaultSub
                            )
                        ) {
                            alreadySelect = true
                            true
                        } else {
                            false
                        }
                    )
                )
            }
            list
        }

        return Video(
            source = finalUrl,
            subtitles = subtitles,
            headers = headers,
            type = "application/vnd.apple.mpegurl"
        )
    }

    private fun extractId(link: String): String? {
        val idx = link.indexOf('#')
        if (idx == -1 || idx == link.lastIndex) return null
        return link.substring(idx + 1).substringBefore("&")
    }

    private fun decryptHexPayload(hex: String): String {
        val bytes = hexToBytes(hex)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(KEY, "AES"), IvParameterSpec(IV))
        val decrypted = cipher.doFinal(bytes)
        return decrypted.toString(Charsets.UTF_8)
    }

    private fun hexToBytes(input: String): ByteArray {
        val cleaned = input.lowercase(Locale.US).replace(Regex("[^0-9a-f]"), "")
        val even = if (cleaned.length % 2 == 0) cleaned else "0$cleaned"
        val out = ByteArray(even.length / 2)
        var i = 0
        var j = 0
        while (i < even.length) {
            out[j++] = ((even[i].digitToInt(16) shl 4) or even[i + 1].digitToInt(16)).toByte()
            i += 2
        }
        return out
    }
}
