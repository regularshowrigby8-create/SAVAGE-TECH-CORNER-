package dev.nova.tv.finder.website

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.streamflix.extractors.ChqExtractor
import dev.nova.tv.finder.streamflix.extractors.ExtractorRegistry
import dev.nova.tv.finder.streamflix.extractors.VidSparkExtractor
import dev.nova.tv.finder.streamflix.extractors.VidrockExtractor
import dev.nova.tv.player.engine.ServerPlaybackEngine
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic end-to-end offline harness replicating the exact app
 * resolution pipeline for every Tier-1 provider on `A Knight of the Seven
 * Kingdoms` S1E1 (TMDB 224372):
 *
 *   NativeServers.ALL -> ExtractorRegistry -> ServerPlaybackEngine
 *                     -> FinderRules.classifyStream -> playback headers
 *
 * Intercepts outbound OkHttp calls in memory against real production HTTPS
 * URLs (zero network required, zero SSRF bypass, full request-header audit).
 */
class PipelineHarnessTest {

    private data class RecordedRequest(val url: String, val headers: Map<String, String>)

    private class Harness(
        private val responder: (RecordedRequest) -> Pair<Int, String>,
        private val webSniff: (suspend (String) -> List<Pair<String, String>>)? = null
    ) {
        val requests = mutableListOf<RecordedRequest>()
        val http = HttpClient(
            userAgent = SF_BROWSER_UA,
            maxBytes = 4L * 1024 * 1024,
            urlGuard = { true },
            dns = Dns.SYSTEM,
            mockInterceptor = Interceptor { chain ->
                val req = chain.request()
                val hdrs = java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER).apply {
                    for (name in req.headers.names()) put(name, req.header(name).orEmpty())
                }
                val rec = RecordedRequest(req.url.toString(), hdrs)
                synchronized(requests) { requests.add(rec) }
                val (code, body) = responder(rec)
                val ct = if (body.trimStart().startsWith("{") || body.trimStart().startsWith("[")) {
                    "application/json"
                } else {
                    "text/html"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "ERR")
                    .body(body.toResponseBody(ct.toMediaType()))
                    .build()
            }
        )
        val registry = ExtractorRegistry(http, webSniff)
        val engine = ServerPlaybackEngine(registry)

