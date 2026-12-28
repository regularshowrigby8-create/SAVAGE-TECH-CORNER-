package dev.nova.tv.finder.engines

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.WebsiteRules
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URL
import java.util.Locale

/**
 * Engine 9 — Universal Website Engine.
 *
 * Designed from live GitHub Actions lab probing of 180 FMHY streaming sites
 * (plus user-reported `wlext.is` and `anisuge.tv`).
 *
 * Classifies any user-added website across 6 stages and produces both:
 *  - reusable search/routing hints for SourceEngine, and
 *  - a transparent, human-readable [WebsiteTestReport] explaining PASS / PARTIAL / FAIL,
 *    exact stuck stage, detected platform, matched Nova extractor(s), and why a site's
 *    servers did (or did not) enter the pool.
 */
object UniversalWebsiteEngine {

    enum class Platform {
        WORDPRESS,
        STREAM_WP_THEME,
        NEXTJS_SPA,
        VITE_REACT_SPA,
        SVELTEKIT_SPA,
        NUXT_SPA,
        TMDB_API_FRONTEND,
        EMBED_FRONTEND,
        ANIME_CMS,
        STATIC_HTML,
        UNKNOWN
    }

    enum class Verdict {
        PASS,
        PARTIAL,
        FAIL
    }

    data class StageLog(
        val stage: String,
        val ok: Boolean,
        val detail: String
    )

    data class WebsiteTestReport(
        val url: String,
        val host: String,
        val verdict: Verdict,
        val platform: Platform,
        val httpStatus: Int,
        val latencyMs: Long,
        val botWall: String,
        val vipWall: Boolean,
        val winningSearchTemplate: String,
        val matchedWatchPage: String,
        val directMediaCount: Int,
        val iframeHosts: List<String>,
        val matchedExtractors: List<String>,
        val serverSwitchLinks: List<String>,
        val stuckStage: String,
        val summary: String,
        val whyNotInPool: String,
        val stages: List<StageLog>,
        val testedAtMs: Long = System.currentTimeMillis()
    )

    private val CF_MARKERS = listOf(
        "just a moment...",
        "cf-browser-verification",
        "challenges.cloudflare.com",
        "attention required! | cloudflare",
        "cf-chl-bypass",
        "ddos-guard",
        "turnstile",
        "checking your browser",
        "enable javascript and cookies to continue"
    )

    private val VIP_MARKERS = listOf(
        "become a vip",
        "become vip member",
        "sign up to vip",
        "subscription required",
        "paywall",
        "members only"
    )

