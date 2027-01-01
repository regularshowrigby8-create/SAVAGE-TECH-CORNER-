package dev.nova.finder.addon

import android.webkit.CookieManager
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import javax.net.ssl.HttpsURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

object Http {

    const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/151.0.0.0 Mobile Safari/537.36"

    private const val CONNECT_MS = 8_000
    private const val READ_MS = 12_000
    private const val MAX_BODY = 512 * 1024
    private var minGapMs = 1_000L

    private val lastHit = ConcurrentHashMap<String, AtomicLong>()
    private val cooldown = ConcurrentHashMap<String, Long>()

    /** Resolve through DoH and connect to the address. Off only for tests. */
    @Volatile private var pinned = true

    fun setPinned(on: Boolean) { pinned = on }

    private fun hostOf(u: String): String = runCatching { URL(u).host.orEmpty() }.getOrDefault("")

    /** False while a rate-limit cooldown is active. Never occupy a worker
     * sleeping through the whole cooldown; callers can skip just this source. */
    private fun coolDown(key: String): Boolean {
        val until = cooldown[key] ?: return true
        val now = System.currentTimeMillis()
        if (now >= until) {
            cooldown.remove(key, until)
            return true
        }
        return false
    }

    private fun noteRetry(host: String, header: String?) {
        val secs = header?.trim()?.toLongOrNull() ?: 30L
        cooldown[host] = System.currentTimeMillis() + (secs * 1_000).coerceIn(5_000, 300_000)
    }

    /**
     * One connection, pinned when DoH has an address. The Host header carries the real name
     * and the verifier checks the certificate against it, so the socket can sit on an IP.
     */
    private fun open(target: String, headers: Map<String, String>, gzip: Boolean): HttpURLConnection {
        val real = hostOf(target)
        val ip = if (pinned) Doh.pick(real) else null
        val wire = if (ip == null) target else Doh.rewrite(target, ip)
        val conn = URL(wire).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = CONNECT_MS
        conn.readTimeout = READ_MS
        conn.requestMethod = "GET"
        conn.setRequestProperty("User-Agent", MOBILE_UA)
        conn.setRequestProperty("Accept", "*/*")
        if (gzip) conn.setRequestProperty("Accept-Encoding", "gzip")
        if (ip != null) {
            conn.setRequestProperty("Host", real)
            if (conn is HttpsURLConnection) conn.hostnameVerifier = Doh.verifier(real)
        }
        headers.forEach { (k, v) -> if (v.isNotBlank()) conn.setRequestProperty(k, v) }
        return conn
    }

    fun setRate(perSecond: Double) {
        minGapMs = if (perSecond <= 0) 0 else (1000 / perSecond).toLong()
    }

    private fun pace(host: String) {
        if (minGapMs == 0L) return
        val slot = lastHit.getOrPut(host) { AtomicLong(0) }
        while (true) {
            val now = System.currentTimeMillis()
            val prev = slot.get()
            val earliest = prev + minGapMs
            if (now >= earliest) {
                if (slot.compareAndSet(prev, now)) return
            } else {
                Thread.sleep(min(earliest - now, 2_000))
            }
        }
    }

