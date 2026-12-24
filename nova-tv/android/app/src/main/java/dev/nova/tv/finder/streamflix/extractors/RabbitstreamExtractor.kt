package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Date
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Port of Streamflix `RabbitstreamExtractor` (§58) + Megacloud /
 * Dokicloud / PremiumEmbeding subclasses: /getSources answers either
 * plaintext sources or an AES-CBC "encrypted" blob whose key is
 * EVP_BytesToKey-derived (MD5) from a remotely rotated secret;
 * Megacloud additionally scrapes a `_k` token from the embed page
 * and its key schedule from the player script.
 *
 * Adaptations: Retrofit+Gson -> [SfClient] + org.json; the
 * developer-local BuildConfig.RABBITSTREAM_SOURCE_API prefix is
 * reconstructed from the class's own `embed` property
 * ("$mainUrl/ajax/v2/embed-4/getSources?id=") — upstream keeps the
 * literal in a private gradle.properties. android.util.Base64 ->
 * [sfB64Decode].
 */
open class RabbitstreamExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Rabbitstream"
    override val mainUrl = "https://rabbitstream.net"
    protected open val embed = "ajax/v2/embed-4"
    protected open val key = "https://keys4.fun"

    override suspend fun extract(link: String): Video {
        val sourceId = link.substringAfterLast("/").substringBefore("?")

        val response = getSources("$mainUrl/$embed/getSources?id=$sourceId")

        val sources = when (response) {
            is Sources -> response
            is Sources.Encrypted -> response.decrypt(
                key = getSourceEncryptedKey(key),
            )
        }

        val video = Video(
            source = sources.sources.map { it.file }.firstOrNull() ?: "",
            subtitles = sources.tracks
                .filter { it.kind == "captions" }
                .map {
                    Video.Subtitle(
                        label = it.label,
                        file = it.file,
                    )
                }
        )

        return video
    }


    class MegacloudExtractor(http: HttpClient) : RabbitstreamExtractor(http) {

        override val name = "Megacloud"
        override val mainUrl = "https://megacloud.blog"
        override val aliasUrls = listOf("https://videostr.net")
        private val scriptUrl = "$mainUrl/js/player/a/prod/e1-player.min.js"

        override suspend fun extract(link: String): Video {
            val httpUrl = link.toHttpUrl()
            val hostUrl = httpUrl.run { "$scheme://$host/" }
            val embedPath = httpUrl.pathSegments.dropLast(1).joinToString("/")

            val embedHtml = sf.get(link, mapOf("Referer" to hostUrl))
            val token = getToken(embedHtml)

            val response = getSourcesWithToken(
                url = "$hostUrl$embedPath/getSources",
                id = httpUrl.pathSegments.last(),
                token = token,
                referer = link,
            )

            val sources = when (response) {
                is Sources -> response
                is Sources.Encrypted -> {
                    val (key, sources) = extractRealKey(response.sources)
                    response.sources = sources
                    response.decrypt(key)
                }
            }

            val video = Video(
                source = sources.sources.map { it.file }.firstOrNull() ?: "",
                headers = mapOf("Referer" to hostUrl),
                subtitles = sources.tracks
                    .filter { it.kind == "captions" }
                    .map {
                        Video.Subtitle(
                            label = it.label,
                            file = it.file,
                        )
                    },
                extraBuffering = true
            )

            return video
        }

        private suspend fun extractRealKey(sources: String): Pair<String, String> {
            val rawKeys = getKeys()
            val sourcesArray = sources.toCharArray()

            var extractedKey = ""
            var currentIndex = 0
            for (index in rawKeys) {
                val start = index[0] + currentIndex
                val end = start + index[1]
                for (i in start until end) {
                    extractedKey += sourcesArray[i].toString()
                    sourcesArray[i] = ' '
                }
                currentIndex += index[1]
            }

            return extractedKey to sourcesArray.joinToString("").replace(" ", "")
        }

        private suspend fun getKeys(): List<List<Int>> {
            val script = sf.get("$scriptUrl?v=${Date().time / 1000}")

            fun matchingKey(value: String): String {
                return Regex(",$value=((?:0x)?([0-9a-fA-F]+))").find(script)?.groupValues?.get(1)
                    ?.removePrefix("0x")
                    ?: throw Exception("Failed to match the key")
            }

            val keys = Regex("case\\s*0x[0-9a-f]+:(?![^;]*=partKey)\\s*\\w+\\s*=\\s*(\\w+)\\s*,\\s*\\w+\\s*=\\s*(\\w+);")
                .findAll(script).toList().map { match ->
                    val matchKey1 = matchingKey(match.groupValues[1])
                    val matchKey2 = matchingKey(match.groupValues[2])
                    try {
                        listOf(matchKey1.toInt(16), matchKey2.toInt(16))
                    } catch (e: NumberFormatException) {
                        emptyList()
                    }
                }.filter { it.isNotEmpty() }

            return keys
        }

        private fun getToken(html: String): String? {
            // Pattern 1: JS object with 2-3 string values
            Regex("""\w+\s*=\s*\{[^}]*?(\w+):\s*"([^"]+)",\s*(\w+):\s*"([^"]+)"(?:,\s*(\w+):\s*"([^"]+)")?""")
                .find(html)?.let { match ->
                    val val1 = match.groupValues[2]
                    val val2 = match.groupValues[4]
                    val val3 = match.groupValues.getOrNull(6)
                    return val1 + val2 + (val3 ?: "")
                }

            // Pattern 2: Sequence of quoted strings
            Regex(""""([A-Za-z0-9+/=]{10,})",\s*"([A-Za-z0-9+/=]{10,})"(?:,\s*"([A-Za-z0-9+/=]{10,})")?""")
                .find(html)?.let { match ->
                    val val1 = match.groupValues[1]
                    val val2 = match.groupValues[2]
                    val val3 = match.groupValues.getOrNull(3)
                    return val1 + val2 + (val3 ?: "")
                }

            // Pattern 3: Longest string (30+ chars) as fallback
            return Regex("""[A-Za-z0-9+/=]{30,}""").findAll(html)
                .map { it.value }
                .maxByOrNull { it.length }
        }
    }

    class DokicloudExtractor(http: HttpClient) : RabbitstreamExtractor(http) {
        override val name = "Dokicloud"
        override val mainUrl = "https://dokicloud.one"
    }

    class PremiumEmbedingExtractor(http: HttpClient) : RabbitstreamExtractor(http) {
        override val name = "PremiumEmbeding"
        override val mainUrl = "https://premiumembeding.cloud"
    }


    private val ajaxHeaders = mapOf(
        "Accept" to "*/*",
        "Accept-Language" to "en-US,en;q=0.5",
        "Connection" to "keep-alive",
        "TE" to "trailers",
        "X-Requested-With" to "XMLHttpRequest"
    )

    protected suspend fun getSources(url: String): SourcesResponse {
        val body = sf.get(url, ajaxHeaders)
        val root = JSONObject(body)
        return if (root.opt("sources") is JSONArray) {
            Sources.parse(root)
        } else {
            Sources.Encrypted.parse(root)
        }
    }

    protected suspend fun getSourcesWithToken(
        url: String,
        id: String,
        token: String?,
        referer: String
    ): SourcesResponse {
        val fullUrl = buildString {
            append(url)
            append("?id=").append(id)
            if (token != null) append("&_k=").append(token)
        }
        val body = sf.get(fullUrl, ajaxHeaders + ("referer" to referer))
        val root = JSONObject(body)
        return if (root.opt("sources") is JSONArray) {
            Sources.parse(root)
        } else {
            Sources.Encrypted.parse(root)
        }
    }

    protected suspend fun getSourceEncryptedKey(url: String): String {
        val body = sf.get(url)
        val root = JSONObject(body)
        return root.optJSONObject("rabbitstream")
            ?.optJSONObject("keys")
            ?.optString("key")
            ?: throw Exception("Rabbitstream: missing encrypted-source key")
    }

    sealed class SourcesResponse

    data class Sources(
        val sources: List<Source> = listOf(),
        val sourcesBackup: List<Source> = listOf(),
        val tracks: List<Track> = listOf(),
        val server: Int? = null,
    ) : SourcesResponse() {

        data class Encrypted(
            var sources: String,
            val sourcesBackup: String? = null,
            val tracks: List<Track> = listOf(),
            val server: Int? = null,
        ) : SourcesResponse() {
            fun decrypt(key: String): Sources {
                fun decryptSourceUrl(decryptionKey: ByteArray, sourceUrl: String): String {
                    val cipherData = sfB64Decode(sourceUrl)
                    val encrypted = cipherData.copyOfRange(16, cipherData.size)
                    val aesCBC = Cipher.getInstance("AES/CBC/PKCS5Padding")!!

                    aesCBC.init(
                        Cipher.DECRYPT_MODE,
                        SecretKeySpec(
                            decryptionKey.copyOfRange(0, 32),
                            "AES"
                        ),
                        IvParameterSpec(decryptionKey.copyOfRange(32, decryptionKey.size))
                    )
                    val decryptedData = aesCBC.doFinal(encrypted)
                    return String(decryptedData, StandardCharsets.UTF_8)
                }

                fun generateKey(salt: ByteArray, secret: ByteArray): ByteArray {
                    fun md5(input: ByteArray) = MessageDigest.getInstance("MD5").digest(input)

                    var output = md5(secret + salt)
                    var currentKey = output
                    while (currentKey.size < 48) {
                        output = md5(output + secret + salt)
                        currentKey += output
                    }
                    return currentKey
                }

                val decrypted = decryptSourceUrl(
                    generateKey(
                        sfB64Decode(sources).copyOfRange(8, 16),
                        key.toByteArray(),
                    ),
                    sources,
                )

                val decryptedArray = JSONArray(decrypted)
                return Sources(
                    sources = (0 until decryptedArray.length()).mapNotNull { i ->
                        val item = decryptedArray.optJSONObject(i) ?: return@mapNotNull null
                        Source(
                            file = item.optString("file"),
                            type = item.optString("type")
                        )
                    },
                    tracks = tracks
                )
            }
        }

        data class Source(
            val file: String = "",
            val type: String = "",
        )

        data class Track(
            val file: String = "",
            val label: String = "",
            val kind: String = "",
            val default: Boolean = false,
        )

        companion object {
            fun parse(root: JSONObject): Sources = Sources(
                sources = parseSourceList(root.optJSONArray("sources")),
                sourcesBackup = parseSourceList(root.optJSONArray("sourcesBackup")),
                tracks = parseTracks(root.optJSONArray("tracks")),
                server = if (root.isNull("server")) null else root.optInt("server")
            )

            fun parseSourceList(arr: JSONArray?): List<Source> {
                if (arr == null) return emptyList()
                return (0 until arr.length()).mapNotNull { i ->
                    val item = arr.optJSONObject(i) ?: return@mapNotNull null
                    Source(
                        file = item.optString("file"),
                        type = item.optString("type")
                    )
                }
            }

            fun parseTracks(arr: JSONArray?): List<Track> {
                if (arr == null) return emptyList()
                return (0 until arr.length()).mapNotNull { i ->
                    val item = arr.optJSONObject(i) ?: return@mapNotNull null
                    Track(
                        file = item.optString("file"),
                        label = item.optString("label"),
                        kind = item.optString("kind"),
                        default = item.optBoolean("default", false)
                    )
                }
            }
        }
    }

    // Encrypted.parse lives on the nested class for call-site symmetry.
    private fun Sources.Encrypted.Companion.parse(root: JSONObject): Sources.Encrypted =
        Sources.Encrypted(
            sources = root.optString("sources"),
            sourcesBackup = root.optString("sourcesBackup").takeIf { !root.isNull("sourcesBackup") },
            tracks = Sources.parseTracks(root.optJSONArray("tracks")),
            server = if (root.isNull("server")) null else root.optInt("server")
        )
}
