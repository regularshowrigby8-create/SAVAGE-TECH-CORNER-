package dev.nova.tv.finder.engines

import dev.nova.tv.data.model.Stream
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.WebsiteRules
import java.net.URI

/**
 * Engine 7 — Source Access Classifier Engine
 *
 * Different streaming sources do NOT share one access mechanism. Treating a
 * signed JSON API, an HTML player shell, an `rcp -> prorcp` iframe chain, an
 * encrypted `.vfm` manifest, and a JS-rendered SPA anime site identically is a
 * major reason providers fail or time out.
 *
 * This engine inspects every provider id / URL / stream and assigns a concrete
 * [AccessProfile] so [AccessTransactionEngine] and [SourceEngineOrchestrator]
 * run the right transaction protocol, headers, timeouts, and validation rules.
 */
enum class AccessProtocol {
    DIRECT_MEDIA,
    JSON_API,
    ENCRYPTED_JSON_API,
    RCP_IFRAME_CHAIN,
    HTML_PLAYER_SHELL,
    OBFUSCATED_CONTAINER,
    SPA_WEBVIEW_EMBED,
    ANIME_CATALOG_SITE,
    GENERIC_SEARCH_SITE,
    JS_PLUGIN_MANIFEST
}

data class AccessProfile(
    val protocol: AccessProtocol,
    val family: String,
    val isTier1Fast: Boolean,
    val requiresBrowserHeaders: Boolean,
    val supportsRangeProbe: Boolean,
    val requiresWebViewSniff: Boolean,
    val itemTimeoutMs: Long,
    val defaultOrigin: String = "",
    val notes: String = ""
) {
    /** Builds the best initial HTTP headers for this access protocol. */
    fun preferredHeaders(
        targetUrl: String,
        existing: Map<String, String> = emptyMap(),
        refererFallback: String = ""
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        existing.forEach { (k, v) -> if (v.isNotBlank()) out[k] = v }

        val host = runCatching { URI(targetUrl).host?.lowercase().orEmpty() }.getOrDefault("")
        // Google download / video endpoints often reject mismatched Referer/Origin with HTTP 400.
        val isGoogleMedia = "googleusercontent.com" in host || "googlevideo.com" in host
        if (isGoogleMedia) {
            if (out.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                out["User-Agent"] = WebsiteRules.BROWSER_UA
            }
            out.keys.filter { it.equals("Referer", true) || it.equals("Origin", true) }.toList()
                .forEach { out.remove(it) }
            return out
        }

        if (out.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            out["User-Agent"] = WebsiteRules.BROWSER_UA
        }

        if (requiresBrowserHeaders) {
            val origin = defaultOrigin.ifBlank { originOf(refererFallback) }.ifBlank { originOf(targetUrl) }
            if (origin.isNotBlank()) {
                if (out.keys.none { it.equals("Origin", ignoreCase = true) }) {
                    out["Origin"] = origin
                }
                if (out.keys.none { it.equals("Referer", ignoreCase = true) }) {
                    out["Referer"] = refererFallback.ifBlank { "$origin/" }
                }
            }
        }
        return out
    }

    private fun originOf(url: String): String = runCatching {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@runCatching ""
        val u = URI(url)
        val h = u.host ?: return@runCatching ""
        val s = u.scheme ?: "https"
        "$s://$h"
    }.getOrDefault("")
}

object SourceAccessClassifierEngine {

    private val JSON_API_IDS = setOf(
        "vixsrc", "vidrock", "vidspark", "chq", "net27", "2embed-online",
        "vidzee", "vidzee-dcloud", "vidzee-tik", "vidzee-v6-en", "vidzee-v4-en"
    )

    private val ENCRYPTED_JSON_IDS = setOf(
        "vidlink", "anyembed"
    )

    private val RCP_CHAIN_IDS = setOf(
        "vidsrc", "vidsrc-net", "vidsrc-net-path", "vidsrc-pm", "vidsrc-sh",
        "vidsrc-cc", "vidsrc-rip", "vidsrc-me", "vidsrc-su", "vidsrc-to", "vsembed"
    )

    private val HTML_SHELL_IDS = setOf(
        "multiembed", "2embed", "superembed"
    )

    private val ANIME_SITE_MARKERS = listOf(
        "anisuge", "hianime", "aniwatch", "zoro.to", "gogoanime",
        "9anime", "miruro", "kaido.to", "anix.to", "animekai", "animetaku"
    )

