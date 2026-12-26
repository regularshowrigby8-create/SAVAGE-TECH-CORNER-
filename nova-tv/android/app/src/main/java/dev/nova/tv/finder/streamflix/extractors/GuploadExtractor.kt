package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject
import java.net.URL

/** Port of Streamflix `GuploadExtractor` (§58): const config videoUrl, or legacy _p/_cfg XOR blob. */
class GuploadExtractor(http: HttpClient) : Extractor(http) {
    override val name = "Gupload"
    override val mainUrl = "https://gupload.xyz"

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }

    override suspend fun extract(link: String): Video {
        val html = http.get(link, mapOf("User-Agent" to DEFAULT_USER_AGENT))
        val baseUrl = runCatching {
            URL(link).let { "${it.protocol}://${it.host}" }
        }.getOrDefault(mainUrl)

        val videoUrl = findDirectConfigVideoUrl(html)
            ?: findLegacyConfigVideoUrl(html)
            ?: throw Exception("Video URL not found in Gupload page")

        return Video(
            source = videoUrl,
            headers = mapOf(
                "User-Agent" to DEFAULT_USER_AGENT,
                "Referer" to baseUrl
            )
        )
    }

    private fun findDirectConfigVideoUrl(html: String): String? {
        val configJson = findObjectLiteralAfter(html, "const config")
            ?: findObjectLiteralAfter(html, "var config")
            ?: findObjectLiteralAfter(html, "let config")

        return configJson
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.optString("videoUrl")
            ?.takeIf { it.isNotBlank() }
    }

    private fun findLegacyConfigVideoUrl(html: String): String? {
        val pContent = Regex("""_p\s*=\s*\[([^\]]+)]""")
            .find(html)
            ?.groupValues
            ?.get(1)
            ?: return null

        val key = Regex("""["']([^"']+)["']""")
            .findAll(pContent)
            .joinToString("") { it.groupValues[1] }
            .takeIf { it.isNotEmpty() }
            ?: return null

        val cfgEncoded = Regex("""_cfg\s*=\s*_(?:dp|xd)\(["']([^"']+)["']\)""")
            .find(html)
            ?.groupValues
            ?.get(1)
            ?: return null

        val cfgJsonStr = xd(cfgEncoded, key) ?: return null

        return runCatching { JSONObject(cfgJsonStr) }
            .getOrNull()
            ?.optString("videoUrl")
            ?.takeIf { it.isNotBlank() }
    }

    private fun findObjectLiteralAfter(text: String, marker: String): String? {
        val markerIndex = text.indexOf(marker)
        if (markerIndex == -1) return null

        val start = text.indexOf('{', markerIndex)
        if (start == -1) return null

        var depth = 0
        var inString: Char? = null
        var escaped = false

        for (i in start until text.length) {
            val char = text[i]

            if (inString != null) {
                if (escaped) {
                    escaped = false
                } else if (char == '\\') {
                    escaped = true
                } else if (char == inString) {
                    inString = null
                }
                continue
            }

            when (char) {
                '"', '\'' -> inString = char
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start, i + 1)
                }
            }
        }

        return null
    }

    private fun xd(encoded: String, key: String): String? {
        return try {
            if ("~" !in encoded) return null

            val b64Data = encoded.substringAfter("~")
            val decodedBytes = sfB64Decode(b64Data)

            val result = StringBuilder()
            for (i in decodedBytes.indices) {
                val xorChar = decodedBytes[i].toInt() xor key[i % key.length].code
                result.append(xorChar.toChar())
            }
            result.toString()
        } catch (e: Exception) {
            null
        }
    }
}
