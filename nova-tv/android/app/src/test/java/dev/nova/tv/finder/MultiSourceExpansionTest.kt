package dev.nova.tv.finder

import dev.nova.tv.finder.engines.ProviderHealthEngine
import dev.nova.tv.finder.engines.SourceEngineOrchestrator
import dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts
import dev.nova.tv.finder.streamflix.extractors.MultiEmbedExtractor
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.NativeServers
import dev.nova.tv.finder.website.SourceDelivery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiSourceExpansionTest {

    @Test
    fun allTenNewEnglishSourcesAreWiredAndMatched() {
        val activeIds = listOf(
            "111flix", "vidqueen", "vidfast", "xprime", "afterdusk",
            "embed-su", "vidsrc-me", "vidsrc-su",
            "vidsrc-cc", "vidrock-ru", "vidjoy",
            "123embed", "anyembed", "nontongo", "godriveplayer", "vidsrc-rip"
        )
        val byId = NativeServers.ALL.associateBy { it.id }
        for (id in activeIds) {
            val p = byId[id]
            assertTrue("missing active source: $id", p != null)
            assertTrue("bad home url for $id", p!!.homeUrl.startsWith("https://"))
            val host = p.homeUrl.removePrefix("https://").substringBefore('/')
            assertTrue("FmhySniffHosts missing $host", FmhySniffHosts.supportsHost(host))
        }
        val standbyIds = NativeServers.STANDBY_REPROBE.map { it.id }.toSet()
        assertTrue("bingebox moved to standby", "bingebox" in standbyIds)
        assertTrue("vidify moved to standby", "vidify" in standbyIds)
        assertEquals(SourceDelivery.JSON_LINKS, byId["multiembed"]?.delivery)
    }

    @Test
    fun parsesSuperEmbedStructuredJsonAndDropsShells() {
        val payload = """
            {
              "status": 200,
              "data": {
                "source": [
                  {"file": "https://streamingnow.mov/?play=abc", "label": "Shell", "type": "embed"},
                  {"file": "https://cdn.example.com/movie.mp4", "label": "MP4", "type": "mp4"},
                  {"file": "https://cdn.example.com/master.m3u8", "label": "1080p", "type": "hls"}
                ]
              }
            }
        """.trimIndent()
        val parsed = MultiEmbedExtractor.parseSuperEmbedJson(payload)
        assertEquals(2, parsed.size)
        assertEquals("https://cdn.example.com/master.m3u8", parsed.first().url)
        assertTrue(MultiEmbedExtractor.parseSuperEmbedJson("""{"status":404,"data":{}}""").isEmpty())
    }

    @Test
    fun familyCapInterleavesWithoutDroppingAnySource() {
        fun np(id: String, fam: String) = NativeProvider(
            id = id, name = id, homeUrl = "https://$id.example",
            movieUrl = { "https://$id.example/m/$it" },
            tvUrl = { idv, s, e -> "https://$id.example/t/$idv/$s/$e" },
            family = fam
        )
        val ordered = listOf(np("vs1", "vidsrc"), np("vs2", "vidsrc"), np("vs3", "vidsrc"), np("bb", "bingebox"), np("vr", "vidrock"))
        val result = SourceEngineOrchestrator.interleaveByFamily(ordered, familyCap = 2)
        assertEquals(5, result.size)
        assertEquals(listOf("vs1", "vs2", "bb", "vr", "vs3"), result.map { it.id })
    }

    @Test
    fun reliabilityUsesFourteenDayHalfLifeDecay() {
        var now = 1_000_000_000L
        val health = ProviderHealthEngine(clock = { now })
        assertEquals(0.5, health.reliability("fresh"), 0.001)

        repeat(4) { health.recordSuccess("host", 100L) }
        val rightNow = health.reliability("host", now)
        assertTrue("expected near 1.0, got $rightNow", rightNow > 0.95)

        // Advance 14 days -> decays halfway back toward 0.5 (~0.75).
        now += 14L * 86_400_000L
        val afterHalfLife = health.reliability("host", now)
        assertEquals(0.75, afterHalfLife, 0.03)
    }
}
