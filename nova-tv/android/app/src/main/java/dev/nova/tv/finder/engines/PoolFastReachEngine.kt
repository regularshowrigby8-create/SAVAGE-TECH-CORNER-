package dev.nova.tv.finder.engines

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.website.WebsiteRules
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
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Pool Probe Engine A — High-Concurrency Fast Reachability Engine.
 *
 * Sweeps hundreds/thousands of [ServerPoolEngine.Entry] rows quickly using
 * `HEAD` (with lightweight ranged `GET` fallback when `HEAD` returns 405/403/501)
 * under bounded global + per-host concurrency caps. Separates reachable and
 * bot-protected hosts from genuinely dead/timeout/invalid entries BEFORE the
 * heavier [PoolDeepProbeEngine] inspects content.
 */
class PoolFastReachEngine(
    private val transport: ReachTransport,
    private val concurrency: Int = DEFAULT_CONCURRENCY,
    private val perHostConcurrency: Int = DEFAULT_PER_HOST,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS
) {
    constructor(
        http: HttpClient,
        concurrency: Int = DEFAULT_CONCURRENCY,
        perHostConcurrency: Int = DEFAULT_PER_HOST,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ) : this(
        transport = OkHttpReachTransport(http.okHttp, timeoutMs),
        concurrency = concurrency,
        perHostConcurrency = perHostConcurrency,
        timeoutMs = timeoutMs
    )

    enum class Status {
        REACHABLE,
        BOT_PROTECTED,
        DEAD,
        TIMEOUT,
        INVALID_URL
    }

    data class Result(
        val entry: ServerPoolEngine.Entry,
        val probeUrl: String,
        val status: Status,
        val httpCode: Int = 0,
        val latencyMs: Long = 0L,
        val contentType: String = "",
        val detail: String = ""
    )

    interface ReachTransport {
        suspend fun check(url: String): RawResponse
    }

    data class RawResponse(
        val code: Int,
        val contentType: String = "",
        val latencyMs: Long = 0L,
        val timedOut: Boolean = false,
        val error: String = ""
    )

    /** Probes all [entries] in parallel with global + per-host semaphores. */
    suspend fun probeBatch(
        entries: List<ServerPoolEngine.Entry>,
        onEach: suspend (Result) -> Unit = {}
    ): List<Result> = coroutineScope {
        if (entries.isEmpty()) return@coroutineScope emptyList()
        val globalGate = Semaphore(concurrency.coerceAtLeast(1))
        val hostGates = ConcurrentHashMap<String, Semaphore>()
        entries.map { entry ->
            async(Dispatchers.IO) {
                val url = selectProbeUrl(entry)
                if (url.isBlank()) {
                    val res = Result(entry, "", Status.INVALID_URL, detail = "missing/blocked url")
                    onEach(res)
                    return@async res
                }
                val host = ServerPoolEngine.hostOf(url).ifBlank { "_unknown" }
                val hostGate = hostGates.computeIfAbsent(host) { Semaphore(perHostConcurrency.coerceAtLeast(1)) }
                val res = globalGate.withPermit {
                    hostGate.withPermit {
                        val started = System.nanoTime()
                        val raw = withTimeoutOrNull(timeoutMs + 1_000L) {
                            transport.check(url)
                        } ?: RawResponse(code = 0, timedOut = true, latencyMs = timeoutMs, error = "timeout")
                        val ms = if (raw.latencyMs > 0) raw.latencyMs
                            else ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
                        classify(entry, url, raw, ms)
                    }
                }
                onEach(res)
                res
            }
        }.awaitAll()
    }

    private fun classify(
        entry: ServerPoolEngine.Entry,
        url: String,
        raw: RawResponse,
        latencyMs: Long
    ): Result {
        if (raw.timedOut) {
            return Result(entry, url, Status.TIMEOUT, 0, latencyMs, raw.contentType, "timeout")
        }
        val code = raw.code
        return when {
            code in 200..399 -> Result(entry, url, Status.REACHABLE, code, latencyMs, raw.contentType, "http $code")
            code == 403 || code == 429 || code == 503 ->
                Result(entry, url, Status.BOT_PROTECTED, code, latencyMs, raw.contentType, "http $code (protected)")
            code == 401 || code == 404 || code == 410 || code >= 500 || code <= 0 ->
                Result(entry, url, Status.DEAD, code, latencyMs, raw.contentType, raw.error.ifBlank { "http $code" })
            else -> Result(entry, url, Status.REACHABLE, code, latencyMs, raw.contentType, "http $code")
        }
    }

    class OkHttpReachTransport(
        baseClient: OkHttpClient,
        timeoutMs: Long
    ) : ReachTransport {
        private val client = baseClient.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 500L, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()

        override suspend fun check(url: String): RawResponse = withContext(Dispatchers.IO) {
            val started = System.nanoTime()
            runCatching {
                val headReq = Request.Builder()
                    .url(url)
                    .head()
                    .header("User-Agent", WebsiteRules.BROWSER_UA)
                    .build()
                var code: Int
                var ctype: String
                client.newCall(headReq).execute().use { resp ->
                    code = resp.code
                    ctype = resp.header("Content-Type").orEmpty()
                }
                // Many streaming CDNs/providers reject HEAD — retry with tiny ranged GET.
                if (code == 400 || code == 403 || code == 405 || code == 501 || code >= 500) {
                    val getReq = Request.Builder()
                        .url(url)
                        .get()
                        .header("User-Agent", WebsiteRules.BROWSER_UA)
                        .header("Range", "bytes=0-1023")
                        .build()
                    client.newCall(getReq).execute().use { resp ->
                        code = resp.code
                        ctype = resp.header("Content-Type").orEmpty()
                    }
                }
                val ms = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
                RawResponse(code = code, contentType = ctype, latencyMs = ms)
            }.getOrElse { err ->
                val ms = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
                val isTimeout = err is java.net.SocketTimeoutException || err is java.io.InterruptedIOException
                RawResponse(
                    code = 0,
                    latencyMs = ms,
                    timedOut = isTimeout,
                    error = err.javaClass.simpleName
                )
            }
        }
    }

    companion object {
        const val DEFAULT_CONCURRENCY = 100
        const val DEFAULT_PER_HOST = 4
        const val DEFAULT_TIMEOUT_MS = 3_500L

        /** Picks the best safe public HTTPS/HTTP probe URL for an entry. */
        fun selectProbeUrl(entry: ServerPoolEngine.Entry): String {
            val candidates = listOf(
                entry.homeUrl,
                entry.movieUrl.replace("{tmdb}", "550").replace("{s}", "1").replace("{e}", "1"),
                entry.tvUrl.replace("{tmdb}", "1396").replace("{s}", "1").replace("{e}", "1")
            )
            for (raw in candidates) {
                val trimmed = raw.trim()
                if (trimmed.isBlank()) continue
                val safe = FinderRules.publicHttpsUrl(trimmed)
                if (safe.isNotEmpty()) return safe
                // Allow explicit public http:// only if valid host & non-private.
                val uri = runCatching { URI(trimmed) }.getOrNull() ?: continue
                val host = uri.host?.lowercase().orEmpty()
                if (uri.scheme.equals("http", true) && host.isNotEmpty() &&
                    !host.equals("localhost") && !host.endsWith(".local") && !FinderRules.isIpLiteral(host)
                ) return trimmed
            }
            return ""
        }
    }
}
