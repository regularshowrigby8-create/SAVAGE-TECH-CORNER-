package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.streamflix.models.Video

/**
 * 2Embed extractor retargeted to `www.2embed.online` (2026 verified flow).
 *
 * The legacy `www.2embed.cc` / `2embed.skin` embed URLs now hit HTTP 403
 * bot walls on device. `www.2embed.online` sets `srcUrl = "https://2embed.stream/..."`
 * whose page contains a plain JSON sources block:
 *   `"url":"https://.../x.m3u8","file":"...","type":"hls","label":"..."`
 */
class TwoEmbedExtractor(http: HttpClient) : Extractor(http) {

    override val name = "2Embed"
    override val mainUrl = "https://www.2embed.online"
    override val aliasUrls = listOf("https://2embed.online", "https://2embed.stream")

    override suspend fun extract(link: String): Video {
        val origin = originOf(link)
        val headers = mapOf(
            "User-Agent" to SF_BROWSER_UA,
            "Referer" to "$origin/",
            "Accept" to "text/html,*/*;q=0.8"
        )
        val page = http.get(link, headers)
        val playerUrl = Regex("""srcUrl\s*=\s*["']([^"']+)["']""")
            .find(page)?.groupValues?.get(1)?.replace("\\/", "/")
            ?: throw Exception("2Embed: srcUrl not found")

        val playerBody = http.get(
            playerUrl,
            mapOf(
                "User-Agent" to SF_BROWSER_UA,
                "Referer" to "$origin/",
                "Accept" to "*/*"
            )
        )
        val sourceMatch = Regex(
            """"url"\s*:\s*"(https?:\\?/\\?/[^"]+?)","file"\s*:\s*"[^"]*","type"\s*:\s*"([^"]*)","label"\s*:\s*"([^"]*)""""
        ).findAll(playerBody).mapNotNull { m ->
            val url = m.groupValues[1].replace("\\/", "/")
            val type = m.groupValues[2].lowercase()
            val label = m.groupValues[3]
            if (!url.startsWith("http")) null else Triple(url, type, qualityScore(label))
        }.maxByOrNull { it.third }
            ?: Regex("""["'](https?:\\?/\\?/[^"']+\.m3u8[^"']*)["']""")
                .find(playerBody)?.groupValues?.get(1)?.replace("\\/", "/")
                ?.let { Triple(it, "hls", 0) }
            ?: throw Exception("2Embed: no playable sources in player page")

        return Video(
            source = sourceMatch.first,
            headers = mapOf(
                "User-Agent" to SF_BROWSER_UA,
                "Referer" to "$origin/"
            ),
            type = if (sourceMatch.second == "mp4" || sourceMatch.first.contains(".mp4")) {
                "video/mp4"
            } else {
                "application/vnd.apple.mpegurl"
            }
        )
    }

    private fun qualityScore(label: String): Int {
        val l = label.lowercase()
        return when {
            "2160" in l || "4k" in l -> 2160
            "1080" in l || "fhd" in l -> 1080
            "720" in l || " hd" in l -> 720
            "480" in l -> 480
            else -> 0
        }
    }

    private fun originOf(url: String): String = runCatching {
        val u = java.net.URI(url)
        if (u.scheme != null && u.host != null) "${u.scheme}://${u.host}" else mainUrl
    }.getOrDefault(mainUrl)
}
