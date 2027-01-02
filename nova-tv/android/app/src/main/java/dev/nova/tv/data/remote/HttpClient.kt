package dev.nova.tv.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import dev.nova.tv.player.PlayFirstMetrics

/**
 * Hybrid CookieJar mirroring Streamflix Reborn (`git.gay/streamflix-reborn2/streamflix`
 * `NetworkClient.kt`): bridges OkHttp cookies with Android WebView's [android.webkit.CookieManager]
 * so Cloudflare (`cf_clearance`) and session cookies solved in [EmbedWebProtocols] flow
 * automatically into OkHttp extractors and ExoPlayer playback.
 *
 * Falls back transparently to pure in-memory storage on JVM unit tests (where Android's
 * `CookieManager` is unavailable).
 */
internal class SessionCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableList<Cookie>>()
    private val webCookieManager: android.webkit.CookieManager? by lazy {
        runCatching { android.webkit.CookieManager.getInstance() }.getOrNull()
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val now = System.currentTimeMillis()
        for (cookie in cookies) {
            val bucket = store.computeIfAbsent(cookie.domain.lowercase()) { ArrayList() }
            synchronized(bucket) {
                bucket.removeAll { existing ->
                    existing.expiresAt <= now ||
                        (existing.name == cookie.name &&
                            existing.domain.equals(cookie.domain, ignoreCase = true) &&
                            existing.path == cookie.path)
                }
                if (cookie.expiresAt > now) {
                    bucket.add(cookie)
                }
            }
        }
        val cm = webCookieManager ?: return
        runCatching {
            val urlStr = url.toString()
            for (cookie in cookies) {
                cm.setCookie(urlStr, cookie.toString())
            }
            cm.flush()
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val host = url.host.lowercase()
        val byName = LinkedHashMap<String, Cookie>()
        // 1. Seed from Android WebView CookieManager (picks up cf_clearance solved in WebView).
        webCookieManager?.let { cm ->
            runCatching {
                val raw = cm.getCookie(url.toString())
                if (!raw.isNullOrBlank()) {
                    for (pair in raw.split(";")) {
                        val trimmed = pair.trim()
                        if (trimmed.isEmpty()) continue
                        Cookie.parse(url, trimmed)?.let { byName[it.name] = it }
                    }
                }
            }
        }
        // 2. Overlay in-memory RFC-6265 jar (more recent OkHttp responses win).
        for ((domain, bucket) in store) {
            if (host != domain && !host.endsWith(".$domain")) continue
            synchronized(bucket) {
                bucket.removeAll { it.expiresAt <= now }
                for (cookie in bucket) {
                    if (cookie.matches(url)) byName[cookie.name] = cookie
                }
            }
        }
        return byName.values.toList()
    }
}

/**
 * Small HTTP layer over OkHttp.
 *
 * Addon feeds are attacker-controlled input, so this class is the place the
 * safety rules live: scheme and host are checked before every request, bodies are
 * size-capped, and transient failures are retried with backoff.
 *
 * Streamflix's contract: every extractor hop speaks with a browser User-Agent
 * and shares one cookie jar across the handshake chain. Callers that need a
 * different User-Agent (e.g. addon finders) pass it explicitly in headers.
 */
