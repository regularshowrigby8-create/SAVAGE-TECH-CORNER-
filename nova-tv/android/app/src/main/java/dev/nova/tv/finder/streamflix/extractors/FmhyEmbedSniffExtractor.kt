package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.SniffMediaFilter
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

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
        "cinemaos.live",
        "cinemaos.tech",
        "rivestream.app",
        "flixer.gd",
        "flixer.su",
        "vidbox.wtf",
        "catflix.mov",
        "mapple.fun",
        "111movies.com",
        // 3.4.0-multisource additions (verified unclaimed English embed hosts).
        "bingebox.bz",
        "vidrock.ru",
        "vidjoy.pro",
        "vidify.top",
        "play.123embed.net",
        "123embed.net",
        "anyembed.xyz",
        "nontongo.win",
        "godriveplayer.com",
        // 3.12.0-dynamic-engine live-verified replacements (200 OK Movie+TV, zero CF).
        "111flix.net",
        "player.vidqueen.st",
        "vidfast.pro",
        "xprime.tv",
        "afterdusk.app",
        "embed.su",
        "vidsrc.me",
        "vidsrc.su",
        "vidsrc.to",
        "arrowtv.net",
        // 3.13.0-browser-verified: live Playwright Chromium winners + wlext/abyss chain.
        "abyssplayer.com",
        "short.icu",
        "wolftv.st",
        "reelix.ac",
        "snugtv.one",
        "pressplayz.top",
        // 3.25.0: Compact 3-server shells & Dec 2026 verified mirrors (kept as backups).
        "1movies.stream",
        "123serieshd.org",
        "vidfast.vc",
        "vidcore.net",
        "vidcore.org",
        "vidsrcme.ru",
        "vidsrc.in",
        // 3.26.0: Live Playwright-discovered downstream embed targets.
        "0123movie.space",
        "kaembed.net",
        "ntwwju5fb.org",
        "stellarconductornexus.com",
        "vidcore.to",
        "vidnest.pro",
        // FMHY 2027-01-02 server update (fmhy/edit docs/video.md + FMHY wiki
        // Streaming.md / Stream-Site-Grading): starred English movie/TV hosts
        // and current 7Movies mirrors (7movies.ws is no longer listed upstream).
        "7movies.la",
        "7shows.st",
        "7movies.mn",
        "arrowtv.st",
        "cinezo.st",
        "flikhub.net",
        "movy.sc",
        "racz.to",
        "vumeto.live",
        "popcornmovies.st",
        "bingebox.st",
        "ghostflix.st",
        "redflix.ac",
        "shuttletv.pk",
        "way2movies.vip",
        "moana.st",
        "moanatv.live",
        "coreflix.tv",
        "rivestream.st",
        "rivestream.pro",
        "bingr.st",
        "4movie.sbs",
        "daoban.lol",
        "nexa.mov",
        "aether.cx",
        "vivarium.cx",
        "cno.to",
        "fli.cx",
        "moovie.fun",
        "nepu.io",
        "media.tung.download",
        "lemovie.site",
        "arc018.stream",
        "zetmoon.live",
        "histream.dpdns.org",
        "aurorascreen.mov",
        "netshows.xyz",
        // Live-probed by .github/workflows/fmhy-server-check.yml (run 53234811323):
        // starred FMHY English movie/TV hosts answering HTTP 200 with no bot wall.
        "1flow.st",
        "1waves.gd",
        "aether.bar",
        "aether.ist",
        "aurorascreen.org",
        "beta.cno.to",
        "bingebang.club",
        "bingr.ac",
        "daoban.live",
        "ee3.me",
        "fireflix4.pages.dev",
        "ghostflix.top",
        "grand.spacedom.vip",
        "imovies.st",
        "rar.to",
        "redflix.fans",
        "rips.cc",
        "spacedom.vip",
        "thugtv.cc",
        "watch.corsflix.dpdns.org"
    )

    /** Additional hosts whose primary HTTP extractors fall back to WebView sniff. */
    val FALLBACK_DOMAINS: List<String> = listOf(
        "vidspark.to",
        "vidsrc.net",
        "vidsrc.pm",
        "vidsrc.cc",
        "vidsrc.rip",
        "vidprime.top",
        "vidsrc.sh",
        "vsembed.ru",
        "vidnest.fun",
        "vidbox.ac",
        "pstream.org"
    )

    private val ALL_MATCH_DOMAINS: List<String> = DOMAINS + FALLBACK_DOMAINS

    /** Hosts dynamically registered from bundled/remote feeds (e.g. `nova_verified_100.json`). */
    private val dynamicHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun registerDynamicHost(urlOrHost: String) {
        val raw = urlOrHost.trim().lowercase()
        if (raw.isEmpty()) return
        val host = runCatching {
            val withScheme = if ("://" in raw) raw else "https://$raw"
            URI(withScheme).host?.lowercase()?.removePrefix("www.")?.trimEnd('.').orEmpty()
        }.getOrDefault("")
        if (host.isNotEmpty() && '.' in host) {
            dynamicHosts.add(host)
        }
    }

    fun supportsDynamicHost(host: String): Boolean {
        val h = host.lowercase().removePrefix("www.").trimEnd('.')
        if (h.isBlank()) return false
        return h in dynamicHosts || dynamicHosts.any { matchesDomain(h, it) }
    }

    fun dynamicHostCount(): Int = dynamicHosts.size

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
    webSniff: (suspend (String) -> List<Pair<String, String>>)? = null,
    private val webSniffRich: (suspend (String) -> List<dev.nova.tv.finder.website.ResolvedMedia>)? = null
) : Extractor(http, webSniff) {

    override val name = "FMHY Embed"
    override val mainUrl = "https://www.vidking.net"
    override val aliasUrls: List<String> = FmhySniffHosts.DOMAINS
        .filter { it != "vidking.net" }
        .map { "https://$it" }

    /**
     * Returns ALL valid sniffed candidates ranked by stream quality (master
     * `.m3u8` first, then `.m3u8`, `.mpd`, API playlists) so callers keep
     * backup streams instead of discarding everything after the first hit.
     */
    suspend fun extractAll(link: String): List<Video> {
        if (webSniffRich != null) {
            val richList = sniffGate.withPermit { webSniffRich.invoke(link) }
                .filter { m -> SniffMediaFilter.isCandidateStream(m.url) }
            if (richList.isEmpty()) return emptyList()
            return richList.map { rich ->
                val fallbackOrigin = rich.referer.ifBlank { FmhySniffHosts.originOf(link) }.trimEnd('/')
                val finalHeaders = LinkedHashMap<String, String>().apply {
                    putAll(rich.headers)
                    if (keys.none { it.equals("Referer", true) }) put("Referer", "$fallbackOrigin/")
                    if (keys.none { it.equals("User-Agent", true) }) put("User-Agent", dev.nova.tv.data.remote.SF_BROWSER_UA)
                }
                Video(
                    source = rich.url,
                    headers = finalHeaders,
                    subtitles = rich.subtitles.mapIndexed { idx, s ->
                        Video.Subtitle(
                            label = s.label.ifBlank { s.lang }.ifBlank { "Subtitle ${idx + 1}" },
                            file = s.url
                        )
                    }
                )
            }
        }
        val sniff = webSniff ?: return emptyList()
        return sniffGate.withPermit { sniff.invoke(link) }
            .filter { (u, _) -> SniffMediaFilter.isCandidateStream(u) }
            .map { (u, ref) ->
                val origin = ref.ifBlank { FmhySniffHosts.originOf(link) }
                Video(
                    source = u,
                    headers = mapOf(
                        "Referer" to "${origin.trimEnd('/')}/",
                        "Origin" to origin.trimEnd('/'),
                        "User-Agent" to dev.nova.tv.data.remote.SF_BROWSER_UA
                    )
                )
            }
    }

    override suspend fun extract(link: String): Video {
        val all = extractAll(link)
        return all.firstOrNull()
            ?: throw Exception("FMHY Embed: sniff found no stream for ${FmhySniffHosts.originOf(link)}")
    }

    companion object {
        const val MAX_CONCURRENT_WEBVIEWS = 4
        private val sniffGate = Semaphore(MAX_CONCURRENT_WEBVIEWS)
    }
}
