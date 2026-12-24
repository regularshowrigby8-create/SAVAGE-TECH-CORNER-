package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/**
 * Nova addition (§57 protocol, §58 registry): VidFast's cloudnestra
 * chain — landing page -> /rcp/ -> /prorcp/ script -> plain `file:`
 * or Playerjs blob. Streamflix never carried VidFast; protocol from
 * Nova's EmbedExtractors port, unchanged onto [HttpClient].
 */
class VidFastExtractor(
    http: HttpClient,
    webSniff: (suspend (String) -> List<Pair<String, String>>)? = null
) : Extractor(http, webSniff) {
    override val name = "VidFast"
    override val mainUrl = "https://vidfast.pro"
    override val aliasUrls = listOf("https://vidfast.vc", "https://vidfast.in")

    override suspend fun extract(link: String): Video {
        try {
            return extractCloudnestra(link)
        } catch (e: Exception) {
            val sniffed = webSniff?.invoke(link).orEmpty()
                .firstOrNull { (u, _) -> dev.nova.tv.finder.website.SniffMediaFilter.isCandidateStream(u) }
            if (sniffed != null) {
                val origin = FmhySniffHosts.originOf(link)
                return Video(
                    source = sniffed.first,
                    headers = mapOf(
                        "Referer" to "${sniffed.second.ifBlank { origin }.trimEnd('/')}/",
                        "Origin" to sniffed.second.ifBlank { origin }.trimEnd('/'),
                        "User-Agent" to dev.nova.tv.data.remote.SF_BROWSER_UA
                    )
                )
            }
            throw e
        }
    }

    private suspend fun extractCloudnestra(link: String): Video {
        val page = http.get(link)
        val rcpUrl = Regex("""(?i)(?:src|href)=["'](?:(?:https?:)?//)?(cloudnestra\.com/rcp/[^"'?#]+)["']""")
            .find(page)?.groupValues?.get(1)
            ?.let { "https://$it" }
            ?: Regex("""data-hash=["']([^"']+)["']""").find(page)?.groupValues?.get(1)
                ?.let { "https://cloudnestra.com/rcp/$it" }
            ?: throw Exception("VidFast: no cloudnestra rcp link on landing page")
        val rcpPage = http.get(rcpUrl, mapOf("Referer" to link))
        val prorcp = Regex("""src:\s*["'](/prorcp/[^"']+)["']""")
            .find(rcpPage)?.groupValues?.get(1)
            ?: throw Exception("VidFast: no /prorcp/ script on rcp page")
        val script = http.get("https://cloudnestra.com$prorcp", mapOf("Referer" to rcpUrl))
        val plain = Regex("""file:\s*"(https://[^"]+)\"""").find(script)?.groupValues?.get(1)
        val stream = if (!plain.isNullOrBlank()) {
            plain
        } else {
            val playerId = Regex("""file:\s*([A-Za-z0-9]*?)\s*,""")
                .find(script)?.groupValues?.get(1).orEmpty()
            if (playerId.isBlank()) throw Exception("VidFast: no playerjs id in prorcp script")
            val encrypted = Regex("""<div id="$playerId" style="display:none;">\s*(.*?)\s*</div>""")
                .find(script)?.groupValues?.get(1) ?: throw Exception("VidFast: no encrypted blob div")
            PlayerjsDecrypt.decrypt(playerId, encrypted)
                ?: throw Exception("VidFast: playerjs decrypt failed")
        }
        val cleaned = stream.split(" or ").firstOrNull()
            ?.replace("{v1}", "cloudnestra.com")
            ?.replace("{v2}", "cloudnestra.com")
            ?.replace("{v3}", "cloudnestra.com")
            ?.replace("{v4}", "cloudnestra.com")
            ?.trim()?.takeIf { it.startsWith("http") }
            ?: throw Exception("VidFast: no usable stream in prorcp script")
        return Video(source = cleaned, headers = mapOf("Referer" to rcpUrl))
    }
}
