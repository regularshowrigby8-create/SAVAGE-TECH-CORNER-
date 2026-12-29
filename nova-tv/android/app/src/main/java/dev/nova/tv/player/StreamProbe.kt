package dev.nova.tv.player
import kotlin.math.pow

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.finder.FinderRules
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
import okio.Buffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * One quality rendition declared inside an HLS master playlist
 * (`#EXT-X-STREAM-INF`).
 */
data class HlsVariant(
    val url: String,
    val width: Int = 0,
    val height: Int = 0,
    val bandwidth: Long = 0L,
    val averageBandwidth: Long = 0L,
    val frameRate: Float = 0f,
    val codecs: String? = null
) {
    /** Effective bitrate in bits per second (prefers AVERAGE-BANDWIDTH when present). */
    val effectiveBitrate: Long get() = if (averageBandwidth > 0L) averageBandwidth else bandwidth

    fun resolutionLabel(): String = when {
        height >= 2000 || width >= 3800 -> "4K"
        height >= 1400 || width >= 2500 -> "1440p"
        height >= 1000 || width >= 1900 -> "1080p"
        height >= 700 || width >= 1200 -> "720p"
        height >= 520 -> "540p"
        height >= 450 || width >= 800 -> "480p"
        height >= 340 -> "360p"
        height > 0 -> "${height}p"
        width > 0 -> "${width}w"
        else -> ""
    }

    fun displayLabel(): String {
        val res = resolutionLabel()
        val fps = if (frameRate >= 48f) " ${frameRate.toInt()}fps" else ""
        val br = when {
            effectiveBitrate >= 1_000_000L -> "${effectiveBitrate / 1_000_000L}.${(effectiveBitrate % 1_000_000L) / 100_000L} Mbps"
            effectiveBitrate >= 1_000L -> "${effectiveBitrate / 1_000L} kbps"
            else -> ""
        }
        return when {
            res.isNotEmpty() && br.isNotEmpty() -> "$res$fps · $br"
            res.isNotEmpty() -> "$res$fps"
            br.isNotEmpty() -> "Stream · $br"
            else -> "Variant"
        }
    }
}

/**
 * Pure JVM HLS master-playlist parser.
 *
 * Extracts `#EXT-X-STREAM-INF` renditions with resolved absolute URLs,
 * resolution, bandwidth, frame rate and codecs, sorted highest-to-lowest.
 */
