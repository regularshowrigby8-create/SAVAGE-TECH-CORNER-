package dev.nova.finder.addon

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class AddonProbeTest {
    private lateinit var serverSocket: ServerSocket
    private lateinit var serverThread: Thread
    private lateinit var base: String
    private val running = AtomicBoolean(true)
    private val requests = ConcurrentHashMap<String, AtomicInteger>()

    @Before
    fun startServer() {
        Http.setPinned(false)
        Http.setRate(0.0)
        running.set(true)
        serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        base = "http://127.0.0.1:${serverSocket.localPort}"
        serverThread = thread(isDaemon = true) { serve() }
    }

    @After
    fun stopServer() {
        running.set(false)
        runCatching { serverSocket.close() }
        serverThread.join(1_000)
        Http.setPinned(true)
        Http.setRate(1.0)
    }

    private fun serve() {
        while (running.get()) {
            val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
            try {
                socket.use { handle(it) }
            } catch (_: Exception) {
                if (!running.get()) break
            }
        }
    }

    private fun handle(socket: Socket) {
        val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
        val requestLine = reader.readLine() ?: return
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
        }
        val path = requestLine.split(' ').getOrNull(1).orEmpty().substringBefore('?')
        val count = requests.getOrPut(path) { AtomicInteger() }.incrementAndGet()
        val response = when {
            path == "/rate" && count == 1 -> Response(429, "rate limited".toByteArray(), "text/plain")
            path == "/rate" -> Response(200, "ok".toByteArray(), "text/plain")
            path == "/manifest.json" -> Response(
                200,
                ("{\"id\":\"test\",\"name\":\"Test\",\"version\":\"1\",\"types\":[\"movie\"]," +
                    "\"resources\":[{\"name\":\"stream\",\"types\":[\"movie\"]}]}").toByteArray(),
                "application/json"
            )
            path == "/master.m3u8" -> Response(
                200,
                ("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000,RESOLUTION=1280x720\nbad.m3u8\n" +
                    "#EXT-X-STREAM-INF:BANDWIDTH=2000,RESOLUTION=1920x1080\nmedia.m3u8\n").toByteArray(),
                "application/vnd.apple.mpegurl"
            )
            path == "/bad.m3u8" -> Response(
                200, "#EXTM3U\n#EXTINF:6,\nmissing.ts\n".toByteArray(), "application/vnd.apple.mpegurl"
            )
            path == "/media.m3u8" -> Response(
                200, "#EXTM3U\n#EXTINF:6,\nsegment.ts\n".toByteArray(), "application/vnd.apple.mpegurl"
            )
            path == "/segment.ts" -> Response(206, byteArrayOf(0x47, 1, 2, 3), "video/mp2t")
            path == "/page" -> Response(200, "<html>play</html>".toByteArray(), "text/html")
            else -> Response(404, "missing".toByteArray(), "text/plain")
        }
        val reason = when (response.code) {
            200 -> "OK"
            206 -> "Partial Content"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            else -> "Response"
        }
        val header = "HTTP/1.1 ${response.code} $reason\r\n" +
            "Content-Type: ${response.type}\r\n" +
            "Content-Length: ${response.body.size}\r\n" +
            "Connection: close\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(response.body)
        out.flush()
    }

    private data class Response(val code: Int, val body: ByteArray, val type: String)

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
        // Android's local org.json stubs do not provide a real parser in this
        // JVM suite. Assert the request path here; manifest parsing itself is
        // covered by the production contracts and device tests.
        ManifestClient().manifest("$base/")
        assertEquals(1, requests.getValue("/manifest.json").get())
        assertEquals(0, requests["//manifest.json"]?.get() ?: 0)
    }
}
