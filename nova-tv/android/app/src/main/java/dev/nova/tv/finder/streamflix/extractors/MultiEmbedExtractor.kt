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

        // Structured SuperEmbed JSON_LINKS shape: {status:200, data:{source:[{file,label,type}]}}.
        if (trimmed.startsWith("{")) {
            val parsed = parseSuperEmbedJson(trimmed)
            if (parsed.isNotEmpty()) {
                val pick = parsed.first()
                return Video(
                    source = pick.url,
                    headers = mapOf(
                        "User-Agent" to SF_BROWSER_UA,
                        "Referer" to "https://superembed.stream/"
                    )
                )
            }
        }

        // Current shape: plain-text playback URL body.
        // If it returns a `streamingnow.mov/?play=...` player shell, follow it
        // once with the right Referer to pull the actual HLS/MP4 stream out!
        if (trimmed.startsWith("http") && '\n' !in trimmed && trimmed.length < 2048) {
            val candidate = trimmed.replace("\\/", "/")
            if (!isHtmlPlayerShell(candidate)) {
                return Video(
                    source = candidate,
                    headers = mapOf(
                        "User-Agent" to SF_BROWSER_UA,
                        "Referer" to "https://streamingnow.mov/"
                    )
                )
            }
            val followed = runCatching {
                http.get(
                    candidate,
                    mapOf(
                        "User-Agent" to SF_BROWSER_UA,
                        "Referer" to "$origin/",
                        "Accept" to "text/html,*/*;q=0.8"
                    )
                )
            }.getOrNull()
            if (!followed.isNullOrBlank()) {
                extractFromHtml(followed, candidate)?.let { return it }
            }
            throw Exception("MultiEmbed returned HTML player shell with no extractable media: $candidate")
        }

        // Quoted streamingnow.mov / getsuperembed.link URL inside HTML/JSON.
        val quoted = Regex("""["'](https?://(?:streamingnow\.mov|getsuperembed\.link)[^"']+)["']""")
            .find(page)?.groupValues?.get(1)?.replace("\\/", "/")
        if (!quoted.isNullOrBlank()) {
            if (!isHtmlPlayerShell(quoted)) {
                return Video(
                    source = quoted,
                    headers = mapOf(
                        "User-Agent" to SF_BROWSER_UA,
                        "Referer" to "https://streamingnow.mov/"
                    )
                )
            }
            val followed = runCatching {
                http.get(
                    quoted,
                    mapOf(
                        "User-Agent" to SF_BROWSER_UA,
                        "Referer" to "$origin/",
                        "Accept" to "text/html,*/*;q=0.8"
                    )
                )
            }.getOrNull()
            if (!followed.isNullOrBlank()) {
                extractFromHtml(followed, quoted)?.let { return it }
            }
            throw Exception("MultiEmbed quoted URL is HTML player shell: $quoted")
        }

        return extractFromHtml(page, reqReferer)
            ?: throw Exception("MultiEmbed: no stream URL in response")
    }

    private fun extractFromHtml(page: String, referer: String): Video? {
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
                        "Referer" to referer
                    )
                )
            }
        }

        val raw = Regex("""(?:source|file|src):\s*['"]([^'"]+\.(?:m3u8|mp4)[^'"]*)['"]""")
            .find(page)?.groupValues?.get(1)
            ?: Regex("""["'](https?://[^"']*\.m3u8[^"']*)["']""").find(page)?.groupValues?.get(1)
            ?: return null
        return Video(
            source = raw.replace("\\/", "/"),
            headers = mapOf(
                "User-Agent" to SF_BROWSER_UA,
                "Referer" to referer
            )
        )
    }

    data class JsonLink(val url: String, val label: String, val kind: String)

    companion object {
        /**
         * Parses SuperEmbed's `{status, data:{source:[{file,label,type}]}}` JSON payload
         * (48 h documented validity), preferring HLS entries and dropping HTML shells.
         */
        fun parseSuperEmbedJson(body: String): List<JsonLink> = runCatching {
            val root = kotlinx.serialization.json.Json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject
                ?: return emptyList()
            val status = (root["status"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
            if (status != null && status != 200) return emptyList()
            val data = root["data"] as? kotlinx.serialization.json.JsonObject ?: return emptyList()
            val arr = data["source"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
            arr.mapNotNull { el ->
                val obj = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val file = (obj["file"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim()
                    ?: return@mapNotNull null
                if (!file.startsWith("http://") && !file.startsWith("https://")) return@mapNotNull null
                if (isHtmlPlayerShell(file)) return@mapNotNull null
                val label = (obj["label"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                val kind = (obj["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                JsonLink(url = file, label = label, kind = kind)
            }.sortedByDescending { it.kind.contains("hls", true) || it.url.contains(".m3u8", true) }
        }.getOrDefault(emptyList())

        /**
         * Rejects HTML shell wrapper links such as
         * `https://streamingnow.mov/?play=...` that have no media extension
         * and previously misclassified as `DIRECT` before failing ExoPlayer.
         */
        fun isHtmlPlayerShell(url: String): Boolean {
            val low = url.trim().lowercase()
            val path = low.substringBefore('?').substringBefore('#')
            val query = low.substringAfter('?', "")
            val hasMediaExt = path.endsWith(".m3u8") || path.endsWith(".mpd") ||
                path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".webm")
            if (hasMediaExt) return false
            if ("play=" in query || "embed=" in query || "data=" in query) return true
            return "streamingnow.mov" in low && (path.endsWith("/") || path.endsWith(".mov"))
        }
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
