package dev.nova.tv.finder.engines

import dev.nova.tv.data.repo.DiagTrace
import java.net.URI
import java.util.Locale

/**
 * Engine 11 — Universal Probing & Source Detection Engine.
 *
 * One protocol-aware detection engine shared by native servers, dynamic standby
 * candidates, and user-added websites. Recognises every real live response shape
 * verified by Nova's GitHub Actions server lab (36 servers × 4 titles) and
 * FMHY website lab (180 live sites):
 *
 *   - Direct `.m3u8` / `.mpd` / `.mp4` / `.webm` / `.mkv` streams
 *   - VixSrc tokenised embed JSON (`{"src":"/embed/...token=..."}`)
 *   - Multi-backend encrypted JSON (e.g. VidRock `Atlas/Nova/Astra/Orion/...`)
 *   - Multi-backend title-absent JSON (all lanes `{"url":""}`)
 *   - `rcp` / `prorcp` / `data-hash` iframe chains (VidSrc / VsEmbed)
 *   - Embed shortener hops (`short.icu` etc.) and iframe redirect shells
 *   - SPA JS shells (Next.js / Vite / SvelteKit / Nuxt)
 *   - Cloudflare / Turnstile / DDoS-Guard bot walls
 *   - Fake HTTP 200 homepage echoes
 *   - Dead DNS / TLS / Timeout / Connection reset / Origin 5xx / 403 / 404 / 429
 */
object UniversalProbingEngine {

    enum class ResponseShape {
        DIRECT_MEDIA_OK,
        VIXSRC_EMBED_TOKEN_JSON,
        MULTI_BACKEND_ENCRYPTED_JSON,
        MULTI_BACKEND_TITLE_ABSENT,
        JSON_DATA_OK,
        JSON_ERROR_OR_EMPTY,
        RCP_CHAIN_HTML,
        IFRAME_REDIRECT_SHELL,
        SPA_JS_SHELL,
        FAKE_200_HOMEPAGE_ECHO,
        PARKED_AD_REDIRECT,
        CF_TURNSTILE,
        CF_CHALLENGE,
        DDOS_GUARD,
        HTTP_403_BLOCKED,
        HTTP_404_TITLE_ABSENT,
        HTTP_429_RATELIMIT,
        ORIGIN_5XX,
        DNS_DEAD,
        TLS_ERROR,
        TIMEOUT,
        CONN_RESET,
        EMPTY_200,
        HTML_UNKNOWN
    }

    enum class RecommendedAction {
        EXTRACT_DIRECT,
        DECRYPT_JSON,
        FOLLOW_EMBED_TOKEN,
        FOLLOW_RCP,
        WEBVIEW_SNIFF,
        SKIP_TITLE_ABSENT,
        RETRY_LATER,
        QUARANTINE
    }

    data class ProbeVerdict(
        val target: String,
        val httpStatus: Int,
        val contentType: String,
        val bytes: Int,
        val latencyMs: Long,
        val shape: ResponseShape,
        val action: RecommendedAction,
        val isPlayableNow: Boolean,
        val needsWebView: Boolean,
        val isTitleAbsent: Boolean,
        val isHardDead: Boolean,
        val mediaUrls: List<String>,
        val iframeHosts: List<String>,
        val detectedJsonKeys: List<String>,
        val nonEmptyBackends: List<String>,
        val why: String
    ) {
        fun emitTrace(engine: String = "PROBE_DETAIL") {
            DiagTrace.logStage(
                engine = engine,
                target = DiagTrace.urlPreview(target),
                status = "${shape.name} (http=$httpStatus ${bytes}b ${latencyMs}ms)",
                why = why,
                action = action.name,
                extra = buildString {
                    if (contentType.isNotBlank()) append("ct=$contentType ")
                    if (mediaUrls.isNotEmpty()) append("media=${mediaUrls.size} ")
                    if (iframeHosts.isNotEmpty()) append("iframes=${iframeHosts.take(3).joinToString(",")} ")
                    if (nonEmptyBackends.isNotEmpty()) append("lanes=${nonEmptyBackends.joinToString(",")}")
                }.trim()
            )
        }
    }

