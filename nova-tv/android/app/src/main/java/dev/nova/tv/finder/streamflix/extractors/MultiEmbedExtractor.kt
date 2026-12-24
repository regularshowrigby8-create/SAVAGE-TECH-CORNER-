package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Nova addition (§57 protocol, §58 registry): MultiEmbed packs its
 * player config with the Hunter obfuscator
 * (eval(function(h,u,n,t,e,r)...)). Hunter-decode, then read
 * `file: "...m3u8..."`; raw-HTML regexes as fallback. Protocol from
 * Nova's EmbedExtractors port, unchanged onto [HttpClient].
 */
class MultiEmbedExtractor(http: HttpClient) : Extractor(http) {
    override val name = "MultiEmbed"
    override val mainUrl = "https://multiembed.mov"
    override val aliasUrls = listOf("https://www.superembed.stream", "https://superembed.stream")

    override suspend fun extract(link: String): Video {
        val origin = link.toHttpUrlOrNull()?.let {
            "${it.scheme}://${it.host}"
        } ?: link
        val referer = "$origin/"
        val page = http.get(link, mapOf("Referer" to referer))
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
                // group 6 (base2) is unused by the reference decoder
            )
            val file = Regex("""file:\s*['"]([^'"]+\.m3u8[^'"]*)['"]""")
                .find(decoded)?.groupValues?.get(1)
            if (!file.isNullOrBlank()) return Video(source = file, headers = mapOf("Referer" to referer))
        }
        val raw = Regex("""(?:source|file|src):\s*['"]([^'"]+\.m3u8[^'"]*)['"]""")
            .find(page)?.groupValues?.get(1)
            ?: Regex("""["']([^"']*\.m3u8[^"']*)["']""").find(page)?.groupValues?.get(1)
            ?: throw Exception("MultiEmbed: no m3u8 in page or Hunter blob")
        return Video(source = raw, headers = mapOf("Referer" to referer))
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
