package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import java.net.URL

/** Port of Streamflix `VoeExtractor` (§58): two-hop base discovery, then DecryptHelper blob -> source + captions. */
class VoeExtractor(http: HttpClient) : Extractor(http) {

    override val name = "VOE"
    override val mainUrl = "https://voe.sx/"
    override val aliasUrls = listOf("https://jilliandescribecompany.com", "https://mikaylaarealike.com","https://christopheruntilpoint.com","https://walterprettytheir.com","https://crystaltreatmenteast.com","https://lauradaydo.com","https://lancewhosedifficult.com", "https://dianaavoidthey.com", "https://jefferycontrolmodel.com", "https://charlestoughrace.com", "https://richardquestionbuilding.com","https://jessicayeahcatch.com","https://juliewomanwish.com", "https://rebeccapracticeloss.com", "https://johnbeyondnation.com")

    override suspend fun extract(link: String): Video {
        // Extract path from original link (handles both mainUrl and alias URLs)
        val parsedUrl = URL(link)
        val originalPath = parsedUrl.path + if (parsedUrl.query != null) "?${parsedUrl.query}" else ""

        val requestHeaders = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7",
            "Accept-Language" to "it-IT,it;q=0.9,en-US;q=0.8,en;q=0.7",
            "X-Requested-With" to "XMLHttpRequest",
            "Referer" to link
        )

        // Hop 1: probe the page on the home host to discover the real base.
        val probeHtml = http.doc("$mainUrl${originalPath.trimStart('/')}", requestHeaders).html()

        val regex = Regex("""https://([a-zA-Z0-9.-]+)(?:/[^'"]*)?""")
        val match = regex.find(probeHtml)
        val redirectBaseUrl = if (match != null) {
            "https://${match.groupValues[1]}/"
        } else {
            throw Exception("Base url not found for VOE")
        }

        // Hop 2: the real page on the discovered base.
        val source = http.doc("$redirectBaseUrl${originalPath.trimStart('/')}", requestHeaders)
        val scriptTag = source.selectFirst("script[type=application/json]")
        val encodedStringInScriptTag = scriptTag?.data()?.trim().orEmpty()
        val encodedString = DecryptHelper.findEncodedRegex(source.html())
        val decryptedContent = if (encodedString != null) {
            DecryptHelper.decrypt(encodedString)
        } else {
            DecryptHelper.decrypt(encodedStringInScriptTag)
        }

        val m3u8 = decryptedContent.optString("source")

        val baseSubtitleScript = source.selectFirst("script")?.data() ?: ""
        var baseSubtitle = ""
        if (baseSubtitleScript.isNotBlank()) {
            val subRegex = Regex("""var\s+base\s*=\s*['"]([^'"]+)['"]""")
            baseSubtitle = subRegex.find(baseSubtitleScript)?.groupValues?.get(1) ?: ""
        }

        val captionsArr = decryptedContent.optJSONArray("captions")
        val subtitles = if (captionsArr == null) {
            emptyList()
        } else {
            (0 until captionsArr.length()).mapNotNull { i ->
                val obj = captionsArr.optJSONObject(i) ?: return@mapNotNull null
                val file = obj.optString("file")
                val isDefault = obj.optBoolean("default", false)
                Video.Subtitle(
                    file = if (file.startsWith("http")) file else baseSubtitle + file,
                    label = obj.optString("label"),
                    initialDefault = isDefault,
                    default = isDefault
                )
            }
        }
        return Video(
            source = m3u8,
            subtitles = subtitles,
            useServerSubtitleSetting = true
        )
    }
}
