package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import java.net.URI
import java.net.URLEncoder

/**
 * Header-aware Customer → Seller request policy (3.27.0):
 * combines the `yt-dlp` per-track header contract with `@movie-web/providers`'
 * pluggable fetcher fallback:
 *  - exact trailing-slash `Referer` and scheme+host `Origin`
 *  - appropriate `Accept` / `Accept-Language` (+ `X-Requested-With` for AJAX)
 *  - automatic bare-header retry on HTTP `401` / `403` (for CDNs rejecting extra headers)
 *  - MIME-type media extension sniffing (`urlhandle_detect_ext` fallback)
 *  - single helper for metadata-aware provider URL resolution (`imdbId` + `tmdbId` + `title` + `year`)
 */
object HeaderPolicy {

    /** Returns `scheme://authority` without trailing slash, or `""` on invalid URL. */
    fun originOf(url: String): String = runCatching {
        val u = URI(url.trim())
        val scheme = u.scheme?.lowercase() ?: return@runCatching ""
        val authority = u.rawAuthority ?: return@runCatching ""
        if (scheme != "http" && scheme != "https") "" else "$scheme://$authority"
    }.getOrDefault("")

    /** Returns `scheme://authority/` with exact trailing slash (matches browser `Referer`). */
    fun originRefererOf(url: String): String {
        val origin = originOf(url)
        return if (origin.isEmpty()) url.trim() else "$origin/"
    }

    /** URL-encodes a search term cleanly for query parameters. */
    fun encodeQuery(value: String): String =
        runCatching { URLEncoder.encode(value.trim(), "UTF-8") }.getOrDefault(value.trim())

    /**
     * Builds browser-like request headers for HTML navigation or AJAX/JSON probes.
     * Explicit entries in [extra] win over defaults.
     */
    fun buildBrowserHeaders(
        targetUrl: String,
        referer: String = originRefererOf(targetUrl),
        ajax: Boolean = false,
        userAgent: String = WebsiteRules.BROWSER_UA,
        extra: Map<String, String> = emptyMap()
    ): Map<String, String> = buildMap {
        put("User-Agent", userAgent)
        val cleanRef = referer.trim()
        if (cleanRef.isNotEmpty()) {
            put("Referer", cleanRef)
            val refOrigin = originOf(cleanRef)
            if (refOrigin.isNotEmpty()) {
                put("Origin", refOrigin)
            }
        }
        put(
            "Accept",
            if (ajax) "application/json, text/javascript, */*; q=0.01"
            else "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"
        )
        put("Accept-Language", "en-US,en;q=0.9")
        if (ajax) {
            put("X-Requested-With", "XMLHttpRequest")
        }
        for ((k, v) in extra) {
            if (k.isNotBlank() && v.isNotBlank()) put(k, v)
        }
    }

    /**
     * Resolves the best URL for [provider] using full metadata when supported
     * (`movieMetaUrl`/`tvMetaUrl`), seamlessly falling back to `movieUrl`/`tvUrl`.
     */
    fun resolveProviderUrl(
        provider: NativeProvider,
        tmdbId: Long,
        title: String = "",
        year: String = "",
        imdbId: String = "",
        isSeries: Boolean = false,
        season: Int = 1,
        episode: Int = 1
    ): String {
        val cleanYear = year.trim().take(4)
        val cleanTitle = title.trim()
        val cleanImdb = imdbId.trim()
        return if (isSeries) {
            val s = season.coerceAtLeast(1)
            val e = episode.coerceAtLeast(1)
            provider.tvMetaUrl?.invoke(tmdbId, s, e, cleanTitle, cleanYear, cleanImdb)
                ?.takeIf { it.isNotBlank() }
                ?: provider.tvUrl(tmdbId, s, e)
        } else {
            provider.movieMetaUrl?.invoke(tmdbId, cleanTitle, cleanYear, cleanImdb)
                ?.takeIf { it.isNotBlank() }
                ?: provider.movieUrl(tmdbId)
        }
    }

    /**
     * HTTP GET using [headers] first, automatically retrying with bare headers
     * (`User-Agent` only, then completely empty headers) if the server returns
     * `401` or `403` (fixes strict CDNs & anti-hotlink edge rules).
     */
    suspend fun getWithBareHeaderFallback(
        http: HttpClient,
        url: String,
        headers: Map<String, String>,
        attempts: Int = 2,
        limitBytes: Long = 1_500_000L
    ): String {
        try {
            return http.get(url, headers = headers, attempts = attempts, limitBytes = limitBytes)
        } catch (err: HttpClient.HttpFailure) {
            if (err.status != 401 && err.status != 403) throw err
            // Backup 1: minimal User-Agent only (no Referer/Origin/X-Requested-With).
            val uaOnly = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.let { mapOf(it.key to it.value) }
                .orEmpty()
            if (uaOnly.isNotEmpty() && uaOnly.size < headers.size) {
                try {
                    return http.get(url, headers = uaOnly, attempts = 1, limitBytes = limitBytes)
                } catch (err2: HttpClient.HttpFailure) {
                    if (err2.status != 401 && err2.status != 403) throw err2
                }
            }
            // Backup 2: completely bare request (mirrors hakunaymatata.com fix).
            return http.get(url, headers = emptyMap(), attempts = 1, limitBytes = limitBytes)
        }
    }

    /**
     * `yt-dlp`-style `urlhandle_detect_ext` fallback: returns a canonical stream
     * hint (`hls`, `dash`, `mp4`, `mkv`, `webm`, or `""`) from MIME type and URL.
     */
    fun sniffMediaExtFromMime(contentType: String?, url: String = ""): String {
        val ct = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        when {
            ct == "application/vnd.apple.mpegurl" || ct == "application/x-mpegurl" || ct == "audio/mpegurl" -> return "m3u8"
            ct == "application/dash+xml" -> return "mpd"
            ct == "video/mp4" -> return "mp4"
            ct == "video/webm" -> return "webm"
            ct == "video/x-matroska" -> return "mkv"
            ct == "video/mp2t" -> return "ts"
            ct == "text/vtt" -> return "vtt"
            ct == "application/x-subrip" -> return "srt"
        }
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".m3u8") -> "m3u8"
            path.endsWith(".mpd") -> "mpd"
            path.endsWith(".mp4") -> "mp4"
            path.endsWith(".webm") -> "webm"
            path.endsWith(".mkv") -> "mkv"
            path.endsWith(".ts") -> "ts"
            path.endsWith(".vtt") -> "vtt"
            path.endsWith(".srt") -> "srt"
            else -> ""
        }
    }

    /** Returns canonical MIME hint suitable for ExoPlayer or diagnostics. */
    fun canonicalMimeHint(url: String, contentType: String? = null): String {
        return when (sniffMediaExtFromMime(contentType, url)) {
            "m3u8" -> "application/x-mpegURL"
            "mpd" -> "application/dash+xml"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            else -> contentType?.substringBefore(';')?.trim().orEmpty()
        }
    }
}
