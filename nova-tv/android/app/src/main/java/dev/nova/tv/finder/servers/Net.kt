package dev.nova.tv.finder.servers

import dev.nova.tv.data.remote.NovaDns
import dev.nova.tv.data.remote.PublicDns
import dev.nova.tv.data.remote.UrlSafety
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object Ua {
    private val pool = listOf(
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/127.0.0.0 Mobile Safari/537.36",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36",
        "Mozilla/5.0 (X11; Linux x86_64; rv:129.0) Gecko/20100101 Firefox/129.0"
    )
    private val cursor = AtomicInteger()
    fun next(): String = pool[Math.floorMod(cursor.getAndIncrement(), pool.size)]
    fun desktop(): String = pool[1]
}

object Net {
    private val dns = PublicDns(NovaDns)
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(9, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(dns)
        .connectionPool(ConnectionPool(24, 4, TimeUnit.MINUTES))
        .build()

    suspend fun get(
        url: String,
        cap: Int = 200_000,
        mobile: Boolean = true,
        referer: String? = null,
        headers: Map<String, String> = emptyMap()
    ): Fetch? {
        if (!UrlSafety.isAllowedUrl(url)) return null
        require(cap in 1..MAX_BODY_BYTES) { "invalid finder body limit" }
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", if (mobile) Ua.next() else Ua.desktop())
            .header("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .apply {
                if (referer != null && UrlSafety.isAllowedUrl(referer)) header("Referer", referer)
                headers.forEach { (name, value) -> header(name, value) }
            }
            .build()
        return fetch(request, cap)
    }

    suspend fun head(url: String): Fetch? {
        if (!UrlSafety.isAllowedUrl(url)) return null
        val request = Request.Builder().url(url).header("User-Agent", Ua.next()).head().build()
        return fetch(request, 0)
    }

    /** Cancellation closes the call even while response bytes are being read. */
    private suspend fun fetch(request: Request, cap: Int): Fetch? = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use { reply ->
                        val bytes = if (cap == 0 || reply.body == null) ByteArray(0) else reply.peekBody(cap.toLong()).bytes()
                        Fetch(
                            status = reply.code,
                            type = reply.header("Content-Type").orEmpty().lowercase(),
                            body = bytes.toString(Charsets.UTF_8),
                            finalUrl = reply.request.url.toString(),
                            location = reply.header("Location"),
                            preview = bytes,
                            headers = listOf("cf-mitigated", "retry-after")
                                .mapNotNull { name -> reply.header(name)?.let { name to it } }
                                .toMap()
                        )
                    }
                    if (continuation.isActive) continuation.resume(result)
                } catch (_: IOException) {
                    if (continuation.isActive) continuation.resume(null)
                } catch (failure: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
            }
        })
    }

    private const val MAX_BODY_BYTES = 1_500_000
}

/** Optional legacy liveness check, using the same filtered DNS as HTTP. */
suspend fun tcpAlive(host: String, ms: Long = 2_500): Boolean = withContext(Dispatchers.IO) {
    if (!UrlSafety.isAllowedUrl("https://$host/")) return@withContext false
    try {
        val address = PublicDns(NovaDns).lookup(host).first()
        Socket().use { socket -> socket.connect(InetSocketAddress(address, 443), ms.toInt()) }
        true
    } catch (_: IOException) {
        false
    }
}

fun now(): Long = System.currentTimeMillis()
