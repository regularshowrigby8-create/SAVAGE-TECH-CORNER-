package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject
import java.net.URLDecoder
import kotlin.experimental.xor

/**
 * Port of Streamflix `VidplayExtractor` (§58) + MyCloud/VidplayOnline:
 * remote key file -> RC4-encode the id twice (path + `h` param) ->
 * /mediainfo/ -> plaintext or RC4+base64url encrypted result.
 * Retrofit+Gson -> [SfClient] + org.json; android.util.Base64 ->
 * [sfB64Encode]/[sfB64Decode].
 */
open class VidplayExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Vidplay"
    override val mainUrl = "https://vidplay.site"
    open val key = "https://raw.githubusercontent.com/Ciarands/vidsrc-keys/main/keys.json"

    override suspend fun extract(link: String): Video {
        val id = link.substringBefore("?").substringAfterLast("/")

        val keys = getKeys(key)

        val encId = encode(keys.encrypt[1], id)
        val h = encode(keys.encrypt[2], id)
        val mediaUrl = "${mainUrl}/mediainfo/${encId}?${link.substringAfter("?")}&autostart=true&ads=0&h=${h}"
        val response = getSources(
            mediaUrl,
            referer = link
        )

        val result = when (response) {
            is Sources -> response.result
            is Sources.Encrypted -> response.decrypt(keys.decrypt[1]).result
        }

        val video = Video(
            source = result.sources?.first()?.file
                ?: throw Exception("Can't retrieve source"),
            subtitles = result.tracks
                ?.filter { it.kind == "captions" }
                ?.mapNotNull {
                    Video.Subtitle(
                        it.label ?: "Unknow",
                        it.file ?: return@mapNotNull null,
                    )
                }
                ?: listOf()
        )

        return video
    }

    private suspend fun getKeys(url: String): Keys {
        val body = sf.get(url)
        val root = JSONObject(body)
        fun stringList(name: String): List<String> {
            val arr = root.optJSONArray(name) ?: return emptyList()
            return (0 until arr.length()).map { arr.optString(it) }
        }
        return Keys(
            encrypt = stringList("encrypt"),
            decrypt = stringList("decrypt")
        )
    }

    private suspend fun getSources(url: String, referer: String): SourcesResponse {
        val body = sf.get(
            url,
            mapOf(
                "Accept" to "application/json, text/javascript, */*; q=0.01",
                "X-Requested-With" to "XMLHttpRequest",
                "Referer" to referer
            )
        )
        val root = JSONObject(body)
        return if (root.opt("result") is JSONObject) {
            Sources.parse(root)
        } else {
            Sources.Encrypted.parse(root)
        }
    }

    companion object {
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
    }

    class Any(http: HttpClient, hostUrl: String) : VidplayExtractor(http) {
        override val mainUrl = hostUrl
    }

    class MyCloud(http: HttpClient) : VidplayExtractor(http) {
        override val name = "MyCloud"
        override val mainUrl = "https://mcloud.bz"
    }

    class VidplayOnline(http: HttpClient) : VidplayExtractor(http) {
        override val mainUrl = "https://vidplay.online"
    }


    sealed class SourcesResponse

    data class Sources(
        val status: Int? = null,
        val result: Result,
    ) : SourcesResponse() {

        data class Encrypted(
            val status: Int? = null,
            val result: String,
        ) : SourcesResponse() {
            fun decrypt(key: String): Sources {
                fun decodeBase64UrlSafe(url: String): ByteArray {
                    val standardizedInput = url
                        .replace('_', '/')
                        .replace('-', '+')

                    return sfB64Decode(standardizedInput)
                }

                fun decodeData(key: String, data: ByteArray): ByteArray {
                    val keyBytes = key.toByteArray(Charsets.UTF_8)
                    val s = ByteArray(256) { it.toByte() }
                    var j = 0

                    for (i in 0 until 256) {
                        j = (j + s[i].toInt() + keyBytes[i % keyBytes.size].toInt()) and 0xff
                        s[i] = s[j].also { s[j] = s[i] }
                    }

                    val decoded = ByteArray(data.size)
                    var i = 0
                    var k = 0

                    for (index in decoded.indices) {
                        i = (i + 1) and 0xff
                        k = (k + s[i].toInt()) and 0xff
                        s[i] = s[k].also { s[k] = s[i] }
                        val t = (s[i].toInt() + s[k].toInt()) and 0xff

                        decoded[index] = (data[index] xor s[t])
                    }

                    return decoded
                }

                fun decodeEmbed(): String {
                    val encoded = decodeBase64UrlSafe(result)
                    val decoded = decodeData(key, encoded)
                    val decodedText = decoded.toString(Charsets.UTF_8)

                    return URLDecoder.decode(decodedText, "utf-8")
                }

                val resultJson = decodeEmbed()
                return Sources(
                    status = status,
                    result = Result.parse(JSONObject(resultJson)),
                )
            }
        }

        data class Result(
            val sources: List<Sources>? = listOf(),
            val tracks: List<Tracks>? = listOf(),
        ) {

            data class Tracks(
                val file: String? = null,
                val label: String? = null,
                val kind: String? = null,
            )

            data class Sources(
                val file: String? = null,
            )

            companion object {
                fun parse(root: JSONObject): Result {
                    fun stringOrNull(obj: JSONObject, name: String): String? =
                        if (obj.isNull(name)) null else obj.optString(name).takeIf { it.isNotEmpty() }

                    val sourcesArr = root.optJSONArray("sources")
                    val tracksArr = root.optJSONArray("tracks")
                    return Result(
                        sources = if (sourcesArr == null) null else (0 until sourcesArr.length()).mapNotNull { i ->
                            val item = sourcesArr.optJSONObject(i) ?: return@mapNotNull null
                            Sources(file = stringOrNull(item, "file"))
                        },
                        tracks = if (tracksArr == null) null else (0 until tracksArr.length()).mapNotNull { i ->
                            val item = tracksArr.optJSONObject(i) ?: return@mapNotNull null
                            Tracks(
                                file = stringOrNull(item, "file"),
                                label = stringOrNull(item, "label"),
                                kind = stringOrNull(item, "kind")
                            )
                        }
                    )
                }
            }
        }

        companion object {
            fun parse(root: JSONObject): Sources = Sources(
                status = if (root.isNull("status")) null else root.optInt("status"),
                result = Result.parse(root.optJSONObject("result") ?: JSONObject())
            )
        }
    }

    // Encrypted.parse lives on the nested class for call-site symmetry.
    private fun Sources.Encrypted.Companion.parse(root: JSONObject): Sources.Encrypted =
        Sources.Encrypted(
            status = if (root.isNull("status")) null else root.optInt("status"),
            result = root.optString("result")
        )

    data class Keys(
        val encrypt: List<String>,
        val decrypt: List<String>,
    )
}
