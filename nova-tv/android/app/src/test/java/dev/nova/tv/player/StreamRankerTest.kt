package dev.nova.tv.player

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.StreamHints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Anti-buffering: rank by whether the host can keep up, not just by resolution. */
class StreamRankerTest {

    private fun s(
        url: String,
        title: String,
        group: String? = null,
        headers: Map<String, String> = emptyMap()
    ) = Stream(
        url = url,
        title = title,
        behaviorHints = if (group != null || headers.isNotEmpty()) {
            StreamHints(bingeGroup = group, proxyHeaders = ProxyHeaders(headers))
        } else {
            null
        }
    )

    @Test
    fun `a host that cannot keep up drops below a slower-looking one that can`() {
        val fast = s("https://a.example/720.mp4", "720p 1.0 GB")
        val slow = s("https://b.example/1080.mp4", "1080p 4.0 GB")
        val probes = mapOf(
            StreamProbe.identityKey(fast) to ProbeResult(ok = true, ttfbMs = 200, bytesPerSecond = 2_000_000),
            // 4 GB over 2 h needs ~555 KB/s; this host gives 400 KB/s.
            StreamProbe.identityKey(slow) to ProbeResult(ok = true, ttfbMs = 200, bytesPerSecond = 400_000)
        )
        val ranked = StreamRanker.rank(listOf(slow, fast), StreamRanker.Context(probes = probes, runtimeSeconds = 7200))
        assertEquals(fast.url, ranked.first().url)
    }

    @Test
    fun `failed probes and oversize files are removed`() {
        val dead = s("https://a.example/x.mp4", "1080p")
        val huge = s("https://b.example/y.mp4", "1080p")
        val ok = s("https://c.example/z.mp4", "1080p")
        val probes = mapOf(
            StreamProbe.identityKey(dead) to ProbeResult(ok = false, status = 404),
            StreamProbe.identityKey(huge) to ProbeResult(ok = true, totalBytes = 7L * 1024 * 1024 * 1024)
        )
        val ranked = StreamRanker.rank(listOf(dead, huge, ok), StreamRanker.Context(probes = probes))
        assertEquals(listOf(ok.url), ranked.map { it.url })
    }

    @Test
    fun `the last source's binge group is preferred for the next episode`() {
        val a = s("https://a.example/1.mp4", "1080p", group = "addon-a|1080p")
        val b = s("https://b.example/1.mp4", "1080p", group = "addon-b|1080p")
        val ranked = StreamRanker.rank(listOf(a, b), StreamRanker.Context(preferredGroup = "addon-b|1080p"))
        assertEquals(b.url, ranked.first().url)
    }

    @Test
    fun `a faster DNS answer ranks an otherwise equal source first`() {
        val slow = s("https://slow.example/1080.mp4", "1080p")
        val fast = s("https://fast.example/1080.mp4", "1080p")
        val ranked = StreamRanker.rank(
            listOf(slow, fast),
            StreamRanker.Context(pings = mapOf(slow.url!! to 420L, fast.url!! to 25L))
        )
        assertEquals(fast.url, ranked.first().url)
        assertEquals(45, StreamRanker.pingScore(25))
        assertEquals(-35, StreamRanker.pingScore(900))
        // Unknown latency neither helps nor hurts.
        assertEquals(0, StreamRanker.pingScore(-1))
    }

    @Test
    fun `headroom and bandwidth seed`() {
        assertNull(StreamRanker.headroom(0, 100, 100))
        assertEquals(2.0, StreamRanker.headroom(1_000, 10, 200)!!, 0.001)
        assertEquals(16_000_000L, StreamRanker.bandwidthEstimate(ProbeResult(ok = true, bytesPerSecond = 2_000_000)))
        assertEquals(0L, StreamRanker.bandwidthEstimate(null))
    }

    @Test
    fun `standard play prefers 720p over 1080p`() {
        val hd = s("https://a.example/1080.mp4", "1080p")
        val standard = s("https://b.example/720.mp4", "720p")
        val ranked = StreamRanker.rank(listOf(hd, standard), StreamRanker.Context())
        assertEquals(standard.url, ranked.first().url)
        assertEquals(70, StreamRanker.qualityPreference("720p", "720p"))
        // An explicit 1080p setting flips the order back.
        val hdPreferred = StreamRanker.rank(
            listOf(hd, standard),
            StreamRanker.Context(preferredQuality = "1080p")
        )
        assertEquals(hd.url, hdPreferred.first().url)
    }

