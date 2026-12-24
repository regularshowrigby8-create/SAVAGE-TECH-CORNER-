package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject
import java.net.URL

/** Port of Streamflix `VidaraExtractor` (§58): POST /api/stream {filecode,device} -> streaming_url + subtitles. */
class VidaraExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Vidara"
    override val mainUrl = "https://vidara.to"
    override val aliasUrls = listOf("https://vidara.so")

    override suspend fun extract(link: String): Video {
        val fileCode = URL(link).path.split("/").last { it.isNotEmpty() }
        if (fileCode.isEmpty()) {
            throw Exception("File code not found in URL")
        }

        val baseUrl = URL(link).protocol + "://" + URL(link).host

        val requestJson = JSONObject()
        requestJson.put("filecode", fileCode)
        requestJson.put("device", "web")
        val responseString = http.post("$baseUrl/api/stream", requestJson.toString())

        val jsonObject = try {
            JSONObject(responseString)
        } catch (e: Exception) {
            throw Exception("Failed to parse API response: ${e.message}")
        }

        val streamingUrl = jsonObject.optString("streaming_url").takeIf { it.isNotEmpty() }
            ?: throw Exception("Streaming URL not found in API response")

        val defaultSub = jsonObject.optString("default_sub_lang")
        var alreadySelect = false
        val subtitles = if (jsonObject.opt("subtitles") is org.json.JSONArray) {
            val arr = jsonObject.optJSONArray("subtitles")
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val label = obj.optString("language")
                Video.Subtitle(
                    label = label,
                    file = obj.optString("file_path"),
                    default = if (alreadySelect == false && defaultSub.isNotEmpty() && label.contains(
                            defaultSub
                        )
                    ) {
                        alreadySelect = true
                        true
                    } else {
                        false
                    }
                )
            }
        } else {
            emptyList()
        }

        return Video(
            source = streamingUrl,
            subtitles = subtitles
        )
    }
}
