package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** Port of Streamflix `NekostreamExtractor` (§58): vidtube/megaplay page -> data-id -> getSources(New). Raw client + DnsResolver -> HttpClient. */
class NekostreamExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Nekostream"
    override val mainUrl = "https://vidtube.site"
    override val aliasUrls = listOf(
        "https://megaplay.buzz",
        "https://vidwish.live",
    )

    override suspend fun extract(link: String): Video {
        val streamPageUrl = link.substringBefore("?") + link.substringAfter("?", "?autostart=true").let {
            if (link.contains("?")) "?${link.substringAfter("?")}" else it
        }
        val pageUrl = streamPageUrl.toHttpUrlOrNull()
        val origin = pageUrl?.let { "${it.scheme}://${it.host}" } ?: mainUrl
        val pageBody = getText(
            url = streamPageUrl,
            referer = "https://anikototv.to/",
            origin = origin,
            accept = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        )

        val fileId = Regex("""id=["']megaplay-player["'][^>]*data-id=["']([^"']+)""")
            .find(pageBody)
            ?.groupValues
            ?.getOrNull(1)
            ?: Regex("""data-id=["']([^"']+)["'][^>]*id=["']megaplay-player["']""")
                .find(pageBody)
                ?.groupValues
                ?.getOrNull(1)
            ?: throw Exception("Nekostream player file id not found")

        val streamType = Regex("""type:\s*['"]([^'"]+)""")
            .find(pageBody)
            ?.groupValues
            ?.getOrNull(1)

        val sourcesUrl = if (pageBody.contains("getSourcesNew")) {
            "$origin/stream/getSourcesNew?id=$fileId" + (streamType?.let { "&type=$it" } ?: "")
        } else {
            "$origin/stream/getSources?id=$fileId"
        }

        val sourcesBody = getText(
            url = sourcesUrl,
            referer = "https://anikototv.to/",
            origin = origin,
            accept = "*/*",
            requestedWith = true,
        )
        val sourcesJson = JSONObject(sourcesBody)
        val file = sourcesJson.optJSONObject("sources")?.optString("file")
            ?.takeIf { it.isNotEmpty() }
            ?: throw Exception("Nekostream source file not found")

        val tracks = sourcesJson.optJSONArray("tracks")
        val subtitles = (0 until (tracks?.length() ?: 0)).mapNotNull { i ->
            val track = tracks?.optJSONObject(i) ?: return@mapNotNull null
            val trackFile = track.optString("file").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Video.Subtitle(
                label = track.optString("label").ifBlank { "Subtitle" },
                file = trackFile,
                default = !track.isNull("default") && track.optBoolean("default", false)
            )
        }

        return Video(
            source = file,
            subtitles = subtitles,
            headers = mapOf(
                "Referer" to "https://anikototv.to/",
                "Origin" to origin,
                "User-Agent" to USER_AGENT,
                "Accept" to "*/*",
                "Accept-Language" to "en-US,en;q=0.9",
                "Connection" to "keep-alive",
                "Sec-Fetch-Dest" to "empty",
                "Sec-Fetch-Mode" to "cors",
                "Sec-Fetch-Site" to "cross-site",
                "Sec-GPC" to "1",
            ),
            type = "application/vnd.apple.mpegurl",
        )
    }

    private suspend fun getText(
        url: String,
        referer: String,
        origin: String,
        accept: String,
        requestedWith: Boolean = false,
    ): String {
        val headers = mutableMapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to accept,
            "Accept-Language" to "en-US,en;q=0.9",
            "Referer" to referer,
            "Origin" to origin,
            "Sec-Fetch-Dest" to "empty",
            "Sec-Fetch-Mode" to "cors",
            "Sec-Fetch-Site" to "same-origin"
        )
        if (requestedWith) {
            headers["X-Requested-With"] = "XMLHttpRequest"
        }
        return http.get(url, headers)
    }

    private companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
