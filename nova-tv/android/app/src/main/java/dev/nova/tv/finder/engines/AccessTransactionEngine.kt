package dev.nova.tv.finder.engines

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.finder.website.WebsiteRules
import java.net.URI

/**
 * Engine 8 — Per-Protocol Access Transaction Engine
 *
 * Pairs with [SourceAccessClassifierEngine] so every access class gets the
 * exact transaction handling it needs instead of one rigid HTTP probe:
 *   - Rejects obfuscated containers (`.vfm` / `/_protection/`) before ExoPlayer.
 *   - Applies protocol-specific headers (browser `Referer`/`Origin`/`UA` vs
 *     bare `UA` for Google-hosted media).
 *   - Auto-adapts and retries on transient access mismatches:
 *       * `403` / `401` with missing headers -> retry with synthesized origin headers
 *       * `403` with Referer/Origin on strict CDNs -> retry with bare User-Agent
 *       * `400` when `Range` was sent -> retry with plain `GET` (no `Range`)
 *   - Returns the WINNING [Stream] with the exact headers that passed validation
 *     so ExoPlayer replays the same successful transaction.
 */
object AccessTransactionEngine {

    enum class FailureClass {
        OBFUSCATED_CONTAINER,
        HEADER_MISMATCH_403,
        TOKEN_EXPIRED_401,
        RANGE_REJECTED_400,
        HTML_SHELL,
        MALFORMED_MEDIA,
        TITLE_NOT_FOUND_404,
        UPSTREAM_5XX,
        OTHER
    }

    data class TransactionOutcome(
        val stream: Stream,
        val profile: AccessProfile,
        val result: StreamValidatorEngine.Result,
        val retriedStrategy: String = ""
    )

    fun classifyHttpFailure(code: Int?, reason: String): FailureClass {
        val low = reason.lowercase()
        return when {
            "obfuscated" in low || ".vfm" in low -> FailureClass.OBFUSCATED_CONTAINER
            "html" in low -> FailureClass.HTML_SHELL
            "sync byte" in low || "unrecognized container" in low || "missing #extm3u" in low || "missing <mpd" in low ->
                FailureClass.MALFORMED_MEDIA
            code == 400 -> FailureClass.RANGE_REJECTED_400
            code == 401 -> FailureClass.TOKEN_EXPIRED_401
            code == 403 -> FailureClass.HEADER_MISMATCH_403
            code == 404 || code == 410 -> FailureClass.TITLE_NOT_FOUND_404
            code != null && code >= 500 -> FailureClass.UPSTREAM_5XX
            else -> FailureClass.OTHER
        }
    }

    private fun Stream.withRequestHeaders(headers: Map<String, String>): Stream {
        val hints = behaviorHints ?: StreamHints()
        val proxy = hints.proxyHeaders ?: ProxyHeaders()
        return copy(
            behaviorHints = hints.copy(
                proxyHeaders = proxy.copy(request = headers)
            )
        )
    }

    /** Returns a copy of [stream] with protocol-tailored request headers. */
    fun prepareStream(
        stream: Stream,
        profile: AccessProfile,
        refererFallback: String = ""
    ): Stream {
        val url = stream.url.orEmpty()
        val prepared = profile.preferredHeaders(url, stream.requestHeaders, refererFallback)
        return if (prepared == stream.requestHeaders) stream else stream.withRequestHeaders(prepared)
    }

    /** Builds a bare-UA variant (drops `Referer`/`Origin`) for CDNs that 403 hotlink headers. */
    fun withBareHeaders(stream: Stream): Stream {
        val keep = LinkedHashMap<String, String>()
        keep["User-Agent"] = stream.requestHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value?.takeIf { it.isNotBlank() }
            ?: WebsiteRules.BROWSER_UA
        return stream.withRequestHeaders(keep)
    }

    /** Builds a synthesized browser-header variant using the stream URL's own origin. */
    fun withOriginHeaders(stream: Stream, fallbackOrigin: String = ""): Stream {
        val url = stream.url.orEmpty()
        val origin = fallbackOrigin.ifBlank { originOf(url) }
        if (origin.isBlank()) return stream
        val next = LinkedHashMap<String, String>(stream.requestHeaders)
        next["User-Agent"] = next["User-Agent"]?.takeIf { it.isNotBlank() } ?: WebsiteRules.BROWSER_UA
        next["Origin"] = origin
        next["Referer"] = "$origin/"
        return stream.withRequestHeaders(next)
    }