    /** Matches host/URL substrings to Nova's 97 bundled `finder/streamflix/extractors/` files. */
    private val KNOWN_HOSTER_EXTRACTORS: List<Pair<String, String>> = listOf(
        "filemoon" to "FilemoonExtractor",
        "byse" to "FilemoonExtractor",
        "streamwish" to "StreamWishExtractor",
        "swhls" to "StreamWishExtractor",
        "wishembed" to "StreamWishExtractor",
        "wishfast" to "StreamWishExtractor",
        "vidhide" to "VidHideExtractor",
        "streamhide" to "VidHideExtractor",
        "filelions" to "VidHideExtractor",
        "dood" to "DoodLaExtractor",
        "playmogo" to "DoodLaExtractor",
        "my3cloud" to "DoodLaExtractor",
        "d000d" to "DoodLaExtractor",
        "ds2play" to "DoodLaExtractor",
        "streamtape" to "StreamtapeExtractor",
        "strtape" to "StreamtapeExtractor",
        "mixdrop" to "MixDropExtractor",
        "ok.ru" to "OkruExtractor",
        "odnoklassniki" to "OkruExtractor",
        "voe.sx" to "VoeExtractor",
        "vidara" to "VidaraExtractor",
        "uqload" to "UqloadExtractor",
        "luluvdo" to "LuluVdoExtractor",
        "lulustream" to "LuluVdoExtractor",
        "vidoza" to "VidozaExtractor",
        "bigwarp" to "BigWarpExtractor",
        "vidmoly" to "VidMoLyExtractor",
        "kaembed" to "FmhyEmbedSniffExtractor",
        "ntwwju5fb" to "FmhyEmbedSniffExtractor",
        "0123movie" to "FmhyEmbedSniffExtractor",
        "stellarconductornexus" to "VidsrcNetExtractor",
        "videasy" to "VideasyExtractor",
        "vidcore" to "FmhyEmbedSniffExtractor",
        "supervideo" to "SupervideoExtractor",
        "dropload" to "DroploadExtractor",
        "streamruby" to "StreamrubyExtractor",
        "streamhub" to "StreamhubExtractor",
        "goodstream" to "GoodstreamExtractor",
        "hxfile" to "HxfileExtractor",
        "rabbitstream" to "RabbitstreamExtractor",
        "megacloud" to "RabbitstreamExtractor",
        "vidsrc" to "VidsrcNetExtractor",
        "vsembed" to "VidsrcNetExtractor",
        "vidlink" to "VidLinkExtractor",
        "vidrock" to "VidrockExtractor",
        "vidzee" to "VidzeeExtractor",
        "vixsrc" to "VixSrcExtractor",
        "vixcloud" to "VixcloudExtractor",
        "vidnest" to "VidnestExtractor",
        "multiembed" to "MultiEmbedExtractor",
        "superembed" to "MultiEmbedExtractor",
        "streamingnow.mov" to "MultiEmbedExtractor",
        "2embed" to "TwoEmbedExtractor",
        "pstream" to "PStreamExtractor",
        "vidfast" to "VidFastExtractor",
        "vidguard" to "VidGuardExtractor",
        "listeamed" to "VidGuardExtractor",
        "dailymotion" to "DailymotionExtractor",
        "mail.ru" to "MailRuExtractor",
        "sibnet" to "VideoSibNet",
        "veev" to "VeevExtractor",
        "vtube" to "VtubeExtractor",
        "yourupload" to "YourUploadExtractor",
        "chillx" to "ChillxExtractor",
        "closeload" to "CloseloadExtractor",
        "dropload" to "DroploadExtractor"
    )

