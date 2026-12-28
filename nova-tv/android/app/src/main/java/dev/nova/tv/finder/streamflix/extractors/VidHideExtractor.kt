package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker
import java.net.URL

/** Port of Streamflix `VidHideExtractor` (§58): packed hls4/hls2. UserPreferences referer -> link host. */
class VidHideExtractor(http: HttpClient) : Extractor(http) {
    override val name = "VidHide"
    override val mainUrl = "https://dhtpre.com"

    override val aliasUrls = listOf(
        "https://peytonepre.com",
        "https://morencius.com",
        "https://vidhideplus.com/",
        "https://mivalyo",
        "https://dinisglows",
        "https://dingtezuni.com",
        "https://dintezuvio.com",
        "https://minochinos.com",
        "https://moflix-stream.click",
        "https://filelions.to"
    )

    override suspend fun extract(link: String): Video {
        val mainLink = URL(link).protocol + "://" + URL(link).host
        val referer = mainLink
        val origin = referer

        val source = http.doc(
            link, mapOf(
                "Referer" to referer,
                "Origin" to origin,
                "User-Agent" to DEFAULT_USER_AGENT
            )
        )
        val packedJS = Regex("(eval\\(function\\(p,a,c,k,e,d\\)(.|\\n)*?)</script>")
            .find(source.toString())?.let { it.groupValues[1] }
            ?: throw Exception("Packed JS not found")

        val unPacked = PackerUnpacker.unpack(packedJS)
            ?: throw Exception("Unpacked is null")

        val links = mutableMapOf<String, String>()
        Regex("""["'](hls\d+)["']\s*:\s*["'](.*?)["']""")
            .findAll(unPacked)
            .forEach {
                links[it.groupValues[1]] = it.groupValues[2]
            }

        val finalUrl = links["hls4"] ?: links["hls2"] ?: throw Exception("No HLS link found")

        // Add domain if the URL starts with "/"
        val completeUrl = if (finalUrl.startsWith("/")) {
            val baseUrl = URL(link).protocol + "://" + URL(link).host
            baseUrl + finalUrl
        } else {
            finalUrl
        }

        return Video(source = completeUrl)
    }

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:109.0) Gecko/20100101 Firefox/115.0"
    }
}
