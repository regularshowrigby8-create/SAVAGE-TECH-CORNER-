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
    }

    @Test
    fun `timestamps are monotonic and logged with request count`() {
        PlayFirstMetrics.onDetailOpen(playFirst = true)
        assertEquals("play-first", PlayFirstMetrics.snapshot().mode)
        assertNull(PlayFirstMetrics.snapshot().candidateMs)
        assertNull(PlayFirstMetrics.snapshot().tapMs)
        assertNull(PlayFirstMetrics.snapshot().firstFrameMs)

        PlayFirstMetrics.onResolveStart(playFirst = true)
        PlayFirstMetrics.addRequests(4)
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
    fun `reopening a title resets the counters and marks legacy mode`() {
        PlayFirstMetrics.onDetailOpen(playFirst = true)
        PlayFirstMetrics.addRequests(9)
        PlayFirstMetrics.onFirstCandidate(6)
        PlayFirstMetrics.onDetailOpen(playFirst = false)
        val s = PlayFirstMetrics.snapshot()
        assertEquals("legacy", s.mode)
        assertEquals(0, s.requests)
        assertNull(s.candidateMs)
        assertNull(s.firstFrameMs)
    }
}
