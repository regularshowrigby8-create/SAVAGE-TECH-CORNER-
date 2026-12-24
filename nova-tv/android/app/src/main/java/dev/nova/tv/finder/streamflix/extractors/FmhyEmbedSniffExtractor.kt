package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.SniffMediaFilter
import java.net.URI

/**
 * Shared registry of FMHY / community-verified English TMDB embed hosts whose
 * players hydrate adaptive HLS/DASH streams in JS (extracted through Nova's
 * hardened [dev.nova.tv.finder.website.EmbedWebProtocols] WebView sniffer).
 *
 * Kept pure (no Android imports) so JVM unit tests verify 100% coverage
 * between `NativeServers.ALL`, `ExtractorRegistry`, and `EmbedWebProtocols`.
 */
object FmhySniffHosts {

    val DOMAINS: List<String> = listOf(
        "vidking.net",
        "vidcore.org",
        "vidapi.xyz",
        "vidbinge.com",
        "vidspark.to",
        "moviesapi.to",
        "autoembed.cc",
        "embed.su",
        "cinemaos.live",
        "cinemaos.tech",
        "rivestream.app",
        "flixer.gd",
        "flixer.su",
        "hexa.su",
        "vidbox.wtf",
        "catflix.mov",
        "mapple.fun",
        "cineby.app",
        "111movies.com",
        "embdmstrplayer.com",
        "vidpro.top"
    )

    /** Additional hosts whose primary HTTP extractors fall back to WebView sniff. */
    val FALLBACK_DOMAINS: List<String> = listOf(
        "vidsrc.net",
        "vidsrc.me",
        "vidsrcme.ru",
        "vidsrc.in",
        "vidsrc.io",
        "vidsrc.pm",
        "vsembed.ru",
        "vidsrc-embed.ru",
        "vidsrc.win",
        "vidsrc.rip",
        "vidsrc.nl",
        "vidsrc.bz",
        "vidsrc.work",
        "vidsrc.su",
        "vidsrc.mov",
        "vidsrc.sh",
        "vidsrc.cc",
        "vid-src.top",
        "vidfast.pro",
        "vidfast.vc",
        "vidfast.in",
        "vidnest.io",
        "vidnest.fun",
        "smashystream.com",
        "smashystream.xyz",
        "pstream.org",
        "movie-src.xyz"
    )

    private val ALL_MATCH_DOMAINS: List<String> = DOMAINS + FALLBACK_DOMAINS

    fun matchesDomain(host: String, domain: String): Boolean {
        val h = host.lowercase().removePrefix("www.")
        val d = domain.lowercase().removePrefix("www.")
        return h == d || h.endsWith(".$d")
    }

    fun supportsHost(host: String): Boolean {
        if (host.isBlank()) return false
        return ALL_MATCH_DOMAINS.any { matchesDomain(host, it) }
    }

    fun originOf(url: String): String = runCatching {
        val u = URI(url)
        if (u.scheme != null && u.host != null) "${u.scheme}://${u.host}" else url
    }.getOrDefault(url)
}

/**
 * Generic WebView-sniff extractor for FMHY / community English TMDB embed
 * players. Uses the hardened [SniffMediaFilter] so raw `.mp4` popup/webcam
 * ads can never hijack playback.
 */
class FmhyEmbedSniffExtractor(
    http: HttpClient,
    webSniff: (suspend (String) -> List<Pair<String, String>>)? = null
) : Extractor(http, webSniff) {

    override val name = "FMHY Embed"
    override val mainUrl = "https://www.vidking.net"
    override val aliasUrls: List<String> = FmhySniffHosts.DOMAINS
        .filter { it != "vidking.net" }
        .map { "https://$it" } +
        listOf(
            "https://player.autoembed.cc",
            "https://player.vidpro.top"
        )

    override suspend fun extract(link: String): Video {
        val sniff = webSniff ?: throw Exception("FMHY Embed: no WebView sniff available")
        val media = sniff.invoke(link).firstOrNull { (u, _) ->
            SniffMediaFilter.isCandidateStream(u)
        } ?: throw Exception("FMHY Embed: sniff found no stream for ${FmhySniffHosts.originOf(link)}")
        val origin = media.second.ifBlank { FmhySniffHosts.originOf(link) }
        return Video(
            source = media.first,
            headers = mapOf(
                "Referer" to "${origin.trimEnd('/')}/",
                "Origin" to origin.trimEnd('/'),
                "User-Agent" to dev.nova.tv.data.remote.SF_BROWSER_UA
            )
        )
    }
}
