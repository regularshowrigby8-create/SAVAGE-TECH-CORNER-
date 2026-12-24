package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

object TokenManager {
    var latestQuery: String? = null
}

/**
 * Port of Streamflix `VidxGoExtractor` (§58): 5th IIFE script XOR-decoded
 * for currentSrc (film) or direct JSON url (TV /t/). The background
 * token-refresh loops are kept (raw client -> HttpClient); Log dropped.
 */
class VidxGoExtractor(http: HttpClient) : Extractor(http) {
    override val name = "VidxGo"
    override val mainUrl = "https://v.vidxgo.co"

    override suspend fun extract(link: String): Video {
        val headers = mutableMapOf(
            "Referer" to "${link.substringBefore("/t/").substringBefore("?").let { u ->
                u.substringBeforeLast("/")
            }}/",
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        )
        if (!link.contains("/t/")) {
            headers["sec-fetch-dest"] = "iframe"
        }
        val html = http.get(link, headers)

        if (link.contains("/t/")) {
            // TV Series logic: the response is JSON-like with an "url" field
            val videoUrlRaw = Regex("\"url\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.get(1)
                ?: throw Exception("VidxGo: Could not find url in TV series response")
            val videoUrl = videoUrlRaw.replace("\\/", "/")

            var expireTime = Regex("\"expire\"\\s*:\\s*(\\d+)").find(html)?.groupValues?.get(1)?.toLongOrNull()

            val initialUri = java.net.URI(videoUrl)
            TokenManager.latestQuery = initialUri.rawQuery

            CoroutineScope(Dispatchers.IO).launch {
                while (true) {
                    val delayMs = if (expireTime != null) {
                        val remaining = expireTime!! - System.currentTimeMillis()
                        (remaining - 15_000).coerceAtLeast(5_000)
                    } else {
                        150_000L
                    }

                    kotlinx.coroutines.delay(delayMs)
                    try {
                        val newHtml = http.get(
                            link,
                            mapOf(
                                "Referer" to headers["Referer"]!!,
                                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
                                "sec-fetch-dest" to "empty"
                            )
                        )
                        if (newHtml.isNotEmpty()) {
                            expireTime = Regex("\"expire\"\\s*:\\s*(\\d+)").find(newHtml)?.groupValues?.get(1)?.toLongOrNull()
                            val newUrlStr = Regex("\"url\"\\s*:\\s*\"([^\"]+)\"").find(newHtml)?.groupValues?.get(1)?.replace("\\/", "/")
                            if (newUrlStr != null) {
                                TokenManager.latestQuery = java.net.URI(newUrlStr).rawQuery
                            }
                        }
                    } catch (e: Exception) {
                        expireTime = System.currentTimeMillis() + 15_000L
                    }
                }
            }

            return Video(
                source = videoUrl,
                headers = mapOf(
                    "origin" to "https://v.vidxgo.co",
                    "referer" to "https://v.vidxgo.co/",
                    "sec-fetch-dest" to "empty",
                    "sec-fetch-site" to "cross-site"
                ),
                maintainToken = true
            )
        }

        // Search for the encrypted script blocks: (function() { var k = ... })()
        val scriptRegex = Regex("<script[\\s\\S]*?>[\\s\\S]*?\\(function\\(\\)\\s*\\{[\\s\\S]*?\\}\\s*\\)\\(\\);[\\s\\S]*?</script>", RegexOption.IGNORE_CASE)
        val scriptMatches = scriptRegex.findAll(html).toList()

        if (scriptMatches.size < 5) {
            throw Exception("VidxGo: Could not find fifth encrypted script")
        }

        val targetScript = scriptMatches[4].value

        val k = Regex("var\\s+k\\s*=\\s*['\"]([^'\"]+)['\"]").find(targetScript)?.groupValues?.get(1)
            ?: throw Exception("VidxGo: Could not find key 'k'")
        val d = Regex("atob\\(['\"]([^'\"]+)['\"]\\)").find(targetScript)?.groupValues?.get(1)
            ?: throw Exception("VidxGo: Could not find data 'd'")

        val decodedD = sfB64Decode(d)
        val decrypted = ByteArray(decodedD.size)
        for (i in decodedD.indices) {
            decrypted[i] = ((decodedD[i].toInt() and 0xFF) xor (k[i % k.length].code and 0xFF)).toByte()
        }

        val decryptedText = String(decrypted)

        // Extract the source URL from currentSrc
        val videoUrlRaw = Regex("currentSrc\\s*=\\s*['\"]([^'\"]+)['\"]").find(decryptedText)?.groupValues?.get(1)
            ?: throw Exception("VidxGo: Could not find currentSrc in decrypted script")

        val videoUrl = videoUrlRaw.replace("\\/", "/")

        // For film URLs (https://v.vidxgo.co/$imdbId), derive the refresh URL using the /t/ endpoint
        val filmPathSegment = java.net.URI(link).path.split("/").firstOrNull { it.isNotEmpty() }
        val filmRefreshUrl = if (filmPathSegment != null) "https://v.vidxgo.co/t/$filmPathSegment" else null

        val initialUri = java.net.URI(videoUrl)

        // Extract currentToken and currentExpire directly from the decrypted JS variables
        val currentToken = Regex("let\\s+currentToken\\s*=\\s*['\"]([^'\"]+)['\"]").find(decryptedText)?.groupValues?.get(1)
        val initialExpireRaw = Regex("let\\s+currentExpire\\s*=\\s*(\\d+)").find(decryptedText)?.groupValues?.get(1)?.toLongOrNull()

        TokenManager.latestQuery = initialUri.rawQuery

        val initialExpireTime = initialExpireRaw

        if (filmRefreshUrl != null) {
            CoroutineScope(Dispatchers.IO).launch {
                var expireTime: Long? = initialExpireTime
                while (true) {
                    val delayMs = if (expireTime != null) {
                        val remaining = expireTime!! - System.currentTimeMillis()
                        (remaining - 15_000).coerceAtLeast(5_000)
                    } else {
                        150_000L
                    }

                    kotlinx.coroutines.delay(delayMs)
                    try {
                        val newHtml = http.get(
                            filmRefreshUrl,
                            mapOf(
                                "Referer" to headers["Referer"]!!,
                                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
                                "sec-fetch-dest" to "empty"
                            )
                        )
                        if (newHtml.isNotEmpty()) {
                            expireTime = Regex("\"expire\"\\s*:\\s*(\\d+)").find(newHtml)?.groupValues?.get(1)?.toLongOrNull()
                            val newUrlStr = Regex("\"url\"\\s*:\\s*\"([^\"]+)\"").find(newHtml)?.groupValues?.get(1)?.replace("\\/", "/")
                            if (newUrlStr != null) {
                                TokenManager.latestQuery = java.net.URI(newUrlStr).rawQuery
                            }
                        }
                    } catch (e: Exception) {
                        expireTime = System.currentTimeMillis() + 150_000L
                    }
                }
            }
        }

        return Video(
            source = videoUrl,
            headers = mapOf(
                "origin" to "https://v.vidxgo.co",
                "referer" to "https://v.vidxgo.co/",
                "sec-fetch-dest" to "empty",
                "sec-fetch-site" to "cross-site"
            ),
            maintainToken = true
        )
    }
}
