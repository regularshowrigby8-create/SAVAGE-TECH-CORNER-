package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/** Port of Streamflix `MailRuExtractor` (§58): /+/video/meta/{id} first non-empty url. */
class MailRuExtractor(http: HttpClient) : Extractor(http) {
    override val name = "MailRu"
    override val mainUrl = "https://my.mail.ru"

    override suspend fun extract(link: String): Video {
        try {
            val videoId = extractVideoId(link) ?: throw Exception("Could not extract video ID from URL")

            val timestamp = System.currentTimeMillis()

            val metaUrl = "$mainUrl/+/video/meta/$videoId?xemail=&ajax_call=1&func_name=&mna=&mnb=&ext=1&_=$timestamp"

            val responseBody = http.get(metaUrl)

            val jsonResponse = JSONObject(responseBody)
            val videos = jsonResponse.optJSONArray("videos")

            if (videos == null || videos.length() == 0) {
                throw Exception("No videos found in response")
            }

            // Get the first available video
            var streamUrl: String? = null
            for (i in 0 until videos.length()) {
                val video = videos.optJSONObject(i) ?: continue
                val candidate = video.optString("url")
                if (candidate.isNotEmpty()) {
                    streamUrl = candidate
                    break
                }
            }

            if (streamUrl == null) {
                throw Exception("No valid videos found")
            }

            val finalUrl = if (streamUrl.startsWith("//")) {
                "https:$streamUrl"
            } else {
                streamUrl
            }

            return Video(
                source = finalUrl
            )

        } catch (e: Exception) {
            throw Exception("MailRu extraction failed: ${e.message}")
        }
    }

    private fun extractVideoId(link: String): String? {
        val embedPattern = Regex("embed/([0-9]+)")
        val matchResult = embedPattern.find(link)
        return matchResult?.groupValues?.get(1)
    }
}
