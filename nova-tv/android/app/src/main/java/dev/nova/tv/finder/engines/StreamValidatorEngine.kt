package dev.nova.tv.finder.engines

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.FinderRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Engine 2 — Pre-Playback Stream Validator Engine
 *
 * Inspired by `hls-proxy-aggregator` (concurrent upstream manifest validation)
 * and `TeamMaxStream/MaxStream` (HLS playlist verification before playback).
 *
 * Catches broken streams in ~200ms BEFORE ExoPlayer or the user ever sees them:
 *   - Rejects HTML player pages masquerading as streams (fixes `MultiEmbed`
 *     `https://streamingnow.mov/?play=...` causing CONTAINER_UNSUPPORTED).
 *   - Rejects HTTP 403 / 404 / 410 / 5xx (fixes `VidLink` hakunaymatata 403
 *     and `Vidzee Tik` 500).
 *   - Confirms HLS manifests begin with `#EXTM3U` and DASH contains `<MPD`.
 *   - Measures real TTFB latency for ranking.
 */
class StreamValidatorEngine(
    private val http: HttpClient,
    private val timeoutMs: Long = 5_000L
) {
    sealed class Result {
        data class Valid(
            val kind: FinderRules.StreamKind,
            val statusCode: Int,
            val latencyMs: Long,
            val contentType: String = "",
            val resolutionHint: Int = 0
        ) : Result()

        data class Invalid(
            val reason: String,
            val statusCode: Int? = null,
            val failureType: ProviderHealthEngine.FailureType = ProviderHealthEngine.FailureType.INVALID_MEDIA
        ) : Result()
    }

    private val probeClient by lazy {
        http.okHttp.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()
    }

    suspend fun validate(stream: Stream): Result = withContext(Dispatchers.IO) {
        val url = stream.url?.trim().orEmpty()
        if (url.isEmpty()) return@withContext Result.Invalid("empty url")

        // Inline materialized HLS playlists (e.g. VixSrc) are already parsed in memory.
        if (url.startsWith("data:application/vnd.apple.mpegurl", ignoreCase = true)) {
            return@withContext Result.Valid(
                kind = FinderRules.StreamKind.HLS,
                statusCode = 200,
                latencyMs = 1L,
                contentType = "application/vnd.apple.mpegurl"
            )
        }

        val verdict = FinderRules.classifyStream(stream)
        val kind = (verdict as? FinderRules.Verdict.Playable)?.kind
            ?: return@withContext Result.Invalid("rejected by FinderRules: $verdict")

        // Query-only player shells like `https://streamingnow.mov/?play=...`
        // have no media extension and serve HTML. Catch them fast before probing if needed.
        val low = url.lowercase()
        val pathOnly = low.substringBefore('?').substringBefore('#')
        val hasKnownMediaExt = pathOnly.endsWith(".m3u8") || pathOnly.endsWith(".mpd") ||
            pathOnly.endsWith(".mp4") || pathOnly.endsWith(".mkv") || pathOnly.endsWith(".webm")

        val startedNs = System.nanoTime()
        val reqBuilder = Request.Builder().url(url).get()
        // Peek only first 2 KB so validation uses negligible bandwidth even on large files.
        reqBuilder.header("Range", "bytes=0-2047")
        val headers = stream.requestHeaders
        for ((k, v) in headers) {
            if (v.isNotBlank()) reqBuilder.header(k, v)
        }

        try {
            probeClient.newCall(reqBuilder.build()).execute().use { resp ->
                val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
                val code = resp.code
                if (code == 401 || code == 403) {
                    return@withContext Result.Invalid(
                        reason = "HTTP $code",
                        statusCode = code,
                        failureType = ProviderHealthEngine.FailureType.HTTP_FORBIDDEN
                    )
                }
                if (code == 404 || code == 410) {
                    return@withContext Result.Invalid(
                        reason = "HTTP $code",
                        statusCode = code,
                        failureType = ProviderHealthEngine.FailureType.HTTP_NOT_FOUND
                    )
                }
                if (code >= 500) {
                    return@withContext Result.Invalid(
                        reason = "HTTP $code",
                        statusCode = code,
                        failureType = ProviderHealthEngine.FailureType.HTTP_SERVER_ERROR
                    )
                }
                if (code !in 200..299 && code != 206) {
                    return@withContext Result.Invalid(
                        reason = "unexpected HTTP $code",
                        statusCode = code,
                        failureType = ProviderHealthEngine.FailureType.OTHER
                    )
                }

                val ct = resp.header("Content-Type").orEmpty().lowercase()
                val buf = ByteArray(2048)
                val source = resp.body?.source()
                val read = if (source != null) {
                    runCatching { source.read(buf) }.getOrDefault(0).coerceAtLeast(0)
                } else 0
                val sample = if (read > 0) String(buf, 0, read, Charsets.UTF_8) else ""
                val sampleTrim = sample.trimStart().lowercase()

                if (ct.contains("text/html") ||
                    sampleTrim.startsWith("<!doctype html") ||
                    sampleTrim.startsWith("<html") ||
                    sampleTrim.startsWith("<script")
                ) {
                    return@withContext Result.Invalid(
                        reason = "HTML page returned instead of media",
                        statusCode = code,
                        failureType = ProviderHealthEngine.FailureType.INVALID_MEDIA
                    )
                }

                if (kind == FinderRules.StreamKind.HLS || sample.contains("#EXTM3U")) {
                    if (read > 0 && !sample.contains("#EXTM3U")) {
                        return@withContext Result.Invalid(
                            reason = "HLS missing #EXTM3U header",
                            statusCode = code,
                            failureType = ProviderHealthEngine.FailureType.INVALID_MEDIA
                        )
                    }
                    return@withContext Result.Valid(
                        kind = FinderRules.StreamKind.HLS,
                        statusCode = code,
                        latencyMs = latencyMs,
                        contentType = ct,
                        resolutionHint = parseHlsResolutionHint(sample, url)
                    )
                }

                if (kind == FinderRules.StreamKind.DASH || pathOnly.endsWith(".mpd")) {
                    if (read > 0 && !sampleTrim.contains("<mpd")) {
                        return@withContext Result.Invalid(
                            reason = "DASH missing <MPD root",
                            statusCode = code,
                            failureType = ProviderHealthEngine.FailureType.INVALID_MEDIA
                        )
                    }
                    return@withContext Result.Valid(
                        kind = FinderRules.StreamKind.DASH,
                        statusCode = code,
                        latencyMs = latencyMs,
                        contentType = ct,
                        resolutionHint = parseResolutionFromUrl(url)
                    )
                }

                // Direct file: require video/octet-stream content type or known media extension.
                val looksBinaryMedia = ct.startsWith("video/") ||
                    ct.contains("octet-stream") ||
                    ct.contains("mp4") ||
                    ct.contains("matroska") ||
                    ct.contains("webm") ||
                    hasKnownMediaExt
                if (!looksBinaryMedia) {
                    return@withContext Result.Invalid(
                        reason = "non-media content-type '$ct'",
                        statusCode = code,
                        failureType = ProviderHealthEngine.FailureType.INVALID_MEDIA
                    )
                }

                Result.Valid(
                    kind = FinderRules.StreamKind.DIRECT,
                    statusCode = code,
                    latencyMs = latencyMs,
                    contentType = ct,
                    resolutionHint = parseResolutionFromUrl(url)
                )
            }
        } catch (e: Exception) {
            val cls = e.javaClass.simpleName
            val type = when {
                "UnknownHost" in cls -> ProviderHealthEngine.FailureType.DNS_DEAD
                "Timeout" in cls -> ProviderHealthEngine.FailureType.TIMEOUT
                else -> ProviderHealthEngine.FailureType.OTHER
            }
            Result.Invalid("$cls: ${e.message ?: "probe failed"}", failureType = type)
        }
    }

    private fun parseHlsResolutionHint(manifest: String, url: String): Int {
        val heights = Regex("""RESOLUTION=\d+x(\d{3,4})""", RegexOption.IGNORE_CASE)
            .findAll(manifest)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .maxOrNull()
        return heights ?: parseResolutionFromUrl(url)
    }

    private fun parseResolutionFromUrl(url: String): Int {
        val low = url.lowercase()
        return when {
            "2160" in low || "4k" in low -> 2160
            "1080" in low -> 1080
            "720" in low -> 720
            "480" in low -> 480
            "360" in low -> 360
            else -> 0
        }
    }
}
