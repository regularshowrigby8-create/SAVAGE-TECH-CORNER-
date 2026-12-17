package dev.nova.tv.player

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.remote.NovaDns
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.StreamSignals
import dev.nova.tv.player.engine.safePlaybackHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * What one short read of a stream told us.
 *
 * [bytesPerSecond] is measured over the first [StreamProbe.SAMPLE_BYTES] after
 * the first byte, which is the number that predicts buffering: a host that
 * answers fast but trickles data stalls ten minutes in.
 */
data class ProbeResult(
    /** HTTP/byte-level reachability only; this does not prove Media3 can decode, seek, or pass DRM. */
    val ok: Boolean,
    val status: Int = 0,
    val ttfbMs: Long = -1,
    val bytesPerSecond: Long = -1,
    /** From Content-Range / Content-Length; 0 when the server did not say. */
    val totalBytes: Long = 0,
    /** DNS resolution latency for the stream's host; -1 when unresolved. */
    val dnsMs: Long = -1,
    /** Response Content-Type, lower-cased and reduced to its media type; "" when absent. */
    val contentType: String = ""
)

/**
 * Anti-buffering, step one: before anything plays, read the first 256 kB of
 * the best candidates in parallel and keep only the ones that are alive, under
 * the size cap and fast enough for their own bitrate.
 *
 * ARVIO warms connections (`warmHttpConnection`) and reorders by host health
 * after the fact; probing first means the stream that starts is the one that
 * will keep playing.
 */
class StreamProbe(baseClient: OkHttpClient) {

    private val client = baseClient.newBuilder()
        .connectTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(PROBE_TIMEOUT_MS + 1_000, TimeUnit.MILLISECONDS)
        .build()

    /** Internal cache keys include request headers but are opaque (SHA-256), never logged. */
    private val cache = ConcurrentHashMap<String, Pair<Long, ProbeResult>>()

    suspend fun probe(stream: Stream): ProbeResult {
        val url = stream.url ?: return ProbeResult(ok = false)
        val key = cacheIdentity(url, stream.requestHeaders)
        cache[key]?.let { (at, result) -> if (System.currentTimeMillis() - at < CACHE_MS) return result }
        // Measured first: the resolver round trip is what a new connection waits
        // for, and the ranker sorts by it before any bytes arrive.
        val dnsMs = withContext(Dispatchers.IO) {
            runCatching { NovaDns.pingMs(HostHealth.host(url)) }.getOrDefault(-1L)
        }
        val result = (withTimeoutOrNull(PROBE_TIMEOUT_MS + 1_500) { read(stream, url) } ?: ProbeResult(ok = false))
            .copy(dnsMs = dnsMs)
        cache[key] = System.currentTimeMillis() to result
        HostHealth.noteProbe(url, result)
        return result
    }

    /** Probe unique requests, [CONCURRENCY] at a time; results use [identityKey]. */
    suspend fun probeAll(streams: List<Stream>, limit: Int = DEFAULT_LIMIT): Map<String, ProbeResult> = coroutineScope {
        val gate = Semaphore(CONCURRENCY)
        streams.asSequence()
            .filter { it.url != null }
            .distinctBy { identityKey(it) }
            .take(limit.coerceAtLeast(0))
            .toList()
            .map { stream -> async { identityKey(stream) to gate.withPermit { probe(stream) } } }
            .awaitAll()
            .toMap()
    }

