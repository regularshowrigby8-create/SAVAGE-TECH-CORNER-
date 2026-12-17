package dev.nova.tv.finder

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** A detected access-control response; the finder reports it and does not bypass it. */
enum class FinderBlockReason {
    CAPTCHA_REQUIRED,
    BROWSER_CHALLENGE,
    RATE_LIMITED,
    ACCESS_DENIED
}

/**
 * Shared, conservative response classification for the direct-HTTP and WebView-backed
 * discovery paths. Marker detection is diagnostic only; it is not a challenge solver.
 */
object FinderBlockClassifier {
    private val captchaControlMarkers = listOf("g-recaptcha", "hcaptcha", "h-captcha", "cf-turnstile")
    private val captchaInstructions = listOf(
        "complete the captcha", "complete the h-captcha", "complete the recaptcha",
        "solve the captcha", "captcha challenge", "verify you are human", "verify you're human",
        "human verification"
    )
    private val explicitChallengeMarkers = listOf("cf-chl-", "challenge-platform", "checking your browser")

    fun classify(status: Int, headers: Map<String, String>, body: String): FinderBlockReason? {
        fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

        if (header("cf-mitigated").equals("challenge", ignoreCase = true)) {
            return FinderBlockReason.BROWSER_CHALLENGE
        }
        val normalized = body.lowercase()
        if (explicitChallengeMarkers.any(normalized::contains)) return FinderBlockReason.BROWSER_CHALLENGE
        val hasCaptchaControl = captchaControlMarkers.any(normalized::contains)
        // A passive CAPTCHA widget on an otherwise usable page is not enough to park
        // HTTP 200; require an instruction phrase. Marker lists remain heuristic.
        val captchaRequested = captchaInstructions.any(normalized::contains)
        if (status !in setOf(401, 403, 429, 503)) {
            return FinderBlockReason.CAPTCHA_REQUIRED.takeIf { hasCaptchaControl && captchaRequested }
        }
        if (hasCaptchaControl || "captcha" in normalized) return FinderBlockReason.CAPTCHA_REQUIRED
        if ("just a moment" in normalized) return FinderBlockReason.BROWSER_CHALLENGE
        return when (status) {
            429 -> FinderBlockReason.RATE_LIMITED
            401, 403 -> FinderBlockReason.ACCESS_DENIED
            else -> null
        }
    }
}

/**
 * Parse delta-seconds or HTTP-date Retry-After values, capped to a 30-second wait.
 * This helper does not sleep or schedule a retry; current finder paths park a
 * blocked host instead of honoring a server-directed retry window.
 */
internal fun retryAfterDelayMillis(value: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
    val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val delayMillis = raw.toLongOrNull()?.let { seconds ->
        seconds.coerceIn(0L, 30L) * 1_000L
    } ?: runCatching {
        ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - nowMillis
    }.getOrNull() ?: return null
    return delayMillis.coerceIn(0L, 30_000L)
}
