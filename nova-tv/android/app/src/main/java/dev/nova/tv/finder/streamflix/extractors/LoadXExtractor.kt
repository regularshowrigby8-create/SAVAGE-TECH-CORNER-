package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/**
 * Port of Streamflix `LoadXExtractor` (§58): landing page sets the
 * fireplayer_player cookie; POST player/index.php?data=&do=getVideo
 * with it -> videoSource. Cookie harvest via SfResponse headers.
 */
open class LoadXExtractor(http: HttpClient) : Extractor(http) {
    override val name = "LoadX"
    override val mainUrl = "https://loadx.ws/"

    override suspend fun extract(link: String): Video {
        val videoId = link.substringAfterLast("/")

        val meta = http.getMeta(
            link,
            mapOf("User-Agent" to "Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:139.0) Gecko/20100101 Firefox/139.0")
        )
        // SfResponse.headers joins repeats with ", "; lift the pair out by regex.
        val setCookieHeader = meta.headers.entries
            .firstOrNull { it.key.equals("set-cookie", ignoreCase = true) }?.value.orEmpty()

        val firePlayerCookie = Regex("""fireplayer_player=[^;,]+""").find(setCookieHeader)?.value
            ?: throw Exception("fireplayer_player cookie not found")

        val bodyText = http.postForm(
            "${mainUrl}player/index.php?data=$videoId&do=getVideo",
            emptyMap(),
            mapOf(
                "Accept" to "*/*",
                "Accept-Language" to "de,en-US;q=0.7,en;q=0.3",
                "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8",
                "X-Requested-With" to "XMLHttpRequest",
                "Origin" to "https://loadx.ws",
                "Sec-GPC" to "1",
                "Connection" to "keep-alive",
                "Sec-Fetch-Dest" to "empty",
                "Sec-Fetch-Mode" to "cors",
                "Sec-Fetch-Site" to "same-origin",
                "User-Agent" to "Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:139.0) Gecko/20100101 Firefox/139.0",
                "Referer" to "https://loadx.ws",
                "Cookie" to firePlayerCookie
            )
        )
        val videoUrl = JSONObject(bodyText).optString("videoSource")
            ?: throw Exception("videoSource not found in response")

        return Video(
            source = videoUrl,
            type = "application/vnd.apple.mpegurl",
            headers = mapOf(
                "User-Agent" to "Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:139.0) Gecko/20100101 Firefox/139.0",
                "Referer" to mainUrl,
                "Origin" to mainUrl,
                "Accept" to "*/*",
                "Accept-Language" to "en-US,en;q=0.5",
                "Connection" to "keep-alive",
                "Cookie" to firePlayerCookie
            )
        )
    }
}
