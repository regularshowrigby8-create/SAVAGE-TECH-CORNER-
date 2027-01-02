package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/** Port of Streamflix `PcloudExtractor` (§58): getpublinkdownload -> host+path. */
class PcloudExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Pcloud"
    override val mainUrl = "https://u.pcloud.link"

    override suspend fun extract(link: String): Video {
        val codeMatch = Regex("""code=([^&]+)""").find(link)
        val code = codeMatch?.groupValues?.get(1)
            ?: throw Exception("Code not found in URL")

        val responseString = http.get("https://api.pcloud.com/getpublinkdownload?code=$code")

        val jsonObject = try {
            JSONObject(responseString)
        } catch (e: Exception) {
            throw Exception("Failed to parse API response: ${e.message}")
        }

        val path = jsonObject.optString("path").takeIf { it.isNotEmpty() }
            ?: throw Exception("Path not found in API response")

        val hostsArray = jsonObject.optJSONArray("hosts")
            ?: throw Exception("Hosts not found in API response")

        if (hostsArray.length() == 0) {
            throw Exception("Hosts array is empty")
        }

        val firstHost = hostsArray.optString(0)

        val downloadlink = "https://$firstHost$path"

        return Video(
            source = downloadlink
        )
    }
}
