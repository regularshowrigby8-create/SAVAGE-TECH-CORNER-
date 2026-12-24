package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.streamflix.models.Video
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * MultiEmbed extractor updated to the 2026 `getsuperembed.link` flow.
 *
 * `getsuperembed.link/?video_id={id}&tmdb=1[&s={s}&e={e}]` resolves the
 * upstream token server-side and returns the playback URL directly as a
 * plain-text HTTP body (no HTML wrapper), or quoted inside HTML/JSON on
 * older variants. Legacy Hunter-packed `multiembed.mov` fallback is kept.
 */
class MultiEmbedExtractor(http: HttpClient) : Extractor(http) {
    override val name = "MultiEmbed"
    override val mainUrl = "https://getsuperembed.link"
    override val aliasUrls = listOf(
        "https://streamingnow.mov",
        "https://multiembed.mov",
        "https://superembed.stream"
    )

    override suspend fun extract(link: String): Video {
        val origin = link.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}" } ?: mainUrl
        val reqReferer = if (origin.contains("getsuperembed")) "https://multiembed.mov/" else "$origin/"
        val page = http.get(
            link,
            mapOf(
                "User-Agent" to SF_BROWSER_UA,
                "Referer" to reqReferer,
                "Accept" to "*/*"
            )
        )
        val trimmed = page.trim()

        // Current shape: plain-text playback URL body.
        if (trimmed.startsWith("http") && '\n' !in trimmed && trimmed.length < 2048) {
            return Video(
                source = trimmed.replace("\\/", "/"),
                headers = mapOf(
                    "User-Agent" to SF_BROWSER_UA,
                    "Referer" to "https://streamingnow.mov/"
                )
            )
        }

        // Quoted streamingnow.mov / getsuperembed.link URL inside HTML/JSON.
        val quoted = Regex("""["'](https?://(?:streamingnow\.mov|getsuperembed\.link)[^"']+)["']""")
            .find(page)?.groupValues?.get(1)?.replace("\\/", "/")
        if (!quoted.isNullOrBlank()) {
            return Video(
                source = quoted,
                headers = mapOf(
                    "User-Agent" to SF_BROWSER_UA,
                    "Referer" to "https://streamingnow.mov/"
                )
            )
        }

        // Legacy Hunter-packed JS decoder fallback.
        val hunter = Regex(
            """eval\(function\(h,u,n,t,e,r\).*?\}\('(.+?)',\s*(\d+),\s*'(.+?)',\s*(\d+),\s*(\d+),\s*(\d+)\)""",
            RegexOption.DOT_MATCHES_ALL
        ).find(page)
        if (hunter != null) {
            val decoded = hunterDecode(
                encoded = hunter.groupValues[1],
                separator = hunter.groupValues[2].toIntOrNull() ?: 0,
                charset = hunter.groupValues[3],
                offset = hunter.groupValues[4].toIntOrNull() ?: 0,
                base1 = hunter.groupValues[5].toIntOrNull() ?: 1
            )
            val file = Regex("""file:\s*['"]([^'"]+\.m3u8[^'"]*)['"]""")
                .find(decoded)?.groupValues?.get(1)
            if (!file.isNullOrBlank()) {
                return Video(
                    source = file,
                    headers = mapOf(
                        "User-Agent" to SF_BROWSER_UA,
                        "Referer" to reqReferer
                    )
                )
            }
        }

        val raw = Regex("""(?:source|file|src):\s*['"]([^'"]+\.m3u8[^'"]*)['"]""")
            .find(page)?.groupValues?.get(1)
            ?: Regex("""["']([^"']*\.m3u8[^"']*)["']""").find(page)?.groupValues?.get(1)
            ?: throw Exception("MultiEmbed: no stream URL in response")
        return Video(
            source = raw,
            headers = mapOf(
                "User-Agent" to SF_BROWSER_UA,
                "Referer" to reqReferer
            )
        )
    }
}

/** Hunter-packed JS decoder: split on the separator codepoint, read
 *  each token in base [base1] over [charset], subtract [offset]. */
internal fun hunterDecode(
    encoded: String,
    separator: Int,
    charset: String,
    offset: Int,
    base1: Int
): String {
    val out = StringBuilder()
    for (token in encoded.split(separator.toChar())) {
        if (token.isEmpty()) continue
        var value = 0
        for (ch in token) {
            val idx = charset.indexOf(ch)
            if (idx >= 0) value = value * base1 + idx
        }
        value -= offset
        if (value > 0 && value < 0x110000) out.append(value.toChar())
    }
    return out.toString()
}