object HlsManifestParser {
    private val ATTR_REGEX = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""")

    /** Decode a `data:application/vnd.apple.mpegurl` inline playlist into UTF-8 text. */
    fun decodeInlineHlsText(dataUri: String): String? = runCatching {
        val comma = dataUri.indexOf(',')
        if (comma < 0) return@runCatching null
        val meta = dataUri.substring(0, comma)
        val payload = dataUri.substring(comma + 1)
        val bytes = if (meta.contains(";base64", ignoreCase = true)) {
            java.util.Base64.getMimeDecoder().decode(payload.trim())
        } else {
            java.net.URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
        }
        val text = bytes.toString(Charsets.UTF_8).trimStart('\uFEFF')
        text.takeIf { it.trimStart().startsWith("#EXTM3U") }
    }.getOrNull()

    fun isMasterPlaylist(manifest: String): Boolean {
        val trimmed = manifest.trimStart('\uFEFF', '\n', '\r', ' ', '\t')
        return trimmed.startsWith("#EXTM3U") &&
            trimmed.contains("#EXT-X-STREAM-INF:", ignoreCase = true)
    }

    fun parseVariants(manifest: String, baseUrl: String): List<HlsVariant> {
        val trimmed = manifest.trimStart('\uFEFF', '\n', '\r', ' ', '\t')
        if (!trimmed.startsWith("#EXTM3U")) return emptyList()
        if (!trimmed.contains("#EXT-X-STREAM-INF:", ignoreCase = true)) return emptyList()

        val lines = trimmed.lineSequence().map { it.trim() }.toList()
        val parsed = ArrayList<HlsVariant>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                val attrText = line.substringAfter(':')
                val attrs = HashMap<String, String>()
                ATTR_REGEX.findAll(attrText).forEach { m ->
                    val k = m.groupValues[1].uppercase()
                    val v = m.groupValues[2].trim().trim('"')
                    attrs[k] = v
                }
                val resolution = attrs["RESOLUTION"].orEmpty()
                val width = resolution.substringBefore('x', "").substringBefore('X', "").toIntOrNull() ?: 0
                val height = if ('x' in resolution || 'X' in resolution) {
                    resolution.substringAfter('x', resolution.substringAfter('X', "")).toIntOrNull() ?: 0
                } else 0
                val bandwidth = attrs["BANDWIDTH"]?.toLongOrNull() ?: 0L
                val avgBandwidth = attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull() ?: 0L
                val frameRate = attrs["FRAME-RATE"]?.toFloatOrNull() ?: 0f
                val codecs = attrs["CODECS"]?.takeIf { it.isNotBlank() }

                // Next non-empty, non-comment line is the variant URI.
                var j = i + 1
                while (j < lines.size && (lines[j].isEmpty() || lines[j].startsWith("#"))) {
                    j++
                }
                if (j < lines.size) {
                    val rawUri = lines[j]
                    val resolved = resolveUrl(baseUrl, rawUri)
                    if (resolved.isNotBlank()) {
                        parsed.add(
                            HlsVariant(
                                url = resolved,
                                width = width,
                                height = height,
                                bandwidth = bandwidth,
                                averageBandwidth = avgBandwidth,
                                frameRate = frameRate,
                                codecs = codecs
                            )
                        )
                    }
                    i = j
                }
            }
            i++
        }

        return parsed
            .distinctBy { "${it.width}x${it.height}|${it.effectiveBitrate}|${it.codecs.orEmpty()}" }
            .sortedWith(
                compareByDescending<HlsVariant> { it.height }
                    .thenByDescending { it.width }
                    .thenByDescending { it.effectiveBitrate }
            )
    }

    internal fun resolveUrl(baseUrl: String, ref: String): String {
        val clean = ref.trim()
        if (clean.isEmpty()) return ""
        if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
            return clean
        }
        if (baseUrl.isBlank() || baseUrl.startsWith("data:", ignoreCase = true)) {
            return clean
        }
        return runCatching {
            val base = java.net.URI(baseUrl)
            if (clean.startsWith("//")) "${base.scheme}:$clean" else base.resolve(clean).toString()
        }.getOrDefault(clean)
    }
}

/**
 * Same-origin master-playlist candidates for an HLS media playlist. This is
 * deliberately conservative: same scheme/authority, standard master names,
 * and at most the current directory plus its parent. The caller still has to
 * fetch and parse a candidate before it can become a quality option.
 */
internal fun hlsMasterCandidates(url: String): List<String> {
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return emptyList()
    if (!uri.scheme.equals("https", ignoreCase = true) &&
        !uri.scheme.equals("http", ignoreCase = true)
    ) return emptyList()
    val authority = uri.rawAuthority ?: return emptyList()
    val path = uri.rawPath.orEmpty()
    if (!path.endsWith(".m3u8", ignoreCase = true)) return emptyList()
    val directory = path.substringBeforeLast('/', "")
    val parent = directory.substringBeforeLast('/', "")
    val directories = linkedSetOf<String>()
    if (parent != directory) directories += parent
    directories += directory
    val query = uri.rawQuery?.let { "?$it" }.orEmpty()
    val origin = "${uri.scheme}://$authority"
    return listOf("master.m3u8", "index.m3u8", "playlist.m3u8").flatMap { name ->
        directories.map { dir ->
            val cleanDir = when {
                dir.isEmpty() -> ""
                dir.startsWith("/") -> dir
                else -> "/$dir"
            }
            "$origin$cleanDir/$name$query"
        }
    }.filter { it != url }.distinct().take(6)
}

/**
 * What one short read of a stream told us.
 *
 * [bytesPerSecond] is measured over the first [StreamProbe.SAMPLE_BYTES] after
 * the first byte, which is the number that predicts buffering: a host that
 * answers fast but trickles data stalls ten minutes in.
 */
data class ProbeResult(
    val ok: Boolean,
    val status: Int = 0,
    val ttfbMs: Long = -1,
    val bytesPerSecond: Long = -1,
    /** From Content-Range / Content-Length; 0 when the server did not say. */
    val totalBytes: Long = 0,
    /**
     * Progressive only: the server answered the Range probe with 206.
     * A 200 means Range was ignored — such hosts restart on seek, and
     * the player's skip ladder must know before the viewer suffers it.
     */
    val rangeHonoured: Boolean = true,
    /** True when the probed manifest declared `#EXT-X-STREAM-INF` quality variants. */
    val isMasterPlaylist: Boolean = false,
    /** Sorted highest-to-lowest HLS renditions parsed during manifest probing. */
    val variants: List<HlsVariant> = emptyList()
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

    /** Short-timeout client for [lightCheck]: the title check, not a benchmark. */
    private val lightClient = baseClient.newBuilder()
        .connectTimeout(LIGHT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(LIGHT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(LIGHT_TIMEOUT_MS + 500L, TimeUnit.MILLISECONDS)
        .build()

    private val cache = ConcurrentHashMap<String, Pair<Long, ProbeResult>>()

    suspend fun probe(stream: Stream): ProbeResult {
        val url = stream.url ?: return ProbeResult(ok = false)
        // Patched-playlist data: URIs (VixSrc/Vixcloud) are local to the
        // player — alive by construction, nothing to probe over HTTP.
        if (isPatchedPlaylist(url)) {
            DiagTrace.log("PROBE", "probe " + DiagTrace.urlPreview(url) + " -> patched-playlist (alive by construction)")
            return ProbeResult(ok = true, status = 200, ttfbMs = 0)
        }
        if (!isHttpUrl(url)) {
            DiagTrace.log("PROBE", "probe " + DiagTrace.urlPreview(url) + " -> unsupported scheme")
            return ProbeResult(ok = false)
        }
        val key = cacheKey(stream, url)
        cache[key]?.let { (at, result) -> if (System.currentTimeMillis() - at < CACHE_MS) return result }
        val result = withTimeoutOrNull(PROBE_TIMEOUT_MS + 1_500) { read(stream, url) } ?: ProbeResult(ok = false)
        cache[key] = System.currentTimeMillis() to result
        HostHealth.noteProbe(url, result)
        DiagTrace.log("PROBE", "probe " + DiagTrace.urlPreview(url) + " -> ok=" + result.ok + " status=" + result.status + " ttfbMs=" + result.ttfbMs + " bps=" + result.bytesPerSecond)
        return result
    }

    /** Probe the first [limit] streams, [CONCURRENCY] at a time. */
    suspend fun probeAll(streams: List<Stream>, limit: Int = DEFAULT_LIMIT): Map<String, ProbeResult> = coroutineScope {
        val gate = Semaphore(CONCURRENCY)
        streams.take(limit).mapNotNull { s -> s.url?.let { it to s } }
            .distinctBy { (url, s) -> cacheKey(s, url) }
            .map { (url, s) -> async { url to gate.withPermit { probe(s) } } }
            .awaitAll().toMap()
    }

    /**
     * The same URL through two different proxies is two different hosts: a
     * cache keyed by URL alone served one host's probe result to the other.
     */
    private fun cacheKey(stream: Stream, url: String): String = url + "|" + stream.requestHeaders.hashCode()

    /**
     * The title check: does this link actually serve media?
     *
     * Deliberately NOT [probe]: no 256 kB bandwidth sample, no ranking.
     * One short ranged read (at most [LIGHT_READ_BYTES], within
     * [LIGHT_TIMEOUT_MS]) that only has to separate "real media" from an
     * HTML error page or a placeholder swap. UNKNOWN covers everything
     * inconclusive (timeout, 403, 5xx): the provider minted this URL for
     * this exact title, so an inconclusive answer still ships - playback
     * failover and [HostHealth] sort out the truly dead ones. Only a
     * clearly-not-media answer is DEAD.
     */
    enum class LightVerdict { ALIVE, DEAD, UNKNOWN }

    suspend fun lightCheck(stream: Stream): LightVerdict {
        val url = stream.url ?: return LightVerdict.DEAD
        if (isPatchedPlaylist(url)) {
            DiagTrace.log("PROBE", "lightCheck " + DiagTrace.urlPreview(url) + " -> ALIVE (patched playlist)")
            return LightVerdict.ALIVE
        }
        if (!isHttpUrl(url)) {
            DiagTrace.log("PROBE", "lightCheck " + DiagTrace.urlPreview(url) + " -> UNKNOWN (unsupported scheme)")
            return LightVerdict.UNKNOWN
        }
        val verdict = withContext(Dispatchers.IO) {
            runCatching {
                val kind = (FinderRules.classifyStream(stream) as? FinderRules.Verdict.Playable)?.kind
                val adaptive = kind == FinderRules.StreamKind.HLS || kind == FinderRules.StreamKind.DASH
                val range = if (adaptive) null else "bytes=0-${LIGHT_READ_BYTES - 1}"
                lightClient.newCall(request(stream, url, range)).execute().use { response ->
                    val status = response.code
                    when {
                        status == 404 || status == 410 -> LightVerdict.DEAD
                        status !in 200..299 -> LightVerdict.UNKNOWN
                        response.header("Content-Type").orEmpty().lowercase()
                            .startsWith("text/html") -> LightVerdict.DEAD
                        else -> {
                            val body = response.body ?: return@use LightVerdict.UNKNOWN
                            val buf = Buffer()
                            val n = body.source().read(buf, LIGHT_READ_BYTES.toLong())
                            if (n <= 0L) {
                                LightVerdict.UNKNOWN
                            } else {
                                val head = buf.readUtf8(minOf(buf.size, 4096L))
                                    .trimStart('\uFEFF', '\n', '\r', ' ', '\t')
                                when {
                                    head.startsWith("#EXTM3U") -> LightVerdict.ALIVE
                                    head.startsWith("<?xml") || head.startsWith("<MPD") -> LightVerdict.ALIVE
                                    head.startsWith("<") -> LightVerdict.DEAD
                                    head.startsWith("{") &&
                                        head.take(256).contains("\"error\"") -> LightVerdict.DEAD
                                    else -> LightVerdict.ALIVE
                                }
                            }
                        }
                    }
                }
            }.getOrDefault(LightVerdict.UNKNOWN)
        }
        DiagTrace.log("PROBE", "lightCheck " + DiagTrace.urlPreview(url) + " -> " + verdict)
        return verdict
    }

    /**
     * ARVIO warmHttpConnection: a one-byte range request so the TLS session
     * and connection are pooled before a failover needs them.
     */
    suspend fun prewarm(stream: Stream) {
        val url = stream.url ?: return
        if (!isHttpUrl(url)) return
        withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(request(stream, url, "bytes=0-1")).execute().close()
            }
        }
    }

    /**
     * Probe and parse quality renditions (`#EXT-X-STREAM-INF`) from an HLS
     * master playlist (including inline `data:application/vnd.apple.mpegurl`
     * playlists). Uses the same cache as [probe] so manifests aren't fetched twice.
     */
    suspend fun probeVariants(stream: Stream): List<HlsVariant> {
        val url = stream.url ?: return emptyList()
        if (isPatchedPlaylist(url)) {
            val text = HlsManifestParser.decodeInlineHlsText(url) ?: return emptyList()
            val variants = HlsManifestParser.parseVariants(text, url)
            DiagTrace.log("PROBE", "probeVariants inline -> ${variants.size} variants")
            return variants
        }
        val result = probe(stream)
        if (result.variants.isNotEmpty()) return result.variants
        val kind = (FinderRules.classifyStream(stream) as? FinderRules.Verdict.Playable)?.kind
        if (kind != FinderRules.StreamKind.HLS) return result.variants

        // Many extractors hand us an already-selected /720/index.m3u8 media
        // playlist rather than its master. A media playlist cannot declare
        // other renditions, so look for the master beside/above it. Candidates
        // are bounded and only real #EXT-X-STREAM-INF results are returned.
        for (candidate in hlsMasterCandidates(url).take(4)) {
            val discovered = probe(stream.copy(url = candidate))
            if (discovered.variants.isNotEmpty()) {
                DiagTrace.log("PROBE", "probeVariants master=$candidate variants=${discovered.variants.size}")
                return discovered.variants
            }
        }
        return result.variants
    }

    internal fun parseDashVariants(mpdXml: String, finalUrl: String): List<HlsVariant> {
        val attrRe = Regex("""([A-Za-z0-9_:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
        fun attribute(tag: String, name: String): String? {
            for (match in attrRe.findAll(tag)) {
                if (match.groupValues[1].equals(name, ignoreCase = true)) {
                    return match.groupValues[2].ifBlank { match.groupValues[3] }
                }
            }
            return null
        }
        val tagRe = Regex(
            """<(?:[A-Za-z0-9_]+:)?(AdaptationSet|Representation)\b[^>]*>""",
            RegexOption.IGNORE_CASE
        )
        val closeRe = Regex("""</(?:[A-Za-z0-9_]+:)?Representation\s*>""", RegexOption.IGNORE_CASE)
        val baseUrlRe = Regex(
            """<(?:[A-Za-z0-9_]+:)?BaseURL\b[^>]*>(.*?)</(?:[A-Za-z0-9_]+:)?BaseURL\s*>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        var adaptationWidth = 0
        var adaptationHeight = 0
        val out = LinkedHashMap<String, HlsVariant>()
        for (match in tagRe.findAll(mpdXml)) {
            val tag = match.value
            if (match.groupValues[1].equals("AdaptationSet", ignoreCase = true)) {
                adaptationWidth = attribute(tag, "width")?.toIntOrNull() ?: 0
                adaptationHeight = attribute(tag, "height")?.toIntOrNull() ?: 0
                continue
            }
            if (attribute(tag, "mimeType")?.startsWith("audio", ignoreCase = true) == true) continue
            val height = attribute(tag, "height")?.toIntOrNull() ?: adaptationHeight
            if (height in 1..143) continue
            val width = attribute(tag, "width")?.toIntOrNull()
                ?: adaptationWidth.takeIf { it > 0 }
                ?: if (height > 0) height * 16 / 9 else 0
            val bandwidth = attribute(tag, "bandwidth")?.toLongOrNull() ?: 0L
            val blockStart = match.range.last + 1
            val close = if (tag.endsWith("/>")) null else closeRe.find(mpdXml, blockStart)
            val block = close?.let { mpdXml.substring(blockStart, it.range.first) }.orEmpty()
            val baseUrl = baseUrlRe.find(block)?.groupValues?.getOrNull(1)?.trim()
            val variantUrl = baseUrl?.takeIf { it.isNotBlank() }
                ?.let { HlsManifestParser.resolveUrl(finalUrl, it) } ?: finalUrl
            val variant = HlsVariant(
                url = variantUrl,
                width = width,
                height = height,
                bandwidth = bandwidth
            )
            out["${variant.height}x${variant.width}|${variant.bandwidth}"] = variant
        }
        return out.values.sortedWith(
            compareByDescending<HlsVariant> { it.height }
                .thenByDescending { it.effectiveBitrate }
        )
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
                if (adaptive) {
                    // A playlist is small and says nothing about segment speed;
                    // verify it actually looks like a manifest and not an HTML
                    // challenge page or JSON error blob answering HTTP 200.
                    val contentType = response.header("Content-Type").orEmpty().lowercase()
                    if (contentType.startsWith("text/html")) {
                        return@use ProbeResult(ok = false, status = status, ttfbMs = ttfb)
                    }
                    // Read up to 256 kB so multi-quality HLS master playlists with
                    // many #EXT-X-STREAM-INF / #EXT-X-MEDIA entries aren't truncated.
                    source.request(MANIFEST_PROBE_BYTES)
                    val sample = source.buffer.clone().readUtf8(minOf(source.buffer.size, MANIFEST_PROBE_BYTES))
                        .trimStart('\uFEFF', '\n', '\r', ' ', '\t')
                    val looksLikeManifest = when (kind) {
                        FinderRules.StreamKind.HLS -> sample.startsWith("#EXTM3U")
                        FinderRules.StreamKind.DASH -> sample.startsWith("<?xml") || sample.startsWith("<MPD")
                        else -> !sample.startsWith("<")
                    }
                    if (!looksLikeManifest) {
                        return@use ProbeResult(ok = false, status = status, ttfbMs = ttfb)
                    }
                    val finalUrl = response.request.url.toString()
                    val variants = when (kind) {
                        FinderRules.StreamKind.HLS -> HlsManifestParser.parseVariants(sample, finalUrl)
                        FinderRules.StreamKind.DASH -> parseDashVariants(sample, finalUrl)
                        else -> emptyList()
                    }
                    val isMaster = (kind == FinderRules.StreamKind.HLS && HlsManifestParser.isMasterPlaylist(sample)) ||
                        (kind == FinderRules.StreamKind.DASH && variants.size > 1)
                    if (variants.isNotEmpty()) {
                        DiagTrace.log("PROBE", "$kind master variants=${variants.size} [${variants.joinToString { it.resolutionLabel().ifEmpty { "${it.effectiveBitrate / 1000}k" } }}]")
                    }
                    return@use ProbeResult(
                        ok = true,
                        status = status,
                        ttfbMs = ttfb,
                        isMasterPlaylist = isMaster,
                        variants = variants
                    )
                }
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                if (contentType.startsWith("text/html")) return@use ProbeResult(ok = false, status = status, ttfbMs = ttfb)
                val wanted = if (status == 206) SAMPLE_BYTES.toLong() else minOf(SAMPLE_BYTES.toLong(), body.contentLength().takeIf { it > 0 } ?: SAMPLE_BYTES.toLong())
                source.request(wanted)
                val read = minOf(source.buffer.size, wanted)
                val elapsedNs = (System.nanoTime() - firstByteAt).coerceAtLeast(1_000_000)
                val total = totalFrom(response.header("Content-Range"), if (status == 200) body.contentLength() else -1)
                ProbeResult(
                    ok = true,
                    status = status,
                    ttfbMs = ttfb,
                    bytesPerSecond = if (read >= MIN_SAMPLE_BYTES) read * 1_000_000_000 / elapsedNs else -1,
                    totalBytes = total,
                    rangeHonoured = status == 206
                )
            }
        }.getOrElse { ProbeResult(ok = false) }
    }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun isPatchedPlaylist(url: String): Boolean =
        url.startsWith("data:application/vnd.apple.mpegurl", ignoreCase = true)

    private fun request(stream: Stream, url: String, range: String?): Request =
        Request.Builder().url(url).apply {
            stream.requestHeaders.safePlaybackHeaders().forEach { (k, v) -> header(k, v) }
            if (range != null) header("Range", range)
        }.build()

    companion object {
        const val SAMPLE_BYTES = 256 * 1024
        private const val MIN_SAMPLE_BYTES = 32 * 1024L
        // Some CDNs put a large audio/subtitle section before the video
        // renditions. Do not truncate the master before those declarations.
        private const val MANIFEST_PROBE_BYTES = 256 * 1024L
        const val PROBE_TIMEOUT_MS = 4_000L
        /** Light-check bounds: one short ranged read, never a sample. */
        private const val LIGHT_TIMEOUT_MS = 2_500L
        private const val LIGHT_READ_BYTES = 4096
        const val CONCURRENCY = 100
        const val DEFAULT_LIMIT = 100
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
        var lastTouchMs: Long = 0L
    )

    private val hosts = ConcurrentHashMap<String, Record>()

    fun host(url: String?): String =
        runCatching { java.net.URI(url ?: "").host?.lowercase()?.removePrefix("www.") }.getOrNull().orEmpty()

    private fun record(url: String?): Record? {
        val key = host(url)
        if (key.isEmpty()) return null
        return hosts.getOrPut(key) { Record() }.also { it.lastTouchMs = System.currentTimeMillis() }
    }

    fun noteSuccess(url: String?) = synchronized(this) { record(url)?.let { it.ok++ } }
    fun noteFailure(url: String?) = synchronized(this) { record(url)?.let { it.failed++ } }
    fun noteStall(url: String?) = synchronized(this) { record(url)?.let { it.stalled++ } }

    fun noteProbe(url: String, result: ProbeResult) {
        val key = host(url)
        if (key.isEmpty()) return
        if (!result.ok) noteFailure(url)
        // Seek memory by host: a probe the server answered without Range
        // (200, not 206) means this host restarts on seek — remember it
        // before the viewer ever presses skip.
        if (result.ok) seekableHosts[key] = result.rangeHonoured
    }

    private val seekableHosts = ConcurrentHashMap<String, Boolean>()

    fun noteSeek(url: String?, honoured: Boolean) {
        val key = host(url)
        if (key.isEmpty()) return
        seekableHosts[key] = honoured
    }

    fun seekable(url: String?): Boolean? {
        val key = host(url)
        return if (key.isEmpty()) null else seekableHosts[key]
    }

    /**
     * Positive is good. Bounded, so one host cannot dominate the ranking
     * forever — and reputation fades with a half-life, so a host that
     * failed a while ago counts for less and can win its way back.
     */
    fun score(url: String?): Int = synchronized(this) {
        val key = host(url)
        if (key.isEmpty()) return 0
        val r = hosts[key] ?: return 0
        val ageMs = (System.currentTimeMillis() - r.lastTouchMs).coerceAtLeast(0L)
        if (ageMs > DECAY_HALF_LIFE_MS * 4) return 0
        val raw = r.ok * 10 - r.failed * 25 - r.stalled * 15
        val decayed = (raw * 0.5.pow(ageMs.toDouble() / DECAY_HALF_LIFE_MS.toDouble())).toInt()
        decayed.coerceIn(-60, 30)
    }

    /**
     * At or below this score a host is treated as known-bad this session.
     * Two failures (-50 <= -40) instead of a single blip (-25).
     */
    const val KNOWN_BAD_SCORE = -40

    private const val DECAY_HALF_LIFE_MS = 10 * 60_000L

    fun reset() {
        hosts.clear()
        seekableHosts.clear()
    }
}
