package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/** Port of Streamflix `ChillxExtractor` (§58) + Jean: EVP-AES encrypted blob (remote keys) -> file + captions. */
open class ChillxExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Chillx"
    override val mainUrl = "https://chillx.top"

    override suspend fun extract(link: String): Video {
        val document = http.doc(link, mapOf("Referer" to mainUrl))
        val content = Regex("\\s*=\\s*'([^']+)").find(document.toString())
            ?.groupValues?.get(1)
            ?: throw Exception("Can't retrieve content")

        val keysBody = http.get("https://raw.githubusercontent.com/Rowdy-Avocado/multi-keys/keys/index.html")
        val key = JSONObject(keysBody).optJSONArray("chillx")?.optString(0)
            ?.takeIf { it.isNotEmpty() }
            ?: throw Exception("Can't retrieve chillx keys")

        val decrypt = AesHelper.cryptoAESHandler(
            content,
            key.toByteArray(),
            false
        )
            ?.replace("\\n", "\n")
            ?.replace("\\", "")
            ?: throw Exception("Failed to decrypt")


        val video = Video(
            source = Regex("\"?file\"?:\\s*\"([^\"]+)").find(decrypt)
                ?.groupValues?.get(1)
                ?: throw Exception("Can't retrieve source"),
            subtitles = Regex("\\{\"file\":\"([^\"]+)\",\"label\":\"([^\"]+)\",\"kind\":\"captions\",\"default\":\\w+\\}")
                .findAll(decrypt)
                .map {
                    Video.Subtitle(
                        label = it.groupValues[2],
                        file = it.groupValues[1],
                    )
                }
                .toList(),
            headers = mapOf(
                "Referer" to mainUrl,
            ),
        )

        return video
    }

    class JeanExtractor(http: HttpClient) : ChillxExtractor(http) {
        override val name = "Jean"
        override val mainUrl = "https://player.jeansaispasplus.homes/"
    }
}
