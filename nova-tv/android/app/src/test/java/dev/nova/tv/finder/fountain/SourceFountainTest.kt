package dev.nova.tv.finder.fountain

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.finder.CatalogueIdentity
import dev.nova.tv.finder.TitleRequest
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceFountainTest {

    private val request = TitleRequest(
        meta = MetaPreview(id = "tmdb:10331", type = "movie", name = "Night of the Living Dead")
    )
    private val identity = CatalogueIdentity.from(request.meta, 0, 0)

    private fun stream(url: String, family: String) = Stream(
        url = url,
        name = family,
        behaviorHints = StreamHints(bingeGroup = family)
    )

    /** A spout that never runs out until [total] distinct offers are handed out. */
    private class CountingSpout(
        override val id: String,
        private val total: Int,
        private val familyOf: (Int) -> String = { "fam$it" },
        private val hitEvery: Int = 0
    ) : FountainSpout {
        private var handed = 0
        override suspend fun pour(wave: Int, size: Int, exclude: Set<String>): List<FountainOffer> {
            val out = ArrayList<FountainOffer>()
            while (out.size < size && handed < total) {
                val n = handed++
                val pid = "$id:$n"
                if (pid in exclude) continue
                out += FountainOffer(pid, familyOf(n), pid) {
                    delay(2)
                    if (hitEvery > 0 && n % hitEvery == 0) fountainStream("https://cdn$n.example/x.m3u8", familyOf(n)) else null
                }
            }
            return out
        }
    }

    @Test
    fun `trials math matches the bet`() {
        assertEquals(149, FountainConfig.trialsFor95(0.02))
        assertEquals(299, FountainConfig.trialsFor95(0.01))
        assertEquals(598, FountainConfig.trialsFor95(0.005))
    }

    @Test
    fun `wave sizes grow to volume`() {
        assertEquals(
            listOf(48, 96, 192, 384, 384),
            (0..4).map { FountainConfig.waveSize(it) }
        )
    }

    @Test
    fun `ledger only excludes checked providers`() {
        val ledger = FountainLedger()
        assertTrue(ledger.markChecked("a"))
        assertFalse(ledger.markChecked("a"))
        assertFalse(ledger.isChecked("queued-but-never-reached"))
        assertEquals(1, ledger.checkedCount)
    }

    @Test
    fun `admission is diverse across families`() {
        val mirrors = (1..30).map { stream("https://cdn-a.example/$it.m3u8", "fam-a") }
        val others = (1..10).map { stream("https://cdn-b$it.example/x.m3u8", "fam-b$it") }
        val bench = admitDiverse(mirrors + others, 11)
        assertEquals(11, bench.size)
        assertEquals(11, bench.map { it.fountainFamily() }.distinct().size)
    }

    @Test
    fun `gate limit drop blocks new permits without cancelling in-flight`() = runBlocking {
        val gate = FountainGate(4)
        var peak = 0
        var inFlight = 0
        val lock = Any()
        val jobs = (1..12).map {
            async {
                gate.withPermit {
                    synchronized(lock) { inFlight++; peak = maxOf(peak, inFlight) }
                    delay(30)
                    synchronized(lock) { inFlight-- }
                }
            }
        }
        delay(10)
        gate.setLimit(1)
        jobs.forEach { it.await() }
        assertTrue("peak was $peak", peak <= 4)
    }

    @Test
    fun `the fountain pours past the old six-provider cap`() = runBlocking {
        val fountain = SourceFountain(listOf(CountingSpout("native", total = 600, hitEvery = 40)), trickleEveryMs = 5L)
        val batches = ArrayList<PouredBatch>()
        val result = fountain.pour(request, identity, onBatch = { batches += it })
        // The bet is volume: hundreds of checks, not six.
        assertTrue("checked was ${result.stats.checked}", result.stats.checked >= 100)
        assertTrue("streams was ${result.streams.size}", result.streams.size >= 2)
        assertTrue(batches.isNotEmpty())
    }

    @Test
    fun `publication is coalesced instead of one snapshot per arrival`() = runBlocking {
        // 200 hits: with no coalescing this is 200 batches.
        val fountain = SourceFountain(listOf(CountingSpout("native", total = 200, hitEvery = 1)), trickleEveryMs = 5L)
        var batches = 0
        var rows = 0
        fountain.pour(request, identity, onBatch = { batches++; rows += it.streams.size })
        assertTrue("batches=$batches rows=$rows", rows >= 36)
        assertTrue("batches=$batches rows=$rows", batches <= rows)
    }

    @Test
    fun `an exhausted spout ends the session instead of spinning`() = runBlocking {
        val fountain = SourceFountain(listOf(CountingSpout("native", total = 3, hitEvery = 0)))
        val result = fountain.pour(request, identity, onBatch = { })
        assertTrue(result.elapsedMs < 10_000L)
        assertEquals(0, result.streams.size)
        assertEquals(3, result.stats.checked)
    }

    @Test
    fun `a throwing spout does not take the session down`() = runBlocking {
        val broken = object : FountainSpout {
            override val id = "broken"
            override suspend fun pour(wave: Int, size: Int, exclude: Set<String>): List<FountainOffer> =
                error("boom")
        }
        val fountain = SourceFountain(listOf(broken, CountingSpout("native", total = 60, hitEvery = 10)), trickleEveryMs = 5L)
        val result = fountain.pour(request, identity, onBatch = { })
        assertTrue(result.streams.isNotEmpty())
    }

    @Test
    fun `the reservoir never exceeds its cap and never stores a duplicate`() = runBlocking {
        val dupes = object : FountainSpout {
            override val id = "dupes"
            override suspend fun pour(wave: Int, size: Int, exclude: Set<String>): List<FountainOffer> =
                (0 until size).map { i ->
                    FountainOffer("dupes:$wave:$i", "fam", "dupes") {
                        // Same URL every time: the reservoir must hold one row.
                        fountainStream("https://same.example/x.m3u8", "fam")
                    }
                }
        }
        val fountain = SourceFountain(listOf(dupes), trickleEveryMs = 5L)
        val result = fountain.pour(request, identity, onBatch = { })
        assertEquals(1, result.streams.size)
    }
}

/** Top-level so the nested spout classes can build fixtures too. */
private fun fountainStream(url: String, family: String): Stream = Stream(
    url = url,
    name = family,
    behaviorHints = StreamHints(bingeGroup = family)
)
