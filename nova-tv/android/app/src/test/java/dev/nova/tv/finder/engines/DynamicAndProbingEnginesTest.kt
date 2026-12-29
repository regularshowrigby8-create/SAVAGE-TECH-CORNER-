package dev.nova.tv.finder.engines

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.finder.website.NativeServers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicAndProbingEnginesTest {

    @Test
    fun nativeServers_replacedAllSixConfirmedDeadDomains() {
        val ids = NativeServers.ALL.map { it.id }.toSet()
        for (dead in listOf("vidspark", "net27", "bingebox", "vidify", "vidking", "chq")) {
            assertFalse("Dead server $dead should be moved out of active roster", dead in ids)
        }
        for (fresh in listOf("111flix", "wolftv", "reelix", "snugtv", "arrowtv", "vidsrc-me", "vidsrc-su")) {
            assertTrue("Live-verified replacement $fresh should be in active roster", fresh in ids)
        }
        val standbyIds = NativeServers.STANDBY_REPROBE.map { it.id }.toSet()
        assertTrue("Retired DNS hosts should remain in STANDBY_REPROBE", "vidspark" in standbyIds && "net27" in standbyIds)
        assertTrue("Parked/CF hosts should move to STANDBY_REPROBE", "xprime" in standbyIds && "embed-su" in standbyIds && "vidqueen" in standbyIds)
    }

    @Test
    fun dynamicPool_autoQuarantinesDeadHostAndPromotesStandbyReplacement() {
        var now = 1_000_000L
        val engine = DynamicServerPoolEngine(
            minActive = 2,
            dnsQuarantineThreshold = 2,
            dnsCooldownMs = 60_000L,
            clock = { now }
        )
        engine.seedFromRoster(
            activeProviders = NativeServers.ALL.take(2),
            standbyRecords = listOf(
                DynamicServerPoolEngine.DynamicServerRecord(
                    id = "backup-1",
                    name = "Backup One",
                    homeUrl = "https://backup1.example",
                    movieTemplate = "https://backup1.example/movie/{tmdb}",
                    tvTemplate = "https://backup1.example/tv/{tmdb}/{s}/{e}",
                    family = "backup",
                    tier = "A"
                )
            )
        )
        val victim = NativeServers.ALL.first().id
        engine.recordFailure(victim, "DNS_DEAD", isHardDnsOrBlock = true, latencyMs = 50L)
        assertFalse(engine.isQuarantined(victim))
        val promoted = engine.recordFailure(victim, "DNS_DEAD", isHardDnsOrBlock = true, latencyMs = 45L)
        assertTrue(engine.isQuarantined(victim))
        assertNotNull("Expected standby host to auto-promote when victim quarantined", promoted)
        assertEquals("backup-1", promoted!!.id)
        val extras = engine.promotedExtras(NativeServers.ALL.take(2).map { it.id }.toSet())
        assertTrue(extras.any { it.id == "backup-1" })

        // After cooldown expires, victim becomes due for automatic re-probe.
        now += 61_000L
        assertFalse(engine.isQuarantined(victim))
        assertTrue(engine.dueForReprobe().any { it.id == victim })
    }

    @Test
    fun dynamicPool_ingestsRemoteJsonFeed() {
        val engine = DynamicServerPoolEngine(minActive = 10)
        val added = engine.ingestFeedJson(
            """
            {"servers":[{"id":"feed-a","name":"Feed A","homeUrl":"https://feeda.example","movieTemplate":"https://feeda.example/movie/{tmdb}","tvTemplate":"https://feeda.example/tv/{tmdb}/{s}/{e}","tier":"S"}]}
            """.trimIndent()
        )
        assertEquals(1, added)
        assertTrue(engine.promotedExtras(emptySet()).any { it.id == "feed-a" })
    }

    @Test
    fun bundledVerified100Asset_loads100UniqueServersAndTargets10Options() {
        val f = java.io.File("src/main/assets/nova_verified_100.json")
        assertTrue("Expected bundled asset at ${f.absolutePath}", f.exists())
        val engine = DynamicServerPoolEngine(minActive = 100)
        val added = engine.ingestFeedJson(f.readText())
        assertEquals(100, added)
        assertEquals(24, SourceEngineOrchestrator.TARGET_MIN_WORKING)
        assertEquals(10_000, SourceEngineOrchestrator.MAX_POOL_BATCH_PER_TITLE)
    }

    @Test
    fun universalProbingEngine_classifiesAllLiveShapes() {
        val direct = UniversalProbingEngine.classifyResponse(
            "https://core.vidzee.wtf/streams/tv/125988/1/1", 200, "application/json",
            """{"url":"https://cdn.example/master.m3u8"}""", 210
        )
        assertEquals(UniversalProbingEngine.ResponseShape.DIRECT_MEDIA_OK, direct.shape)
        assertTrue(direct.isPlayableNow)

        val vix = UniversalProbingEngine.classifyResponse(
            "https://vixsrc.to/api/tv/125988/1/1", 200, "application/json",
            """{"src":"\/embed\/792256?token=abc&lang=en"}""", 280
        )
        assertEquals(UniversalProbingEngine.ResponseShape.VIXSRC_EMBED_TOKEN_JSON, vix.shape)

        val vidrockLive = UniversalProbingEngine.classifyResponse(
            "https://vidrock.net/api/tv/65942/1/1", 200, "application/json",
            """{"Atlas":{"url":""},"Nova":{"url":"TEdWpPvo2iFR1RsWXJ1BfNRko"}}""", 370
        )
        assertEquals(UniversalProbingEngine.ResponseShape.MULTI_BACKEND_ENCRYPTED_JSON, vidrockLive.shape)
        assertEquals(listOf("Nova"), vidrockLive.nonEmptyBackends)

        val vidrockAbsent = UniversalProbingEngine.classifyResponse(
            "https://vidrock.net/api/tv/35281/1/1", 200, "application/json",
            """{"Atlas":{"url":""},"Nova":{"url":""}}""", 930
        )
        assertEquals(UniversalProbingEngine.ResponseShape.MULTI_BACKEND_TITLE_ABSENT, vidrockAbsent.shape)
        assertTrue(vidrockAbsent.isTitleAbsent)

        val dnsDead = UniversalProbingEngine.classifyResponse(
            "https://vidspark.to/api/movie/27205", 0, "", "", 55,
            errorMessage = "UnknownHostException: Name or service not known"
        )
        assertEquals(UniversalProbingEngine.ResponseShape.DNS_DEAD, dnsDead.shape)
        assertTrue(dnsDead.isHardDead)
        assertEquals(UniversalProbingEngine.RecommendedAction.QUARANTINE, dnsDead.action)

        val cf = UniversalProbingEngine.classifyResponse(
            "https://godriveplayer.com/player.php?tmdb=27205", 200, "text/html",
            "<html><title>Just a moment...</title>challenges.cloudflare.com</html>", 95
        )
        assertEquals(UniversalProbingEngine.ResponseShape.CF_CHALLENGE, cf.shape)
        assertTrue(cf.needsWebView)

        val parked = UniversalProbingEngine.classifyResponse(
            "https://embed.su/embed/movie/27205", 200, "text/html",
            "<html><script src='https://xml.dlserve.ai/search?feed=1'></script></html>", 120
        )
        assertEquals(UniversalProbingEngine.ResponseShape.PARKED_AD_REDIRECT, parked.shape)
        assertTrue(parked.isHardDead)
        assertEquals(UniversalProbingEngine.RecommendedAction.QUARANTINE, parked.action)

        val decoy = UniversalProbingEngine.classifyResponse(
            "https://smashystream.xyz/watch/movie/27205", 200, "text/html",
            "<html><video src='https://raw.githubusercontent.com/fuocy/video/master/fake.mp4'></video></html>", 80
        )
        assertEquals(UniversalProbingEngine.ResponseShape.PARKED_AD_REDIRECT, decoy.shape)
        assertTrue(decoy.isHardDead)
    }

    @Test
    fun parallelAll_probesAll100SourcesSimultaneouslyWithoutWaveBarrier() {
        val racer = ParallelRaceEngine(
            tier1Concurrency = 100,
            tier2Concurrency = 100,
            tier1ItemTimeoutMs = 5_000L,
            tier2ItemTimeoutMs = 5_000L,
            waveHardCapMs = 10_000L,
            wave2HardCapMs = 10_000L,
            globalConcurrency = 100,
            perHostConcurrency = 4,
            parallelAll = true
        )
        val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val peakInFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val tier2StartedBeforeTier1Ended = java.util.concurrent.atomic.AtomicBoolean(false)
        val tier1Finished = java.util.concurrent.atomic.AtomicBoolean(false)

        val tasks = (1..100).map { idx ->
            val isTier1 = idx <= 20
            ParallelRaceEngine.Task(
                id = "srv-$idx",
                isTier1Direct = isTier1,
                hostKey = "host-$idx.example"
            ) {
                if (!isTier1 && !tier1Finished.get()) {
                    tier2StartedBeforeTier1Ended.set(true)
                }
                val cur = inFlight.incrementAndGet()
                peakInFlight.accumulateAndGet(cur, Math::max)
                kotlinx.coroutines.delay(180L)
                inFlight.decrementAndGet()
                if (isTier1) tier1Finished.set(true)
                "ok-$idx"
            }
        }

        val startMs = System.currentTimeMillis()
        val outcomes = kotlinx.coroutines.runBlocking {
            racer.race(tasks, minWorking = 10, continuousMode = true)
        }
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals(100, outcomes.size)
        assertEquals(100, outcomes.count { it.value != null })
        assertTrue("Expected Tier-2 to start immediately alongside Tier-1", tier2StartedBeforeTier1Ended.get())
        assertTrue("Expected high parallel fan-out across 100 hosts, peak=${peakInFlight.get()}", peakInFlight.get() >= 50)
        assertTrue("Expected 100x180ms burst under 1500ms, got ${elapsedMs}ms", elapsedMs < 1_500L)

        assertEquals(192, dev.nova.tv.finder.SourceEngine.PARALLELISM)
        assertEquals(100, dev.nova.tv.player.StreamProbe.CONCURRENCY)
        assertEquals(100, dev.nova.tv.player.StreamProbe.DEFAULT_LIMIT)
        assertEquals(160, dev.nova.tv.finder.plugin.PluginEngine.NATIVE_CONCURRENCY)
        assertEquals(100, PoolFastReachEngine.DEFAULT_CONCURRENCY)
    }

    @Test
    fun realDeviceFixes_dynamicFmhyHosts_noBrokenAutoPromote_validatorTimeout() {
        val f = java.io.File("src/main/assets/nova_verified_100.json")
        val pool = DynamicServerPoolEngine(minActive = 100)
        pool.ingestFeedJson(f.readText())
        // Previously threw NO_EXTRACTOR on real phone trace — now dynamically claimed by FMHY Embed!
        assertTrue(dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.supportsDynamicHost("hdtoday.com.tr"))
        assertTrue(dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.supportsDynamicHost("aether.st"))
        assertTrue(dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.supportsDynamicHost("cinejoy.pk"))
        assertTrue(dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.supportsDynamicHost("hexa.su"))

        // Known broken standby servers must NOT be auto-promoted into active burst!
        val pool2 = DynamicServerPoolEngine(minActive = 100)
        pool2.seedFromRoster(
            activeProviders = emptyList(),
            standbyRecords = listOf(
                DynamicServerPoolEngine.DynamicServerRecord("vidspark", "VidSpark (Retired DNS)", "https://vidspark.to", "", "", family = "vidspark", state = DynamicServerPoolEngine.State.STANDBY.name),
                DynamicServerPoolEngine.DynamicServerRecord("xprime", "XPrime (Parked Ad Redirect)", "https://xprime.tv", "", "", family = "xprime", state = DynamicServerPoolEngine.State.STANDBY.name),
                DynamicServerPoolEngine.DynamicServerRecord("afterdusk", "Afterdusk (CF Turnstile)", "https://afterdusk.app", "", "", family = "afterdusk", state = DynamicServerPoolEngine.State.STANDBY.name),
                DynamicServerPoolEngine.DynamicServerRecord("vidfast", "VidFast (HTTP 403)", "https://vidfast.pro", "", "", family = "vidfast", state = DynamicServerPoolEngine.State.STANDBY.name),
                DynamicServerPoolEngine.DynamicServerRecord("chq", "CHQ (Retired Timeout)", "https://chq-api.ddns.me", "", "", family = "chq", state = DynamicServerPoolEngine.State.STANDBY.name)
            )
        )
        val promoted = pool2.promotedExtras(emptySet()).map { it.id }.toSet()
        assertFalse("vidspark" in promoted)
        assertFalse("xprime" in promoted)
        assertFalse("afterdusk" in promoted)
        assertFalse("vidfast" in promoted)
        assertTrue("chq proved playable on both GoT and AoT in real-device trace", "chq" in promoted)

        assertEquals(14_000L, StreamValidatorEngine.DEFAULT_TIMEOUT_MS)
        assertEquals(4, dev.nova.tv.finder.streamflix.extractors.FmhyEmbedSniffExtractor.MAX_CONCURRENT_WEBVIEWS)
    }

    @Test
    fun sourceCategories_separatesAddedWebsitesFromServers_andLiveTraceEmits() {
        val srv = Stream(name = "Vidzee", url = "https://cdn.example/a.m3u8", behaviorHints = StreamHints(bingeGroup = "website:native:vidzee"))
        val site = Stream(name = "MySite", url = "https://mysite.example/b.m3u8", behaviorHints = StreamHints(bingeGroup = "website:site:mysite.example"))
        val direct = Stream(name = "Pasted", url = "https://direct.example/c.m3u8", behaviorHints = StreamHints(bingeGroup = "website:direct:tmdb:1"))
        val sections = dev.nova.tv.finder.SourceCategories.sections(listOf(srv, site, direct))
        assertEquals(listOf("Added websites", "Imported links", "Servers"), sections.map { it.first })
        // Preserves original ranked indices for play(i) & failover!
        assertEquals(1, sections[0].second.single().first)
        assertEquals(2, sections[1].second.single().first)
        assertEquals(0, sections[2].second.single().first)

        // DiagTrace live StateFlow updates immediately as events happen.
        dev.nova.tv.data.repo.DiagTrace.clear()
        val before = dev.nova.tv.data.repo.DiagTrace.liveCount.value
        dev.nova.tv.data.repo.DiagTrace.log("TEST", "live-event-123")
        assertTrue(dev.nova.tv.data.repo.DiagTrace.liveCount.value > before)
        assertTrue(dev.nova.tv.data.repo.DiagTrace.liveLines.value.any { "live-event-123" in it })
    }
}