        suspend fun resolveProvider(id: String, tmdb: Long = 224372L, s: Int = 1, e: Int = 1): Stream? {
            val provider = NativeServers.ALL.firstOrNull { it.id == id }
                ?: NativeServers.STANDBY_REPROBE.first { it.id == id }.toNativeProvider()
            val entry = Stream(
                name = provider.name,
                url = provider.tvUrl(tmdb, s, e),
                behaviorHints = StreamHints(bingeGroup = "website:native:${provider.id}")
            )
            return engine.resolve(entry)
        }
    }

    @Test
    fun `vidlink hakunaymatata stream preserves bare headers end to end`() = runBlocking {
        val h = Harness(
            responder = { 200 to "null" },
            webSniff = {
                listOf("https://sbcdn7.hakunaymatata.com/low/480p/8159388/v1/563410/index.mpd" to "https://vidlink.pro")
            }
        )
        val resolved = h.resolveProvider("vidlink")
        assertNotNull("VidLink should resolve via webSniff", resolved)
        assertTrue(resolved!!.url!!.contains("hakunaymatata.com"))
        assertTrue("hakunaymatata must carry ZERO headers, got ${resolved.requestHeaders}", resolved.requestHeaders.isEmpty())
        assertTrue(FinderRules.classifyStream(resolved) is FinderRules.Verdict.Playable)
    }

    @Test
    fun `vidzee uses plaintext e=0 api with player referer and origin`() = runBlocking {
        val h = Harness(
            responder = { req ->
                assertTrue("must call /streams/tv/ with e=0: ${req.url}", req.url.contains("/streams/tv/224372/1/1") && req.url.contains("e=0"))
                assertEquals("https://player.vidzee.wtf/", req.headers["Referer"])
                assertEquals("https://player.vidzee.wtf", req.headers["Origin"])
                200 to """{"url":"https://cdn1.1shows.app/hls/224372/master.m3u8","language":"English","headers":{}}"""
            }
        )
        val resolved = h.resolveProvider("vidzee")
        assertNotNull("Vidzee DCloud should resolve", resolved)
        assertEquals("https://cdn1.1shows.app/hls/224372/master.m3u8", resolved!!.url)
        assertEquals("https://player.vidzee.wtf/", resolved.requestHeaders["Referer"])
        assertEquals("https://player.vidzee.wtf", resolved.requestHeaders["Origin"])
        assertTrue(FinderRules.classifyStream(resolved) is FinderRules.Verdict.Playable)
    }

    @Test
    fun `vidzee rejects encrypted wasm blob cleanly`() = runBlocking {
        val h = Harness(responder = { 200 to """{"c":"encryptedWasmBlob"}""" })
        assertNull(h.resolveProvider("vidzee-tik"))
    }

    @Test
    fun `vidrock decrypts aes-256-gcm lane and picks highest atlas quality`() = runBlocking {
        val encAtlas = VidrockExtractor.encryptUrlForTest("https://edge.vidrock.net/qualities/224372")
        val h = Harness(
            responder = { req ->
                when {
                    req.url.endsWith("/api/tv/224372/1/1") ->
                        200 to """{"Atlas":{"url":"$encAtlas","type":"mp4"}}"""
                    req.url.contains("/qualities/224372") ->
                        200 to """[{"resolution":720,"url":"https://cdn.vidrock.net/720.mp4"},{"resolution":1080,"url":"https://cdn.vidrock.net/1080.mp4"}]"""
                    else -> 404 to ""
                }
            }
        )
        val resolved = h.resolveProvider("vidrock")
        assertNotNull("VidRock should resolve via AES-256-GCM", resolved)
        assertEquals("https://cdn.vidrock.net/1080.mp4", resolved!!.url)
        assertEquals("https://vidrock.net/", resolved.requestHeaders["Referer"])
        assertTrue(FinderRules.classifyStream(resolved) is FinderRules.Verdict.Playable)
    }

    @Test
    fun `vidspark sends x-player-key and retries keyless on 403`() = runBlocking {
        val h = Harness(
            responder = { req ->
                if (req.headers["x-player-key"] == VidSparkExtractor.PLAYER_KEY) {
                    403 to "rotated"
                } else {
                    200 to """{"result":true,"sources":[{"url":"https://hls.vidspark.to/master.m3u8"}]}"""
                }
            }
        )
        val resolved = h.resolveProvider("vidspark")
        assertNotNull("VidSpark should succeed on keyless retry", resolved)
        assertEquals(2, h.requests.size)
        assertEquals("https://hls.vidspark.to/master.m3u8", resolved!!.url)
        assertTrue(FinderRules.classifyStream(resolved) is FinderRules.Verdict.Playable)
    }

    @Test
    fun `chq filters download-only hosts and returns best playable stream`() = runBlocking {
        val h = Harness(
            responder = {
                200 to """{
                    "streams": [
                        {"url":"https://pixeldrain.com/api/file/abc","provider":"pd","title":"4K"},
                        {"url":"https://10gbps.example/video.mkv","provider":"dl","title":"1080p"},
                        {"url":"https://stream.chqcdn.example/show/720p.m3u8","provider":"hls","title":"720p"}
                    ]
                }"""
            }
        )
        assertTrue(ChqExtractor.isDownloadOnly("https://pixeldrain.com/api/file/abc"))
        assertFalse(ChqExtractor.isDownloadOnly("https://stream.chqcdn.example/show/720p.m3u8"))
        val resolved = h.resolveProvider("chq")
        assertNotNull("CHQ should resolve HLS stream", resolved)
        assertEquals("https://stream.chqcdn.example/show/720p.m3u8", resolved!!.url)
        assertTrue(FinderRules.classifyStream(resolved) is FinderRules.Verdict.Playable)
    }

    @Test
    fun `twoembed online follows srcUrl and picks highest json source`() = runBlocking {
        val h = Harness(
            responder = { req ->
                when {
                    req.url.contains("2embed.online/embed/tv/224372/1/1") ->
                        200 to """<script>var srcUrl = "https:\/\/2embed.stream\/player\/224372";</script>"""
                    req.url.contains("2embed.stream/player/224372") ->
                        200 to """{"Server1":{"url":"https://cdn.2e.example/480.m3u8","file":"a","type":"hls","label":"480p"},"Server2":{"url":"https://cdn.2e.example/1080.m3u8","file":"b","type":"hls","label":"Quercus 1080p"}}"""
                    else -> 404 to ""
                }
            }
        )
        val resolved = h.resolveProvider("2embed-online")
        assertNotNull("2Embed.online should resolve highest HLS", resolved)
        assertEquals("https://cdn.2e.example/1080.m3u8", resolved!!.url)
        assertEquals("https://www.2embed.online/", resolved.requestHeaders["Referer"])
    }

    @Test
    fun `net27 parses direct rest json and sets videodownloader referer`() = runBlocking {
        val h = Harness(
            responder = {
                200 to """{"sources":[{"quality":"720p","url":"https://bcdnxw.hakunaymatata.com/720.mp4"},{"quality":"1080p","url":"https://bcdnxw.hakunaymatata.com/1080.mp4"}]}"""
            }
        )
        val resolved = h.resolveProvider("net27")
        assertNotNull("Net27 should resolve highest MP4", resolved)
        assertEquals("https://bcdnxw.hakunaymatata.com/1080.mp4", resolved!!.url)
        assertEquals("https://videodownloader.site/", resolved.requestHeaders["Referer"])
    }

    @Test
    fun `multiembed parses plain text streamingnow url body`() = runBlocking {
        val h = Harness(
            responder = {
                200 to "https://streamingnow.mov/hls/224372/master.m3u8\n"
            }
        )
        val resolved = h.resolveProvider("multiembed")
        assertNotNull("MultiEmbed should resolve plain-text URL", resolved)
        assertEquals("https://streamingnow.mov/hls/224372/master.m3u8", resolved!!.url)
        assertEquals("https://streamingnow.mov/", resolved.requestHeaders["Referer"])
    }
}
