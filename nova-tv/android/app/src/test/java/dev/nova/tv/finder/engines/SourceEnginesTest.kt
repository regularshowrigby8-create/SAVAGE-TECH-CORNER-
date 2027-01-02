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
                "1080.m3u8" in url -> Triple(200, "application/vnd.apple.mpegurl", "#EXTM3U\n#EXTINF:6.0,\nseg0.ts\n")
                "seg0.ts" in url -> Triple(206, "video/mp2t", "TSDATA")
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
    fun `canonical key preserves case-sensitive media paths`() {
        val upper = StreamDedupeRankEngine.canonicalKey("https://cdn.example/A/playlist.m3u8")
        val lower = StreamDedupeRankEngine.canonicalKey("https://cdn.example/a/playlist.m3u8")
        assertFalse(upper == lower)
    }

    @Test
    fun `rank dedupe keeps unknown and distinct known resolutions`() {
        fun candidate(provider: String, resolution: Int) = StreamDedupeRankEngine.Candidate(
            providerId = provider,
            stream = Stream(url = "https://cdn.ngcloud.app/tv/shared/master.m3u8"),
            kind = FinderRules.StreamKind.HLS,
            latencyMs = 100L,
            resolutionHint = resolution,
            healthScore = 80,
            isDirectApi = true
        )
        val ranked = StreamDedupeRankEngine.dedupeAndRank(listOf(
            candidate("unknown", 0), candidate("720", 720), candidate("1080", 1080)
        ))
        assertEquals(3, ranked.size)
        assertEquals(setOf(0, 720, 1080), ranked.map { it.resolutionHint }.toSet())
    }

    @Test
    fun `display dedupe collapses canonical mirrors but keeps distinct playlists`() {
        fun server(name: String, url: String, quality: String = "") = Stream(
            url = url,
            name = name,
            sourceName = name,
            behaviorHints = StreamHints(
                bingeGroup = "website:direct:hls",
                qualityHint = quality
            )
        )
        val rows = listOf(
            server("Vidzee DCloud", "https://cdn2.ngcloud.app/tv/HiDbRgU-voBAYo7U_0tn_fpLKuNMDmc6mgvsxVdYCq8.k-Sdrknb/bigtits.m3u8"),
            server("Vidzee Tik", "https://cdn.ngcloud.app/tv/HiDbRgU-voBAYo7U_0tn_R-z2hoVTsU91anNjE8VBdA.yoYZxki5/bigtits.m3u8"),
            server("Vidzee V6 EN", "https://img1.hscow.com/hls/245089905/720/index_287.m3u8", "720p"),
            server("Vidzee V6 Mirror", "https://img.hscow.com/hls/245089905/720/index.m3u8", "720p"),
            server("Vidzee HD", "https://img.hscow.com/hls/245089905/1080/index.m3u8", "1080p")
        )
        val deduped = StreamDedupeRankEngine.dedupeForDisplay(rows)
        // The two ngcloud URLs and the two /720/ playlist URLs are canonical
        // mirrors. The /1080/ playlist is a different media identity and must
        // remain available instead of being hidden by a Vidzee family rule.
        assertEquals(3, deduped.size)
        assertEquals(setOf("", "720p", "1080p"), deduped.map { it.quality }.toSet())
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
        // Anchor-first is deliberate: the ten widest-catalogue families are
        // offered before anything else, one mirror per family ahead of any
        // second mirror. Health still decides inside the fleet and among the
        // rest, so a dead anchor can never come first.
        assertTrue(
            "first must be an anchor, was ${ranked.first().id}",
            dev.nova.tv.finder.website.AnchorFleet.isAnchor(ranked.first())
        )
        assertEquals(
            "anchors lead in trace order, so vidrock (fleet #1) is first",
            "vidrock",
            ranked.first().family
        )
        val firstFamilies = ranked.take(4).map { dev.nova.tv.finder.website.AnchorFleet.normalize(it.family) }
        assertEquals(
            "no family may take two of the first four slots: $firstFamilies",
            firstFamilies.size,
            firstFamilies.distinct().size
        )
        assertTrue(
            "a healthy non-anchor must still be ranked, not dropped",
            ranked.any { it.id == "vidzee-v6-en" }
        )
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

    @Test
    fun `title stream cache returns instant hits respects signed exp and caches 404s`() {
        var now = 1_700_000_000_000L
        val store = TitleStreamCacheEngine.InMemoryCacheStore()
        val cache = TitleStreamCacheEngine(store = store, clock = { now })

        val signedExpSec = (now / 1_000L) + 180L // expires in 3 min
        val ranked = listOf(
            StreamDedupeRankEngine.RankedStream(
                providerId = "vidzee",
                stream = Stream(
                    name = "Vidzee DCloud",
                    url = "https://cdn2.ngcloud.app/tv/loki/master.m3u8?expires=$signedExpSec"
                ),
                kind = FinderRules.StreamKind.HLS,
                score = 210,
                latencyMs = 420L,
                resolutionHint = 1080,
                canonicalKey = "cdn2.ngcloud.app/tv/loki/master.m3u8"
            )
        )
        cache.putStreams("tmdb:84958:1:1", ranked)
        cache.markAbsent("tmdb:84958:1:1", "vidzee-v6-en")

        assertEquals(1, cache.getValidStreams("tmdb:84958:1:1").size)
        assertTrue(cache.isAbsent("tmdb:84958:1:1", "vidzee-v6-en"))
        assertFalse(cache.isAbsent("tmdb:84958:1:1", "vidzee"))

        // Reload from persisted store -> instant hit preserved
        val reloaded = TitleStreamCacheEngine(store = store, clock = { now })
        assertEquals(1, reloaded.getValidStreams("tmdb:84958:1:1").size)

        // Advance past signed expiry minus 60s safety margin -> link dropped automatically
        now += 130_000L
        assertEquals(0, reloaded.getValidStreams("tmdb:84958:1:1").size)
        // 404 negative cache still active for 1 hour
        assertTrue(reloaded.isAbsent("tmdb:84958:1:1", "vidzee-v6-en"))
    }

    @Test
    fun `stream validator deep HLS segment probe rejects 200 playlist with 500 segment`() = runBlocking {
        val http = mockHttp { url ->
            when {
                url.endsWith("bad.m3u8") -> Triple(
                    200,
                    "application/vnd.apple.mpegurl",
                    "#EXTM3U\n#EXTINF:6.0,\nseg0.ts\n"
                )
                url.endsWith("seg0.ts") -> Triple(500, "text/plain", "Internal Error")
                url.endsWith("good.m3u8") -> Triple(
                    200,
                    "application/vnd.apple.mpegurl",
                    "#EXTM3U\n#EXTINF:6.0,\nok0.ts\n"
                )
                url.endsWith("ok0.ts") -> Triple(206, "video/mp2t", "TSDATA")
                else -> Triple(404, "text/plain", "missing")
            }
        }
        val validator = StreamValidatorEngine(http, probeHlsSegment = true)
        val bad = validator.validate(Stream(url = "https://cdn.ngcloud.app/bad.m3u8"))
        assertTrue("200 playlist with 500 segment must be rejected", bad is StreamValidatorEngine.Result.Invalid)
        assertEquals(ProviderHealthEngine.FailureType.HTTP_SERVER_ERROR, (bad as StreamValidatorEngine.Result.Invalid).failureType)

        val good = validator.validate(Stream(url = "https://cdn2.ngcloud.app/good.m3u8"))
        assertTrue("200 playlist with 206 segment must pass", good is StreamValidatorEngine.Result.Valid)
    }

    @Test
    fun `orchestrator live dedupes shared cdn before onValid and caches winners`() = runBlocking {
        val http = mockHttp { url ->
            when {
                url.endsWith(".m3u8") -> Triple(200, "application/vnd.apple.mpegurl", "#EXTM3U\n#EXTINF:6.0,\nok0.ts\n")
                url.endsWith("ok0.ts") -> Triple(206, "video/mp2t", "TSDATA")
                else -> Triple(404, "text/plain", "missing")
            }
        }
        val cache = TitleStreamCacheEngine()
        val health = ProviderHealthEngine()
        val orchestrator = SourceEngineOrchestrator(
            health = health,
            validator = StreamValidatorEngine(http, probeHlsSegment = true),
            titleCache = cache
        )
        val emittedLive = mutableListOf<String>()
        val entries = listOf(
            Stream(name = "Vidzee DCloud", url = "https://core.vidzee.wtf/dcloud", behaviorHints = StreamHints(bingeGroup = "website:native:vidzee")),
            Stream(name = "VidRock", url = "https://vidrock.net/api/tv/84958/1/1", behaviorHints = StreamHints(bingeGroup = "website:native:vidrock")),
            Stream(name = "VixSrc", url = "https://vixsrc.to/api/tv/84958/1/1", behaviorHints = StreamHints(bingeGroup = "website:native:vixsrc"))
        )
        val winners = orchestrator.raceAndValidate(
            entries = entries,
            titleKey = "tmdb:84958:1:1",
            minWorking = 2,
            resolveOne = { e ->
                when (e.name) {
                    "Vidzee DCloud" -> e.copy(url = "https://cdn2.ngcloud.app/tv/d8P35iJAvi-Lfep1sau_olw6apCYLzVH_uHWdVDzmsI.Q8cMADK5/bigtits.m3u8")
                    "VidRock" -> e.copy(url = "https://cdn2.ngcloud.app/tv/d8P35iJAvi-Lfep1sau_ogyG3T4c3uoC-KtlFzg56e4.54G-EZR8/bigtits.m3u8")
                    else -> e.copy(url = "data:application/vnd.apple.mpegurl;base64,I0VYVE0zVQ==")
                }
            },
            onValid = { r -> synchronized(emittedLive) { emittedLive.add(r.providerId) } }
        )
        assertEquals("live dedupe must emit 2 unique streams, not 3", 2, emittedLive.size)
        assertEquals(2, winners.size)
        assertEquals("winners must be cached for instant reopen", 2, cache.getValidStreams("tmdb:84958:1:1").size)
    }

    @Test
    fun `health engine does not lock out providers on 404 or brief timeout streaks`() {
        var now = 5_000_000L
        val health = ProviderHealthEngine(clock = { now })

        // Per-title 404s never open the global circuit breaker.
        repeat(6) {
            health.recordFailure("vidzee", ProviderHealthEngine.FailureType.HTTP_NOT_FOUND, "404")
        }
        assertFalse("404s must not open circuit globally", health.isOpen("vidzee"))

        // Up to 3 consecutive timeouts leave provider eligible.
        repeat(3) {
            health.recordFailure("vidrock", ProviderHealthEngine.FailureType.TIMEOUT, "timeout")
        }
        assertFalse("3 timeouts must not lock out vidrock", health.isOpen("vidrock"))

        // 4th consecutive timeout opens a short 60s cooldown, then half-opens.
        health.recordFailure("vidrock", ProviderHealthEngine.FailureType.TIMEOUT, "timeout")
        assertTrue("4th timeout should open short cooldown", health.isOpen("vidrock"))
        now += ProviderHealthEngine.SHORT_COOLDOWN_MS + 1_000L
        assertFalse("vidrock should half-open after 60s", health.isOpen("vidrock"))
    }

    @Test
    fun `extensionless HLS tag classifies as HLS and garbage octet-stream is rejected`() = runBlocking {
        val tagged = Stream(
            url = "https://upcloud2.2embed.stream/cdn/abc123",
            behaviorHints = StreamHints(bingeGroup = "website:direct:hls")
        )
        assertEquals(
            FinderRules.Verdict.Playable(FinderRules.StreamKind.HLS),
            FinderRules.classifyStream(tagged)
        )

        val http = mockHttp { url ->
            when {
                url.endsWith("/garbage") -> Triple(200, "application/octet-stream", "NOT_A_REAL_CONTAINER_HEADER_DATA")
                else -> Triple(200, "application/vnd.apple.mpegurl", "#EXTM3U\n#EXTINF:6.0,\nseg0.ts\n")
            }
        }
        val validator = StreamValidatorEngine(http, probeHlsSegment = false)
        val bad = validator.validate(Stream(url = "https://upcloud2.2embed.stream/cdn/garbage"))
        assertTrue("extensionless non-media blob must be rejected", bad is StreamValidatorEngine.Result.Invalid)
        val ok = validator.validate(Stream(url = "https://upcloud2.2embed.stream/cdn/real-hls"))
        assertTrue("extensionless #EXTM3U must pass as HLS", ok is StreamValidatorEngine.Result.Valid && ok.kind == FinderRules.StreamKind.HLS)
    }

    @Test
    fun `stream validator keeps valid HLS playlist when follow-up segment peek times out`() = runBlocking {
        val http = HttpClient(
            userAgent = SF_BROWSER_UA,
            maxBytes = 2L * 1024 * 1024,
            urlGuard = { true },
            dns = Dns.SYSTEM,
            mockInterceptor = Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.endsWith("slow_seg.ts")) {
                    throw java.net.SocketTimeoutException("read timed out")
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("#EXTM3U\n#EXTINF:6.0,\nslow_seg.ts\n".toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                    .build()
            }
        )
        val validator = StreamValidatorEngine(http, probeHlsSegment = true)
        val res = validator.validate(Stream(url = "https://cdn.vidzee.wtf/live.m3u8"))
        assertTrue("valid 200 #EXTM3U must survive slow segment peek timeout", res is StreamValidatorEngine.Result.Valid)
    }

    @Test
    fun `continuous race mode keeps scanning Wave 2 after Wave 1 succeeds and reports progress`() = runBlocking {
        val racer = ParallelRaceEngine(
            tier1Concurrency = 2,
            tier2Concurrency = 2,
            tier1ItemTimeoutMs = 2_000L,
            tier2ItemTimeoutMs = 2_000L,
            waveHardCapMs = 5_000L
        )
        val progressEvents = mutableListOf<Triple<Int, Int, Int>>()
        val tasks = listOf(
            ParallelRaceEngine.Task("t1-a", isTier1Direct = true) { "a" },
            ParallelRaceEngine.Task("t1-b", isTier1Direct = true) { "b" },
            ParallelRaceEngine.Task("t2-c", isTier1Direct = false) { "c" },
            ParallelRaceEngine.Task("t2-d", isTier1Direct = false) { "d" }
        )
        val outcomes = racer.race(
            tasks = tasks,
            minWorking = 1,
            continuousMode = true,
            onProgress = { checked, total, found ->
                synchronized(progressEvents) { progressEvents.add(Triple(checked, total, found)) }
            }
        )
        assertEquals("continuousMode must scan all 4 servers across both waves", 4, outcomes.size)
        assertEquals(4, outcomes.count { it.value != null })
        assertEquals("final progress must reach 4/4 found 4", Triple(4, 4, 4), progressEvents.last())
    }

    @Test
    fun `recipe pack expandDirectCatalog scales cleanly to 1000 entries`() {
        val engine = RecipePackEngine()
        val entries = (1..1000).map { i ->
            RecipePackEngine.DirectServerTemplate(
                id = "srv-$i",
                name = "Server $i",
                homeUrl = "https://s$i.example",
                movieUrl = "https://s$i.example/movie/{tmdb}",
                tvUrl = "https://s$i.example/tv/{tmdb}/{s}/{e}",
                tier = if (i <= 20) 1 else 2
            )
        }
        val pack = RecipePackEngine.Pack(version = "2.3.0", directServers = entries)
        val movieUrls = engine.expandDirectCatalog(pack, tmdbId = 438631L, isSeries = false, season = 0, episode = 0)
        val tvUrls = engine.expandDirectCatalog(pack, tmdbId = 84958L, isSeries = true, season = 1, episode = 1)
        assertEquals(1000, movieUrls.size)
        assertEquals("https://s1.example/movie/438631", movieUrls.first().second)
        assertEquals("https://s1000.example/tv/84958/1/1", tvUrls.last().second)
    }

    @Test
    fun `server pool engine handles 12000 entries enforces host cap ranks proven and persists`() {
        val store = ServerPoolEngine.InMemoryPoolEngineStore()
        val pool = ServerPoolEngine(store = store, capacity = ServerPoolEngine.DEFAULT_CAPACITY, maxPerHost = 12)
        assertTrue("pool capacity must support 10k+", pool.capacity >= 10_000)
        assertTrue("legacy ServerPool capacity must support 10k+", dev.nova.tv.finder.pool.ServerPool.CAPACITY >= 10_000)

        val bulk = (1..12_000).map { i ->
            ServerPoolEngine.Entry(
                id = "srv-$i",
                name = "Server $i",
                homeUrl = "https://host-$i.example",
                movieUrl = "https://host-$i.example/movie/{tmdb}",
                tvUrl = "https://host-$i.example/tv/{tmdb}/{s}/{e}",
                tier = if (i <= 50) 1 else 2,
                registryId = "bulk-test"
            )
        }
        val inserted = pool.upsertAll(bulk, persistNow = true)
        assertEquals(12_000, inserted)
        assertEquals(12_000, pool.size)

        // Per-host cap stops a single host from flooding the pool.
        val flood = (1..30).map { i ->
            ServerPoolEngine.Entry(
                id = "flood-$i",
                name = "Flood $i",
                homeUrl = "https://spam.example",
                movieUrl = "https://spam.example/m/{tmdb}/$i"
            )
        }
        assertEquals(12, pool.upsertAll(flood))

        // Proven winner ranks at the very top of nextBatch.
        pool.recordOutcome("srv-9999", hit = true)
        pool.recordOutcome("srv-9999", hit = true)
        pool.flush()
        val reloaded = ServerPoolEngine(store = store)
        assertEquals(12_012, reloaded.size)
        val batch = reloaded.nextBatch(maxCount = 5, isSeries = false)
        assertEquals("srv-9999", batch.first().id)

        // Eviction protects proven winners when capacity is tight.
        val tiny = ServerPoolEngine(capacity = 2, maxPerHost = 5)
        tiny.upsertAll(
            listOf(
                ServerPoolEngine.Entry("keep", "Keep", "https://keep.example", movieUrl = "https://keep.example/{tmdb}", tier = 1),
                ServerPoolEngine.Entry("dead", "Dead", "https://dead.example", movieUrl = "https://dead.example/{tmdb}", tier = 2)
            )
        )
        tiny.recordOutcome("keep", hit = true)
        tiny.recordOutcome("dead", hit = false)
        tiny.recordOutcome("dead", hit = false)
        tiny.upsertAll(
            listOf(ServerPoolEngine.Entry("fresh", "Fresh", "https://fresh.example", movieUrl = "https://fresh.example/{tmdb}", tier = 1))
        )
        val ids = tiny.snapshotAll().map { it.id }.toSet()
        assertTrue("keep must survive eviction", "keep" in ids)
        assertTrue("fresh must displace dead", "fresh" in ids)
    }

    @Test
    fun `source registry engine enforces https parses multiple formats and keeps last good on error`() = runBlocking {
        assertFalse(SourceRegistryEngine.isAllowedRegistryUrl("http://example.com/pack.json"))
        assertFalse(SourceRegistryEngine.isAllowedRegistryUrl("https://localhost/pack.json"))
        assertFalse(SourceRegistryEngine.isAllowedRegistryUrl("https://192.168.1.5/pack.json"))
        assertTrue(SourceRegistryEngine.isAllowedRegistryUrl("https://raw.githubusercontent.com/org/repo/main/pack.json"))

        var failRemote = false
        val http = mockHttp { url ->
            if (failRemote) Triple(503, "text/plain", "down")
            else Triple(
                200,
                "application/json",
                """{"providers":[{"id":"ext-1","name":"Ext 1","homeUrl":"https://ext1.example","movieUrl":"https://ext1.example/m/{tmdb}","tvUrl":"https://ext1.example/t/{tmdb}/{s}/{e}","tier":1}]}"""
            )
        }
        val pool = ServerPoolEngine()
        val reg = SourceRegistryEngine(http = http, pool = pool)

        // Bundled RecipePackEngine JSON format
        val b = reg.ingestBundledPack("""{"directServers":[{"id":"b1","name":"Bundled 1","homeUrl":"https://b1.example","movieUrl":"https://b1.example/{tmdb}"}]}""")
        assertEquals(1, b.addedCount)

        // Raw array format
        val arrParsed = reg.parseEntries("""[{"id":"a1","name":"Arr 1","homeUrl":"https://a1.example","movieUrl":"https://a1.example/{tmdb}"}]""", "arr")
        assertEquals(1, arrParsed.size)

        // Remote HTTPS registry syncs cleanly
        val added = reg.addRegistry("https://raw.githubusercontent.com/org/repo/main/providers.json", "Test")!!
        val ok = reg.syncOne(added.id)
        assertTrue(ok.ok)
        assertEquals(1, ok.addedCount)
        assertEquals(2, pool.size)

        // Network outage preserves existing pool entries and records error.
        failRemote = true
        val err = reg.syncOne(added.id)
        assertFalse(err.ok)
        assertEquals(2, pool.size)

        // Orchestrator poolCandidates excludes built-ins and open-circuit providers.
        val health = ProviderHealthEngine()
        health.recordFailure("ext-1", ProviderHealthEngine.FailureType.DNS_DEAD, "nxdomain")
        val orch = SourceEngineOrchestrator(health = health, pool = pool, registries = reg)
        val extras = orch.poolCandidates(tmdbId = 438631L, isSeries = false, season = 0, episode = 0, excludeIds = setOf("b1"))
        assertTrue("excluded built-in and open-circuit entry must be skipped", extras.isEmpty())
    }

    @Test
    fun `direct-server registry parses Nuvio scrapers and CloudStream meta-repo and blocks addons and torrents`() {
        val pool = ServerPoolEngine(capacity = 500)
        val reg = SourceRegistryEngine(http = null, pool = pool)

        // Addon & torrent URLs are strictly rejected at registration time.
        assertTrue(reg.addRegistry("https://torrentio.strem.fun/manifest.json", "Torrentio") == null)
        assertTrue(reg.addRegistry("https://example.org/stremio-addon/manifest.json", "Addon") == null)
        assertTrue(reg.addRegistry("https://example.org/debrid/providers.json", "Debrid") == null)

        // Nuvio `scrapers` format resolves relative `filename` against raw manifest base URL.
        val nuvio = """
            {"name":"Sample","scrapers":[
              {"id":"alpha","name":"Alpha Direct","filename":"providers/alpha.js","enabled":true},
              {"id":"torr","name":"Torrent Mirror","filename":"providers/torrent.js","enabled":true},
              {"id":"rd","name":"RealDebrid Source","url":"https://rd.example/api","enabled":true}
            ]}
        """.trimIndent()
        val parsedNuvio = reg.parseEntries(
            nuvio,
            registryId = "sample",
            sourceUrl = "https://raw.githubusercontent.com/org/sample/main/manifest.json"
        )
        assertEquals(1, parsedNuvio.size)
        assertEquals("alpha", parsedNuvio[0].id)
        assertEquals("https://raw.githubusercontent.com/org/sample/main/providers/alpha.js", parsedNuvio[0].homeUrl)

        // CloudStream `repo.json` meta-repo `pluginLists` parsing excludes addon/torrent lists.
        val metaRepo = """
            {"name":"Meta","pluginLists":[
              "https://raw.githubusercontent.com/org/ext/builds/plugins.json",
              "https://raw.githubusercontent.com/org/torrent-ext/builds/plugins.json",
              "http://insecure.example/plugins.json"
            ]}
        """.trimIndent()
        assertEquals(
            listOf("https://raw.githubusercontent.com/org/ext/builds/plugins.json"),
            reg.parsePluginLists(metaRepo)
        )

        // CloudStream compiled `.cs3` binaries cannot execute in Kotlin/WebView and are
        // deliberately skipped (previously flooded the pool with 500+ dead rows).
        val pluginsJson = """
            [
              {"internalName":"DirectHub","name":"Direct Hub","url":"https://example.org/DirectHub.cs3"},
              {"internalName":"MagnetBox","name":"Magnet Box","url":"https://example.org/MagnetBox.cs3"},
              {"internalName":"PlayableJs","name":"Playable JS","url":"https://example.org/playable.js"}
            ]
        """.trimIndent()
        val parsedPlugins = reg.parseEntries(pluginsJson, registryId = "cs")
        assertEquals(1, parsedPlugins.size)
        assertEquals("playablejs", parsedPlugins[0].id)
    }

    @Test
    fun `github discovery accepts direct-server provider repos and rejects addon or torrent repos`() {
        val pool = ServerPoolEngine(capacity = 500)
        val reg = SourceRegistryEngine(http = null, pool = pool)
        val searchPayload = """
            {"items":[
              {"full_name":"alice/nuvio-providers","description":"Direct HLS scrapers","homepage":"","default_branch":"main","archived":false},
              {"full_name":"bob/cloudstream-extensions","description":"Direct extensions","homepage":"https://raw.githubusercontent.com/bob/ext/builds/repo.json","default_branch":"master","archived":false},
              {"full_name":"eve/stremio-torrent-addon","description":"Stremio addon","homepage":"","default_branch":"main","archived":false},
              {"full_name":"old/nuvio-providers","description":"Old repo","homepage":"","default_branch":"main","archived":true}
            ]}
        """.trimIndent()
        val discovered = reg.parseGitHubDiscoveryResponse(searchPayload)
        assertEquals(2, discovered.size)
        assertTrue(discovered.any { it.first == "https://raw.githubusercontent.com/alice/nuvio-providers/main/manifest.json" })
        assertTrue(discovered.any { it.first == "https://raw.githubusercontent.com/bob/ext/builds/repo.json" })
    }

    @Test
    fun `parallel race preserves completed Wave 2 outcomes and uses independent wave2HardCapMs`() = runBlocking {
        val racer = ParallelRaceEngine(
            tier1Concurrency = 2,
            tier2Concurrency = 2,
            tier1ItemTimeoutMs = 500L,
            tier2ItemTimeoutMs = 500L,
            waveHardCapMs = 120L,
            wave2HardCapMs = 450L
        )
        val tasks = listOf(
            ParallelRaceEngine.Task("fast", isTier1Direct = true) { kotlinx.coroutines.delay(90L); "w1" },
            ParallelRaceEngine.Task("w2-ok", isTier1Direct = false) { kotlinx.coroutines.delay(150L); "w2-ok" },
            ParallelRaceEngine.Task("w2-slow", isTier1Direct = false) { kotlinx.coroutines.delay(1_000L); "w2-slow" }
        )
        val outcomes = racer.race(tasks, minWorking = 1, continuousMode = true)
        assertTrue("Wave 2 fast winner must survive even when tail task hits wave2HardCapMs", outcomes.any { it.id == "w2-ok" && it.value == "w2-ok" })
        assertTrue("Wave 1 winner must be present", outcomes.any { it.id == "fast" && it.value == "w1" })
    }

    @Test
    fun `Nuvio JS plugin runtime filters script URLs and parses only direct streams`() {
        assertTrue(NuvioJsPluginRuntime.isAllowedScriptUrl("https://raw.githubusercontent.com/org/repo/main/providers/demo.js"))
        assertFalse(NuvioJsPluginRuntime.isAllowedScriptUrl("http://insecure.example/demo.js"))
        assertFalse(NuvioJsPluginRuntime.isAllowedScriptUrl("https://example.org/demo.cs3"))
        assertFalse(NuvioJsPluginRuntime.isAllowedScriptUrl("https://example.org/torrent-provider.js"))
        assertFalse(NuvioJsPluginRuntime.isAllowedScriptUrl("https://192.168.1.10/demo.js"))

        val payload = """
            [
              {"name":"Demo","title":"1080p HLS","quality":"1080p","url":"https://cdn.example.org/video/master.m3u8","headers":{"Referer":"https://example.org/"}},
              {"name":"BadMagnet","url":"magnet:?xt=urn:btih:123456"},
              {"name":"BadAddon","url":"https://torrentio.strem.fun/stream/movie/123.json"},
              {"name":"DirectMP4","url":"https://cdn2.example.org/film.mp4"}
            ]
        """.trimIndent()
        val streams = NuvioJsPluginRuntime.parsePluginStreams(payload, "demo", "Demo Provider")
        assertEquals(2, streams.size)
        assertEquals("https://cdn.example.org/video/master.m3u8", streams[0].url)
        assertEquals("https://example.org/", streams[0].behaviorHints?.proxyHeaders?.request?.get("Referer"))
        assertEquals("website:plugin:demo", streams[0].behaviorHints?.bingeGroup)
        assertEquals("https://cdn2.example.org/film.mp4", streams[1].url)
    }

    @Test
    fun `orchestrator separates JS plugins from ExtractorRegistry poolCandidates`() {
        val pool = ServerPoolEngine(capacity = 500)
        pool.upsertAll(
            listOf(
                ServerPoolEngine.Entry("js1", "JS One", "https://raw.githubusercontent.com/org/r/main/providers/one.js"),
                ServerPoolEngine.Entry("cs1", "CS One", "https://raw.githubusercontent.com/org/r/builds/One.cs3"),
                ServerPoolEngine.Entry("dir1", "Direct One", "https://direct.example", movieUrl = "https://direct.example/movie/{tmdb}")
            )
        )
        val orch = SourceEngineOrchestrator(pool = pool)
        val js = orch.jsPluginEntries(isSeries = false)
        assertEquals(1, js.size)
        assertEquals("js1", js[0].id)

        val candidates = orch.poolCandidates(tmdbId = 12345L, isSeries = false, season = 0, episode = 0)
        assertEquals(1, candidates.size)
        assertTrue(candidates[0].url!!.contains("direct.example/movie/12345"))
    }

    @Test
    fun `access classifier routes every source type to its own protocol and penalizes anime OVA for TV`() {
        assertEquals(
            AccessProtocol.JSON_API,
            SourceAccessClassifierEngine.classify(providerId = "vixsrc", url = "https://vixsrc.to/api/tv/1/1/1").protocol
        )
        assertEquals(
            AccessProtocol.ENCRYPTED_JSON_API,
            SourceAccessClassifierEngine.classify(providerId = "vidlink", url = "https://vidlink.pro/tv/1/1/1").protocol
        )
        assertEquals(
            AccessProtocol.RCP_IFRAME_CHAIN,
            SourceAccessClassifierEngine.classify(providerId = "vidsrc-pm", url = "https://vidsrc.pm/embed/tv/1/1/1").protocol
        )
        assertEquals(
            AccessProtocol.HTML_PLAYER_SHELL,
            SourceAccessClassifierEngine.classify(providerId = "multiembed", url = "https://streamingnow.mov/?play=abc").protocol
        )
        assertEquals(
            AccessProtocol.OBFUSCATED_CONTAINER,
            SourceAccessClassifierEngine.classify(providerId = "mapple", url = "https://vidfast.vc/_protection/v3/abc/manifest.vfm").protocol
        )
        assertEquals(
            AccessProtocol.SPA_WEBVIEW_EMBED,
            SourceAccessClassifierEngine.classify(providerId = "vidnest-fun", url = "https://vidnest.fun/tv/1/1/1").protocol
        )
        assertEquals(
            AccessProtocol.ANIME_CATALOG_SITE,
            SourceAccessClassifierEngine.classify(providerId = "site:anisuge.tv", url = "https://anisuge.tv/anime/re-zero/ep-1").protocol
        )
        // Google-hosted direct media must NOT force Range or Referer/Origin.
        val gProfile = SourceAccessClassifierEngine.classify(
            providerId = "chq",
            url = "https://video-downloads.googleusercontent.com/ADGPM2m.mp4"
        )
        assertEquals(AccessProtocol.DIRECT_MEDIA, gProfile.protocol)
        assertFalse(gProfile.supportsRangeProbe)
        assertFalse(gProfile.requiresBrowserHeaders)

        // Anime TV series disambiguation penalizes movie/OVA slugs like The Frozen Bond.
        val ovaPenalty = SourceAccessClassifierEngine.animeTypeAdjustment(
            "https://anisuge.tv/anime/re-zero-starting-life-in-another-world-the-frozen-bond-tgool/ep-1",
            isSeries = true
        )
        assertTrue("Expected movie/OVA slug to be penalized for TV series", ovaPenalty < 0)
    }

    @Test
    fun `access transaction engine adapts headers and classifies failures cleanly`() {
        val googleStream = Stream(
            url = "https://video-downloads.googleusercontent.com/ADGPM2m.mp4",
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(request = mapOf("Referer" to "https://chq-api.ddns.me/", "Origin" to "https://chq-api.ddns.me"))
            )
        )
        val gProfile = SourceAccessClassifierEngine.classifyStream(googleStream, "chq")
        val prepared = AccessTransactionEngine.prepareStream(googleStream, gProfile)
        assertTrue("Google media must strip Referer", prepared.requestHeaders.keys.none { it.equals("Referer", true) })
        assertTrue("Google media must strip Origin", prepared.requestHeaders.keys.none { it.equals("Origin", true) })
        assertTrue("Google media must keep User-Agent", prepared.requestHeaders.keys.any { it.equals("User-Agent", true) })

        val bareStream = Stream(url = "https://cdn.example.org/video/index.m3u8")
        val withOrigin = AccessTransactionEngine.withOriginHeaders(bareStream)
        assertEquals("https://cdn.example.org", withOrigin.requestHeaders["Origin"])
        assertEquals("https://cdn.example.org/", withOrigin.requestHeaders["Referer"])

        assertEquals(
            AccessTransactionEngine.FailureClass.OBFUSCATED_CONTAINER,
            AccessTransactionEngine.classifyHttpFailure(null, "obfuscated container (.vfm)")
        )
        assertEquals(
            AccessTransactionEngine.FailureClass.RANGE_REJECTED_400,
            AccessTransactionEngine.classifyHttpFailure(400, "unexpected HTTP 400")
        )
        assertEquals(
            AccessTransactionEngine.FailureClass.HEADER_MISMATCH_403,
            AccessTransactionEngine.classifyHttpFailure(403, "HTTP 403")
        )
        assertEquals(
            AccessTransactionEngine.FailureClass.MALFORMED_MEDIA,
            AccessTransactionEngine.classifyHttpFailure(200, "HLS segment missing TS/fMP4 sync byte")
        )
    }
}
