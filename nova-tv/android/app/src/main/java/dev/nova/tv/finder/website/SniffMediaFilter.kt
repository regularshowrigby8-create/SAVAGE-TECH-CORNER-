package dev.nova.tv.finder.website

import java.net.URI

/**
 * Pure filtering rules for WebView media sniffing ([EmbedWebProtocols]).
 * Kept free of Android imports so JVM unit tests verify ad/popup rejection
 * directly.
 *
 * Background: `iframe.pstream.org` and similar embed pages inject third-party
 * video ads (for example 10-second `1.4 MB` webcam-ad `.mp4` clips served from
 * ad/cam CDNs such as `gallery.vcmdiawe.com/lpp/...`). Accepting the first raw
 * `.mp4` request hijacked playback with the ad clip.
 */
object SniffMediaFilter {

    private val BLOCKED_HOSTS = setOf(
        "vcmdiawe.com",
        "chaturbate.com",
        "stripchat.com",
        "bongacams.com",
        "camsoda.com",
        "myfreecams.com",
        "livejasmin.com",
        "cam4.com",
        "flirt4free.com",
        "xlovecam.com",
        "jerkmate.com",
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "googletagmanager.com",
        "google-analytics.com",
        "adservice.google.com",
        "exoclick.com",
        "realsrv.com",
        "trafficjunky.com",
        "trafficjunky.net",
        "popads.net",
        "popcash.net",
        "adsterra.com",
        "juicyads.com",
        "propellerads.com",
        "hilltopads.net",
        "clickadu.com",
        "adnxs.com",
        "tsyndicate.com",
        "pemsrv.com",
        "magsrv.com",
        "a-ads.com",
        "outbrain.com",
        "taboola.com",
        "monetag.com",
        "richads.com",
        "adspyglass.com",
        "wpushsdk.com",
        "onclckmn.com",
        "whoursie.com",
        "acscdn.com"
    )

    private val BLOCKED_PATH_TOKENS = listOf(
        "/lpp/",
        "/ads/",
        "/ad/",
        "/vast",
        "/vpaid",
        "/preroll",
        "/midroll",
        "/popunder",
        "/pop-under",
        "/webcam",
        "/camshow",
        "/livecam",
        "/clickserve",
        "/syndication",
        "/banner",
        "/analytics",
        "/telemetry",
        "/pixel"
    )

    private val STATIC_EXTENSIONS = listOf(
        ".js", ".css", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg",
        ".woff", ".woff2", ".ico", ".html", ".htm", ".json", ".vtt", ".srt",
        ".ts", ".m4s"
    )

    private val NOISE_TOKENS = listOf(
        "preview", "thumb", "sprite", "favicon",
        "bumper", "teaser", "trailer", "promo",
        "intro", "ad-break", "adbreak"
    )

    private val API_PLAYLIST_TOKENS = listOf(
        "/file2/", "/api/b/", "/playlist", "/master", "/hls/", "/manifest"
    )

    private fun hostOf(url: String): String =
        runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")

    private fun hostMatches(host: String, domain: String): Boolean =
        host == domain || host.endsWith(".$domain")

    /** True for known adult-cam, popunder, ad-network, or tracker URLs. */
    fun isBlockedAdOrTracker(url: String): Boolean {
        if (url.isBlank()) return false
        val low = url.lowercase()
        val host = hostOf(url)
        if (host.isNotEmpty() && BLOCKED_HOSTS.any { hostMatches(host, it) }) {
            return true
        }
        val pathAndQuery = low.substringAfter("://", low).substringAfter('/', "")
        val check = "/$pathAndQuery"
        return BLOCKED_PATH_TOKENS.any { it in check }
    }

    /**
     * True when [url] is a plausible adaptive stream manifest for a real
     * movie/episode. Deliberately rejects raw `.mp4` files (the primary vector
     * for injected pre-roll/popunder webcam ads) and any blocked/noise URL.
     */
    fun isCandidateStream(url: String): Boolean {
        val low = url.trim().lowercase()
        if (!low.startsWith("https://") && !low.startsWith("http://")) return false
        if (isBlockedAdOrTracker(url)) return false
        val path = low.substringBefore('?').substringBefore('#')
        if (STATIC_EXTENSIONS.any { path.endsWith(it) }) return false
        if (NOISE_TOKENS.any { it in low }) return false
        val isAdaptiveManifest = ".m3u8" in low || ".mpd" in low
        val isApiPlaylist = API_PLAYLIST_TOKENS.any { it in path }
        return isAdaptiveManifest || isApiPlaylist
    }

    /**
     * Verified first-party mirror redirects discovered on device traces:
     * `vidsrc.pm` redirects to `vidprime.top` and `vidbox.wtf` redirects to
     * `vidbox.ac`. Popup/ad hosts remain blocked.
     */
    private val MIRROR_REDIRECTS: Map<String, Set<String>> = mapOf(
        "vidsrc.pm" to setOf("vidprime.top"),
        "vidbox.wtf" to setOf("vidbox.ac")
    )

    /**
     * Keeps WebView navigation on the same site (or its subdomains / verified
     * first-party mirror) so popup scripts cannot redirect the hidden sniffer
     * onto an ad landing page.
     */
    fun isAllowedNavigation(allowedOriginUrl: String, targetUrl: String): Boolean {
        if (isBlockedAdOrTracker(targetUrl)) return false
        val allowedHost = hostOf(allowedOriginUrl)
        val targetHost = hostOf(targetUrl)
        if (allowedHost.isEmpty() || targetHost.isEmpty()) return false
        val allowedBase = baseDomain(allowedHost)
        val targetBase = baseDomain(targetHost)
        if (allowedBase == targetBase) return true
        return MIRROR_REDIRECTS[allowedBase]?.contains(targetBase) == true
    }

    private fun baseDomain(host: String): String {
        val parts = host.split('.').filter { it.isNotBlank() }
        return if (parts.size >= 2) parts.takeLast(2).joinToString(".") else host
    }
}