    /**
     * Executes protocol-aware pre-playback validation with targeted retries
     * and returns the winning [Stream] header set.
     */
    suspend fun transactValidate(
        stream: Stream,
        validator: StreamValidatorEngine,
        providerId: String? = null,
        refererFallback: String = ""
    ): TransactionOutcome {
        val profile = SourceAccessClassifierEngine.classifyStream(stream, providerId)

        // Never hand protected/obfuscated playlists (.vfm) to ExoPlayer as direct media.
        if (profile.protocol == AccessProtocol.OBFUSCATED_CONTAINER) {
            return TransactionOutcome(
                stream = stream,
                profile = profile,
                result = StreamValidatorEngine.Result.Invalid(
                    reason = "obfuscated container (.vfm) is not directly playable",
                    failureType = ProviderHealthEngine.FailureType.INVALID_MEDIA
                )
            )
        }

        val initialStream = prepareStream(stream, profile, refererFallback)
        val first = validator.validate(initialStream, sendRange = profile.supportsRangeProbe)
        if (first is StreamValidatorEngine.Result.Valid) {
            return TransactionOutcome(initialStream, profile, first)
        }

        val invalid = first as StreamValidatorEngine.Result.Invalid
        val failure = classifyHttpFailure(invalid.statusCode, invalid.reason)

        // Adaptive retry 1: HTTP 400 with Range -> retry plain GET without Range (fixes CHQ / googleusercontent).
        if (failure == FailureClass.RANGE_REJECTED_400 && profile.supportsRangeProbe) {
            val bare = withBareHeaders(initialStream)
            val retry = validator.validate(bare, sendRange = false)
            if (retry is StreamValidatorEngine.Result.Valid) {
                DiagTrace.log("TX", "recovered ${providerId ?: profile.family} via no-Range bare-UA retry")
                return TransactionOutcome(bare, profile, retry, retriedStrategy = "no_range_bare_ua")
            }
        }

        // Adaptive retry 2: HTTP 403/401 -> try provider's referer origin, bare UA, and no-Range GET
        // (fixes VidLink 403 missing Referer and AnyEmbed signed proxy 401 rejecting Range headers).
        if (failure == FailureClass.HEADER_MISMATCH_403 || failure == FailureClass.TOKEN_EXPIRED_401) {
            val attempts = ArrayList<Triple<Stream, Boolean, String>>()
            val playerOrigin = originOf(refererFallback).ifBlank { profile.defaultOrigin }
            if (playerOrigin.isNotBlank()) {
                attempts += Triple(withOriginHeaders(initialStream, playerOrigin), profile.supportsRangeProbe, "provider_origin")
                attempts += Triple(withOriginHeaders(initialStream, playerOrigin), false, "provider_origin_no_range")
            }
            val hasRefOrOrigin = initialStream.requestHeaders.keys.any {
                it.equals("Referer", true) || it.equals("Origin", true)
            }
            if (hasRefOrOrigin) {
                attempts += Triple(withBareHeaders(initialStream), profile.supportsRangeProbe, "bare_ua")
            }
            attempts += Triple(withOriginHeaders(initialStream, originOf(initialStream.url.orEmpty())), false, "stream_origin_no_range")
            for ((candidate, useRange, label) in attempts) {
                val retry = validator.validate(candidate, sendRange = useRange)
                if (retry is StreamValidatorEngine.Result.Valid) {
                    DiagTrace.log("TX", "recovered ${providerId ?: profile.family} from HTTP ${invalid.statusCode} via $label retry")
                    return TransactionOutcome(candidate, profile, retry, retriedStrategy = label)
                }
            }
        }

        return TransactionOutcome(initialStream, profile, invalid)
    }

    private fun originOf(url: String): String = runCatching {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@runCatching ""
        val u = URI(url)
        val h = u.host ?: return@runCatching ""
        "${u.scheme ?: "https"}://$h"
    }.getOrDefault("")
}
