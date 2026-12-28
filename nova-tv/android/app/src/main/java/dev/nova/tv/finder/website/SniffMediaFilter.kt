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
     * Verified first-party mirror redirects discovered on device traces &
     * Playwright HTML/XHR audits:
     * `vidsrc.pm` -> `vidprime.top`, `vidbox.wtf` -> `vidbox.ac`, plus the
     * Dec 2026 live aggregator hops (`1movies.stream`, `123serieshd.org`,
     * `0123movie.space`, `vidsrc.to`, `vidsrc.sh`, `vidcore.net`, `vidcore.org`).
     * Popup/ad hosts remain blocked.
     */
    private val MIRROR_REDIRECTS: Map<String, Set<String>> = mapOf(
        "vidsrc.pm" to setOf("vidprime.top"),
        "vidbox.wtf" to setOf("vidbox.ac"),
        "1movies.stream" to setOf("ntwwju5fb.org", "kaembed.net", "videasy.net", "qqqcdn.cloud"),
        "123serieshd.org" to setOf("0123movie.space", "ntwwju5fb.org", "vidsrc.sh", "stellarconductornexus.com", "vidfast.pro", "qqqcdn.cloud"),
        "0123movie.space" to setOf("ntwwju5fb.org", "qqqcdn.cloud"),
        "vidsrc.to" to setOf("vidsrc.sh", "stellarconductornexus.com"),
        "vidsrc.sh" to setOf("stellarconductornexus.com"),
        "vidcore.net" to setOf("vidcore.to"),
        "vidcore.org" to setOf("vidnest.pro")
    )

    private val PARKED_FOR_SALE_MARKERS = listOf(
        "this domain is for sale",
        "domain is for sale",
        "buy this domain",
        "this domain is parked",
        "sedoparking",
        "parkingcrew",
        "bodis.com",
        "hugedomains",
        "afternic",
        "dan.com/buy"
    )

    private val SUBTITLE_PARAM_NAMES = setOf("sub.info", "subget", "subtitles", "subtitle", "captions", "sub")

    private val MIN_PROGRESSIVE_VIDEO_BYTES = 5L * 1024L * 1024L

    /**
     * Keeps top-level WebView navigation on the same site (or its subdomains /
     * verified first-party mirrors) so popup scripts cannot redirect onto an ad
     * landing page.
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

    /**
     * Backup cross-origin embed-hop guard for generic page hydration & nested
     * iframe chasing (3.26.0). Unlike [isAllowedNavigation], this allows
     * legitimate HTTPS third-party player iframes/redirects up to [maxHops]
     * while strictly rejecting ad/tracker hosts, non-HTTP(S) schemes, and
     * local/private hostnames.
     */
    fun isAllowedEmbedHop(targetUrl: String, hopDepth: Int = 0, maxHops: Int = 4): Boolean {
        if (hopDepth > maxHops) return false
        val raw = targetUrl.trim()
        val low = raw.lowercase()
        if (!low.startsWith("https://")) return false
        if (isBlockedAdOrTracker(raw)) return false
        val host = hostOf(raw)
        if (host.isEmpty() || '.' !in host) return false
        if (host == "localhost" || host.endsWith(".local") || host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.")) {
            return false
        }
        return true
    }

    /**
     * Backup MIME-type stream check for extension-less HLS/DASH manifests
     * (many players serve `application/vnd.apple.mpegurl` or `application/dash+xml`
     * from opaque URLs with no `.m3u8`/`.mpd` extension).
     */
    fun isCandidateStreamByMime(url: String, contentType: String?): Boolean {
        val raw = url.trim()
        val low = raw.lowercase()
        if (!low.startsWith("https://") && !low.startsWith("http://")) return false
        if (isBlockedAdOrTracker(raw)) return false
        val ct = contentType?.lowercase().orEmpty()
        return "mpegurl" in ct || "dash+xml" in ct
    }

    /**
     * Backup progressive video check (used only when no adaptive `.m3u8`/`.mpd`
     * candidate exists): accepts direct `video/mp4` or `video/webm` responses
     * only when non-ad, non-noise, and large enough (>= 5 MB) to skip pre-roll clips.
     */
    fun isNonAdProgressiveVideo(url: String, contentType: String?, contentLengthBytes: Long): Boolean {
        val raw = url.trim()
        val low = raw.lowercase()
        if (!low.startsWith("https://") && !low.startsWith("http://")) return false
        if (isBlockedAdOrTracker(raw)) return false
        if (NOISE_TOKENS.any { it in low }) return false
        val ct = contentType?.lowercase().orEmpty()
        val path = low.substringBefore('?').substringBefore('#')
        val looksVideo = "video/mp4" in ct || "video/webm" in ct || path.endsWith(".mp4") || path.endsWith(".webm")
        return looksVideo && contentLengthBytes >= MIN_PROGRESSIVE_VIDEO_BYTES
    }

    /**
     * Detects HTTP 200 parked / domain-for-sale pages (e.g. `vidsrcme.ru`
     * returning `<h1>This domain is for sale</h1>`), reusing the same markers
     * as `PoolDeepProbeEngine` and `Verifier`.
     */
    fun isParkedOrForSaleHtml(html: String): Boolean {
        if (html.isBlank()) return false
        val sample = html.take(24_000).lowercase()
        return PARKED_FOR_SALE_MARKERS.any { it in sample }
    }

    /**
     * Extracts sidecar subtitle URLs passed via embed query parameters such as
     * `?sub.info=https://qqqcdn.cloud/...json` or `?subget=https%3A%2F%2F...json`
     * (used by both `1movies.stream` and `123serieshd.org`).
     */
    fun extractSubtitleSidecarUrls(url: String): List<String> {
        val query = runCatching { URI(url).rawQuery }.getOrNull().orEmpty()
        if (query.isBlank()) return emptyList()
        val out = LinkedHashSet<String>()
        for (pair in query.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val key = pair.substring(0, idx).lowercase()
            if (key !in SUBTITLE_PARAM_NAMES) continue
            val rawVal = runCatching { java.net.URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }
                .getOrDefault(pair.substring(idx + 1)).trim()
            if ((rawVal.startsWith("https://") || rawVal.startsWith("http://")) && !isBlockedAdOrTracker(rawVal)) {
                out.add(rawVal)
            }
        }
        return out.toList()
    }

    /**
     * Parses JSON subtitle sidecars returned by `qqqcdn.cloud` (`[{"file","label"}]`)
     * or `vidnest.pro` (`{"tracks":[{"src","label","language"}]}`).
     */
    fun parseSubtitleSidecarJson(jsonText: String): List<ResolvedSubtitle> {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) return emptyList()
        val out = LinkedHashMap<String, ResolvedSubtitle>()
        val objRe = Regex("""\{[^{}]{10,1200}\}""")
        val urlRe = Regex(""""(?:file|src|url)"\s*:\s*"([^"]+)"""")
        val labelRe = Regex(""""(?:label|languageName|name)"\s*:\s*"([^"]+)"""")
        val langRe = Regex(""""(?:lang|language|srclang)"\s*:\s*"([^"]+)"""")
        for (m in objRe.findAll(trimmed)) {
            val chunk = m.value.replace("\\/", "/")
            val u = urlRe.find(chunk)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (!u.startsWith("https://") && !u.startsWith("http://")) continue
            if (isBlockedAdOrTracker(u)) continue
            val lowPath = u.lowercase().substringBefore('?').substringBefore('#')
            if (!lowPath.endsWith(".vtt") && !lowPath.endsWith(".srt") && !lowPath.endsWith(".ass") && !lowPath.endsWith(".ttml") && "/get/" !in lowPath) {
                continue
            }
            val label = labelRe.find(chunk)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val lang = langRe.find(chunk)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            out.putIfAbsent(u, ResolvedSubtitle(url = u, label = label.ifBlank { lang }.ifBlank { "Subtitle ${out.size + 1}" }, lang = lang))
            if (out.size >= 30) break
        }
        return out.values.toList()
    }

    private val NON_EMBED_ASSET_EXTENSIONS = listOf(
        ".js", ".css", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg",
        ".woff", ".woff2", ".ico", ".json", ".vtt", ".srt", ".ass", ".ttml",
        ".ts", ".m4s"
    )

    /**
     * Extracts HTTP(S) embed/player URLs from deferred AJAX JSON payloads such as
     * `1movies.stream/ajax/ajax.php` (`[{"name":"...","link":"https://..."}]`)
     * or `vidsrc.sh/vs_src.php` (`{"src":"https://..."}`).
     * Deliberately permits `.html`/`.htm` embed pages (e.g. `kaembed.net/embed-*.html`,
     * `vidmoly.to/embed-*.html`).
     */
    fun extractJsonEmbedUrls(jsonText: String): List<String> {
        val text = jsonText.replace("\\/", "/")
        if (text.isBlank()) return emptyList()
        val re = Regex(""""(?:link|src|embed|embed_url|embedUrl|iframe|player|url)"\s*:\s*"(https?://[^"\\\s]+)"""", RegexOption.IGNORE_CASE)
        val out = LinkedHashSet<String>()
        for (m in re.findAll(text)) {
            val u = m.groupValues[1].trim()
            if (!isAllowedEmbedHop(u, hopDepth = 0)) continue
            val lowPath = u.lowercase().substringBefore('?').substringBefore('#')
            if (NON_EMBED_ASSET_EXTENSIONS.any { lowPath.endsWith(it) }) continue
            out.add(u)
            if (out.size >= 16) break
        }
        return out.toList()
    }

    /**
     * Extracts server-tab `(name, embedUrl)` pairs from AJAX HTML fragments such
     * as `123serieshd.org/ajax/ajax.php?vdkz=...`
     * (`<a data-srv="UpCloud" data-id="https://0123movie.space/...">`).
     * Deliberately permits `.html`/`.htm` embed pages (e.g. `kaembed.net/embed-*.html`).
     */
    fun extractHtmlServerLinks(html: String, baseUrl: String): List<Pair<String, String>> {
        if (html.isBlank()) return emptyList()
        val out = LinkedHashMap<String, Pair<String, String>>()
        val tagRe = Regex("""<(?:a|button|li|option|div)\b[^>]*>""", RegexOption.IGNORE_CASE)
        val urlAttrRe = Regex("""\b(?:data-id|data-link|data-embed|data-src|data-url|data-iframe|href|value)\s*=\s*["']((?:https?:|//)[^"']+)["']""", RegexOption.IGNORE_CASE)
        val srvAttrRe = Regex("""\b(?:data-srv|data-server|data-name|title)\s*=\s*["']([^"']{1,60})["']""", RegexOption.IGNORE_CASE)
        for (tm in tagRe.findAll(html)) {
            val tag = tm.value
            val srv = srvAttrRe.find(tag)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val rawUrl = urlAttrRe.find(tag)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (rawUrl.isEmpty()) continue
            val resolved = if (rawUrl.startsWith("//")) "https:$rawUrl" else rawUrl
            if (!isAllowedEmbedHop(resolved, hopDepth = 0)) continue
            val lowPath = resolved.lowercase().substringBefore('?').substringBefore('#')
            if (NON_EMBED_ASSET_EXTENSIONS.any { lowPath.endsWith(it) }) continue
            val baseHost = hostOf(baseUrl)
            val targetHost = hostOf(resolved)
            // Ignore plain same-site navigation links unless they explicitly carry a server attribute
            if (srv.isEmpty() && targetHost.isNotEmpty() && baseHost.isNotEmpty() && baseDomain(targetHost) == baseDomain(baseHost)) {
                if (!lowPath.contains("/embed") && !lowPath.contains("/player")) continue
            }
            out.putIfAbsent(resolved, (srv.ifBlank { targetHost }) to resolved)
            if (out.size >= 16) break
        }
        return out.values.toList()
    }

    private fun baseDomain(host: String): String {
        val parts = host.split('.').filter { it.isNotBlank() }
        return if (parts.size >= 2) parts.takeLast(2).joinToString(".") else host
    }
}
