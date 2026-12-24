package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/** Port of Streamflix `OnRegardeOuExtractor` (§58): expand() reads const videoData servers[]. */
class OnRegardeOuExtractor(http: HttpClient) : Extractor(http) {

    override val name = "OnRegardeOu"
    override val mainUrl = "https://onregardeou.site"

    suspend fun expand(link: String, referer: String = mainUrl, suffix: String = ""): List<Video.Server> {
        val doc = http.doc(link, mapOf("Referer" to referer, "User-agent" to "Mozilla/5.0"))

        val script = doc.select("script")
            .firstOrNull { it.html().contains("videoData") }
            ?.html() ?: return emptyList()

        val jsonRaw = script.substringAfter("const videoData=")
            .substringBefore("};") + "}"

        val json = try {
            JSONObject(jsonRaw)
        } catch (e: Exception) {
            return emptyList()
        }
        val servers = json.getJSONArray("servers")

        val list = mutableListOf<Video.Server>()

        for (i in 0 until servers.length()) {
            val server = servers.optJSONObject(i) ?: continue

            val name = suffix + server.optString("name", "Server$i")
            val url = server.optString("url")

            if (url.isEmpty()) continue

            list.add(
                Video.Server(
                    "${this.name}_$i",
                    name = name,
                    src = url.replace("\\/", "/") // nettoie les URLs
                )
            )
        }

        return list
    }

    override suspend fun extract(link: String): Video {
        throw Exception("Use expand() instead")
    }
}
