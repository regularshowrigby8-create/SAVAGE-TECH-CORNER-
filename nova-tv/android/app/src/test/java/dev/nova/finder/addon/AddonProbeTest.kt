package dev.nova.finder.addon

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class AddonProbeTest {
    private lateinit var server: HttpServer
    private lateinit var base: String
    private val requests = ConcurrentHashMap<String, AtomicInteger>()

    @Before
    fun startServer() {
        Http.setPinned(false)
        Http.setRate(0.0)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun stopServer() {
        server.stop(0)
        Http.setPinned(true)
        Http.setRate(1.0)
    }

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val count = requests.getOrPut(path) { AtomicInteger() }.incrementAndGet()
        when {
            path == "/rate" && count == 1 -> respond(exchange, 429, "rate limited", "text/plain")
            path == "/rate" -> respond(exchange, 200, "ok", "text/plain")
            path == "/manifest.json" -> respond(
                exchange, 200,
                "{\"id\":\"test\",\"name\":\"Test\",\"version\":\"1\",\"types\":[\"movie\"]," +
                    "\"resources\":[{\"name\":\"stream\",\"types\":[\"movie\"]}]}",
                "application/json"
            )
            path == "/master.m3u8" -> respond(
                exchange, 200,
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000,RESOLUTION=1280x720\nbad.m3u8\n" +
                    "#EXT-X-STREAM-INF:BANDWIDTH=2000,RESOLUTION=1920x1080\nmedia.m3u8\n",
                "application/vnd.apple.mpegurl"
            )
            path == "/bad.m3u8" -> respond(
                exchange, 200, "#EXTM3U\n#EXTINF:6,\nmissing.ts\n", "application/vnd.apple.mpegurl"
            )
            path == "/media.m3u8" -> respond(
                exchange, 200, "#EXTM3U\n#EXTINF:6,\nsegment.ts\n", "application/vnd.apple.mpegurl"
            )
            path == "/segment.ts" -> respond(exchange, 206, byteArrayOf(0x47, 1, 2, 3), "video/mp2t")
            path == "/missing.ts" -> respond(exchange, 404, "missing", "text/plain")
            path == "/page" -> respond(exchange, 200, "<html>play</html>", "text/html")
            else -> respond(exchange, 404, "missing", "text/plain")
        }
    }

    private fun respond(exchange: HttpExchange, code: Int, text: String, type: String) =
        respond(exchange, code, text.toByteArray(Charsets.UTF_8), type)

    private fun respond(exchange: HttpExchange, code: Int, body: ByteArray, type: String) {
        exchange.responseHeaders.add("Content-Type", type)
        exchange.sendResponseHeaders(code, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
    }

    private fun candidate(path: String) = RawCandidate(
        url = "$base$path", kind = RawCandidate.Kind.HLS, replay = emptyMap(), page = base
    )

    @Test
    fun `rate limit cooldown is scoped to one addon key`() {
        val first = Http.get("$base/rate", rateLimitKey = "addon-a")
        assertEquals(429, first.code)
        val cached = Http.get("$base/rate", rateLimitKey = "addon-a")
        assertEquals(429, cached.code)
        assertEquals(1, requests.getValue("/rate").get())

        val otherAddon = Http.get("$base/rate", rateLimitKey = "addon-b")
        assertEquals(200, otherAddon.code)
        assertEquals(2, requests.getValue("/rate").get())
    }

    @Test
    fun `hls probe rejects a playlist whose only segment is dead`() {
        val verdict = AddonProbe().run(candidate("/bad.m3u8"))
        assertTrue(verdict is AddonProbe.Verdict.Dead)
    }

    @Test
    fun `hls probe tries a bounded fallback variant and accepts real media`() {
        val verdict = AddonProbe().run(candidate("/master.m3u8"))
        assertTrue(verdict is AddonProbe.Verdict.Ok)
        assertEquals(RawCandidate.Kind.HLS, (verdict as AddonProbe.Verdict.Ok).kind)
    }

    @Test
    fun `html play shell is not reported as a live stream`() {
        assertTrue(AddonProbe().run(candidate("/page")) is AddonProbe.Verdict.Html)
    }

    @Test
    fun `manifest client normalizes a trailing slash before appending endpoints`() {
        val manifest = ManifestClient().manifest("$base/")
        assertTrue(manifest != null)
        assertEquals(1, requests.getValue("/manifest.json").get())
        assertEquals(0, requests["//manifest.json"]?.get() ?: 0)
    }
}
