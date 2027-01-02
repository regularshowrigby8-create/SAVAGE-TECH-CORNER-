package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/** Port of Streamflix `AmazonDriveExtractor` (§58): shares -> node -> children[0].tempLink. */
class AmazonDriveExtractor(http: HttpClient) : Extractor(http) {

    override val name = "AmazonDrive"
    override val mainUrl = "https://www.amazon.com"

    private val driveHeaders = mapOf(
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "en-US,en;q=0.9",
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        "Referer" to "$mainUrl/clouddrive"
    )

    override suspend fun extract(link: String): Video {
        val shareIdMatch = Regex("""/shares/([^/]+)""").find(link)
        val shareId = shareIdMatch?.groupValues?.get(1)
            ?: throw Exception("ShareId not found in URL")

        val shareResponse = http.get(
            "$mainUrl/drive/v1/shares/$shareId?resourceVersion=V2&ContentType=JSON&asset=ALL",
            driveHeaders
        )
        val shareJson = JSONObject(shareResponse)
        val nodeId = shareJson.optJSONObject("nodeInfo")?.optString("id")?.takeIf { it.isNotEmpty() }
            ?: throw Exception("Node ID not found in share response")

        val sort = java.net.URLEncoder.encode("""["kind DESC", "modifiedDate DESC"]""", "UTF-8")
        val childrenResponse = http.get(
            "$mainUrl/drive/v1/nodes/$nodeId/children?resourceVersion=V2&ContentType=JSON&limit=200&sort=$sort&asset=ALL&tempLink=true&shareId=$shareId",
            driveHeaders
        )
        val childrenJson = JSONObject(childrenResponse)

        val tempLink = childrenJson.optJSONArray("data")
            ?.optJSONObject(0)
            ?.optString("tempLink")
            ?.takeIf { it.isNotEmpty() }
            ?: throw Exception("No tempLink found in data[0]")

        return Video(
            source = tempLink
        )
    }
}
