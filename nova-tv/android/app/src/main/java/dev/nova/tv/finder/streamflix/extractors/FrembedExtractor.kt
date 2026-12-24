package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * Port of Streamflix `FrembedExtractor` (§58): /api/films|series link
 * slots (FR/VOSTFR/VO) -> per-link redirect resolution to the real
 * host. Nova note: HttpClient follows redirects, so the redirect
 * hop uses getMeta.finalUrl; upstream's provider-domain cache
 * rotation degrades to the same cross-domain follow.
 */
class FrembedExtractor(http: HttpClient, var newUrl: String = "") : Extractor(http) {

    override val name = "Frembed"
    val defaultUrl = "https://frembed.casa"
    override val mainUrl = newUrl.ifBlank { defaultUrl }

    data class listLinks(
        val link1: String? = null,
        val link2: String? = null,
        val link3: String? = null,
        val link4: String? = null,
        val link5: String? = null,
        val link6: String? = null,
        val link7: String? = null,
        val link1vostfr: String? = null,
        val link2vostfr: String? = null,
        val link3vostfr: String? = null,
        val link4vostfr: String? = null,
        val link5vostfr: String? = null,
        val link6vostfr: String? = null,
        val link7vostfr: String? = null,
        val link1vo: String? = null,
        val link2vo: String? = null,
        val link3vo: String? = null,
        val link4vo: String? = null,
        val link5vo: String? = null,
        val link6vo: String? = null,
        val link7vo: String? = null,
    )

    private fun getExtractorName(url: String): String {
        return url.substringAfter("://")
            .substringBefore("/")
            .substringBefore(".")
            .replace("crystaltreatmenteast", "voe")
            .replace("lauradaydo", "voe")
            .replace("lancewhosedifficult", "voe")
            .replace("dianaavoidthey", "voe")
            .replace("jefferycontrolmodel", "voe")
            .replace("richardquestionbuilding", "voe")
            .replace("juliewomanwish", "voe")
            .replace("myvidplay", "dood")
            .replace("playmogo", "dood")
            .replaceFirstChar { it.uppercase() }
    }

    fun listLinks.toServers(): List<Video.Server> {
        return listOf(
            link1, link2, link3, link4, link5, link6, link7,
            link1vostfr, link2vostfr, link3vostfr, link4vostfr, link5vostfr, link6vostfr, link7vostfr,
            link1vo, link2vo, link3vo, link4vo, link5vo, link6vo, link7vo
        )
            .mapIndexedNotNull { index, data ->
                if (data.isNullOrEmpty()) return@mapIndexedNotNull null
                val lang = when {
                    index < 7 -> "French"
                    index < 14 -> "VOSTFR"
                    else -> "VO"
                }
                (if (data.startsWith("/")) mainUrl.removeSuffix("/") + data else data).let {
                    Video.Server(id = "link$index", name = "${getExtractorName(it)} ($lang)", src = it)
                }
            }
    }

    private fun JSONObject.toListLinks(): listLinks {
        fun slot(field: String): String? = if (isNull(field)) null else optString(field).takeIf { it.isNotEmpty() }
        return listLinks(
            link1 = slot("link1"), link2 = slot("link2"), link3 = slot("link3"),
            link4 = slot("link4"), link5 = slot("link5"), link6 = slot("link6"), link7 = slot("link7"),
            link1vostfr = slot("link1vostfr"), link2vostfr = slot("link2vostfr"), link3vostfr = slot("link3vostfr"),
            link4vostfr = slot("link4vostfr"), link5vostfr = slot("link5vostfr"), link6vostfr = slot("link6vostfr"), link7vostfr = slot("link7vostfr"),
            link1vo = slot("link1vo"), link2vo = slot("link2vo"), link3vo = slot("link3vo"),
            link4vo = slot("link4vo"), link5vo = slot("link5vo"), link6vo = slot("link6vo"), link7vo = slot("link7vo")
        )
    }

    override suspend fun extract(link: String): Video {
        throw Exception("None")
    }

    suspend fun servers(videoType: Video.Type): List<Video.Server> {
        return try {
            val url = when (videoType) {
                is Video.Type.Movie -> "$mainUrl/api/films?id=${videoType.id}&idType=tmdb"
                is Video.Type.Episode -> "$mainUrl/api/series?id=${videoType.tvShow.id}&sa=${videoType.season.number}&epi=${videoType.number}&idType=tmdb"
            }
            val body = http.get(
                url,
                mapOf(
                    "Referer" to "$mainUrl/",
                    "User-Agent" to USER_AGENT,
                    "Content-Type" to "application/json"
                )
            )
            val ret = JSONObject(body).toListLinks()
            val initialServers = ret.toServers()

            coroutineScope {
                initialServers.map { server ->
                    async(Dispatchers.IO) {
                        try {
                            val referer = server.src.toHttpUrlOrNull()?.let {
                                "${it.scheme}://${it.host}/"
                            } ?: "$mainUrl/"
                            val fullRedirect = http.getMeta(server.src, mapOf("Referer" to referer, "User-Agent" to USER_AGENT)).finalUrl
                            if (fullRedirect.isNotEmpty() && fullRedirect != server.src) {
                                val lang = server.name.substringAfter(" (").substringBefore(")")
                                val resolvedName = "${getExtractorName(fullRedirect)} ($lang)"
                                server.copy(
                                    name = resolvedName,
                                    src = fullRedirect
                                )
                            } else {
                                server
                            }
                        } catch (e: Exception) {
                            server
                        }
                    }
                }.awaitAll()
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    suspend fun server(videoType: Video.Type): Video.Server {
        return this.servers(videoType).first()
    }

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.124 Safari/537.36"
    }
}
