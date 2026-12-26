package dev.nova.tv.finder.servers

import dev.nova.tv.player.HostHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

/**
 * Unit tests for discovery/verifier gate fixes: multi-part TLD keys and
 * path cap in Admission, Pool score replacement / TTL / reindex, per-round
 * RoundLog isolation, and HostHealth empty-host guard & two-failure threshold.
 */
class DiscoveryGatesTest {

    @Before
    fun resetState() {
        Admission.reset()
        HostHealth.reset()
    }

    @Test
    fun `admission handles multi-part TLDs and platform subdomains`() {
        assertEquals("example.co.uk", Admission.key("https://sub.example.co.uk/watch/1"))
        assertEquals("stream.co.za", Admission.key("https://www.stream.co.za/movie/2"))
        assertEquals("site.com.br", Admission.key("https://cdn.site.com.br/a"))
        assertEquals("example.com", Admission.key("https://a.b.example.com/c"))
        assertEquals("demo.pages.dev", Admission.key("https://demo.pages.dev/index"))
    }

    @Test
    fun `admission allows up to eight paths per host key before rejecting`() {
        for (i in 1..8) {
            assertNull("path $i should be allowed", Admission.claim("https://site.example/watch/$i"))
        }
        assertNotNull("9th path should be capped", Admission.claim("https://site.example/watch/9"))
    }

    @Test
    fun `pool replaces lower score, honors TTL, and evicts lowest on cap`() {
        val dir = Files.createTempDirectory("nova-pool-test").toFile()
        try {
            val pool = Pool(dir.resolve("pool.json"), cap = 2)
            val now = System.currentTimeMillis()
            val old = now - (Pool.DEFAULT_RECHECK_TTL_MS + 10_000L)

            assertTrue(pool.putSite(SiteRecord("a.example", 5.0, 20, 1, true, Source.LISTICLE, at = old)))
            assertTrue(pool.needsRecheck("a.example"))
            assertFalse(pool.putSite(SiteRecord("a.example", 4.0, 15, 1, true, Source.LISTICLE, at = now)))
            assertTrue(pool.putSite(SiteRecord("a.example", 8.0, 30, 2, true, Source.LISTICLE, at = now)))
            assertFalse(pool.needsRecheck("a.example"))

            assertTrue(pool.putSite(SiteRecord("b.example", 6.0, 25, 1, true, Source.REDDIT, at = now)))
            assertTrue(pool.full())

            pool.reindex()
            assertTrue(pool.putSite(SiteRecord("c.example", 9.0, 40, 3, true, Source.GITHUB, at = now)))
            assertTrue(pool.known("a.example"))
            assertFalse("lowest-scored b.example must be evicted", pool.known("b.example"))
            assertTrue(pool.known("c.example"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `round log isolates dedupe per round and creates parent dirs`() {
        val dir = Files.createTempDirectory("nova-roundlog-test").toFile()
        try {
            val logFile = dir.resolve("rounds/r1.log")
            RoundLog(logFile, "r1").use { log ->
                val t1 = log.enter("host.example", Source.LISTICLE)
                assertTrue(t1.isNewHost)
                t1.resolve(Outcome.NO_EMBEDS)
                val t2 = log.enter("host.example", Source.LISTICLE)
                assertFalse(t2.isNewHost)
                t2.resolve(Outcome.DUPLICATE_HOST)
                log.audit()
            }
            RoundLog(logFile, "r2").use { log ->
                val t = log.enter("host.example", Source.LISTICLE)
                assertTrue("earlier round must not poison later round", t.isNewHost)
                t.resolve(Outcome.ACCEPT_SITE)
                log.audit()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `host health guards empty keys and requires two failures for known-bad`() {
        HostHealth.noteFailure("")
        HostHealth.noteFailure("not-a-url")
        assertEquals(0, HostHealth.score(""))

        val url = "https://cdn.example/master.m3u8"
        HostHealth.noteFailure(url)
        assertTrue("one failure (-25) must stay above KNOWN_BAD_SCORE (-40)", HostHealth.score(url) > HostHealth.KNOWN_BAD_SCORE)

        HostHealth.noteFailure(url)
        assertTrue("two failures (-50) must hit KNOWN_BAD_SCORE (-40)", HostHealth.score(url) <= HostHealth.KNOWN_BAD_SCORE)

        HostHealth.noteSuccess(url)
        assertEquals(-40, HostHealth.score(url))
    }
}