    /**
     * ARVIO warmHttpConnection: a one-byte range request so the TLS session
     * and connection are pooled before a failover needs them.
     */
    suspend fun prewarm(stream: Stream) {
        val url = stream.url ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(request(stream, url, "bytes=0-1")).execute().close()
            }
        }
    }

    private suspend fun read(stream: Stream, url: String): ProbeResult = withContext(Dispatchers.IO) {
        val kind = (FinderRules.classifyStream(stream) as? FinderRules.Verdict.Playable)?.kind
        val adaptive = kind == FinderRules.StreamKind.HLS || kind == FinderRules.StreamKind.DASH
        val started = System.nanoTime()
        runCatching {
            client.newCall(request(stream, url, if (adaptive) null else "bytes=0-${SAMPLE_BYTES - 1}")).execute().use { response ->
                val status = response.code
                if (status !in 200..299) return@use ProbeResult(ok = false, status = status)
                val body = response.body ?: return@use ProbeResult(ok = false, status = status)
                val source = body.source()
                // First byte.
                if (!source.request(1)) return@use ProbeResult(ok = false, status = status)
                val firstByteAt = System.nanoTime()
                val ttfb = (firstByteAt - started) / 1_000_000
                // Content-Type decides before path or body does: a .mp4 that
                // answers text/html is a page, and an extensionless CDN URL
                // only counts as media when the response says so.
                val contentType = response.header("Content-Type").orEmpty().trim().lowercase()
                if (adaptive) {
                    // A playlist is small and says nothing about segment speed;
                    // still sniff its prefix so a missing/misreported Content-Type
                    // cannot turn a CDN challenge page into an apparently live playlist.
                    val kind = StreamSignals.mediaKind(contentType)
                    val sniffBytes = minOf(body.contentLength().takeIf { it > 0L } ?: 256L, 256L)
                    source.request(sniffBytes.coerceAtLeast(1L))
                    val prefix = source.buffer.clone().readUtf8(minOf(source.buffer.size, 256L).toLong())
                    val looksHtml = StreamSignals.looksLikeHtml(prefix)
                    val ok = kind != StreamSignals.MediaKind.HTML && !looksHtml
                    return@use ProbeResult(ok = ok, status = status, ttfbMs = ttfb, contentType = contentType)
                }
                if (StreamSignals.mediaKind(contentType) == StreamSignals.MediaKind.HTML) {
                    return@use ProbeResult(ok = false, status = status, ttfbMs = ttfb, contentType = contentType)
                }
                val wanted = if (status == 206) SAMPLE_BYTES.toLong() else minOf(SAMPLE_BYTES.toLong(), body.contentLength().takeIf { it > 0 } ?: SAMPLE_BYTES.toLong())
                source.request(wanted)
                val read = minOf(source.buffer.size, wanted)
                val elapsedNs = (System.nanoTime() - firstByteAt).coerceAtLeast(1_000_000)
                val total = totalFrom(response.header("Content-Range"), if (status == 200) body.contentLength() else -1)
                // Some hosts omit or mislabel Content-Type, so a body that is
                // plainly an HTML document is refused on its own evidence.
                val head = if (read > 0) source.buffer.clone().readUtf8(minOf(read, 256).toLong()) else ""
                val html = StreamSignals.looksLikeHtml(head)
                ProbeResult(
                    ok = !html,
                    status = status,
                    ttfbMs = ttfb,
                    bytesPerSecond = if (read >= MIN_SAMPLE_BYTES) read * 1_000_000_000 / elapsedNs else -1,
                    totalBytes = total,
                    contentType = contentType
                )
            }
        }.getOrElse { ProbeResult(ok = false) }
    }

    private fun request(stream: Stream, url: String, range: String?): Request =
        Request.Builder().url(url).apply {
            stream.requestHeaders.safePlaybackHeaders().forEach { (k, v) -> header(k, v) }
            if (range != null) header("Range", range)
        }.build()

    companion object {
        /**
         * Stable identity for the request that was actually probed. Header names
         * are HTTP case-insensitive; values and the URL remain significant. Length
         * prefixes prevent delimiter ambiguity, and hashing keeps credentials out
         * of cache-key dumps. This identity is shared by the probe cache, result
         * map, ranker, and finder snapshots so same-URL/header variants stay separate.
         */
        fun identityKey(stream: Stream): String =
            cacheIdentity(stream.url.orEmpty(), stream.requestHeaders)

        internal fun cacheIdentity(url: String, headers: Map<String, String>): String {
            val requestUrl = url.trim()
            val normalizedHeaders = linkedMapOf<String, String>()
            headers.safePlaybackHeaders().forEach { (name, value) ->
                normalizedHeaders[name.lowercase(Locale.ROOT)] = value
            }
            val normalized = normalizedHeaders.entries
                .map { it.key to it.value }
                .sortedWith(compareBy<Pair<String, String>>({ it.first }, { it.second }))
            val canonical = buildString {
                append(requestUrl.length).append(':').append(requestUrl)
                normalized.forEach { (name, value) ->
                    append(name.length).append(':').append(name)
                    append(value.length).append(':').append(value)
                }
            }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray(StandardCharsets.UTF_8))
            val hex = "0123456789abcdef"
            return buildString(digest.size * 2) {
                digest.forEach { byte ->
                    val unsigned = byte.toInt() and 0xff
                    append(hex[unsigned ushr 4])
                    append(hex[unsigned and 0x0f])
                }
            }
        }

        const val SAMPLE_BYTES = 256 * 1024
        private const val MIN_SAMPLE_BYTES = 32 * 1024L
        const val PROBE_TIMEOUT_MS = 4_000L
        const val CONCURRENCY = 6
        const val DEFAULT_LIMIT = 10
        private const val CACHE_MS = 5 * 60_000L

        /** "bytes 0-262143/1234567" -> 1234567; falls back to Content-Length on a 200. */
        fun totalFrom(contentRange: String?, contentLength: Long): Long {
            val total = contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()
            return total ?: contentLength.coerceAtLeast(0)
        }
    }
}

