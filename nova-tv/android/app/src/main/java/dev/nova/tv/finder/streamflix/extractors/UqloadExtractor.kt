package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker
import java.net.URL

/** Port of Streamflix `UqloadExtractor` (§58): packed JS file:. DnsResolver dropped (NovaDns built-in). */
class UqloadExtractor(http: HttpClient) : Extractor(http) {
    override val name = "Uqload"
    override val mainUrl = "https://uqload.cx"
    override val aliasUrls = listOf("https://uqload.is", "https://uqload.vc")

    override suspend fun extract(link: String): Video {
        val baseUrl = URL(link).protocol + "://" + URL(link).host
        val document = http.doc(link, mapOf("User-Agent" to USER_AGENT))

        val scripts = document.select("script[type=\"text/javascript\"]")
        val scriptContent = scripts.find { it.html().contains("eval(function(p,a,c,k,e,d)") }?.html()
            ?: throw Exception("Script with eval function not found")

        val scriptData = scriptContent
            .substringAfter("eval(function(p,a,c,k,e,d)")
            .let { "eval(function(p,a,c,k,e,d)$it" }

        val unpacked = PackerUnpacker.unpack(scriptData) ?: throw Exception("Unpack failed")

        val fileRegex = Regex("""file\s*:\s*["']([^"']+)["']""")
        val sourceUrl = fileRegex.find(unpacked)?.groupValues?.get(1)
            ?: throw Exception("Sources not found in unpacked script")

        return Video(
            source = sourceUrl,
            headers = mapOf(
                "Referer" to baseUrl,
                "User-Agent" to USER_AGENT
            )
        )
    }

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }
}
