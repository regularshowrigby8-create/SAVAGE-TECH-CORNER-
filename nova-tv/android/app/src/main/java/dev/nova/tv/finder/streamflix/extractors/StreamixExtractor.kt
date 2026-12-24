package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject
import java.net.URL

/** Port of Streamflix `StreamixExtractor` (§58): /ajax/stream?filecode= -> streaming_url. */
class StreamixExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Streamix"
    override val mainUrl = "https://streamix.so"
    override val aliasUrls = listOf("https://stmix.io")

    override suspend fun extract(link: String): Video {
        val uri = URL(link)
        val host = uri.host
        val apiBaseUrl = (listOf(mainUrl) + aliasUrls).find { it.contains(host) } ?: "${uri.protocol}://${host}"
        val fileCode = uri.path.split("/").last { it.isNotEmpty() }

        if (fileCode.isEmpty()) {
            throw Exception("File code not found in URL")
        }

        val responseString = http.get("$apiBaseUrl/ajax/stream?filecode=$fileCode")

        val jsonObject = try {
            JSONObject(responseString)
        } catch (e: Exception) {
            throw Exception("Failed to parse Streamix API response: ${e.message}")
        }

        val streamingUrl = jsonObject.optString("streaming_url").takeIf { it.isNotEmpty() }
            ?: throw Exception("Streaming URL not found in Streamix API response")

        return Video(
            source = streamingUrl
        )
    }
}