    private val MEDIA_RE = Regex(
        """https?://[^\s"'<>\\]+\.(?:m3u8|mpd|mp4|webm|mkv)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE
    )
    private val IFRAME_RE = Regex(
        """<iframe\b[^>]*(?:src|data-src|data-lazy-src)\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val JSON_KEY_RE = Regex(""""([A-Za-z0-9_]{2,24})"\s*:\s*\{""")
    private val LANE_URL_RE = Regex(""""([A-Za-z0-9_]{2,24})"\s*:\s*\{\s*"url"\s*:\s*"([^"]*)"""")

    /** Classifies a raw HTTP response (or transport error) into a rich [ProbeVerdict]. */
    fun classifyResponse(
        targetUrl: String,
        httpStatus: Int,
        contentType: String = "",
        body: String = "",
        latencyMs: Long = 0L,
        errorMessage: String = "",
        homeHtmlForEchoCheck: String = ""
    ): ProbeVerdict {
        val lowErr = errorMessage.lowercase(Locale.ROOT)
        if (httpStatus == 0) {
            return when {
                listOf("unknownhost", "name or service not known", "nodename", "getaddrinfo", "name resolution")
                    .any { it in lowErr } -> verdict(
                    targetUrl, 0, contentType, 0, latencyMs,
                    ResponseShape.DNS_DEAD, RecommendedAction.QUARANTINE,
                    isHardDead = true,
                    why = "DNS lookup failed: ${errorMessage.take(100)}"
                )
                "timeout" in lowErr || "timed out" in lowErr -> verdict(
                    targetUrl, 0, contentType, 0, latencyMs,
                    ResponseShape.TIMEOUT, RecommendedAction.RETRY_LATER,
                    why = "Timed out after ${latencyMs}ms: ${errorMessage.take(80)}"
                )
                "ssl" in lowErr || "tls" in lowErr || "certificate" in lowErr -> verdict(
                    targetUrl, 0, contentType, 0, latencyMs,
                    ResponseShape.TLS_ERROR, RecommendedAction.QUARANTINE,
                    isHardDead = true,
                    why = "TLS/SSL handshake failed: ${errorMessage.take(90)}"
                )
                else -> verdict(
                    targetUrl, 0, contentType, 0, latencyMs,
                    ResponseShape.CONN_RESET, RecommendedAction.RETRY_LATER,
                    why = "Connection failed/reset: ${errorMessage.take(90)}"
                )
            }
        }

        val lowBody = body.lowercase(Locale.ROOT)
        // Parked / ad-monetised redirect & fake placeholder decoy domains caught by real-Chromium lab (xprime, embed.su, smashystream).
        if (listOf(
                "xml.dlserve.ai", "gatekeeperconsent.com", "cdn.delivrfy.cloud",
                "parkingcrew.net", "sedoparking.com", "raw.githubusercontent.com/fuocy/video"
            ).any { it in lowBody }
        ) {
            return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.PARKED_AD_REDIRECT, RecommendedAction.QUARANTINE,
                isHardDead = true,
                why = "Parked/ad-redirect domain detected instead of streaming player"
            )
        }
        if (homeHtmlForEchoCheck.isNotBlank() &&
            httpStatus == 200 &&
            dev.nova.tv.finder.website.WebsiteRules.isFakeHomepageEcho(homeHtmlForEchoCheck, body)
        ) {
            return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.FAKE_200_HOMEPAGE_ECHO, RecommendedAction.WEBVIEW_SNIFF,
                needsWebView = true,
                why = "Search endpoint echoed homepage HTML (${body.length}b)"
            )
        }

        when {
            "ddos-guard" in lowBody -> return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.DDOS_GUARD, RecommendedAction.QUARANTINE,
                needsWebView = true, isHardDead = true,
                why = "DDoS-Guard anti-bot page blocked headless HTTP"
            )
            "turnstile" in lowBody -> return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.CF_TURNSTILE, RecommendedAction.QUARANTINE,
                needsWebView = true, isHardDead = true,
                why = "Cloudflare Turnstile captcha challenge"
            )
            listOf("just a moment...", "cf-browser-verification", "challenges.cloudflare.com")
                .any { it in lowBody } -> return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.CF_CHALLENGE, RecommendedAction.QUARANTINE,
                needsWebView = true, isHardDead = true,
                why = "Cloudflare JS challenge page (${body.length}b)"
            )
        }

        when {
            httpStatus == 403 -> return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.HTTP_403_BLOCKED, RecommendedAction.QUARANTINE,
                isHardDead = true,
                why = "HTTP 403 forbidden / WAF block (${body.length}b)"
            )
            httpStatus == 404 -> return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.HTTP_404_TITLE_ABSENT, RecommendedAction.SKIP_TITLE_ABSENT,
                isTitleAbsent = true,
                why = "HTTP 404 — title or endpoint absent"
            )
            httpStatus == 429 -> return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.HTTP_429_RATELIMIT, RecommendedAction.RETRY_LATER,
                why = "HTTP 429 rate-limited by upstream host"
            )
            httpStatus >= 500 -> return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.ORIGIN_5XX, RecommendedAction.RETRY_LATER,
                why = "Upstream server error HTTP $httpStatus"
            )
        }

        val normalized = body.replace("\\/", "/")
        val media = MEDIA_RE.findAll(normalized).map { it.value }.distinct().take(6).toList()
        val iframeHosts = IFRAME_RE.findAll(body)
            .mapNotNull { m ->
                val raw = m.groupValues[1].trim().let { if (it.startsWith("//")) "https:$it" else it }
                if (raw.startsWith("http")) runCatching { URI(raw).host?.lowercase()?.removePrefix("www.") }.getOrNull() else null
            }
            .distinct()
            .take(6)
            .toList()

        if (media.isNotEmpty()) {
            return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.DIRECT_MEDIA_OK, RecommendedAction.EXTRACT_DIRECT,
                isPlayableNow = true, mediaUrls = media, iframeHosts = iframeHosts,
                why = "Found ${media.size} direct playable media URL(s) in response"
            )
        }

        val trimmed = body.trimStart()
        val looksJson = contentType.lowercase(Locale.ROOT).contains("json") ||
            trimmed.startsWith("{") || trimmed.startsWith("[")
        if (looksJson) {
            // Check unescaped `normalized` so JSON-escaped `\/embed\/` (live VixSrc) matches!
            val normTrimmed = normalized.trimStart()
            if (normTrimmed.contains("\"src\"") && normTrimmed.contains("/embed/")) {
                return verdict(
                    targetUrl, httpStatus, contentType, body.length, latencyMs,
                    ResponseShape.VIXSRC_EMBED_TOKEN_JSON, RecommendedAction.FOLLOW_EMBED_TOKEN,
                    detectedJsonKeys = listOf("src"),
                    why = "VixSrc-style tokenised /embed/ JSON returned"
                )
            }
            val laneMatches = LANE_URL_RE.findAll(body).toList()
            if (laneMatches.size >= 2) {
                val nonEmpty = laneMatches.filter { it.groupValues[2].isNotBlank() }.map { it.groupValues[1] }
                val allKeys = laneMatches.map { it.groupValues[1] }.distinct().take(10)
                return if (nonEmpty.isEmpty()) {
                    verdict(
                        targetUrl, httpStatus, contentType, body.length, latencyMs,
                        ResponseShape.MULTI_BACKEND_TITLE_ABSENT, RecommendedAction.SKIP_TITLE_ABSENT,
                        isTitleAbsent = true, detectedJsonKeys = allKeys,
                        why = "All ${laneMatches.size} backend lane(s) returned empty url='' (title absent)"
                    )
                } else {
                    verdict(
                        targetUrl, httpStatus, contentType, body.length, latencyMs,
                        ResponseShape.MULTI_BACKEND_ENCRYPTED_JSON, RecommendedAction.DECRYPT_JSON,
                        detectedJsonKeys = allKeys, nonEmptyBackends = nonEmpty,
                        why = "${nonEmpty.size}/${laneMatches.size} backend lane(s) returned payload URLs (${nonEmpty.joinToString(", ")})"
                    )
                }
            }
            val keys = JSON_KEY_RE.findAll(body).map { it.groupValues[1] }.distinct().take(8).toList()
            return if (body.trim() in setOf("{}", "[]", "null", "")) {
                verdict(
                    targetUrl, httpStatus, contentType, body.length, latencyMs,
                    ResponseShape.JSON_ERROR_OR_EMPTY, RecommendedAction.SKIP_TITLE_ABSENT,
                    isTitleAbsent = true,
                    why = "Empty JSON response"
                )
            } else {
                verdict(
                    targetUrl, httpStatus, contentType, body.length, latencyMs,
                    ResponseShape.JSON_DATA_OK, RecommendedAction.EXTRACT_DIRECT,
                    detectedJsonKeys = keys,
                    why = "Non-empty JSON response (${body.length}b)"
                )
            }
        }

        if ("/rcp/" in lowBody || "/prorcp/" in lowBody || "data-hash=" in lowBody) {
            return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.RCP_CHAIN_HTML, RecommendedAction.FOLLOW_RCP,
                needsWebView = true, iframeHosts = iframeHosts,
                why = "Detected rcp/prorcp iframe chain shell (${body.length}b)"
            )
        }

        if (iframeHosts.isNotEmpty()) {
            return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.IFRAME_REDIRECT_SHELL, RecommendedAction.WEBVIEW_SNIFF,
                needsWebView = true, iframeHosts = iframeHosts,
                why = "Page embeds player iframe(s): ${iframeHosts.joinToString(", ")}"
            )
        }

        if (listOf("__next_data__", "/_next/", "id=\"root\"", "id=\"app\"", "type=\"module\"")
                .any { it in lowBody }
        ) {
            return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.SPA_JS_SHELL, RecommendedAction.WEBVIEW_SNIFF,
                needsWebView = true,
                why = "JS SPA shell (${body.length}b) — requires WebView execution/sniff"
            )
        }

        if (body.trim().length < 40) {
            return verdict(
                targetUrl, httpStatus, contentType, body.length, latencyMs,
                ResponseShape.EMPTY_200, RecommendedAction.RETRY_LATER,
                why = "Suspicious empty HTTP $httpStatus (${body.trim().length}b)"
            )
        }

        return verdict(
            targetUrl, httpStatus, contentType, body.length, latencyMs,
            ResponseShape.HTML_UNKNOWN, RecommendedAction.WEBVIEW_SNIFF,
            needsWebView = true,
            why = "Unrecognised HTML shell (${body.length}b) — escalate to WebView"
        )
    }

    private fun verdict(
        target: String,
        status: Int,
        contentType: String,
        bytes: Int,
        latencyMs: Long,
        shape: ResponseShape,
        action: RecommendedAction,
        isPlayableNow: Boolean = false,
        needsWebView: Boolean = false,
        isTitleAbsent: Boolean = false,
        isHardDead: Boolean = false,
        mediaUrls: List<String> = emptyList(),
        iframeHosts: List<String> = emptyList(),
        detectedJsonKeys: List<String> = emptyList(),
        nonEmptyBackends: List<String> = emptyList(),
        why: String
    ) = ProbeVerdict(
        target = target,
        httpStatus = status,
        contentType = contentType,
        bytes = bytes,
        latencyMs = latencyMs,
        shape = shape,
        action = action,
        isPlayableNow = isPlayableNow,
        needsWebView = needsWebView,
        isTitleAbsent = isTitleAbsent,
        isHardDead = isHardDead,
        mediaUrls = mediaUrls,
        iframeHosts = iframeHosts,
        detectedJsonKeys = detectedJsonKeys,
        nonEmptyBackends = nonEmptyBackends,
        why = why
    )
}
