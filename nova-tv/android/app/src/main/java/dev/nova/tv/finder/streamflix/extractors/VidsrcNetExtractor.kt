package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.jsoup.Jsoup
import java.net.URI

/**
 * Port of Streamflix `VidsrcNetExtractor` (§58): embed page ->
 * iframe#player_iframe (rcp) -> /prorcp/ script -> Playerjs blob
 * (decrypted by Nova's literal [PlayerjsDecrypt] port) or plain
 * `file:` -> stream; `default_subtitles` parsed into [Video.Subtitle]s.
 * Adaptations: Retrofit -> [HttpClient.doc]; Html.fromHtml -> Jsoup text
 * unescape; android.net.Uri -> [URI]; provider language -> "" (EN).
 */
class VidsrcNetExtractor(
    http: HttpClient,
    webSniff: (suspend (String) -> List<Pair<String, String>>)? = null
) : Extractor(http, webSniff) {

    override val name = "Vidsrc.net"
    override val mainUrl = "https://vidsrc-embed.ru"
    override val aliasUrls = listOf(
        "https://vsembed.ru",
        "https://vidsrc.net",
        "https://vidsrc.me",
        "https://vidsrcme.ru",
        "https://vidsrc.in",
        "https://vidsrc.io",
        "https://vidsrc.pm",
        "https://vidsrc.win",
        "https://vidsrc.rip",
        "https://vidsrc.nl",
        "https://vidsrc.bz",
        "https://vidsrc.work",
        "https://vidsrc.su",
        "https://vidsrc.mov",
        "https://vidsrc.sh",
        "https://vidsrc.cc",
        "https://vid-src.top"
    )

    fun server(videoType: Video.Type): Video.Server {
        return Video.Server(
            id = name,
            name = name,
            src = when (videoType) {
                is Video.Type.Episode -> "$mainUrl/embed/tv?tmdb=${videoType.tvShow.id}&season=${videoType.season.number}&episode=${videoType.number}"
                is Video.Type.Movie -> "$mainUrl/embed/movie?tmdb=${videoType.id}"
            },
        )
    }

    override suspend fun extract(link: String): Video {
        try {
            return extractRcp(link)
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

    private suspend fun extractRcp(link: String): Video {
        val landing = http.doc(link)
        val landingHtml = landing.toString()
        val iframedoc = landing.selectFirst("iframe#player_iframe")?.attr("src")
            ?.takeIf { it.isNotBlank() }
            ?.let { if (it.startsWith("//")) "https:$it" else it }
            ?: Regex("""(?i)(?:src|href)=["']((?:https?:)?//[^"']*?/rcp/[^"'?#]+)["']""")
                .find(landingHtml)?.groupValues?.get(1)
                ?.let { if (it.startsWith("//")) "https:$it" else it }
            ?: landing.selectFirst("[data-hash]")?.attr("data-hash")
                ?.takeIf { it.isNotBlank() }
                ?.let { "https://cloudnestra.com/rcp/$it" }
            ?: throw Exception("Can't retrieve rcp")

        val doc = http.doc(iframedoc, mapOf("Referer" to link))
        val prorcp = Regex("""src:\s*['"](/prorcp/[^'"]+)['"]""")
            .find(doc.toString())?.groupValues?.get(1)
            ?.let { iframedoc.substringBefore("/rcp") + it }
            ?: throw Exception("Can't retrieve prorcp")

        val script = http.doc(
            prorcp,
            mapOf("Referer" to iframedoc)
        ).toString()

        val playerId = Regex("Playerjs.*file: ([a-zA-Z0-9]*?) ,")
            .find(script)?.groupValues?.get(1)
            ?: ""

        val decryptedData =
            if (playerId.isNotBlank()) {
                val encryptedSource =
                    Regex("""<div id="$playerId" style="display:none;">\s*(.*?)\s*</div>""")
                        .find(script)?.groupValues?.get(1)
                        ?: throw Exception("Can't retrieve encrypted source")

                PlayerjsDecrypt.decrypt(playerId, encryptedSource)
                    ?: throw Exception("Encryption type not implemented yet: $playerId")
            } else {
                Regex("""Playerjs.*file: "([^"]*?)" ,""")
                    .find(script)?.groupValues?.get(1)
            }

        if (decryptedData.isNullOrBlank())
            throw Exception("Can't retrieve file")

        val streamUrl = decryptedData.split(" or ")
            .firstOrNull()
            ?.replace(Regex("\\{[a-z]\\d+\\}"), "quibblezoomfable.com")
            ?: throw Exception("No stream found after decryption")

        /* Now try to extract subtitles */
        val regex = Regex(
            """default_subtitles\s*=\s*["']([^"']+)["']""",
            RegexOption.DOT_MATCHES_ALL
        )

        val subtitlesRaw = regex.find(script)?.groupValues?.get(1) ?: ""
        val subtitles = if (subtitlesRaw.isNotBlank()) {
            val base = URI(iframedoc)
            val baseUrl = "${base.scheme}://${base.host}"

            /* Subtitles are selected based on the provider's language, except when the language is English */
            val preferredSubtitle = ""

            var alreadySet = false
            subtitlesRaw.split(",")
                .mapNotNull { item ->
                    val language = item.substringAfter("[")
                        .substringBefore("]")
                    val url = item.substringAfter("]")
                    if (!url.startsWith("/")) return@mapNotNull null
                    Video.Subtitle(
                        label = Jsoup.parseBodyFragment(language).text(),
                        file = "${baseUrl}/${url}",
                        default = if (alreadySet == false && preferredSubtitle.isNotEmpty() && language.contains(
                                preferredSubtitle, ignoreCase = true
                            )
                        ) {
                            alreadySet = true
                            true
                        } else false
                    )
                }
        } else emptyList()
        return Video(
            source = streamUrl,
            subtitles = subtitles,
            headers = mapOf(
                "Referer" to iframedoc
            ),
        )
    }
}