    @Test
    fun `1080p is the sweet spot`() {
        assertTrue(StreamRanker.qualityScore("1080p") > StreamRanker.qualityScore("2160p"))
        assertTrue(StreamRanker.qualityScore("2160p") > StreamRanker.qualityScore("480p"))
    }

    @Test
    fun `4K remains available but ranks below preferred 1080p`() {
        val uhd = s("https://a.example/4k.mp4", "2160p")
        val hd = s("https://b.example/1080.mp4", "1080p")
        val ranked = StreamRanker.rank(
            listOf(uhd, hd),
            StreamRanker.Context(preferredQuality = "1080p")
        )
        assertEquals(listOf(hd.url, uhd.url), ranked.map { it.url })
        assertEquals(listOf(uhd.url), StreamRanker.rank(listOf(uhd), StreamRanker.Context()).map { it.url })
        assertEquals(
            listOf(uhd.url, hd.url),
            StreamRanker.rank(listOf(hd, uhd), StreamRanker.Context(preferredQuality = "2160p")).map { it.url }
        )
    }

    @Test
    fun `same URL with different headers uses its own probe result`() {
        val url = "https://cdn.example/video"
        val unauthorized = s(url, "1080p", headers = mapOf("Authorization" to "Bearer bad"))
        val authorized = s(url, "1080p", headers = mapOf("Authorization" to "Bearer good"))
        val probes = mapOf(
            StreamProbe.identityKey(unauthorized) to ProbeResult(ok = false, status = 403),
            StreamProbe.identityKey(authorized) to ProbeResult(ok = true, status = 206, bytesPerSecond = 2_000_000)
        )
        val ranked = StreamRanker.rank(listOf(unauthorized, authorized), StreamRanker.Context(probes = probes))
        assertEquals(listOf(authorized), ranked)
    }

    @Test
    fun `adaptive source gets fit bonus only when headroom is sufficient`() {
        val direct = s("https://a.example/video.mp4", "1080p 1 GB")
        val adaptive = s("https://b.example/master.m3u8", "1080p 1 GB")
        val probes = mapOf(
            StreamProbe.identityKey(direct) to ProbeResult(ok = true, bytesPerSecond = 500_000),
            StreamProbe.identityKey(adaptive) to ProbeResult(ok = true, bytesPerSecond = 500_000)
        )
        val ranked = StreamRanker.rank(
            listOf(direct, adaptive),
            StreamRanker.Context(probes = probes, runtimeSeconds = 7_200)
        )
        assertEquals(adaptive.url, ranked.first().url)
    }

    @Test
    fun `probe cache identity distinguishes request headers without depending on map order`() {
        val url = "https://cdn.example/video"
        val first = StreamProbe.cacheIdentity(url, linkedMapOf("Authorization" to "Bearer alpha", "Referer" to "https://a.example"))
        val sameRequest = StreamProbe.cacheIdentity(url, linkedMapOf("referer" to "https://a.example", "authorization" to "Bearer alpha"))
        val otherCredentials = StreamProbe.cacheIdentity(url, linkedMapOf("Authorization" to "Bearer beta", "Referer" to "https://a.example"))
        val otherHeader = StreamProbe.cacheIdentity(url, mapOf("Authorization" to "Bearer alpha"))

        assertEquals(first, sameRequest)
        assertNotEquals(first, otherCredentials)
        assertNotEquals(first, otherHeader)
        assertNotEquals(first, StreamProbe.cacheIdentity("https://cdn.example/other", linkedMapOf("Authorization" to "Bearer alpha", "Referer" to "https://a.example")))
    }

    @Test
    fun `host reputation decays so recovered hosts can re-enter prewarm order`() {
        val url = "https://recovered.example/video.mp4"
        HostHealth.reset()
        try {
            repeat(3) { HostHealth.noteFailure(url) }
            assertEquals(-60, HostHealth.score(url))
            val now = System.nanoTime() / 1_000_000L
            assertEquals(-25, HostHealth.scoreAt(url, now + 6L * 60 * 60 * 1_000 + 1_000))
            assertEquals(0, HostHealth.scoreAt(url, now + 48L * 60 * 60 * 1_000))
        } finally {
            HostHealth.reset()
        }
    }

    @Test
    fun `content range gives the full size`() {
        assertEquals(123_456_789L, StreamProbe.totalFrom("bytes 0-262143/123456789", 262_144))
        assertEquals(500L, StreamProbe.totalFrom(null, 500))
        assertEquals(0L, StreamProbe.totalFrom("bytes 0-1/*", -1))
    }
}
