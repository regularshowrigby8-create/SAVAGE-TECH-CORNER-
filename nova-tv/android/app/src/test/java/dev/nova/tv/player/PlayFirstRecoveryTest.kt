package dev.nova.tv.player

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Play-first recovery seam.
 *
 * From S1E1 failed with three dead candidates because nothing could produce
 * more sources once the queue was full: the zero-stream fallback stayed shut
 * (streams existed), the first-frame fill never ran (no frame), and
 * `appendSources` had no free slot. These pin the three states the player used
 * to conflate, and the embed-candidate identity that replaced the header
 * heuristic which opened the VidRock docs page.
 */
class PlayFirstRecoveryTest {

    @Test
    fun `locked source never produces`() {
        assertEquals(ExhaustionKind.LOCKED, classifyExhaustion(locked = true, next = 2))
        assertFalse(producerEligible(ExhaustionKind.LOCKED, firstFrameReported = false, alreadyNotified = false, hasProducer = true))
    }

    @Test
    fun `section 49 stop never produces`() {
        // Untried sources remain, but the count/time budget stopped the walk.
        assertEquals(ExhaustionKind.AUTO_BUDGET, classifyExhaustion(locked = false, next = 3))
        assertFalse(producerEligible(ExhaustionKind.AUTO_BUDGET, firstFrameReported = false, alreadyNotified = false, hasProducer = true))
    }

    @Test
    fun `true exhaustion produces exactly once before the first frame`() {
        assertEquals(ExhaustionKind.QUEUE_EMPTY, classifyExhaustion(locked = false, next = -1))
        assertTrue(producerEligible(ExhaustionKind.QUEUE_EMPTY, firstFrameReported = false, alreadyNotified = false, hasProducer = true))
        assertFalse(producerEligible(ExhaustionKind.QUEUE_EMPTY, firstFrameReported = false, alreadyNotified = true, hasProducer = true))
    }

    @Test
    fun `post first frame exhaustion does not produce`() {
        // After the first frame the quiet background fill owns the job.
        assertFalse(producerEligible(ExhaustionKind.QUEUE_EMPTY, firstFrameReported = true, alreadyNotified = false, hasProducer = true))
    }

    @Test
    fun `no producer wired means no producer`() {
        assertFalse(producerEligible(ExhaustionKind.QUEUE_EMPTY, firstFrameReported = false, alreadyNotified = false, hasProducer = false))
    }

    @Test
    fun `embed candidate rejects a referer-derived page`() {
        // The From trace: a direct stream carrying a docs page as Referer was
        // launched in the embed WebView. Referer is a playback header, not an
        // embed identity.
        val direct = Stream(
            url = "https://cdn.example/hls/master.m3u8",
            name = "VidRock 1080p",
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(request = mapOf("Referer" to "https://vidrock.example/docs/embed"))
            )
        )
        assertNull(embedCandidate(listOf(direct), emptySet(), listOf(direct)))
    }

    @Test
    fun `embed candidate rejects provider-name substrings in a direct url`() {
        val direct = Stream(url = "https://cdn.vidlink.pro/resolve/abc123.m3u8", name = "VidLink")
        val vidsrc = Stream(url = "https://cdn.example/vidsrc/stream.m3u8", name = "VidSrc")
        assertNull(embedCandidate(listOf(direct, vidsrc), emptySet(), listOf(direct, vidsrc)))
    }

    @Test
    fun `embed candidate accepts an unchecked native entry`() {
        val entry = Stream(
            url = "https://vidlink.pro/embed/tv/93405/1/1",
            name = "VidLink",
            behaviorHints = StreamHints(bingeGroup = "website:native:vidlink")
        )
        val resolved = Stream(
            url = "https://cdn.example/hls/master.m3u8",
            name = "VidLink 1080p",
            behaviorHints = StreamHints(bingeGroup = "website:checked")
        )
        assertEquals(entry, embedCandidate(listOf(resolved, entry), emptySet(), listOf(resolved, entry)))
    }

    @Test
    fun `embed candidate prefers an untried native entry`() {
        val tried = Stream(
            url = "https://vidsrc.me/embed/tv?tmdb=93405&s=1&e=1",
            name = "VidSrc",
            behaviorHints = StreamHints(bingeGroup = "website:native:vidsrc")
        )
        val untried = Stream(
            url = "https://vidrock.example/embed/93405/1/1",
            name = "VidRock",
            behaviorHints = StreamHints(bingeGroup = "website:native:vidrock")
        )
        val queue = listOf(tried, untried)
        // A tried native entry is still a valid embed candidate (WebView is a
        // different mechanism), but only after the untried one.
        assertEquals(untried, embedCandidate(queue, triedIndices = setOf(0), queue = queue))
        assertEquals(tried, embedCandidate(listOf(tried), triedIndices = setOf(0), queue = listOf(tried)))
    }

    @Test
    fun `embed candidate accepts an intact webpage stream`() {
        val page = Stream(
            url = "https://server.example/watch/93405",
            name = "Server page",
            behaviorHints = StreamHints(bingeGroup = "webpage:server.example")
        )
        assertEquals(page, embedCandidate(listOf(page), emptySet(), listOf(page)))
    }

    @Test
    fun `embed candidate ignores non-https and blank urls`() {
        val insecure = Stream(
            url = "http://vidlink.pro/embed/tv/1/1/1",
            behaviorHints = StreamHints(bingeGroup = "website:native:vidlink")
        )
        val blank = Stream(behaviorHints = StreamHints(bingeGroup = "website:native:vidlink"))
        assertNull(embedCandidate(listOf(insecure, blank), emptySet(), listOf(insecure, blank)))
    }

    @Test
    fun `grace deadline is inside the section 49 budget`() {
        // The join deadline must be shorter than the failover time budget: the
        // wait happens inside those 45 s, it is not added after them.
        assertTrue(PlayFirstConfig.FAILURE_FILL_JOIN_MS < 45_000L)
        assertTrue(PlayFirstConfig.FAILURE_FILL_JOIN_MS > PlayFirstConfig.FALLBACK_AFTER_MS)
    }
}
