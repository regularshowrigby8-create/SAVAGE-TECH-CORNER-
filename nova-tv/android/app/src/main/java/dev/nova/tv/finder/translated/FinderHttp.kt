package dev.nova.tv.finder.translated

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.FinderBlockClassifier
import dev.nova.tv.finder.FinderBlockReason
import dev.nova.tv.finder.retryAfterDelayMillis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlin.random.Random

/**
 * One HTTP response. [body] holds at most the caller's requested read limit.
 */
class Resp(
    val status: Int,
    val url: String,
    val headers: Map<String, String>,
    val body: ByteArray
) {
    val text: String get() = String(body, Charsets.UTF_8)
    val blockReason: FinderBlockReason? get() = FinderBlockClassifier.classify(status, headers, text)

    /** Parsed body or null; never throws. */
    fun json(): JsonElement? = runCatching { Json.parseToJsonElement(text) }.getOrNull()
}

/**
 * Shared session: per-host fairness, bounded retries, and explicit reporting of
 * access-control responses.
 *
 * The request path uses a global semaphore, a per-host semaphore, a 60-second
 * circuit breaker, a shared HTTP cookie jar, and capped exponential backoff.
 * `Retry-After` is honored for both delta-seconds and HTTP-date values. A
 * detected CAPTCHA or browser challenge is returned immediately and parked;
 * it is not solved or retried with copied browser-clearance cookies.
 * `prime` warms ordinary HTTP cookies, while `auth` can rotate configured
 * GitHub API tokens (empty by default on Android).
 *
 * Every URL is checked with [HttpClient.isAllowedUrl] before it is requested,
 * and the shared OkHttp network interceptor re-checks every redirect hop.
 */
class FinderHttp(
    baseClient: OkHttpClient,
    concurrency: Int,
    private val hostPermits: Int = 3,
    var delaySeconds: Double = 0.35,
    private val ghTokens: List<String> = emptyList(),
    private val cors: Boolean = false,
    private val fingerprint: FinderFingerprint = FinderFingerprint()
) {
    /**
     * Retains cookies received through ordinary HTTP `Set-Cookie` responses and
     * replays them according to OkHttp's domain, path, secure and expiry rules.
     * This store is separate from Android WebView's CookieManager; it does not
     * import challenge cookies or bypass a CAPTCHA.
     *
     * Declared *before* [client] on purpose: Kotlin initialises properties in
     * declaration order, so `.cookieJar(jar)` below would otherwise capture a
     * null field.
     */
    private val jar = MemoryCookieJar()

    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .cookieJar(jar)
        .build()

    val okHttp: OkHttpClient get() = client
    val fp: FinderFingerprint get() = fingerprint

    private val sem = Semaphore(concurrency)
    private val hostSem = HashMap<String, Semaphore>()
    private val breaker = HashMap<String, Long>()
    private val lock = Any()
    val stats = HashMap<String, Int>()
    private var ghIndex = 0

    private fun hs(host: String): Semaphore = synchronized(lock) {
        hostSem.getOrPut(host) { Semaphore(hostPermits) }
    }

    fun tripped(host: String): Boolean = synchronized(lock) {
        (breaker[host] ?: 0L) > System.nanoTime()
    }

    /** Park a hostile host for 60 s instead of hammering it. */
    fun trip(host: String) {
        synchronized(lock) { breaker[host] = System.nanoTime() + 60_000_000_000L }
    }

    private suspend fun backoff(attempt: Int, status: Int, headers: Map<String, String>) {
        if (status == 429 || status == 503) {
            val retryAfter = headers.entries.firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }?.value
            retryAfterDelayMillis(retryAfter)?.let { delay(it); return }
        }
        delay((((2.0.pow(attempt)) * 0.8 + Random.nextDouble()) * 1000.0).toLong())
    }

    /** Rotate GitHub tokens across calls; anonymous when none is configured. */
    fun auth(url: String): Map<String, String> {
        if ("api.github.com" in url && ghTokens.isNotEmpty()) {
            val tok = ghTokens[ghIndex % ghTokens.size]
            ghIndex += 1
            return mapOf(
                "Authorization" to "Bearer $tok",
                "X-GitHub-Api-Version" to "2022-11-28"
            )
        }
        return emptyMap()
    }

    fun headers(url: String, referer: String?): Map<String, String> =
        if (cors) fingerprint.headersCors(url, referer) else fingerprint.headersDocument(url, referer)

    /** Retry transient network/rate-limit failures; return access challenges for diagnosis. */
    suspend fun get(
        url: String,
        referer: String? = null,
        tries: Int = 3,
        timeoutMs: Long = 20_000L,
        read: Int = 65_536,
        allowRedirects: Boolean = true
    ): Resp? {
        val host = FinderHelpers.hostOf(url)
        if (host.isEmpty() || tripped(host) || !HttpClient.isAllowedUrl(url)) return null
        var last: Resp? = null
        sem.withPermit {
            hs(host).withPermit {
                delay((delaySeconds * Random.nextDouble(0.4, 1.6) * 1000).toLong())
                for (attempt in 0 until tries) {
                    try {
                        val resp = withContext(Dispatchers.IO) { execute(url, referer, read, timeoutMs) }
                        synchronized(lock) {
                            stats[resp.status.toString()] = (stats[resp.status.toString()] ?: 0) + 1
                            resp.blockReason?.let { reason ->
                                val key = "blocked:${reason.name.lowercase()}"
                                stats[key] = (stats[key] ?: 0) + 1
                            }
                        }
                        if (resp.blockReason == FinderBlockReason.CAPTCHA_REQUIRED ||
                            resp.blockReason == FinderBlockReason.BROWSER_CHALLENGE ||
                            resp.blockReason == FinderBlockReason.ACCESS_DENIED
                        ) {
                            trip(host)
                            return resp
                        }
                        if (resp.status == 429 || resp.status == 503) {
                            last = resp
                            backoff(attempt, resp.status, resp.headers)
                            continue
                        }
                        return resp
                    } catch (e: IOException) {
                        last = Resp(0, url, emptyMap(), ByteArray(0))
                        delay((((2.0.pow(attempt)) + Random.nextDouble()) * 1000.0).toLong())
                    }
                }
                trip(host)
                return last
            }
        }
    }

    private fun execute(url: String, referer: String?, read: Int, timeoutMs: Long): Resp {
        val builder = Request.Builder().url(url)
        headers(url, referer).forEach { (k, v) -> builder.header(k, v) }
        auth(url).forEach { (k, v) -> builder.header(k, v) }
        val call = client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build().newCall(builder.build())
        call.execute().use { response ->
            val body = response.body
            val bytes = if (body == null) ByteArray(0) else readUpTo(body.source(), read)
            val hdrs = response.headers.toMultimap().mapValues { it.value.firstOrNull().orEmpty() }
            return Resp(response.code, response.request.url.toString(), hdrs, bytes)
        }
    }

    private fun readUpTo(source: okio.BufferedSource, max: Int): ByteArray {
        val buf = Buffer()
        while (buf.size < max && !source.exhausted()) {
            val n = source.read(buf, minOf(max - buf.size, 8192L))
            if (n == -1L) break
        }
        return buf.readByteArray()
    }

    /** Warm cookies for a site and return its final origin (redirect-safe). */
    suspend fun prime(base: String): String? {
        val r = get(base, tries = 2)
        return if (r != null && r.status < 400) FinderHelpers.originOf(r.url) else null
    }

    /**
     * Open a streaming response for the byte-level probers.
     * Returns (status, headers, finalUrl, source) or null when the URL is
     * blocked / the host is tripped. The caller reads [source] chunk by
     * chunk, exactly like `async with session.get(...) as r: r.content.read`.
     */
    suspend fun openStream(
        url: String,
        referer: String?,
        timeoutMs: Long = 25_000L
    ): StreamHandle? {
        val host = FinderHelpers.hostOf(url)
        if (host.isEmpty() || tripped(host) || !HttpClient.isAllowedUrl(url)) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val builder = Request.Builder().url(url)
                headers(url, referer).forEach { (k, v) -> builder.header(k, v) }
                val call = client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build().newCall(builder.build())
                val response = call.execute()
                val hdrs = response.headers.toMultimap().mapValues { it.value.firstOrNull().orEmpty() }
                StreamHandle(response.code, response.request.url.toString(), hdrs, response.body?.source(), response)
            }.getOrNull()
        }
    }

    class StreamHandle(
        val status: Int,
        val url: String,
        val headers: Map<String, String>,
        val source: okio.BufferedSource?,
        private val response: okhttp3.Response
    ) {
        fun close() = runCatching { response.close() }
    }
}

