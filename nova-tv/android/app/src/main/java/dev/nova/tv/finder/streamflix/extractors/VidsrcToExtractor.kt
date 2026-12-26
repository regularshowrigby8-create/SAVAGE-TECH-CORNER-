package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject
import java.net.URLDecoder
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Port of Streamflix `VidsrcToExtractor` (§58): embed page ->
 * episode media id -> RC4-token sources list -> per-source RC4
 * {"url"} decrypt -> host-family extractor or registry dispatch;
 * subtitles list attached. `retry` (utils) inlined as a source loop.
 * Retrofit -> [HttpClient]; android.util.Base64 -> [sfB64Decode]/
 * [sfB64Encode].
 */
class VidsrcToExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Vidsrc.to"
    override val mainUrl = "https://vidsrc.to"
    val key = "https://raw.githubusercontent.com/Ciarands/vidsrc-keys/main/keys.json"

    fun server(videoType: Video.Type): Video.Server {
        return Video.Server(
            id = name,
            name = name,
            src = when (videoType) {
                is Video.Type.Episode -> "$mainUrl/embed/tv/${videoType.tvShow.id}/${videoType.season.number}/${videoType.number}"
                is Video.Type.Movie -> "$mainUrl/embed/movie/${videoType.id}"
            },
        )
    }

    override suspend fun extract(link: String): Video {
        val mediaId = http.doc(link)
            .selectFirst("ul.episodes li a")
            ?.attr("data-id")
            ?.takeIf { it.isNotBlank() }
            ?: throw Exception("Can't retrieve media ID")

        val keys = getKeys(key)

        val sources = getSources(
            mediaId,
            token = encode(keys.encrypt[0], mediaId)
        )
            ?: throw Exception("Can't retrieve sources")

        var lastError: Exception? = null
        var video: Video? = null
        for (source in sources) {
            try {
                val embedRes = getEmbedSource(
                    source.id,
                    token = encode(keys.encrypt[0], source.id)
                )
                val finalUrl = decryptUrl(keys.decrypt[0], embedRes.url)

                if (finalUrl == embedRes.url) throw Exception("finalUrl == embedUrl")

                video = when (source.title) {
                    "F2Cloud",
                    "Vidplay" -> VidplayExtractor.Any(http, finalUrl.substringBefore("/e/"))
                        .extract(finalUrl)

                    "Filemoon" -> FilemoonExtractor.Any(http, finalUrl.substringBefore("/e/"))
                        .extract(finalUrl)

                    else -> dispatch(finalUrl)
                }
                break
            } catch (e: Exception) {
                lastError = e
            }
        }
        val resolved = video ?: throw lastError ?: Exception("No source extracted")

        return resolved.copy(
            subtitles = getSubtitles(mediaId).map {
                Video.Subtitle(
                    it.label,
                    it.file,
                )
            }
        )
    }

    private suspend fun getKeys(url: String): Keys {
        val root = JSONObject(http.get(url))
        fun stringList(name: String): List<String> {
            val arr = root.optJSONArray(name) ?: return emptyList()
            return (0 until arr.length()).map { arr.optString(it) }
        }
        return Keys(encrypt = stringList("encrypt"), decrypt = stringList("decrypt"))
    }

    private suspend fun getSources(mediaId: String, token: String): List<Result>? {
        val body = http.get("$mainUrl/ajax/embed/episode/$mediaId/sources?token=$token")
        val root = JSONObject(body)
        val arr = root.optJSONArray("result") ?: return null
        return (0 until arr.length()).mapNotNull { i ->
            val item = arr.optJSONObject(i) ?: return@mapNotNull null
            Result(id = item.optString("id"), title = item.optString("title"))
        }
    }

    private suspend fun getEmbedSource(sourceId: String, token: String): EmbedResult {
        val body = http.get("$mainUrl/ajax/embed/source/$sourceId?token=$token")
        val root = JSONObject(body)
        val result = root.optJSONObject("result") ?: throw Exception("Can't retrieve embed source")
        return EmbedResult(url = result.optString("url"))
    }

    private suspend fun getSubtitles(mediaId: String): List<Subtitles> {
        val body = http.get("$mainUrl/ajax/embed/episode/$mediaId/subtitles")
        val arr = org.json.JSONArray(body)
        return (0 until arr.length()).mapNotNull { i ->
            val item = arr.optJSONObject(i) ?: return@mapNotNull null
            Subtitles(label = item.optString("label"), file = item.optString("file"))
        }
    }

    private fun decryptUrl(key: String, encUrl: String): String {
        var data = sfB64Decode(encUrl)
        val rc4Key = SecretKeySpec(key.toByteArray(), "RC4")
        val cipher = Cipher.getInstance("RC4")
        cipher.init(Cipher.DECRYPT_MODE, rc4Key, cipher.parameters)
        data = cipher.doFinal(data)
        return URLDecoder.decode(data.toString(Charsets.UTF_8), "utf-8")
    }

    private fun encode(key: String, vId: String): String {
        val decodedId = decodeData(key, vId)

        val encodedBase64 = sfB64Encode(decodedId)

        val decodedResult = encodedBase64
            .replace("/", "_")
            .replace("+", "-")

        return decodedResult
    }

    private fun decodeData(key: String, data: String): ByteArray {
        val keyBytes = key.toByteArray(Charsets.UTF_8)
        val s = ByteArray(256) { it.toByte() }
        var j = 0

        for (i in 0 until 256) {
            j = (j + s[i].toInt() + keyBytes[i % keyBytes.size].toInt()) and 0xff
            s[i] = s[j].also { s[j] = s[i] }
        }

        val decoded = ByteArray(data.length)
        var i = 0
        var k = 0

        for (index in decoded.indices) {
            i = (i + 1) and 0xff
            k = (k + s[i].toInt()) and 0xff
            s[i] = s[k].also { s[k] = s[i] }
            val t = (s[i].toInt() + s[k].toInt()) and 0xff

            decoded[index] = (data[index].code xor s[t].toInt()).toByte()
        }

        return decoded
    }

    data class Result(
        val id: String,
        val title: String
    )

    data class EmbedResult(
        val url: String
    )

    data class Subtitles(
        val label: String,
        val file: String,
    )

    data class Keys(
        val encrypt: List<String>,
        val decrypt: List<String>,
    )
}
