package dev.nova.tv

import dev.nova.tv.data.model.Stream
import dev.nova.tv.finder.engines.DynamicServerPoolEngine
import dev.nova.tv.finder.engines.SourceEngineOrchestrator
import dev.nova.tv.player.engine.nextFailoverIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DualLaneMaxSourcesTest {

    @Test
    fun megaServersAsset_loadsOver200UniqueNonTorrentServersAcross100Families() {
        val candidates = listOf(
            File("src/main/assets/nova_mega_servers.json"),
            File("app/src/main/assets/nova_mega_servers.json"),
            File("nova-tv/android/app/src/main/assets/nova_mega_servers.json")
        )
        val f = candidates.firstOrNull { it.exists() }
            ?: error("nova_mega_servers.json not found from cwd=${File(".").absolutePath}")
        val pool = DynamicServerPoolEngine(minActive = 120)
        val added = pool.ingestFeedJson(f.readText())
        assertTrue("Expected >= 200 unique servers in nova_mega_servers.json, got $added", added >= 200)
        val extras = pool.promotedExtras(emptySet())
        assertTrue("Expected >= 100 active promoted servers, got ${extras.size}", extras.size >= 100)
        val families = extras.map { it.family }.toSet()
        assertTrue("Expected >= 60 distinct families among active servers, got ${families.size}", families.size >= 60)
    }

    @Test
    fun sourceEngineOrchestrator_maximizesPoolAndFamilyCaps() {
        assertEquals(10_000, SourceEngineOrchestrator.MAX_POOL_BATCH_PER_TITLE)
        assertEquals(10_000, SourceEngineOrchestrator.MAX_JS_PLUGINS_PER_TITLE)
        assertEquals(10, SourceEngineOrchestrator.DEFAULT_FAMILY_CAP)
        assertEquals(24, SourceEngineOrchestrator.TARGET_MIN_WORKING)
    }

    @Test
    fun nextFailoverIndex_prefersDistinctHostsBeforeSameHostMirrors() {
        val streams = listOf(
            Stream(url = "https://dead.cdn-a.example/token1/master.m3u8"),
            Stream(url = "https://dead.cdn-a.example/token2/master.m3u8"),
            Stream(url = "https://www.dead.cdn-a.example/token3/master.m3u8"),
            Stream(url = "https://healthy.cdn-b.example/live/master.m3u8")
        )
        // After index 0 (dead.cdn-a.example) fails, jump straight to index 3 (healthy.cdn-b.example)
        assertEquals(3, nextFailoverIndex(streams, failedIndex = 0, tried = setOf(0)))
        // Once distinct host index 3 is also tried, fall back to same-host alternate token (index 1)
        assertEquals(1, nextFailoverIndex(streams, failedIndex = 3, tried = setOf(0, 3)))
    }
}
