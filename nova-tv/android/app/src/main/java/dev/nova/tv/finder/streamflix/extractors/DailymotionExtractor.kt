package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** Port of Streamflix `DailymotionExtractor` (§58): geo player JSON auto quality manifest. */
class DailymotionExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Dailymotion"
    override val mainUrl = "https://www.dailymotion.com"
    override val aliasUrls = listOf("https://geo.dailymotion.com")

    override suspend fun extract(link: String): Video {
        val id = link.substringAfterLast("/").substringAfter("video=")

        val locale = Locale.getDefault().language
        val v1st = UUID.randomUUID().toString()
        val ts = (System.currentTimeMillis() / 1000).toString()
        val viewId = List(19) { (('a'..'z') + ('0'..'9')).random() }.joinToString("")
        val url = "${aliasUrls[0]}/video/$id.json?legacy=true&player-id=xtv3w&is_native_app=0&app=com.dailymotion.neon&client_type=website&section_type=player&component_style=_&parallelCalls=1" +
            "&locale=$locale&dmV1st=$v1st&dmTs=$ts&dmViewId=$viewId"
        val responseText = http.get(
            url,
            mapOf(
                "Referer" to "${aliasUrls[0]}/player/xtv3w.html?",
                "User-Agent" to DEFAULT_USER_AGENT
            )
        )

        val json = JSONObject(responseText)
        val manifestUrl = json.optJSONObject("qualities")
            ?.optJSONArray("auto")
            ?.optJSONObject(0)
            ?.optString("url")
            ?.takeIf { it.isNotEmpty() }
            ?: throw Exception("Manifest URL not found")

        return Video(
            source = manifestUrl,
            headers = mapOf("Referer" to aliasUrls[0])
        )
    }

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/121.0.0.0 Safari/537.36"
    }
}
