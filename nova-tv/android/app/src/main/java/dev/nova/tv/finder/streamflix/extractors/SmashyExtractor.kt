package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/**
 * Nova addition (§57 protocol, §58 registry): SmashyStream's embed
 * php endpoint answers JSON directly: {sourceUrls:[<obfuscated>],
 * subtitles}. The first source is base64 with five junk markers
 * spliced in; strip, decode, done. Protocol from Nova's
 * EmbedExtractors port, unchanged onto [HttpClient].
 */
class SmashyExtractor(
    http: HttpClient,
    webSniff: (suspend (String) -> List<Pair<String, String>>)? = null
) : Extractor(http, webSniff) {
    override val name = "SmashyStream"
    override val mainUrl = "https://embed.smashystream.com"
    override val aliasUrls = listOf("https://player.smashystream.com", "https://smashystream.xyz")

    override suspend fun extract(link: String): Video {
        try {
            return extractJson(link)
        } catch (e: Exception) {
            val sniffed = webSniff?.invoke(link).orEmpty()
                .firstOrNull { (u, _) -> dev.nova.tv.finder.website.SniffMediaFilter.isCandidateStream(u) }
            if (sniffed != null) {
                val origin = FmhySniffHosts.originOf(link)
                return Video(
                    source = sniffed.first,
                    headers = mapOf(
                        "Referer" to "${sniffed.second.ifBlank { origin }.trimEnd('/')}/",
                        "Origin" to sniffed.second.ifBlank { origin }.trimEnd('/'),
                        "User-Agent" to dev.nova.tv.data.remote.SF_BROWSER_UA
                    )
                )
            }
            throw e
        }
    }

    private suspend fun extractJson(link: String): Video {
        val text = http.get(link, mapOf("Referer" to link))
        val root = JSONObject(text)
        val encoded = root.optJSONArray("sourceUrls")?.optString(0)
            ?.takeIf { it.isNotEmpty() }
            ?: throw Exception("Smashy: no sourceUrls in response")
        val playlist = smashyDecode(encoded)
            ?: throw Exception("Smashy: marker-strip decode failed")
        if (!playlist.contains(".m3u8")) throw Exception("Smashy: decoded source is not a playlist")
        return Video(source = playlist, headers = mapOf("Referer" to mainUrl))
    }
}

private val SMASHY_MARKERS = listOf(
    "U0ZML2RVN0IvRGx4", "MGNhL0JWb0kvTlM5", "Ym94LzJTSS9aU0Zj",
    "SGJ0L1dGakIvN0dX", "eE52L1QwOC96N0Yz"
)

/** Drops the 2-char prefix, strips each junk marker (first occurrence,
 *  matching the reference JS replace semantics), base64-decodes. */
internal fun smashyDecode(encoded: String): String? = runCatching {
    var value = encoded.drop(2)
    for (i in SMASHY_MARKERS.indices.reversed()) {
        value = value.replaceFirst("//" + SMASHY_MARKERS[i], "")
    }
    String(java.util.Base64.getMimeDecoder().decode(value), Charsets.UTF_8)
}.getOrNull()