/**
 * In-memory cookie store for one [FinderHttp] session.
 *
 * Mirrors what `aiohttp.ClientSession` gives the Python scripts for free:
 * Set-Cookie responses are remembered and replayed on later requests to the
 * same host, including while following redirects and inside the byte-level
 * probe. Domain and path matching are delegated to OkHttp's [Cookie] so the
 * usual rules (`Domain`, `Path`, `Secure`, `HttpOnly`, expiry) are honoured.
 *
 * Deliberately memory-only: the finder's cookies are throwaway session
 * identifiers for hosts it is crawling, so nothing is written to disk. The jar
 * is bounded by [MAX_PER_HOST] so a hostile host cannot grow it without limit.
 */
internal class MemoryCookieJar : CookieJar {

    private val lock = Any()
    private val cookies = ArrayList<Cookie>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = synchronized(lock) {
        for (cookie in cookies) {
            this.cookies.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
            this.cookies += cookie
        }
        // Evict the oldest entry for any host that grew past the cap.
        val over = this.cookies.groupBy { it.domain }.filterValues { it.size > MAX_PER_HOST }
        if (over.isNotEmpty()) {
            val keep = HashSet<Cookie>()
            for ((_, group) in over) keep += group.sortedBy { it.expiresAt }.takeLast(MAX_PER_HOST)
            val dropped = over.values.flatten().filterNot { it in keep }.toSet()
            this.cookies.removeAll { it in dropped }
        }
        // Drop expired entries as they are noticed, rather than growing forever.
        val now = System.currentTimeMillis()
        this.cookies.removeAll { it.expiresAt < now }
        Unit
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(lock) {
        val now = System.currentTimeMillis()
        this.cookies.removeAll { it.expiresAt < now }
        this.cookies.filter { it.matches(url) }
    }

    private companion object {
        const val MAX_PER_HOST = 64
    }
}
