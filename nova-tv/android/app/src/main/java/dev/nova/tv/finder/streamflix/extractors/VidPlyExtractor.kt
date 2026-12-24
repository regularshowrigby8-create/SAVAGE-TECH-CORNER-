package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `VidPlyExtractor` (§58): Dood-family pass_md5 with token+expiry. */
class VidPlyExtractor(http: HttpClient) : Extractor(http) {
    override val name = "VidPly"
    override val mainUrl = "https://vidply.com/"

    override suspend fun extract(link: String): Video {
        val document = http.doc(link.replace("/d/", "/e/", ignoreCase = true), mapOf("Accept" to "text/html"))

        val (passMd5Endpoint, token) = extractParameters(document.toString())

        val baseVideoUrl = http.get("$mainUrl$passMd5Endpoint", mapOf("Referer" to mainUrl))
            .trim()
            .takeIf { it.isNotEmpty() }
            ?: throw Exception("Empty video URL received")

        return Video(
            source = createSource(baseVideoUrl, token),
            headers = mapOf(
                "Referer" to mainUrl,
                "User-Agent" to USER_AGENT
            )
        )
    }

    private fun extractParameters(docString: String): Pair<String, String> {
        // Extract the pass_md5 endpoint
        val passMd5Endpoint = PASS_MD5_REGEX.find(docString)?.groupValues?.get(1)
            ?: throw Exception("Could not find pass_md5 endpoint")

        // Extract the token from makePlay function
        val token = TOKEN_REGEX.find(docString)?.groupValues?.get(1)
            ?: throw Exception("Could not find token in makePlay function")

        return Pair(passMd5Endpoint, token)
    }

    private fun createSource(baseVideoUrl: String, token: String): String = buildString {
        if (baseVideoUrl.endsWith("~")) {
            append(baseVideoUrl)
            append(generateRandomString())
            append("?token=")
            append(token)
            append("&expiry=")
            append(System.currentTimeMillis())
        } else {
            append(baseVideoUrl)
        }
    }

    private fun generateRandomString(): String = buildString(10) {
        repeat(10) { append(ALLOWED_CHARS.random()) }
    }

    companion object {
        private val PASS_MD5_REGEX = Regex("""\$\.get\('(/pass_md5/[^']*)'""")
        private val TOKEN_REGEX = Regex("""return\s*[^?]+\?token=([^&]+)&expiry=""")
        private const val ALLOWED_CHARS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
    }
}
