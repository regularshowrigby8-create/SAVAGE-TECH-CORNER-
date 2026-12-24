package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject
import java.net.URL

/** Port of Streamflix `StreamUpExtractor` (§58): /ajax/stream?filecode= -> streaming_url + subtitles. */
class StreamUpExtractor(http: HttpClient) : Extractor(http) {

    override val name = "StreamUp"
    override val mainUrl = "https://strmup.to"

    override suspend fun extract(link: String): Video {
        val fileCode = URL(link).path.split("/").last { it.isNotEmpty() }
        if (fileCode.isEmpty()) {
            throw Exception("File code not found in URL")
        }

        val responseString = http.get(
            "$mainUrl/ajax/stream?filecode=$fileCode",
            mapOf("Referer" to "$mainUrl/v/$fileCode")
        )

        val jsonObject = try {
            JSONObject(responseString)
        } catch (e: Exception) {
            throw Exception("Failed to parse API response: ${e.message}")
        }

        val streamingUrl = jsonObject.optString("streaming_url").takeIf { it.isNotEmpty() }
            ?: throw Exception("Streaming URL not found in API response")

        val defaultSub = jsonObject.optString("default_sub_lang")
        var alreadySelect = false
        val subsArr = jsonObject.optJSONArray("subtitles")
        val subtitles = if (subsArr == null) {
            emptyList()
        } else {
            (0 until subsArr.length()).mapNotNull { i ->
                val obj = subsArr.optJSONObject(i) ?: return@mapNotNull null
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
        }

        return Video(
            source = streamingUrl,
            subtitles = subtitles
        )
    }
}