    data class Res(val code: Int, val body: String, val headers: Map<String, List<String>>, val finalUrl: String)

    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBody: Int = MAX_BODY,
        follow: Boolean = true,
        cookies: Boolean = true,
        paced: Boolean = true,
        rateLimitKey: String? = null,
    ): Res {
        var target = url
        var hops = 0
        while (true) {
            val requestKey = rateLimitKey?.takeIf { it.isNotBlank() } ?: hostOf(target)
            if (!coolDown(requestKey)) return Res(429, "", emptyMap(), target)
            if (paced) pace(hostOf(target))
            val conn = try {
                open(target, headers, gzip = true)
            } catch (t: Exception) {
                return Res(0, "", emptyMap(), target)
            }
            if (cookies) {
                val jar = runCatching { CookieManager.getInstance().getCookie(target) }.getOrNull()
                if (!jar.isNullOrBlank()) conn.setRequestProperty("Cookie", jar)
            }
            val code = runCatching { conn.responseCode }.getOrElse {
                conn.disconnect(); return Res(0, "", emptyMap(), target)
            }
            if (code == 429 || code == 503) noteRetry(requestKey, conn.getHeaderField("Retry-After"))
            val location = conn.getHeaderField("Location")
            if (follow && code in 300..399 && !location.isNullOrBlank() && hops < 6) {
                hops++
                target = runCatching { URL(URL(target), location).toString() }.getOrNull() ?: target
                conn.disconnect()
                continue
            }
            val hdrs = conn.headerFields.orEmpty()
                .filterKeys { it != null }
                .mapValues { it.value.orEmpty() }

            val body = try {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                stream?.use { s ->
                    val src = if (conn.contentEncoding?.contains("gzip", true) == true)
                        java.util.zip.GZIPInputStream(s) else s
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8 * 1024)
                    var total = 0
                    while (total < maxBody) {
                        val n = src.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.toString("UTF-8")
                }.orEmpty()
            } catch (t: Exception) {
                ""
            } finally {
                conn.disconnect()
            }
            return Res(code, body, hdrs, target)
        }
    }

    /** Liveness. Many CDNs answer HEAD with 405, so this is a one-byte range GET [17]. */
    fun head(url: String): Int = runCatching {
        get(url, mapOf("Range" to "bytes=0-0"), maxBody = 1, follow = true).code
    }.getOrDefault(0)

    /** Range read used by every probe: first bytes only. */
    fun head(url: String, headers: Map<String, String>, bytes: Int): String {
        val r = get(url, headers + mapOf("Range" to "bytes=0-${bytes - 1}"), maxBody = bytes + 64)
        return r.body
    }

    data class RawRes(val code: Int, val body: ByteArray, val contentType: String, val contentRange: String?)

    /**
     * Binary fetch for the replay proxy. Everything else decodes to UTF-8; segments must not.
     * Keeps Range both ways so seeking works, and follows redirects by hand so the captured
     * headers survive a cross-host jump.
     */
    fun raw(
        url: String,
        headers: Map<String, String>,
        follow: Boolean,
        paced: Boolean,
        maxBytes: Int = 4 * 1024 * 1024,
        rateLimitKey: String? = null,
    ): RawRes {
        var target = url
        var hops = 0
        while (true) {
            val requestKey = rateLimitKey?.takeIf { it.isNotBlank() } ?: hostOf(target)
            if (!coolDown(requestKey)) return RawRes(429, ByteArray(0), OCTET, null)
            if (paced) pace(hostOf(target))
            val conn = runCatching { open(target, headers, gzip = true) }.getOrNull()
                ?: return RawRes(0, ByteArray(0), OCTET, null)
            if (!headers.containsKey("Cookie")) {
                val jar = runCatching { CookieManager.getInstance().getCookie(target) }.getOrNull()
                if (!jar.isNullOrBlank()) conn.setRequestProperty("Cookie", jar)
            }
            val code = runCatching { conn.responseCode }.getOrElse {
                conn.disconnect(); return RawRes(0, ByteArray(0), OCTET, null)
            }
            if (code == 429 || code == 503) noteRetry(requestKey, conn.getHeaderField("Retry-After"))
            val location = conn.getHeaderField("Location")
            if (follow && code in 300..399 && !location.isNullOrBlank() && hops < 6) {
                hops++
                target = runCatching { URL(URL(target), location).toString() }.getOrNull() ?: target
                conn.disconnect()
                continue
            }

            val type = conn.contentType?.substringBefore(';')?.trim().orEmpty().ifBlank { OCTET }
            val contentRange = conn.getHeaderField("Content-Range")
            val body = try {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                stream?.use { s ->
                    val src = if (conn.contentEncoding?.contains("gzip", true) == true)
                        java.util.zip.GZIPInputStream(s) else s
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (total < maxBytes) {
                        val n = src.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.toByteArray()
                } ?: ByteArray(0)
            } catch (t: Exception) {
                ByteArray(0)
            } finally {
                conn.disconnect()
            }
            return RawRes(code, body, type, contentRange)
        }
    }

    fun reason(code: Int): String = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        304 -> "Not Modified"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        410 -> "Gone"
        416 -> "Range Not Satisfiable"
        429 -> "Too Many Requests"
        500 -> "Internal Server Error"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        else -> "Status"
    }

    private const val OCTET = "application/octet-stream"
}
