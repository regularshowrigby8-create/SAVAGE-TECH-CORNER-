package dev.nova.tv.finder

import dev.nova.tv.finder.engines.PoolDeepProbeEngine
import dev.nova.tv.finder.engines.PoolFastReachEngine
import dev.nova.tv.finder.engines.PoolSweepCoordinator
import dev.nova.tv.finder.engines.ProviderHealthEngine
import dev.nova.tv.finder.engines.ServerPoolEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolSweepCoordinatorTest {

    @Test
    fun sweepsAll850EntriesWithoutTruncation() = runBlocking {
        val pool = ServerPoolEngine()
        val health = ProviderHealthEngine()

        // Seed 850 distinct entries (> 800, far above the old 60-entry per-title batch).
        val entries = (0 until 850).map { i ->
            val home = when {
                i < 820 -> "https://srv$i.example.com/"
                else -> "http://127.0.0.${i - 819}/blocked" // 30 distinct invalid/private hosts
            }
            ServerPoolEngine.Entry(
                id = "srv-$i",
                name = "Server $i",
                homeUrl = home,
                movieUrl = if (i < 820) "https://srv$i.example.com/movie/{tmdb}" else ""
            )
        }
        pool.upsertAll(entries, persistNow = false)
        assertEquals(850, pool.size)

        val fast = PoolFastReachEngine(
            transport = object : PoolFastReachEngine.ReachTransport {
                override suspend fun check(url: String): PoolFastReachEngine.RawResponse {
                    val idx = Regex("srv(\\d+)").find(url)?.groupValues?.get(1)?.toInt() ?: -1
                    return when {
                        idx in 0..349 -> PoolFastReachEngine.RawResponse(200, "text/html", 25L)
                        idx in 350..449 -> PoolFastReachEngine.RawResponse(403, "text/html", 40L) // bot wall
                        idx in 450..699 -> PoolFastReachEngine.RawResponse(404, "text/html", 30L) // dead
                        idx in 700..799 -> PoolFastReachEngine.RawResponse(0, "", 3500L, timedOut = true)
                        else -> PoolFastReachEngine.RawResponse(200, "text/html", 20L) // 800..819 will fail deep parked check
                    }
                }
            },
            concurrency = 64,
            perHostConcurrency = 4,
            timeoutMs = 1_000L
        )

        val deep = PoolDeepProbeEngine(
            fetcher = object : PoolDeepProbeEngine.BodyFetcher {
                override suspend fun fetchSample(url: String, maxBytes: Int): PoolDeepProbeEngine.SampleResponse {
                    val idx = Regex("srv(\\d+)").find(url)?.groupValues?.get(1)?.toInt() ?: -1
                    return if (idx in 800..819) {
                        PoolDeepProbeEngine.SampleResponse(200, "<html>This domain is parked at sedoparking</html>", "text/html", 35L)
                    } else {
                        PoolDeepProbeEngine.SampleResponse(200, "<html><title>Watch</title></html>", "text/html", 30L)
                    }
                }
            },
            concurrency = 24,
            perHostConcurrency = 2,
            timeoutMs = 1_000L
        )

        val coordinator = PoolSweepCoordinator(
            pool = pool,
            health = health,
            fastEngine = fast,
            deepEngine = deep,
            waveSize = 120
        )

        val report = coordinator.sweepAll()
        assertFalse(report.running)
        assertEquals(850, report.total)
        assertEquals(850, report.probed)
        assertEquals(350, report.alive)       // 0..349
        assertEquals(100, report.botWalled)   // 350..449
        assertEquals(270, report.dead)        // 450..699 (250) + 800..819 parked (20)
        assertEquals(100, report.timeout)     // 700..799
        assertEquals(30, report.invalid)      // 820..849
        assertTrue(report.summaryLine.contains("Probed 850/850"))
        assertTrue(report.summaryLine.contains("350 alive"))
    }
}