/**
 * Per-host track record for this session, after ARVIO's
 * notePlaybackHostSuccess / notePlaybackHostFailure. A host that stalled or
 * failed is tried later; one that started cleanly is tried first.
 */
object HostHealth {
    private data class Record(
        var ok: Int = 0,
        var failed: Int = 0,
        var stalled: Int = 0,
        var lastDecayAtMs: Long
    )

    private val hosts = ConcurrentHashMap<String, Record>()

    fun host(url: String?): String =
        runCatching { java.net.URI(url ?: "").host?.lowercase()?.removePrefix("www.") }.getOrNull().orEmpty()

    private fun record(url: String?, nowMs: Long): Record =
        hosts.getOrPut(host(url)) { Record(lastDecayAtMs = nowMs) }

    private fun decay(record: Record, nowMs: Long) {
        val windows = ((nowMs - record.lastDecayAtMs) / DECAY_WINDOW_MS).coerceAtLeast(0L)
        if (windows == 0L) return
        if (windows >= MAX_DECAY_WINDOWS) {
            record.ok = 0
            record.failed = 0
            record.stalled = 0
        } else {
            repeat(windows.toInt()) {
                record.ok /= 2
                record.failed /= 2
                record.stalled /= 2
            }
        }
        record.lastDecayAtMs += windows * DECAY_WINDOW_MS
    }

    fun noteSuccess(url: String?) = synchronized(this) {
        val now = elapsedRealtimeMs()
        record(url, now).also { decay(it, now) }.ok++
    }

    fun noteFailure(url: String?) = synchronized(this) {
        val now = elapsedRealtimeMs()
        record(url, now).also { decay(it, now) }.failed++
    }

    fun noteStall(url: String?) = synchronized(this) {
        val now = elapsedRealtimeMs()
        record(url, now).also { decay(it, now) }.stalled++
    }

    fun noteProbe(url: String, result: ProbeResult) {
        if (!result.ok) noteFailure(url)
    }

    /** Positive is good. Evidence halves every 6 hours and eventually expires. */
    fun score(url: String?): Int = scoreAt(url, elapsedRealtimeMs())

    internal fun scoreAt(url: String?, nowMs: Long): Int = synchronized(this) {
        val r = hosts[host(url)] ?: return 0
        decay(r, nowMs)
        (r.ok * 10 - r.failed * 25 - r.stalled * 15).coerceIn(-60, 30)
    }

    fun reset() = synchronized(this) { hosts.clear() }

    private fun elapsedRealtimeMs(): Long = System.nanoTime() / 1_000_000L

    private const val DECAY_WINDOW_MS = 6 * 60 * 60 * 1_000L
    private const val MAX_DECAY_WINDOWS = 16L
}