    private val OBFUSCATED_EXTS = listOf(".vfm", ".efm", ".xmpd")

    fun isObfuscatedContainerUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val path = url.lowercase().substringBefore('?').substringBefore('#')
        return OBFUSCATED_EXTS.any { path.endsWith(it) } || "/_protection/" in path
    }

    fun isGoogleHostedMedia(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val low = url.lowercase()
        return "googleusercontent.com" in low || "googlevideo.com" in low
    }

    fun classifyProvider(provider: NativeProvider): AccessProfile =
        classify(providerId = provider.id, url = provider.homeUrl, homeUrl = provider.homeUrl)

    fun classifyStream(stream: Stream, providerId: String? = null): AccessProfile {
        val url = stream.url.orEmpty()
        val pid = providerId?.lowercase()?.trim()
            ?: stream.behaviorHints?.bingeGroup
                ?.substringAfter("website:native:", "")
                ?.substringBefore(":")
                ?.lowercase()
                ?.trim()
                .orEmpty()
        return classify(providerId = pid, url = url, homeUrl = stream.requestHeaders["Referer"].orEmpty())
    }

    fun classify(providerId: String = "", url: String = "", homeUrl: String = ""): AccessProfile {
        val pid = providerId.lowercase().trim()
        val lowUrl = url.lowercase().trim()
        val path = lowUrl.substringBefore('?').substringBefore('#')
        val family = pid.substringBefore('-').substringBefore('.').ifBlank { hostFamily(lowUrl) }

        if (isObfuscatedContainerUrl(lowUrl)) {
            return AccessProfile(
                protocol = AccessProtocol.OBFUSCATED_CONTAINER,
                family = family,
                isTier1Fast = false,
                requiresBrowserHeaders = true,
                supportsRangeProbe = false,
                requiresWebViewSniff = false,
                itemTimeoutMs = 5_000L,
                defaultOrigin = originOf(homeUrl.ifBlank { url }),
                notes = "Protected/obfuscated playlist container (.vfm) — reject raw ExoPlayer handoff"
            )
        }

        if (path.endsWith(".js") && ("plugin" in lowUrl || "provider" in lowUrl || "nuvio" in lowUrl || "manifest" in lowUrl)) {
            return AccessProfile(
                protocol = AccessProtocol.JS_PLUGIN_MANIFEST,
                family = family,
                isTier1Fast = false,
                requiresBrowserHeaders = false,
                supportsRangeProbe = false,
                requiresWebViewSniff = true,
                itemTimeoutMs = 25_000L,
                notes = "Nuvio/Cloudstream JS provider executed via WebView runtime"
            )
        }

        if (lowUrl.startsWith("data:application/vnd.apple.mpegurl") ||
            path.endsWith(".m3u8") || path.endsWith(".mpd") ||
            path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".webm")
        ) {
            val isGoogle = isGoogleHostedMedia(lowUrl)
            return AccessProfile(
                protocol = AccessProtocol.DIRECT_MEDIA,
                family = family,
                isTier1Fast = true,
                requiresBrowserHeaders = !isGoogle,
                supportsRangeProbe = !isGoogle,
                requiresWebViewSniff = false,
                itemTimeoutMs = 8_000L,
                defaultOrigin = if (isGoogle) "" else originOf(homeUrl.ifBlank { url }),
                notes = if (isGoogle) "Google-hosted direct stream (bare UA, no Range/Referer)" else "Direct media stream"
            )
        }

        if (ANIME_SITE_MARKERS.any { it in lowUrl || it in pid || it in homeUrl.lowercase() }) {
            return AccessProfile(
                protocol = AccessProtocol.ANIME_CATALOG_SITE,
                family = "anime-site",
                isTier1Fast = false,
                requiresBrowserHeaders = true,
                supportsRangeProbe = true,
                requiresWebViewSniff = true,
                itemTimeoutMs = 22_000L,
                defaultOrigin = originOf(homeUrl.ifBlank { url }),
                notes = "Anime catalog site — disambiguate TV series vs OVA/movie & sniff watch-page iframe"
            )
        }

        if (pid in ENCRYPTED_JSON_IDS || "api.anyembed.xyz/api/proxy" in lowUrl || "hakunaymatata.com" in lowUrl) {
            return AccessProfile(
                protocol = AccessProtocol.ENCRYPTED_JSON_API,
                family = family,
                isTier1Fast = true,
                requiresBrowserHeaders = "hakunaymatata.com" !in lowUrl,
                supportsRangeProbe = true,
                requiresWebViewSniff = pid == "vidlink",
                itemTimeoutMs = 12_000L,
                defaultOrigin = originOf(homeUrl.ifBlank { url }),
                notes = "Token/header-sensitive API — auto-retries bare vs browser headers on 401/403"
            )
        }

        if (pid in JSON_API_IDS || pid.startsWith("vidzee")) {
            return AccessProfile(
                protocol = AccessProtocol.JSON_API,
                family = family,
                isTier1Fast = true,
                requiresBrowserHeaders = true,
                supportsRangeProbe = true,
                requiresWebViewSniff = false,
                itemTimeoutMs = 10_000L,
                defaultOrigin = originOf(homeUrl.ifBlank { url }),
                notes = "Fast direct JSON stream API"
            )
        }

        if (pid in RCP_CHAIN_IDS || "vidsrc." in lowUrl || "vsembed." in lowUrl) {
            return AccessProfile(
                protocol = AccessProtocol.RCP_IFRAME_CHAIN,
                family = "vidsrc",
                isTier1Fast = false,
                requiresBrowserHeaders = true,
                supportsRangeProbe = true,
                requiresWebViewSniff = true,
                itemTimeoutMs = 20_000L,
                defaultOrigin = originOf(homeUrl.ifBlank { url }),
                notes = "Multi-hop embed -> rcp -> prorcp chain with WebView sniff fallback"
            )
        }

        if (pid in HTML_SHELL_IDS || "streamingnow.mov" in lowUrl || "getsuperembed.link" in lowUrl) {
            return AccessProfile(
                protocol = AccessProtocol.HTML_PLAYER_SHELL,
                family = family,
                isTier1Fast = false,
                requiresBrowserHeaders = true,
                supportsRangeProbe = false,
                requiresWebViewSniff = true,
                itemTimeoutMs = 20_000L,
                defaultOrigin = originOf(homeUrl.ifBlank { url }),
                notes = "HTML player shell — route directly to iframe/WebView sniffer"
            )
        }

        if (pid.startsWith("site:")) {
            return AccessProfile(
                protocol = AccessProtocol.GENERIC_SEARCH_SITE,
                family = "site",
                isTier1Fast = false,
                requiresBrowserHeaders = true,
                supportsRangeProbe = true,
                requiresWebViewSniff = true,
                itemTimeoutMs = 20_000L,
                defaultOrigin = originOf(homeUrl.ifBlank { url }),
                notes = "User/built-in website search + watch-page extractor"
            )
        }

        return AccessProfile(
            protocol = AccessProtocol.SPA_WEBVIEW_EMBED,
            family = family,
            isTier1Fast = false,
            requiresBrowserHeaders = true,
            supportsRangeProbe = true,
            requiresWebViewSniff = true,
            itemTimeoutMs = 22_000L,
            defaultOrigin = originOf(homeUrl.ifBlank { url }),
            notes = "JS/SPA embed player — requires headless WebView media sniffing"
        )
    }

    /**
     * Adjusts candidate match score for anime/series sites so a TV series
     * (`S1E1`) never picks a movie/OVA slug like `the-frozen-bond` over the show.
     */
    fun animeTypeAdjustment(candidateUrl: String, isSeries: Boolean): Int {
        val low = candidateUrl.lowercase()
        val movieOvaMarkers = listOf(
            "movie", "ova", "special", "recap", "the-frozen-bond",
            "memory-snow", "the-final-chapters", "film", "gekijouban"
        )
        val hasMovieOva = movieOvaMarkers.any { it in low }
        return when {
            isSeries && hasMovieOva -> -35
            !isSeries && hasMovieOva -> +15
            else -> 0
        }
    }

    fun protocolSummary(providers: List<NativeProvider>): String {
        val grouped = providers.groupingBy { classifyProvider(it).protocol }.eachCount()
        return grouped.entries.sortedByDescending { it.value }
            .joinToString(", ") { "${it.key.name.lowercase()}=${it.value}" }
    }

    private fun hostFamily(url: String): String = runCatching {
        URI(url).host?.lowercase()?.removePrefix("www.")?.substringBefore('.').orEmpty()
    }.getOrDefault("generic").ifBlank { "generic" }

    private fun originOf(url: String): String = runCatching {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@runCatching ""
        val u = URI(url)
        val h = u.host ?: return@runCatching ""
        "${u.scheme ?: "https"}://$h"
    }.getOrDefault("")
}
