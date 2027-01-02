package dev.nova.tv.data

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.player.engine.safePlaybackHeaders
import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Contract tests for the shared HTTP client: browser User-Agent alignment,
 * two-hop cookie persistence across a handshake chain, and playback header
 * sanitisation. Uses a pure ServerSocket loopback server so it runs cleanly
 * on the Android JVM unit-test classpath without com.sun.net.httpserver.
 */
class HttpClientContractTest {

    @Test
    fun `two-hop handshake sends browser UA and returns session cookie`() = runTest {
        val seenUa = Collections.synchronizedList(mutableListOf<String>())
        val seenCookie = Collections.synchronizedList(mutableListOf<String>())

        val serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port = serverSocket.localPort
        val running = AtomicBoolean(true)
        val serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
                try {
                    socket.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                        val requestLine = reader.readLine() ?: return@use
                        val headers = mutableMapOf<String, String>()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                headers[line.substring(0, idx).trim().lowercase()] =
                                    line.substring(idx + 1).trim()
                            }
                        }
                        val path = requestLine.split(' ').getOrNull(1).orEmpty()
                        seenUa += headers["user-agent"].orEmpty()
                        val extraHeader: String
                        val body: String
                        if (path.startsWith("/hop1")) {
                            extraHeader = "Set-Cookie: nova_sess=abc123; Path=/\r\n"
                            body = "ok-1"
                        } else {
                            seenCookie += headers["cookie"].orEmpty()
                            extraHeader = ""
                            body = "ok-2"
                        }
                        val bytes = body.toByteArray(Charsets.UTF_8)
                        val response = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: text/plain\r\n" +
                            "Content-Length: ${bytes.size}\r\n" +
                            "Connection: close\r\n" +
                            extraHeader + "\r\n"
                        val out = s.getOutputStream()
                        out.write(response.toByteArray(Charsets.US_ASCII))
                        out.write(bytes)
                        out.flush()
                    }
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }
        try {
            val client = HttpClient(
                userAgent = SF_BROWSER_UA,
                maxBytes = 1024L * 1024L,
                urlGuard = { true },
                dns = Dns.SYSTEM
            )
            assertEquals("ok-1", client.get("http://127.0.0.1:$port/hop1"))
            assertEquals("ok-2", client.get("http://127.0.0.1:$port/hop2"))

            assertEquals(2, seenUa.size)
            seenUa.forEach { ua ->
                assertFalse("UA must not be NovaTV/1.0: $ua", ua.contains("NovaTV"))
                assertEquals(SF_BROWSER_UA, ua)
            }
            assertTrue(
                "second hop must replay cookie from first hop, got: ${seenCookie.firstOrNull()}",
                seenCookie.firstOrNull().orEmpty().contains("nova_sess=abc123")
            )
        } finally {
            running.set(false)
            runCatching { serverSocket.close() }
            serverThread.join(1_000)
        }
    }

    @Test
    fun `website browser UA matches shared HTTP client UA`() {
        assertEquals(SF_BROWSER_UA, WebsiteRules.BROWSER_UA)
        assertTrue(SF_BROWSER_UA.contains("Chrome/"))
        assertFalse(SF_BROWSER_UA.contains("NovaTV"))
    }

    @Test
    fun `safePlaybackHeaders keeps valid headers and drops blank or invalid ones`() {
        val cleaned = mapOf(
            "Referer" to " https://vidlink.pro/ ",
            "User-Agent" to SF_BROWSER_UA,
            "" to "ignored",
            "X-Blank" to "   ",
            "Bad:Name" to "value",
            "X-CRLF" to "ok\r\nInjected: bad"
        ).safePlaybackHeaders()

        assertEquals(2, cleaned.size)
        assertEquals("https://vidlink.pro/", cleaned["Referer"])
        assertEquals(SF_BROWSER_UA, cleaned["User-Agent"])
    }
}
