package dev.nova.tv.finder.engines

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.FinderRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/**
 * Engine 2 — Deep Pre-Playback Stream Validator Engine
 *
 * Inspired by `levicocoa/movies` (master playlist -> child playlist -> first
 * media segment probe) and `hls-proxy-aggregator`.
 *
 * Catches broken streams BEFORE ExoPlayer or the user ever sees them:
 *   - Rejects HTML player pages masquerading as streams (`streamingnow.mov/?play=...`,
 *     `i-arch-400.limtx454mso.com/...`).
 *   - Rejects HTTP 401 / 403 / 404 / 410 / 5xx (`VidLink` 403, `Vidzee V6` 404).
 *   - For HLS playlists, verifies `#EXTM3U` AND probes the first child/media
 *     segment (1 hop max, 512 bytes) so servers like `Vidzee Tik` (200 on `.m3u8`
 *     followed by 500/403 on segments!) are caught BEFORE listing!
 *   - Measures real TTFB latency for ranking.
 */
class StreamValidatorEngine(
    private val http: HttpClient,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val probeHlsSegment: Boolean = true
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

    suspend fun validate(stream: Stream, sendRange: Boolean = true): Result = withContext(Dispatchers.IO) {
        val url = stream.url?.trim().orEmpty()
        if (url.isEmpty()) return@withContext Result.Invalid("empty url")

        if (SourceAccessClassifierEngine.isObfuscatedContainerUrl(url)) {
            return@withContext Result.Invalid(
                reason = "obfuscated container (.vfm) is not directly playable",
                failureType = ProviderHealthEngine.FailureType.INVALID_MEDIA
            )
        }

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

        val low = url.lowercase()
        val pathOnly = low.substringBefore('?').substringBefore('#')
        val hasKnownMediaExt = pathOnly.endsWith(".m3u8") || pathOnly.endsWith(".mpd") ||
            pathOnly.endsWith(".mp4") || pathOnly.endsWith(".mkv") || pathOnly.endsWith(".webm")

        val startedNs = System.nanoTime()
        val headers = stream.requestHeaders
        val looksLikeManifest = pathOnly.endsWith(".m3u8") || pathOnly.endsWith(".mpd") ||
            kind == FinderRules.StreamKind.HLS || kind == FinderRules.StreamKind.DASH
        // Do NOT force Range: bytes=0-4095 on HLS/DASH manifests: several CDNs
        // answer 400/403/416 to ranged playlist GETs or truncate master variants.
        val useRange = sendRange && !looksLikeManifest

        fun buildReq(withRange: Boolean): Request {
            val b = Request.Builder().url(url).get()
            if (withRange) b.header("Range", "bytes=0-4095")
            for ((k, v) in headers) {
                if (v.isNotBlank()) b.header(k, v)
            }
            return b.build()
        }

        try {
            var resp = fetch(buildReq(useRange))
            if (useRange && (resp.code == 400 || resp.code == 403 || resp.code == 416)) {
                resp.close()
                resp = fetch(buildReq(false))
            }
            resp.use { r ->
                val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
                val code = r.code
                checkHttpStatus(code)?.let { return@withContext it }

                val ct = r.header("Content-Type").orEmpty().lowercase()
                // Read up to 32 KB so master HLS playlists with multiple ABR variants
                // and #EXT-X-MEDIA:TYPE=SUBTITLES entries are never truncated.
                val maxRead = if (looksLikeManifest) 32_768 else 4_096
                val buf = readUpTo(r.body?.source(), maxRead)
                val read = buf.size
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
                    // AES-128 / SAMPLE-AES encrypted playlists have random ciphertext segments
                    // (no 0x47 / ftyp magic bytes). Flag them so valid encrypted CDNs aren't killed.
                    val isEncrypted = sample.contains("#EXT-X-KEY", ignoreCase = true) &&
                        !sample.contains("METHOD=NONE", ignoreCase = true)
                    // Deep HLS segment check (catches servers like Vidzee Tik that
                    // serve 200 on .m3u8 and 500/403 on the actual media segment).
                    if (probeHlsSegment) {
                        val firstUri = firstPlaylistUri(sample, url)
                        if (firstUri != null) {
                            val segErr = verifyFirstHlsTarget(firstUri, headers, depth = 0, encrypted = isEncrypted)
                            if (segErr != null) return@withContext segErr
                        }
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
                // For extensionless CDN URLs (e.g. upcloud2.2embed.stream/cdn/...),
                // verify a real container signature (MP4 ftyp / MKV-WebM EBML / FLV / TS)
                // so unreadable blobs don't crash ExoPlayer with NoDeclaredBrand.
                if (!hasKnownMediaExt && read >= 12 && !hasKnownContainerMagic(buf, read)) {
                    return@withContext Result.Invalid(
                        reason = "extensionless stream has unrecognized container header",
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
        } catch (e: CancellationException) {
            // The lane was cancelled (play tap / left the app): abort the call,
            // never report a cancelled probe as a broken host.
            throw e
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

    /**
     * Cancellable HTTP: the play-first lane cancels this coroutine on tap, and
     * OkHttp's `Call.cancel()` then tears the socket down immediately — the
     * probe does not keep running 6 s past the tap as it did on the traces.
     */
    private suspend fun fetch(req: Request): Response = suspendCancellableCoroutine { cont ->
        val call = probeClient.newCall(req)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (!cont.isActive) {
                    // Probe was cancelled between enqueue and answer: release
                    // the body rather than leaking a connection.
                    runCatching { response.close() }
                    return
                }
                cont.resume(response) { _, value, _ -> runCatching { value.close() } }
            }
        })
    }

    private fun readUpTo(source: okio.BufferedSource?, maxBytes: Int): ByteArray {
        if (source == null || maxBytes <= 0) return ByteArray(0)
        val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 4096))
        val chunk = ByteArray(4096)
        var total = 0
        while (total < maxBytes) {
            val n = runCatching { source.read(chunk, 0, minOf(chunk.size, maxBytes - total)) }.getOrDefault(-1)
            if (n <= 0) break
            out.write(chunk, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private suspend fun verifyFirstHlsTarget(
        targetUrl: String,
        headers: Map<String, String>,
        depth: Int,
        encrypted: Boolean = false
    ): Result.Invalid? {
        if (depth > 1 || (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://"))) {
            return null
        }
        val b = Request.Builder().url(targetUrl).get()
        // Only range-probe likely media segments, not nested .m3u8 playlists.
        if (!targetUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) {
            b.header("Range", "bytes=0-1023")
        }
        for ((k, v) in headers) {
            if (v.isNotBlank()) b.header(k, v)
        }
        return try {
            fetch(b.build()).use { resp ->
                checkHttpStatus(resp.code)?.let { return it }
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                if (ct.contains("text/html")) {
                    return Result.Invalid(
                        reason = "HLS segment returned HTML",
                        statusCode = resp.code,
                        failureType = ProviderHealthEngine.FailureType.INVALID_MEDIA
                    )
                }
                val isSubPlaylist = targetUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true) ||
                    ct.contains("mpegurl")
                val buf = readUpTo(resp.body?.source(), if (isSubPlaylist) 16_384 else 4_096)
                val n = buf.size
                if (isSubPlaylist && depth == 0) {
                    val text = if (n > 0) String(buf, 0, n, Charsets.UTF_8) else ""
                    val subEncrypted = encrypted ||
                        (text.contains("#EXT-X-KEY", ignoreCase = true) && !text.contains("METHOD=NONE", ignoreCase = true))
                    val nextUri = firstPlaylistUri(text, targetUrl)
                    if (nextUri != null) return verifyFirstHlsTarget(nextUri, headers, depth = 1, encrypted = subEncrypted)
                } else if (n >= 16 && !isSubPlaylist) {
                    val head = String(buf, 0, minOf(n, 128), Charsets.UTF_8).trimStart().lowercase()
                    val isTextError = head.startsWith("<!doctype") || head.startsWith("<html") ||
                        head.startsWith("<script") || head.startsWith("{") || head.startsWith("error")
                    if (isTextError) {
                        return Result.Invalid(
                            reason = "HLS segment returned error text/HTML instead of media",
                            statusCode = resp.code,
                            failureType = ProviderHealthEngine.FailureType.INVALID_MEDIA
                        )
                    }
                    // Allow encrypted HLS ciphertext and binary segments served under disguised
                    // extensions/types (image/*, application/octet-stream, video/mp2t) — modern
                    // CDNs routinely wrap or disguise TS segments.
                    val disguisedOk = encrypted ||
                        ct.startsWith("image/") ||
                        ct.contains("video/mp2t") ||
                        ct.contains("octet-stream")
                    if (!disguisedOk && !looksLikeHlsSegment(buf, n)) {
                        return Result.Invalid(
                            reason = "HLS segment missing TS/fMP4 sync byte (malformed media)",
                            statusCode = resp.code,
                            failureType = ProviderHealthEngine.FailureType.INVALID_MEDIA
                        )
                    }
                }
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val cls = e.javaClass.simpleName
            // A slow follow-up segment peek should NOT kill a playlist that
            // already answered HTTP 200 with a valid #EXTM3U header on mobile.
            if ("Timeout" in cls || "InterruptedIO" in cls) {
                return null
            }
            val type = when {
                "UnknownHost" in cls -> ProviderHealthEngine.FailureType.DNS_DEAD
                else -> ProviderHealthEngine.FailureType.OTHER
            }
            Result.Invalid("HLS segment failed ($cls: ${e.message})", failureType = type)
        }
    }

    private fun looksLikeHlsSegment(buf: ByteArray, len: Int): Boolean {
        if (len <= 0) return true
        // MPEG-TS sync byte (0x47), checking first byte or packet boundary
        if (buf[0] == 0x47.toByte()) return true
        if (len >= 189 && buf[188] == 0x47.toByte()) return true
        // ID3-tagged AAC/TS segment
        if (len >= 3 && buf[0] == 'I'.code.toByte() && buf[1] == 'D'.code.toByte() && buf[2] == '3'.code.toByte()) return true
        // Nested HLS playlist
        if (len >= 7 && String(buf, 0, 7, Charsets.US_ASCII) == "#EXTM3U") return true
        // fMP4 boxes (ftyp / styp / moof / sidx)
        if (len >= 8) {
            val box = String(buf, 4, 4, Charsets.US_ASCII)
            if (box == "ftyp" || box == "styp" || box == "moof" || box == "sidx") return true
        }
        // Standard binary containers
        return hasKnownContainerMagic(buf, len)
    }

    private fun hasKnownContainerMagic(buf: ByteArray, len: Int): Boolean {
        if (len >= 8 && buf[4] == 'f'.code.toByte() && buf[5] == 't'.code.toByte() &&
            buf[6] == 'y'.code.toByte() && buf[7] == 'p'.code.toByte()
        ) return true // MP4 / M4V / MOV
        if (len >= 4 && buf[0] == 0x1A.toByte() && buf[1] == 0x45.toByte() &&
            buf[2] == 0xDF.toByte() && buf[3] == 0xA3.toByte()
        ) return true // Matroska / WebM
        if (len >= 3 && buf[0] == 'F'.code.toByte() && buf[1] == 'L'.code.toByte() &&
            buf[2] == 'V'.code.toByte()
        ) return true // FLV
        if (len >= 1 && buf[0] == 0x47.toByte()) return true // MPEG-TS sync byte
        if (len >= 4 && buf[0] == 'R'.code.toByte() && buf[1] == 'I'.code.toByte() &&
            buf[2] == 'F'.code.toByte() && buf[3] == 'F'.code.toByte()
        ) return true // AVI
        return false
    }

    private fun checkHttpStatus(code: Int): Result.Invalid? = when {
        code == 401 || code == 403 -> Result.Invalid(
            reason = "HTTP $code",
            statusCode = code,
            failureType = ProviderHealthEngine.FailureType.HTTP_FORBIDDEN
        )
        code == 404 || code == 410 -> Result.Invalid(
            reason = "HTTP $code",
            statusCode = code,
            failureType = ProviderHealthEngine.FailureType.HTTP_NOT_FOUND
        )
        code >= 500 -> Result.Invalid(
            reason = "HTTP $code",
            statusCode = code,
            failureType = ProviderHealthEngine.FailureType.HTTP_SERVER_ERROR
        )
        code !in 200..299 && code != 206 -> Result.Invalid(
            reason = "unexpected HTTP $code",
            statusCode = code,
            failureType = ProviderHealthEngine.FailureType.OTHER
        )
        else -> null
    }

    internal fun firstPlaylistUri(manifest: String, baseUrl: String): String? {
        val raw = manifest.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            ?: return null
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        return runCatching { URI(baseUrl).resolve(raw).toString() }.getOrNull()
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

    companion object {
        /** Deep background sweep timeout (kept at 14s for sweep callers/tests). */
        const val DEFAULT_TIMEOUT_MS = 14_000L
        /** Fast interactive click-to-play timeout: healthy CDNs respond in <600ms. */
        const val FAST_TIMEOUT_MS = 3_800L
    }
}
