package dev.nova.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The play-first harness caps work and records the four timestamps + request count. */
class PlayFirstMetricsTest {

    @Test
    fun `config caps candidates and concurrency to the stripped harness`() {
        assertEquals(6, PlayFirstConfig.MAX_CANDIDATES)
        assertTrue(PlayFirstConfig.CONCURRENCY in 6..8)
        assertEquals(6, PlayFirstConfig.MAX_BACKGROUND_FILL)
        assertTrue(PlayFirstConfig.BACKGROUND_CONCURRENCY < PlayFirstConfig.CONCURRENCY)
        assertTrue(PlayFirstConfig.FALLBACK_AFTER_MS >= 10_000L)
    }

    @Test
    fun `capQueue enforces the six candidate invariant at every queue boundary`() {
        val ten = (1..10).toList()
        assertEquals((1..6).toList(), PlayFirstConfig.capQueue(ten))
        assertEquals(ten, PlayFirstConfig.capQueue(ten, 10))
        assertEquals(emptyList<Int>(), PlayFirstConfig.capQueue(ten, 0))
    }

    @Test
    fun `appendCapped dedupes by url and never exceeds cap`() {
        val current = listOf("a", "b")
        val incoming = listOf("b", "c", "c", "d", "e", "f")
        val merged = PlayFirstConfig.appendCapped(current, incoming, { it })
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), merged)
        assertEquals(6, merged.size)
        assertEquals(merged, PlayFirstConfig.appendCapped(merged, listOf("g", "h"), { it }))
    }

    @Test
    fun `timestamps are monotonic and logged with actual http request count`() {
        PlayFirstMetrics.onDetailOpen(playFirst = true)
        assertEquals("play-first", PlayFirstMetrics.snapshot().mode)
        assertNull(PlayFirstMetrics.snapshot().candidateMs)
        assertNull(PlayFirstMetrics.snapshot().tapMs)
        assertNull(PlayFirstMetrics.snapshot().firstFrameMs)

        PlayFirstMetrics.onResolveStart(playFirst = true)
        repeat(4) { PlayFirstMetrics.addHttpRequest() }
        PlayFirstMetrics.onFirstCandidate(4)
        PlayFirstMetrics.onPlayTap()
        PlayFirstMetrics.onFirstFrame()
        PlayFirstMetrics.onFailover(index = 1, errorCode = -1)

        val s = PlayFirstMetrics.snapshot()
        assertEquals(4, s.requests)
        assertEquals(4, s.candidates)
        assertEquals(1, s.failovers)
        val c = s.candidateMs!!
        val t = s.tapMs!!
        val f = s.firstFrameMs!!
        assertTrue("candidate <= tap", c <= t)
        assertTrue("tap <= firstFrame", t <= f)
        assertTrue(s.logLine().contains("mode=play-first"))
        assertTrue(s.logLine().contains("requests=4"))
        assertTrue(s.screenLine().contains("firstFrame"))
    }

    @Test
    fun `a metadata re-resolve does not reset counters or keep a stale timestamp hidden`() {
        PlayFirstMetrics.onDetailOpen(playFirst = true)
        PlayFirstMetrics.addHttpRequest()
        PlayFirstMetrics.addHttpRequest()
        PlayFirstMetrics.onFirstCandidate(3)
        val candidateBefore = PlayFirstMetrics.snapshot().candidateMs

        PlayFirstMetrics.onResolveStart(playFirst = true)
        assertEquals(2, PlayFirstMetrics.snapshot().requests)
        assertEquals(candidateBefore, PlayFirstMetrics.snapshot().candidateMs)
        assertEquals(3, PlayFirstMetrics.snapshot().candidates)
    }

    @Test
    fun `episode change resets metrics via CAS so timestamps are never inherited`() {
        PlayFirstMetrics.onDetailOpen(playFirst = true)
        PlayFirstMetrics.addHttpRequest()
        PlayFirstMetrics.onFirstCandidate(6)
        PlayFirstMetrics.onPlayTap()
        PlayFirstMetrics.onFirstFrame()
        assertTrue(PlayFirstMetrics.snapshot().firstFrameMs != null)

        // selectEpisode calls onDetailOpen again.
        PlayFirstMetrics.onDetailOpen(playFirst = true)
        val fresh = PlayFirstMetrics.snapshot()
        assertEquals(0, fresh.requests)
        assertEquals(0, fresh.candidates)
        assertEquals(0, fresh.failovers)
        assertNull(fresh.candidateMs)
        assertNull(fresh.tapMs)
        assertNull(fresh.firstFrameMs)
    }

    @Test
    fun `reopening a title marks legacy mode and clears all counters`() {
        PlayFirstMetrics.onDetailOpen(playFirst = true)
        PlayFirstMetrics.addHttpRequest()
        PlayFirstMetrics.onFirstCandidate(6)
        PlayFirstMetrics.onDetailOpen(playFirst = false)
        val s = PlayFirstMetrics.snapshot()
        assertEquals("legacy", s.mode)
        assertEquals(0, s.requests)
        assertNull(s.candidateMs)
        assertNull(s.firstFrameMs)
    }
}
