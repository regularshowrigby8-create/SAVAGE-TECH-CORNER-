package dev.nova.tv.finder.engines

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts
import dev.nova.tv.finder.streamflix.extractors.MultiEmbedExtractor
import dev.nova.tv.finder.website.NativeServers
import dev.nova.tv.finder.website.SniffMediaFilter
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SourceEnginesTest {

    private fun mockHttp(handler: (String) -> Triple<Int, String, String>): HttpClient =
        HttpClient(
            userAgent = SF_BROWSER_UA,
            maxBytes = 2L * 1024 * 1024,
            urlGuard = { true },
            dns = Dns.SYSTEM,
            mockInterceptor = Interceptor { chain ->
                val req = chain.request()
                val (code, ct, body) = handler(req.url.toString())
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "ERR")
                    .body(body.toResponseBody(ct.toMediaType()))
                    .build()
            }
        )

    @Test
    fun `health engine opens circuit immediately on DNS dead and ranks fast winners first`() {
        var now = 1_000_000L
        val store = ProviderHealthEngine.InMemoryHealthStore()
        val health = ProviderHealthEngine(store = store, clock = { now })

        // DNS-dead (e.g. vidspark.to) opens circuit immediately for 15 min
        health.recordFailure("vidspark", ProviderHealthEngine.FailureType.DNS_DEAD, "UnknownHostException")
        assertEquals(ProviderHealthEngine.CircuitState.OPEN, health.state("vidspark"))
        assertTrue(health.isOpen("vidspark"))
        assertEquals(0, health.score("vidspark"))

        // Healthy fast winner beats slow/unknown providers
        health.recordSuccess("vidzee-v6-en", 320L)
        health.recordSuccess("vixsrc", 1_200L)
        health.recordSuccess("flixer", 15_400L)
        assertTrue(health.score("vidzee-v6-en") > health.score("vixsrc"))
        assertTrue(health.score("vixsrc") > health.score("flixer"))

        // After cooldown expires circuit moves to HALF_OPEN
        now += ProviderHealthEngine.DNS_COOLDOWN_MS + 1_000L
        assertEquals(ProviderHealthEngine.CircuitState.HALF_OPEN, health.state("vidspark"))
        assertFalse(health.isOpen("vidspark"))

        // Persisted snapshot reloads cleanly
        health.flush()
        val reloaded = ProviderHealthEngine(store = store, clock = { now })
        assertTrue(reloaded.score("vidzee-v6-en") > reloaded.score("flixer"))
    }

    @Test
    fun `stream validator rejects HTML play shells 403 and 500 while accepting HLS and inline data`() = runBlocking {
        val http = mockHttp { url ->
            when {
                "streamingnow.mov" in url -> Triple(200, "text/html", "<!DOCTYPE html><html><script>play()</script></html>")
                "hakunaymatata.com" in url -> Triple(403, "text/plain", "Forbidden")
                "tik-500.example" in url -> Triple(500, "text/plain", "Internal Error")
                "master.m3u8" in url -> Triple(200, "application/vnd.apple.mpegurl", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1920x1080\n1080.m3u8\n")
                else -> Triple(404, "text/plain", "Not Found")
            }
        }
        val validator = StreamValidatorEngine(http)

        val inline = validator.validate(Stream(url = "data:application/vnd.apple.mpegurl;base64,I0VYVE0zVQ=="))
        assertTrue(inline is StreamValidatorEngine.Result.Valid)

        val htmlShell = validator.validate(Stream(url = "https://streamingnow.mov/?play=abc123"))
        assertTrue("HTML shell must be rejected", htmlShell is StreamValidatorEngine.Result.Invalid)
        assertEquals(ProviderHealthEngine.FailureType.INVALID_MEDIA, (htmlShell as StreamValidatorEngine.Result.Invalid).failureType)

        val forbidden = validator.validate(Stream(url = "https://sbcdn7.hakunaymatata.com/index.mpd"))
        assertTrue(forbidden is StreamValidatorEngine.Result.Invalid)
        assertEquals(ProviderHealthEngine.FailureType.HTTP_FORBIDDEN, (forbidden as StreamValidatorEngine.Result.Invalid).failureType)

        val srvErr = validator.validate(Stream(url = "https://tik-500.example/video.m3u8"))
        assertTrue(srvErr is StreamValidatorEngine.Result.Invalid)
        assertEquals(ProviderHealthEngine.FailureType.HTTP_SERVER_ERROR, (srvErr as StreamValidatorEngine.Result.Invalid).failureType)

        val validHls = validator.validate(Stream(url = "https://img1.hscow.com/tv/master.m3u8"))
        assertTrue("valid HLS must pass", validHls is StreamValidatorEngine.Result.Valid)
        assertEquals(1080, (validHls as StreamValidatorEngine.Result.Valid).resolutionHint)
    }

    @Test
    fun `dedupe rank engine collapses VidRock and Vidzee DCloud ngcloud duplicates`() {
        val candidates = listOf(
            StreamDedupeRankEngine.Candidate(
                providerId = "vidrock",
                stream = Stream(url = "https://cdn2.ngcloud.app/tv/1AlHxjqi5zvaZ6BTJMGxX3lyS6gA/master.m3u8"),
                kind = FinderRules.StreamKind.HLS,
                latencyMs = 1_500L,
                resolutionHint = 1080,
                healthScore = 70,
                isDirectApi = true
            ),
            StreamDedupeRankEngine.Candidate(
                providerId = "vidzee",
                stream = Stream(url = "https://cdn2.ngcloud.app/tv/1AlHxjqi5zvaZ6BTJMGx3iBM0UE/master.m3u8"),
                kind = FinderRules.StreamKind.HLS,
                latencyMs = 580L,
                resolutionHint = 1080,
                healthScore = 88,
                isDirectApi = true
            ),
            StreamDedupeRankEngine.Candidate(
                providerId = "vidzee-v6-en",
                stream = Stream(url = "https://img1.hscow.com/stream/97546/index.m3u8"),
                kind = FinderRules.StreamKind.HLS,
                latencyMs = 320L,
                resolutionHint = 1080,
                healthScore = 92,
                isDirectApi = true
            )
        )
        val ranked = StreamDedupeRankEngine.dedupeAndRank(candidates)
        assertEquals("two ngcloud mirrors must collapse into one", 2, ranked.size)
        assertEquals("vidzee-v6-en", ranked[0].providerId)
        assertEquals("vidzee", ranked[1].providerId)
        assertEquals(listOf("vidrock"), ranked[1].alternateProviders)
    }

    @Test
    fun `parallel race engine skips tier2 wave when tier1 hits minWorking`() = runBlocking {
        val tier2Ran = AtomicInteger(0)
        val racer = ParallelRaceEngine(
            tier1Concurrency = 4,
            tier2Concurrency = 2,
            tier1ItemTimeoutMs = 2_000L,
            tier2ItemTimeoutMs = 2_000L
        )
        val tasks = listOf(
            ParallelRaceEngine.Task("vixsrc", isTier1Direct = true) { delay(20); "ok1" },
            ParallelRaceEngine.Task("vidrock", isTier1Direct = true) { delay(30); "ok2" },
            ParallelRaceEngine.Task("vidzee-v6-en", isTier1Direct = true) { delay(10); "ok3" },
            ParallelRaceEngine.Task("vidking", isTier1Direct = false) { tier2Ran.incrementAndGet(); "slow" }
        )
        val outcomes = racer.race(tasks, minWorking = 3)
        assertEquals(3, outcomes.count { it.value != null })
        assertEquals("Tier-2 WebView wave must not run when Tier-1 found 3 working", 0, tier2Ran.get())
    }

    @Test
    fun `recipe pack engine parses bundled pack and runs declarative JSON recipe`() = runBlocking {
        val seenUrls = mutableListOf<String>()
        val http = mockHttp { url ->
            seenUrls.add(url)
            Triple(200, "application/json", """{"url":"https://img1.hscow.com/ted/master.m3u8"}""")
        }
        val engine = RecipePackEngine(http)
        val pack = engine.parse(RecipePackEngine.BUNDLED_PACK_JSON)
        assertTrue("expected >= 2 recipes, got ${pack.recipes.size}", pack.recipes.size >= 2)
        val v6 = pack.recipes.first { it.id == "vidzee-v6-en" }
        val emitted = engine.runRecipe(v6, mapOf("type" to "series", "tmdb" to "97546", "season" to "1", "episode" to "1"))
        assertTrue("expected request to /streams/tv/97546/1/1, seen=$seenUrls", seenUrls.any {
            it.contains("/streams/tv/97546/1/1") && (it.contains("s=v6:English") || it.contains("s=v6%3AEnglish"))
        })
        assertEquals("expected 1 emitted stream for seen=$seenUrls", 1, emitted.size)
        assertEquals("https://img1.hscow.com/ted/master.m3u8", emitted[0].url)
        assertEquals("https://player.vidzee.wtf/", emitted[0].headers["Referer"])
    }

    @Test
    fun `orchestrator ranks healthy providers first and skips open circuit hosts`() {
        val health = ProviderHealthEngine()
        health.recordFailure("vidspark", ProviderHealthEngine.FailureType.DNS_DEAD, "UnknownHostException")
        health.recordSuccess("vidzee-v6-en", 250L)
        val orchestrator = SourceEngineOrchestrator(health = health)
        val ranked = orchestrator.rankSeeded(NativeServers.ALL, skipOpen = true)
        assertEquals("vidzee-v6-en", ranked.first().id)
        assertFalse("DNS-dead vidspark must be skipped", ranked.any { it.id == "vidspark" })
    }

    @Test
    fun `trace bug fixes allow vidprime and vidbox mirror redirects and reject play shells`() {
        assertTrue(SniffMediaFilter.isAllowedNavigation("https://vidsrc.pm/embed/tv/97546/1/1", "https://vidprime.top/tv/97546/1/1"))
        assertTrue(SniffMediaFilter.isAllowedNavigation("https://vidbox.wtf/tv/97546/1/1", "https://vidbox.ac/tv/97546/1/1"))
        assertFalse(SniffMediaFilter.isAllowedNavigation("https://vidbox.wtf/tv/97546/1/1", "https://evil-popup.example/ad"))
        assertTrue(FmhySniffHosts.supportsHost("vidprime.top"))
        assertTrue(FmhySniffHosts.supportsHost("vidbox.ac"))
        assertTrue(MultiEmbedExtractor.isHtmlPlayerShell("https://streamingnow.mov/?play=abc123"))
        assertFalse(MultiEmbedExtractor.isHtmlPlayerShell("https://streamingnow.mov/hls/97546/master.m3u8"))
    }
}