    private val TITLE_RE = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val MEDIA_RE = Regex("""https?://[^\s"'<>\\]+\.(?:m3u8|mpd|mp4|webm|mkv)(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
    private val IFRAME_RE = Regex("""<iframe\b[^>]*(?:src|data-src|data-lazy-src)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val DATA_EMBED_RE = Regex("""\bdata-(?:embed|src|url|video|link|player|server|iframe)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val PACKER_RE = Regex("""eval\(function\(p,a,c,k,e,[dr]\)""", RegexOption.IGNORE_CASE)

    fun hostOf(url: String): String =
        runCatching { URL(url).host.lowercase(Locale.ROOT).removePrefix("www.") }.getOrDefault("")

    fun originOf(url: String): String = runCatching {
        val u = URL(url)
        "${u.protocol}://${u.authority}"
    }.getOrDefault("")

    fun detectBotWall(html: String): String {
        val low = html.lowercase(Locale.ROOT)
        if (CF_MARKERS.none { it in low }) return ""
        return when {
            "ddos-guard" in low -> "DDOS_GUARD"
            "turnstile" in low -> "CF_TURNSTILE"
            else -> "CLOUDFLARE_CHALLENGE"
        }
    }

    fun detectVipWall(html: String): Boolean {
        val low = html.lowercase(Locale.ROOT)
        return VIP_MARKERS.any { it in low }
    }

    fun classifyPlatform(html: String, url: String): Platform {
        val low = html.lowercase(Locale.ROOT)
        val host = hostOf(url)
        return when {
            "dooplay" in low || "dt_ajax_updater" in low || "psyplay" in low || "toroplay" in low -> Platform.STREAM_WP_THEME
            "wp-content/" in low || "wp-json" in low || "wordpress" in low -> Platform.WORDPRESS
            "__next_data__" in low || "/_next/static/" in low -> Platform.NEXTJS_SPA
            "__nuxt__" in low || "/_nuxt/" in low -> Platform.NUXT_SPA
            "__sveltekit" in low || "/_app/immutable/" in low -> Platform.SVELTEKIT_SPA
            listOf("vidsrc", "vidlink", "vidnest", "vixsrc", "embed.su", "autoembed", "multiembed").any { it in low } -> Platform.EMBED_FRONTEND
            listOf("hianime", "aniwatch", "anisuge", "gogoanime", "9anime", "miruro", "kaido", "animekai").any { it in host } -> Platform.ANIME_CMS
            "api/" in low && "tmdb" in low -> Platform.TMDB_API_FRONTEND
            (low.contains("id=\"root\"") || low.contains("id=\"app\"")) && html.length < 30_000 &&
                (low.contains("type=\"module\"") || low.contains("assets/index-")) -> Platform.VITE_REACT_SPA
            html.isNotBlank() -> Platform.STATIC_HTML
            else -> Platform.UNKNOWN
        }
    }

    fun matchExtractorName(embedUrl: String): String? {
        val low = embedUrl.lowercase(Locale.ROOT)
        return KNOWN_HOSTER_EXTRACTORS.firstOrNull { (key, _) -> key in low }?.second
    }

    fun isSpaPlatform(platform: Platform): Boolean = when (platform) {
        Platform.NEXTJS_SPA,
        Platform.VITE_REACT_SPA,
        Platform.SVELTEKIT_SPA,
        Platform.NUXT_SPA,
        Platform.TMDB_API_FRONTEND,
        Platform.EMBED_FRONTEND -> true
        else -> false
    }

    /**
     * Runs a bounded 6-stage live test of [site] using [http] and returns a
     * complete diagnostic report showing PASS / PARTIAL / FAIL and why.
     */
    suspend fun testWebsite(
        site: SavedWebsite,
        http: HttpClient,
        sampleQuery: String = "Inception",
        sampleTmdbMovieId: Long = 27205L
    ): WebsiteTestReport {
        val stages = mutableListOf<StageLog>()
        val target = site.url.trim()
        val host = hostOf(target).ifBlank { target }
        val ua = mapOf(
            "User-Agent" to WebsiteRules.BROWSER_UA,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9"
        )
        val t0 = System.currentTimeMillis()

        val homeHtml = withTimeoutOrNull(12_000L) {
            runCatching { http.get(target, headers = ua, attempts = 1) }.getOrNull()
        }
        val latency = (System.currentTimeMillis() - t0).coerceAtLeast(1L)

        if (homeHtml.isNullOrBlank()) {
            stages += StageLog("1. Reach", false, "No response / blocked / DNS or timeout in ${latency}ms")
            return WebsiteTestReport(
                url = target,
                host = host,
                verdict = Verdict.FAIL,
                platform = Platform.UNKNOWN,
                httpStatus = 0,
                latencyMs = latency,
                botWall = "",
                vipWall = false,
                winningSearchTemplate = "",
                matchedWatchPage = "",
                directMediaCount = 0,
                iframeHosts = emptyList(),
                matchedExtractors = emptyList(),
                serverSwitchLinks = emptyList(),
                stuckStage = "STAGE_1_REACH",
                summary = "Unreachable (DNS / timeout / HTTP 4xx-5xx)",
                whyNotInPool = "Nova could not load the homepage over HTTPS. Check the domain or try a mirror.",
                stages = stages
            )
        }
        stages += StageLog("1. Reach", true, "Loaded ${homeHtml.length} chars in ${latency}ms")

        val botWall = detectBotWall(homeHtml)
        val parked = dev.nova.tv.finder.website.SniffMediaFilter.isParkedOrForSaleHtml(homeHtml)
        val vipHome = detectVipWall(homeHtml)
        val platform = classifyPlatform(homeHtml, target)
        stages += StageLog(
            "2. Classify",
            botWall.isEmpty() && !parked,
            buildString {
                append(platform.name)
                if (parked) append(" · parked/for-sale domain")
                if (botWall.isNotEmpty()) append(" · bot-wall=$botWall")
                if (vipHome) append(" · VIP markers")
            }
        )

        if (parked) {
            return WebsiteTestReport(
                url = target,
                host = host,
                verdict = Verdict.FAIL,
                platform = platform,
                httpStatus = 200,
                latencyMs = latency,
                botWall = "",
                vipWall = false,
                winningSearchTemplate = "",
                matchedWatchPage = "",
                directMediaCount = 0,
                iframeHosts = emptyList(),
                matchedExtractors = emptyList(),
                serverSwitchLinks = emptyList(),
                stuckStage = "STAGE_1_PARKED",
                summary = "Parked / domain-for-sale page",
                whyNotInPool = "Homepage returned HTTP 200 but contains domain-for-sale / parking markers (no streaming site hosted here).",
                stages = stages
            )
        }

        if (botWall.isNotEmpty()) {
            return WebsiteTestReport(
                url = target,
                host = host,
                verdict = Verdict.FAIL,
                platform = platform,
                httpStatus = 200,
                latencyMs = latency,
                botWall = botWall,
                vipWall = vipHome,
                winningSearchTemplate = "",
                matchedWatchPage = "",
                directMediaCount = 0,
                iframeHosts = emptyList(),
                matchedExtractors = emptyList(),
                serverSwitchLinks = emptyList(),
                stuckStage = "STAGE_1_BOT_WALL",
                summary = "Blocked by $botWall",
                whyNotInPool = "Site returned a $botWall challenge page instead of content. Headless HTTP cannot bypass it — use a mirror or open it in a browser session.",
                stages = stages
            )
        }

        // Stage 3: SPA TMDB route probe OR HTML search discovery (with homepage-echo detection!)
        val origin = originOf(target)
        var winningTpl = ""
        var watchUrl = ""
        var watchHtml = ""
        var sawEcho = false

        if (isSpaPlatform(platform) && origin.isNotBlank()) {
            val tmdbRoutes = listOf(
                "$origin/watch/movie/$sampleTmdbMovieId",
                "$origin/movie/$sampleTmdbMovieId",
                "$origin/embed/movie/$sampleTmdbMovieId"
            )
            for (route in tmdbRoutes) {
                val rHtml = withTimeoutOrNull(8_000L) {
                    runCatching { http.get(route, headers = ua + ("Referer" to "$origin/"), attempts = 1) }.getOrNull()
                }
                if (!rHtml.isNullOrBlank() && rHtml.length > 500) {
                    val title = TITLE_RE.find(rHtml)?.groupValues?.getOrNull(1).orEmpty().lowercase(Locale.ROOT)
                    val isRealRoute = !WebsiteRules.isFakeHomepageEcho(homeHtml, rHtml) &&
                        kotlin.math.abs(rHtml.length - homeHtml.length) > 300
                    if (isRealRoute && !title.contains("404") && !title.contains("not found")) {
                        watchUrl = route
                        watchHtml = rHtml
                        winningTpl = route.replace(sampleTmdbMovieId.toString(), "{tmdb}")
                        break
                    }
                }
            }
            if (watchUrl.isNotBlank()) {
                stages += StageLog("3. Route Probe", true, "SPA accepts direct TMDB route: $winningTpl")
            } else {
                stages += StageLog("3. Route Probe", false, "$platform requires client-side JS / WebView search")
                return WebsiteTestReport(
                    url = target,
                    host = host,
                    verdict = Verdict.PARTIAL,
                    platform = platform,
                    httpStatus = 200,
                    latencyMs = latency,
                    botWall = "",
                    vipWall = vipHome,
                    winningSearchTemplate = "",
                    matchedWatchPage = "",
                    directMediaCount = 0,
                    iframeHosts = emptyList(),
                    matchedExtractors = emptyList(),
                    serverSwitchLinks = emptyList(),
                    stuckStage = "STAGE_2_JS_RENDER",
                    summary = "$platform needs WebView JS rendering",
                    whyNotInPool = "Site is a JS single-page app with no static HTML search results or open TMDB route. It can only be probed when opened with WebView sniffing.",
                    stages = stages
                )
            }
        } else {
            val discovered = runCatching { WebsiteRules.searchTemplatesFromHtml(homeHtml, target) }.getOrDefault(emptyList())
            val orderedTemplates = (
                if (platform == Platform.WORDPRESS || platform == Platform.STREAM_WP_THEME) {
                    listOf("$origin/?s={q}") + discovered + WebsiteRules.commonSearchTemplates(target)
                } else {
                    discovered + site.templates + WebsiteRules.commonSearchTemplates(target)
                }
            ).filter { it.isNotBlank() }.distinct().take(8)

            val query = WebsiteRules.Query(titles = listOf(sampleQuery))
            for (tpl in orderedTemplates) {
                val searchUrl = runCatching { WebsiteRules.buildSearchUrl(tpl, sampleQuery) }.getOrNull() ?: continue
                val sHtml = withTimeoutOrNull(8_000L) {
                    runCatching { http.get(searchUrl, headers = ua + ("Referer" to "$origin/"), attempts = 1) }.getOrNull()
                } ?: continue
                if (WebsiteRules.isFakeHomepageEcho(homeHtml, sHtml)) {
                    sawEcho = true
                    continue
                }
                val cands = runCatching { WebsiteRules.parseResultLinks(sHtml, searchUrl) }.getOrDefault(emptyList())
                val best = cands
                    .map { it to runCatching { WebsiteRules.titleScore(it, query) }.getOrDefault(0) }
                    .filter { it.second >= 50 }
                    .maxByOrNull { it.second }
                if (best != null) {
                    winningTpl = tpl
                    watchUrl = best.first.url
                    break
                }
            }
            if (winningTpl.isBlank()) {
                val msg = if (sawEcho) {
                    "Search URLs returned identical homepage (fake HTTP 200 echo)"
                } else {
                    "Tried ${orderedTemplates.size} search templates; no matching links found"
                }
                stages += StageLog("3. Search", false, msg)
                return WebsiteTestReport(
                    url = target,
                    host = host,
                    verdict = Verdict.FAIL,
                    platform = platform,
                    httpStatus = 200,
                    latencyMs = latency,
                    botWall = "",
                    vipWall = vipHome,
                    winningSearchTemplate = "",
                    matchedWatchPage = "",
                    directMediaCount = 0,
                    iframeHosts = emptyList(),
                    matchedExtractors = emptyList(),
                    serverSwitchLinks = emptyList(),
                    stuckStage = "STAGE_3_SEARCH",
                    summary = if (sawEcho) "Search returned fake-200 homepage echo" else "No working search template found",
                    whyNotInPool = if (sawEcho) {
                        "Every GET search endpoint echoed the homepage HTML. This site likely uses POST search or client-side JS search."
                    } else {
                        "Could not find a working HTML search endpoint matching '$sampleQuery'. Add a custom watch link or try a different site."
                    },
                    stages = stages
                )
            }
            stages += StageLog("3. Search", true, "Matched via ${winningTpl.removePrefix(origin)} -> $watchUrl")
        }

        // Stage 4: Fetch watch page (if not already fetched by SPA TMDB probe)
        if (watchHtml.isBlank() && watchUrl.isNotBlank()) {
            watchHtml = withTimeoutOrNull(10_000L) {
                runCatching { http.get(watchUrl, headers = ua + ("Referer" to "$origin/"), attempts = 1) }.getOrNull()
            }.orEmpty()
        }
        if (watchHtml.isBlank()) {
            stages += StageLog("4. Watch Page", false, "Watch page failed to load: $watchUrl")
            return WebsiteTestReport(
                url = target,
                host = host,
                verdict = Verdict.FAIL,
                platform = platform,
                httpStatus = 200,
                latencyMs = latency,
                botWall = "",
                vipWall = vipHome,
                winningSearchTemplate = winningTpl,
                matchedWatchPage = watchUrl,
                directMediaCount = 0,
                iframeHosts = emptyList(),
                matchedExtractors = emptyList(),
                serverSwitchLinks = emptyList(),
                stuckStage = "STAGE_4_WATCH_PAGE",
                summary = "Search worked, but watch page failed to load",
                whyNotInPool = "Found the title page ($watchUrl) but fetching it timed out or returned blocked.",
                stages = stages
            )
        }

        val vipPage = vipHome || detectVipWall(watchHtml)
        val switchLinks = WebsiteRules.parseServerSwitchLinks(watchHtml, watchUrl)
        stages += StageLog(
            "4. Watch Page",
            true,
            buildString {
                append("Loaded ${watchHtml.length} chars")
                if (switchLinks.isNotEmpty()) append(" · ${switchLinks.size} server/ep switchers")
                if (vipPage) append(" · VIP/paywall detected")
            }
        )

        // Stage 5: Inspect direct media, packed JS, iframes, and match Nova's 97 extractors
        val normalized = watchHtml.replace("\\/", "/")
        val directMedia = MEDIA_RE.findAll(normalized).map { it.value }.distinct().toList()
        val hasPacker = PACKER_RE.containsMatchIn(watchHtml)
        val embeds = (IFRAME_RE.findAll(watchHtml).map { it.groupValues[1] } +
            DATA_EMBED_RE.findAll(watchHtml).map { it.groupValues[1] })
            .map { it.trim().let { u -> if (u.startsWith("//")) "https:$u" else u } }
            .filter { it.startsWith("http") }
            .filterNot { u ->
                val low = u.lowercase(Locale.ROOT)
                listOf("facebook", "twitter", "recaptcha", "disqus", "googletagmanager", "doubleclick").any { it in low }
            }
            .distinct()
            .toList()
        val iframeHosts = embeds.map(::hostOf).filter { it.isNotBlank() }.distinct().take(8)
        val extractors = embeds.mapNotNull(::matchExtractorName).distinct()

        val stage5Ok = directMedia.isNotEmpty() || extractors.isNotEmpty()
        stages += StageLog(
            "5. Extract",
            stage5Ok,
            buildString {
                append("direct=${directMedia.size}")
                append(" · iframes=${iframeHosts.size}")
                if (iframeHosts.isNotEmpty()) append(" (${iframeHosts.take(3).joinToString(", ")})")
                if (extractors.isNotEmpty()) append(" · extractors=[${extractors.joinToString(", ")}]")
                if (hasPacker) append(" · packedJS")
            }
        )

        val (verdict, stuck, summary, why) = when {
            directMedia.isNotEmpty() -> Quad(
                Verdict.PASS,
                "NONE",
                "Working — direct playable media found (${directMedia.size})",
                ""
            )
            extractors.isNotEmpty() -> Quad(
                Verdict.PASS,
                "NONE",
                "Working — matched Nova extractor(s): ${extractors.joinToString(", ")}",
                ""
            )
            hasPacker -> Quad(
                Verdict.PARTIAL,
                "STAGE_5_UNPACK",
                "Packed JS player detected — needs PackerUnpacker / WebView",
                "Page uses packed JavaScript (p,a,c,k,e,d) instead of a plain stream link."
            )
            switchLinks.isNotEmpty() -> Quad(
                Verdict.PARTIAL,
                "STAGE_4_SWITCH_SERVER",
                "Server dropdown switcher found (${switchLinks.size}) — ${if (vipPage) "VIP/partial" else "needs hop"}",
                if (vipPage) {
                    "Site gates most episodes behind VIP and serves embeds via switcher/shortener (${iframeHosts.joinToString(", ").ifBlank { "JS player" }})."
                } else {
                    "Site switches players via ?server= / dropdown links (${iframeHosts.joinToString(", ").ifBlank { "JS player" }})."
                }
            )
            iframeHosts.isNotEmpty() -> Quad(
                Verdict.PARTIAL,
                "STAGE_5_IFRAME_SNIFF",
                "Embed iframe(s) found (${iframeHosts.take(2).joinToString(", ")}) — needs WebView sniff",
                "Found player iframe(s) on ${iframeHosts.joinToString(", ")}, which are not mapped to a direct HTTP extractor yet."
            )
            vipPage -> Quad(
                Verdict.FAIL,
                "STAGE_4_PAYWALL",
                "VIP / paywall gated",
                "Site requires a paid account/VIP membership to unlock streams."
            )
            else -> Quad(
                Verdict.PARTIAL,
                "STAGE_5_JS_HYDRATE",
                "Watch page loaded, player rendered by JS (needs WebView)",
                "No static stream or iframe in HTML — the video player is likely injected dynamically by JavaScript."
            )
        }

        stages += StageLog("6. Verdict", verdict == Verdict.PASS, summary)
        return WebsiteTestReport(
            url = target,
            host = host,
            verdict = verdict,
            platform = platform,
            httpStatus = 200,
            latencyMs = latency,
            botWall = "",
            vipWall = vipPage,
            winningSearchTemplate = winningTpl,
            matchedWatchPage = watchUrl,
            directMediaCount = directMedia.size,
            iframeHosts = iframeHosts,
            matchedExtractors = extractors,
            serverSwitchLinks = switchLinks.take(6),
            stuckStage = stuck,
            summary = summary,
            whyNotInPool = why,
            stages = stages
        )
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
}