class HttpClient internal constructor(
    private val userAgent: String,
    private val maxBytes: Long,
    private val urlGuard: (String) -> Boolean,
    private val dns: okhttp3.Dns,
    private val mockInterceptor: okhttp3.Interceptor? = null
) {
    constructor(
        userAgent: String = SF_BROWSER_UA,
        maxBytes: Long = 8L * 1024 * 1024
    ) : this(userAgent, maxBytes, ::isAllowedUrl, NovaDns)

    /**
     * Separate connection pools (ARVIO OkHttpProvider parity) so 100 concurrent
     * scraper probes can never starve live HLS video segments or poster images.
     */
    private val sharedCookieJar = SessionCookieJar()
    private val scraperPool = okhttp3.ConnectionPool(100, 5, TimeUnit.MINUTES)
    private val playbackPool = okhttp3.ConnectionPool(32, 5, TimeUnit.MINUTES)
    private val imagePool = okhttp3.ConnectionPool(8, 30, TimeUnit.SECONDS)

    private val noCacheErrorsInterceptor = okhttp3.Interceptor { chain ->
        val response = chain.proceed(chain.request())
        if (response.isSuccessful) response
        else response.newBuilder().header("Cache-Control", "no-store").build()
    }

    /**
     * Shared with scraper/API callers (large pool + dispatcher for wide sweeps).
     * Redirects re-run [urlGuard] on every hop so a public host cannot 302 to
     * a private/loopback address.
     */
    val okHttp: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(sharedCookieJar)
        .socketFactory(NoDelaySocketFactory)
        .connectionSpecs(
            listOf(
                okhttp3.ConnectionSpec.Builder(okhttp3.ConnectionSpec.MODERN_TLS)
                    .tlsVersions(
                        okhttp3.TlsVersion.TLS_1_3,
                        okhttp3.TlsVersion.TLS_1_2,
                        okhttp3.TlsVersion.TLS_1_1,
                        okhttp3.TlsVersion.TLS_1_0
                    )
                    .build(),
                okhttp3.ConnectionSpec.COMPATIBLE_TLS,
                okhttp3.ConnectionSpec.CLEARTEXT
            )
        )
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .connectionPool(scraperPool)
        .dispatcher(Dispatcher().apply { maxRequests = 256; maxRequestsPerHost = 20 })
        .dns(dns)
        .retryOnConnectionFailure(true)
        .addInterceptor(noCacheErrorsInterceptor)
        // Play-first harness metric: count actual HTTP requests (including
        // retries and redirect hops) made by the scraper lane, never ExoPlayer
        // playback traffic (playbackHttp inherits this interceptor but its
        // requests do not carry HTTP_TAG).
        .addNetworkInterceptor { chain ->
            if (PlayFirstMetrics.countHttp &&
                chain.request().tag(String::class.java) == PlayFirstMetrics.HTTP_TAG
            ) {
                PlayFirstMetrics.addHttpRequest()
            }
            chain.proceed(chain.request())
        }
        // Streamflix Reborn (git.gay NetworkClient.kt) browser-parity headers:
        // fill Accept / Accept-Language / Sec-Fetch-* ONLY when unset, and never
        // force document/navigate headers onto CORS calls or media segments.
        .addInterceptor { chain ->
            val orig = chain.request()
            val path = orig.url.encodedPath.lowercase()
            val isMedia = orig.header("Range") != null ||
                path.endsWith(".m3u8") || path.endsWith(".mpd") ||
                path.endsWith(".ts") || path.endsWith(".m4s") ||
                path.endsWith(".mp4") || path.endsWith(".mkv") ||
                path.endsWith(".vtt") || path.endsWith(".srt") ||
                path.endsWith(".aac")
            val isCors = orig.header("Sec-Fetch-Mode") == "cors" ||
                orig.header("Sec-Fetch-Dest") == "empty" ||
                orig.method != "GET" ||
                path.contains("/api/") ||
                path.endsWith(".json")
            val b = orig.newBuilder()
            if (!isMedia) {
                if (orig.header("Accept") == null) {
                    b.header(
                        "Accept",
                        if (isCors) "application/json, text/plain, */*"
                        else "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"
                    )
                }
                if (orig.header("Accept-Language") == null) {
                    b.header("Accept-Language", "en-US,en;q=0.9")
                }
                if (!isCors) {
                    if (orig.header("Sec-Fetch-Dest") == null) b.header("Sec-Fetch-Dest", "document")
                    if (orig.header("Sec-Fetch-Mode") == null) b.header("Sec-Fetch-Mode", "navigate")
                    if (orig.header("Sec-Fetch-Site") == null) b.header("Sec-Fetch-Site", "none")
                    if (orig.header("Upgrade-Insecure-Requests") == null) b.header("Upgrade-Insecure-Requests", "1")
                } else {
                    if (orig.header("Sec-Fetch-Dest") == null) b.header("Sec-Fetch-Dest", "empty")
                    if (orig.header("Sec-Fetch-Mode") == null) b.header("Sec-Fetch-Mode", "cors")
                }
            }
            chain.proceed(b.build())
        }
        .apply { if (mockInterceptor != null) addInterceptor(mockInterceptor) }
        .addNetworkInterceptor { chain ->
            val url = chain.request().url.toString()
            if (!urlGuard(url)) throw HttpFailure("refused unsafe redirect: $url")
            chain.proceed(chain.request())
        }
        .build()

    /**
     * Dedicated ExoPlayer / preloader client (shares cookies & TLS specs,
     * isolated pool + dispatcher + NoDelaySocketFactory so scraping never
     * stalls live HLS playback).
     */
    val playbackHttp: OkHttpClient by lazy {
        okHttp.newBuilder()
            .connectionPool(playbackPool)
            .dispatcher(Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 12 })
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Dedicated artwork client for Coil (ARVIO OkHttpProvider parity: short 10s
     * timeouts + isolated pool so dead scrapers never freeze poster grids).
     */
    val imageHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .socketFactory(NoDelaySocketFactory)
            .connectionPool(imagePool)
            .dispatcher(Dispatcher().apply { maxRequests = 32; maxRequestsPerHost = 12 })
            .dns(dns)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor(noCacheErrorsInterceptor)
            .addNetworkInterceptor { chain ->
                val url = chain.request().url.toString()
                if (!urlGuard(url)) throw HttpFailure("refused unsafe redirect: $url")
                chain.proceed(chain.request())
            }
            .build()
    }

    /** Call after changing DNS provider so stale pooled sockets reconnect cleanly. */
    fun evictPools() {
        runCatching { scraperPool.evictAll() }
        runCatching { playbackPool.evictAll() }
        runCatching { imagePool.evictAll() }
    }

    private val client get() = okHttp

    val agent: String get() = userAgent

    /** Thrown for anything the caller should surface to the user. */
    class HttpFailure(message: String, val status: Int? = null) : IOException(message)

    /**
     * GET a text body.
     *
     * [attempts] and [limitBytes] exist for the source finder, which probes
     * dozens of unknown hosts: one try each, and a manifest larger than
     * 160 kB is not a manifest.
     */
    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        attempts: Int = MAX_ATTEMPTS,
        limitBytes: Long = maxBytes
    ): String =
        withContext(Dispatchers.IO) {
            if (!urlGuard(url)) throw HttpFailure("refused unsafe url: $url")
            var lastError: IOException? = null
            repeat(attempts.coerceIn(1, MAX_ATTEMPTS)) { attempt ->
                try {
                    return@withContext execute(url, headers, limitBytes)
                } catch (error: HttpFailure) {
                    // 4xx other than 429 is not worth retrying.
                    if (error.status != null && error.status in 400..499 && error.status != 429) throw error
                    lastError = error
                } catch (error: IOException) {
                    lastError = error
                }
                if (attempt < attempts - 1) delay(backoffMillis(attempt))
            }
            val err = lastError ?: HttpFailure("request failed: $url")
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", "request failed " + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> " + err.javaClass.simpleName + ": " + err.message)
            throw err
        }

    /**
     * POST a UTF-8 JSON body (the embed services' decrypt round-trips,
     * e.g. Videasy). Same safety rules and retry shape as [get].
     */
    suspend fun post(
        url: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
        attempts: Int = MAX_ATTEMPTS,
        limitBytes: Long = maxBytes
    ): String =
        withContext(Dispatchers.IO) {
            if (!urlGuard(url)) throw HttpFailure("refused unsafe url: $url")
            var lastError: IOException? = null
            repeat(attempts.coerceIn(1, MAX_ATTEMPTS)) { attempt ->
                try {
                    return@withContext execute(
                        url, headers, limitBytes,
                        requestBody = body.toRequestBody("application/json".toMediaTypeOrNull())
                    )
                } catch (error: HttpFailure) {
                    if (error.status != null && error.status in 400..499 && error.status != 429) throw error
                    lastError = error
                } catch (error: IOException) {
                    lastError = error
                }
                if (attempt < attempts - 1) delay(backoffMillis(attempt))
            }
            val err = lastError ?: HttpFailure("request failed: $url")
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", "request failed " + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> " + err.javaClass.simpleName + ": " + err.message)
            throw err
        }

    /**
     * POST a raw UTF-8 body with a caller-chosen content type (§58: the
     * ported Streamflix extractors round-trip crypto payloads and token
     * forms that are neither JSON nor form-encoded). Same safety rules
     * and retry shape as [post].
     */
    suspend fun postRaw(
        url: String,
        body: String,
        contentType: String = "text/plain; charset=utf-8",
        headers: Map<String, String> = emptyMap(),
        attempts: Int = MAX_ATTEMPTS,
        limitBytes: Long = maxBytes
    ): String =
        withContext(Dispatchers.IO) {
            if (!urlGuard(url)) throw HttpFailure("refused unsafe url: $url")
            val requestBody = body.toRequestBody(contentType.toMediaTypeOrNull())
            var lastError: IOException? = null
            repeat(attempts.coerceIn(1, MAX_ATTEMPTS)) { attempt ->
                try {
                    return@withContext execute(url, headers, limitBytes, requestBody = requestBody)
                } catch (error: HttpFailure) {
                    if (error.status != null && error.status in 400..499 && error.status != 429) throw error
                    lastError = error
                } catch (error: IOException) {
                    lastError = error
                }
                if (attempt < attempts - 1) delay(backoffMillis(attempt))
            }
            val err = lastError ?: HttpFailure("request failed: $url")
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", "request failed " + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> " + err.javaClass.simpleName + ": " + err.message)
            throw err
        }

    /** POST an application/x-www-form-urlencoded body (file-host token forms). */
    suspend fun postForm(
        url: String,
        fields: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
        attempts: Int = MAX_ATTEMPTS,
        limitBytes: Long = maxBytes
    ): String =
        withContext(Dispatchers.IO) {
            if (!urlGuard(url)) throw HttpFailure("refused unsafe url: $url")
            val builder = FormBody.Builder()
            fields.forEach { (k, v) -> builder.add(k, v) }
            val requestBody = builder.build()
            var lastError: IOException? = null
            repeat(attempts.coerceIn(1, MAX_ATTEMPTS)) { attempt ->
                try {
                    return@withContext execute(url, headers, limitBytes, requestBody = requestBody)
                } catch (error: HttpFailure) {
                    if (error.status != null && error.status in 400..499 && error.status != 429) throw error
                    lastError = error
                } catch (error: IOException) {
                    lastError = error
                }
                if (attempt < attempts - 1) delay(backoffMillis(attempt))
            }
            val err = lastError ?: HttpFailure("request failed: $url")
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", "request failed " + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> " + err.javaClass.simpleName + ": " + err.message)
            throw err
        }

    /** GET parsed as Jsoup (the Streamflix Jsoup-converter shape). */
    suspend fun doc(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): Document = Jsoup.parse(get(url, headers), url)

    /**
     * GET returning the final URL after redirects plus response headers
     * (Streamflix protocol: extractors whose protocol continues from the
     * landed page — redirect chains, token cookies echoed as headers).
     * Same guarded client + SSRF rules as [get]; like the upstream
     * shape it follows redirects itself and reads the whole body.
     */
    suspend fun getMeta(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): SfResponse = withContext(Dispatchers.IO) {
        if (!urlGuard(url)) throw HttpFailure("refused unsafe url: $url")
        val builder = Request.Builder().url(url).header("User-Agent", userAgent)
        headers.forEach { (k, v) -> builder.header(k, v) }
        okHttp.newCall(builder.build()).execute().use { response ->
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", "getMeta " + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> HTTP " + response.code)
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw HttpFailure("HTTP ${response.code} for $url", response.code)
            }
            SfResponse(
                finalUrl = response.request.url.toString(),
                headers = response.headers.toMap(),
                body = body
            )
        }
    }

    /**
     * POST variant of [getMeta] (Streamflix protocol): raw body with final
     * URL + headers back — Filemoon's cookie-carrying attestation handshake.
     */
    suspend fun postMeta(
        url: String,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
        contentType: String = "application/json"
    ): SfResponse = withContext(Dispatchers.IO) {
        if (!urlGuard(url)) throw HttpFailure("refused unsafe url: $url")
        val requestBody = body.toRequestBody(contentType.toMediaTypeOrNull())
        val builder = Request.Builder().url(url).post(requestBody)
            .header("User-Agent", userAgent)
        headers.forEach { (k, v) -> builder.header(k, v) }
        okHttp.newCall(builder.build()).execute().use { response ->
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", "postMeta " + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> HTTP " + response.code)
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw HttpFailure("HTTP ${response.code} for $url", response.code)
            }
            SfResponse(
                finalUrl = response.request.url.toString(),
                headers = response.headers.toMap(),
                body = text
            )
        }
    }

    private fun execute(
        url: String,
        headers: Map<String, String>,
        limitBytes: Long,
        requestBody: okhttp3.RequestBody? = null
    ): String {
        val builder = Request.Builder().url(url).header("User-Agent", userAgent)
            .tag(String::class.java, PlayFirstMetrics.HTTP_TAG)
            .method(if (requestBody == null) "GET" else "POST", requestBody)
        headers.forEach { (key, value) -> builder.header(key, value) }
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw HttpFailure("HTTP ${response.code} for $url", response.code)
            val body = response.body ?: throw HttpFailure("empty body for $url")
            val declared = body.contentLength()
            if (declared > limitBytes) throw HttpFailure("response too large: $declared bytes")
            // Read at most limit+1 bytes, so a server that lies about (or
            // omits) Content-Length cannot make the app buffer gigabytes.
            val source = body.source()
            source.request(limitBytes + 1)
            if (source.buffer.size > limitBytes) throw HttpFailure("response too large after read")
            val text = source.buffer.readUtf8()
            dev.nova.tv.data.repo.DiagTrace.log("HTTP", (if (requestBody == null) "GET " else "POST ") + dev.nova.tv.data.repo.DiagTrace.urlPreview(url) + " -> " + response.code + " " + text.length + "b")
            return text
        }
    }

    private fun backoffMillis(attempt: Int): Long {
        val base = (400L shl attempt).coerceAtMost(8_000L)
        return (base * (0.6 + Random.nextDouble() * 0.8)).toLong()
    }

    companion object {
        private const val MAX_ATTEMPTS = 3

        /**
         * Only http/https, and never a loopback or private address. Without this
         * an addon could point the app at the user's own router or a metadata
         * service and read the response back through the UI.
         */
        fun isAllowedUrl(url: String): Boolean {
            val parsed = runCatching { java.net.URI(url) }.getOrNull() ?: return false
            val scheme = parsed.scheme?.lowercase() ?: return false
            if (scheme != "http" && scheme != "https") return false
            // A trailing dot is the same host ("localhost." resolves like
            // "localhost"), and a bare integer is still an IPv4 address
            // ("http://2130706433/" is 127.0.0.1), so neither may slip past.
            val host = parsed.host?.lowercase()?.removePrefix("[")?.removeSuffix("]")?.trimEnd('.') ?: return false
            if (host.isEmpty()) return false
            if (host.all { it.isDigit() }) return false
            if (host.startsWith("0x") && host.length > 2 && host.drop(2).all { it in '0'..'9' || it in 'a'..'f' }) return false
            if (host == "localhost" || host.endsWith(".localhost") ||
                host.endsWith(".local") || host.endsWith(".internal")
            ) return false
            if (host == "0.0.0.0") return false
            // IPv6 literals: loopback, unspecified, unique-local (fc00::/7),
            // link-local (fe80::/10) and IPv4-mapped private ranges.
            if (host.contains(':')) {
                if (host == "::1" || host == "::") return false
                if (host.startsWith("fc") || host.startsWith("fd")) return false
                if (host.startsWith("fe8") || host.startsWith("fe9") ||
                    host.startsWith("fea") || host.startsWith("feb")
                ) return false
                if (host.startsWith("::ffff:")) return isAllowedUrl("http://" + host.removePrefix("::ffff:") + "/")
            }
            val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
            val match = ipv4.find(host)
            if (match != null) {
                val octets = match.groupValues.drop(1).mapNotNull { it.toIntOrNull() }
                if (octets.size != 4) return false
                val (a, b) = octets
                if (a == 10 || a == 127) return false
                if (a == 192 && b == 168) return false
                if (a == 172 && b in 16..31) return false
                if (a == 169 && b == 254) return false
                if (a == 0) return false
                if (a == 100 && b in 64..127) return false // carrier-grade NAT
                if (octets.any { it > 255 }) return false
            }
            return true
        }
    }
}

/** Browser UA stamped on extractor (Streamflix-protocol) traffic. */
const val SF_BROWSER_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36"

/** Final URL + headers + body of a [HttpClient.getMeta]/[HttpClient.postMeta] call. */
data class SfResponse(
    val finalUrl: String,
    val headers: Map<String, String>,
    val body: String
)
