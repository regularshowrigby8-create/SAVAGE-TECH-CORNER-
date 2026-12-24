package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import java.net.URI

/** Port of Streamflix `DoodLaExtractor` (§58) + DoodLi/Dood: /d/ -> /e/, pass_md5 token assembly. */
open class DoodLaExtractor(http: HttpClient) : Extractor(http) {

    override val name = "DoodStream"
    override val mainUrl = "https://dood.la"
    override val aliasUrls = listOf(
        "https://dsvplay.com",
        "https://mikaylaarealike.com",
        "https://myvidplay.com",
        "https://playmogo.com",
        "https://do7go.com",
        "https://d000d.com"
    )

    private val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

    override suspend fun extract(link: String): Video {
        val embedUrl = link.replace("/d/", "/e/")
        val meta = http.getMeta(embedUrl, mapOf("Referer" to link))
        val document = org.jsoup.Jsoup.parse(meta.body, meta.finalUrl)

        // Get the final URL after redirects to use the correct domain for pass_md5
        val finalUrl = meta.finalUrl
        val finalBaseUrl = getBaseUrl(finalUrl)

        val md5Path = Regex("/pass_md5/[^']*").find(document.toString())?.value
            ?: throw Exception("Could not find md5 path")

        val md5Url = finalBaseUrl + md5Path

        val videoPrefix = http.get(md5Url, mapOf("Referer" to finalUrl))

        val url = videoPrefix +
                createHashTable() +
                "?token=${md5Url.substringAfterLast("/")}"

        return Video(
            source = url,
            headers = mapOf(
                "Referer" to finalBaseUrl
            )
        )
    }

    private fun createHashTable(): String {
        return buildString {
            repeat(10) {
                append(alphabet.random())
            }
        }
    }

    private fun getBaseUrl(url: String) = URI(url).let { "${it.scheme}://${it.host}" }


    class DoodLiExtractor(http: HttpClient) : DoodLaExtractor(http) {
        override val mainUrl = "https://dood.li"
    }

    class DoodExtractor(http: HttpClient) : DoodLaExtractor(http) {
        override val mainUrl = "https://vide0.net"
    }
}
