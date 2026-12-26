package dev.nova.tv.finder.engines

import dev.nova.tv.data.remote.HttpClient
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Pool Probe Engine B — Deep Content-Truth Verifier.
 *
 * Inspects candidates that passed [PoolFastReachEngine] to reject parked
 * domains, empty/broken `.js` provider scripts, HTML error shells, and dead
 * API responses before they count as "alive" in the pool.
 */
class PoolDeepProbeEngine(
    private val fetcher: BodyFetcher,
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
        fetcher = OkHttpBodyFetcher(http.okHttp, timeoutMs),
        concurrency = concurrency,
        perHostConcurrency = perHostConcurrency,
        timeoutMs = timeoutMs
    )

    enum class Verdict {
        VERIFIED_ALIVE,
        BOT_WALLED,
        PARKED_OR_FAKE,
        DEAD,
        TIMEOUT
    }

    data class DeepResult(
        val entry: ServerPoolEngine.Entry,
        val url: String,
        val verdict: Verdict,
        val httpCode: Int = 0,
        val latencyMs: Long = 0L,
        val reason: String = ""
    )

    interface BodyFetcher {
        suspend fun fetchSample(url: String, maxBytes: Int): SampleResponse
    }

    data class SampleResponse(
        val code: Int,
        val body: String = "",
        val contentType: String = "",
        val latencyMs: Long = 0L,
        val timedOut: Boolean = false,
        val error: String = ""
    )

    suspend fun verifyBatch(
        candidates: List<PoolFastReachEngine.Result>,
        onEach: suspend (DeepResult) -> Unit = {}
    ): List<DeepResult> = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope emptyList()
        val globalGate = Semaphore(concurrency.coerceAtLeast(1))
        val hostGates = ConcurrentHashMap<String, Semaphore>()
        candidates.map { reach ->
            async(Dispatchers.IO) {
                val url = reach.probeUrl
                if (reach.status == PoolFastReachEngine.Status.BOT_PROTECTED) {
                    val res = DeepResult(reach.entry, url, Verdict.BOT_WALLED, reach.httpCode, reach.latencyMs, "bot wall ${reach.httpCode}")
                    onEach(res)
                    return@async res
                }
                val host = ServerPoolEngine.hostOf(url).ifBlank { "_unknown" }
                val hostGate = hostGates.computeIfAbsent(host) { Semaphore(perHostConcurrency.coerceAtLeast(1)) }
                val res = globalGate.withPermit {
                    hostGate.withPermit {
                        val started = System.nanoTime()
                        val sample = withTimeoutOrNull(timeoutMs + 1_000L) {
                            fetcher.fetchSample(url, MAX_SAMPLE_BYTES)
                        } ?: SampleResponse(code = 0, timedOut = true, latencyMs = timeoutMs, error = "timeout")
                        val ms = if (sample.latencyMs > 0) sample.latencyMs
                            else ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
                        evaluate(reach.entry, url, sample, ms)
                    }
                }
                onEach(res)
                res
            }
        }.awaitAll()
    }

    private fun evaluate(
        entry: ServerPoolEngine.Entry,
        url: String,
        sample: SampleResponse,
        latencyMs: Long
    ): DeepResult {
        if (sample.timedOut) return DeepResult(entry, url, Verdict.TIMEOUT, 0, latencyMs, "timeout")
        val code = sample.code
        if (code == 403 || code == 429 || code == 503) {
            return DeepResult(entry, url, Verdict.BOT_WALLED, code, latencyMs, "protected http $code")
        }
        if (code !in 200..399) {
            return DeepResult(entry, url, Verdict.DEAD, code, latencyMs, sample.error.ifBlank { "http $code" })
        }
        val body = sample.body
        val low = body.lowercase()
        if (code == 403 && CHALLENGE_MARKERS.any { low.contains(it) }) {
            return DeepResult(entry, url, Verdict.BOT_WALLED, code, latencyMs, "cloudflare challenge")
        }
        if (PARKED_MARKERS.any { low.contains(it) }) {
            return DeepResult(entry, url, Verdict.PARKED_OR_FAKE, code, latencyMs, "parked domain")
        }
        val isJs = url.substringBefore('?').substringBefore('#').lowercase().endsWith(".js")
        if (isJs) {
            if (body.length < 40 || !JS_PROVIDER_MARKERS.any { low.contains(it) }) {
                return DeepResult(entry, url, Verdict.PARKED_OR_FAKE, code, latencyMs, "invalid js provider")
            }
            return DeepResult(entry, url, Verdict.VERIFIED_ALIVE, code, latencyMs, "js ok")
        }
        if (low.contains("404 not found") || low.contains("page not found") && body.length < 4_000) {
            return DeepResult(entry, url, Verdict.DEAD, code, latencyMs, "soft 404")
        }
        return DeepResult(entry, url, Verdict.VERIFIED_ALIVE, code, latencyMs, "verified ${code}")
    }

    class OkHttpBodyFetcher(
        baseClient: OkHttpClient,
        timeoutMs: Long
    ) : BodyFetcher {
        private val client = baseClient.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 500L, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()

        override suspend fun fetchSample(url: String, maxBytes: Int): SampleResponse = withContext(Dispatchers.IO) {
            val started = System.nanoTime()
            runCatching {
                val req = Request.Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", WebsiteRules.BROWSER_UA)
                    .header("Accept", "text/html,application/json,application/javascript,*/*;q=0.8")
                    .header("Range", "bytes=0-${maxBytes - 1}")
                    .build()
                client.newCall(req).execute().use { resp ->
                    val source = resp.body?.source()
                    val bytes = if (source != null) {
                        source.request(maxBytes.toLong())
                        val take = minOf(source.buffer.size, maxBytes.toLong())
                        source.buffer.readByteArray(take)
                    } else ByteArray(0)
                    val ms = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
                    SampleResponse(
                        code = resp.code,
                        body = String(bytes, Charsets.UTF_8),
                        contentType = resp.header("Content-Type").orEmpty(),
                        latencyMs = ms
                    )
                }
            }.getOrElse { err ->
                val ms = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
                val isTimeout = err is java.net.SocketTimeoutException || err is java.io.InterruptedIOException
                SampleResponse(
                    code = 0,
                    latencyMs = ms,
                    timedOut = isTimeout,
                    error = err.javaClass.simpleName
                )
            }
        }
    }

    companion object {
        const val DEFAULT_CONCURRENCY = 12
        const val DEFAULT_PER_HOST = 2
        const val DEFAULT_TIMEOUT_MS = 6_000L
        const val MAX_SAMPLE_BYTES = 16 * 1024

        private val PARKED_MARKERS = listOf(
            "sedoparking", "parkingcrew", "bodis.com", "dan.com/buy", "dan.com", "hugedomains",
            "afternic", "domain is for sale", "buy this domain", "this domain is parked",
            "namecheap parking", "godaddy.com/domainsearch"
        )

        private val CHALLENGE_MARKERS = listOf(
            "just a moment", "_cf_chl_opt", "cf-browser-verification", "cf_chl_prog"
        )

        private val JS_PROVIDER_MARKERS = listOf(
            "getstreams", "module.exports", "export ", "exports.", "fetch(", "axios", "async function"
        )
    }
}
