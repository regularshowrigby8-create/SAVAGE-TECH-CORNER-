package dev.nova.tv.data

import com.sun.net.httpserver.HttpServer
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
import java.net.InetSocketAddress

/**
 * Contract tests for the shared HTTP client: browser User-Agent alignment,
 * two-hop cookie persistence across a handshake chain, and playback header
 * sanitisation.
 */
class HttpClientContractTest {

    @Test
    fun `two-hop handshake sends browser UA and returns session cookie`() = runTest {
        val seenUa = mutableListOf<String>()
        val seenCookie = mutableListOf<String>()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/hop1") { exchange ->
            seenUa += exchange.requestHeaders.getFirst("User-Agent").orEmpty()
            exchange.responseHeaders.add("Set-Cookie", "nova_sess=abc123; Path=/")
            val body = "ok-1".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/hop2") { exchange ->
            seenUa += exchange.requestHeaders.getFirst("User-Agent").orEmpty()
            seenCookie += exchange.requestHeaders.getFirst("Cookie").orEmpty()
            val body = "ok-2".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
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
            server.stop(0)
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
