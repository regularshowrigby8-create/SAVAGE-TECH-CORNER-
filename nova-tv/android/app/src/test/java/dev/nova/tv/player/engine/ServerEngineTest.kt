package dev.nova.tv.player.engine

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.player.HostHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** ServerEngine decision rules: decayed request health, lock, stall blame, seekability. */
class ServerEngineTest {

    // ServerEngine now also reads/writes the process-wide HostHealth seek
    // memory; reset it per test so host verdicts never leak between cases.
    @Before
    fun resetHostHealth() {
        HostHealth.reset()
    }

    private val t0 = 1_000_000L
    private val half = ServerEngine.HALF_LIFE_MS

    private fun stream(url: String = "https://cdn.example/movie/master.m3u8") = Stream(url = url)

    // -- health ---------------------------------------------------------------

    @Test
    fun `success adds ten and a network failure subtracts twenty five`() {
        val engine = ServerEngine()
        val s = stream()
        engine.noteSuccess(s, t0)
        assertEquals(10, engine.score(s, t0))
        engine.noteNetworkFailure(s, t0)
        assertEquals(-15, engine.score(s, t0))
    }

    @Test
    fun `one network failure makes a request known bad`() {
        val engine = ServerEngine()
        val s = stream()
        assertFalse(engine.isKnownBad(s, t0))
        engine.noteNetworkFailure(s, t0)
        assertEquals(ServerEngine.KNOWN_BAD_SCORE, engine.score(s, t0))
        assertTrue(engine.isKnownBad(s, t0))
    }

    @Test
    fun `stalls count, but less than failures`() {
        val engine = ServerEngine()
        val s = stream()
        engine.noteStall(s, t0)
        assertEquals(-15, engine.score(s, t0))
        assertFalse(engine.isKnownBad(s, t0))
    }

    @Test
    fun `health decays with a ten minute half life and then expires`() {
        val engine = ServerEngine()
        val s = stream()
        engine.noteNetworkFailure(s, t0)
        engine.noteNetworkFailure(s, t0)
        assertEquals(-50, engine.score(s, t0))
        assertEquals(-25, engine.score(s, t0 + half))
        assertEquals(-12, engine.score(s, t0 + half * 2))
        assertEquals(0, engine.score(s, t0 + half * 5))
        assertFalse(engine.isKnownBad(s, t0 + half * 5))
    }

    @Test
    fun `headers are part of the request identity`() {
        val engine = ServerEngine()
        val url = "https://cdn.example/movie/master.m3u8"
        val bare = Stream(url = url)
        val headed = Stream(
            url = url,
            behaviorHints = StreamHints(proxyHeaders = ProxyHeaders(mapOf("Referer" to "https://site.example/")))
        )
        engine.noteNetworkFailure(bare, t0)
        assertTrue(engine.isKnownBad(bare, t0))
        assertFalse(engine.isKnownBad(headed, t0))
        assertEquals(0, engine.score(headed, t0))
    }

    @Test
    fun `null and blank streams score zero`() {
        val engine = ServerEngine()
        assertEquals(0, engine.score(null, t0))
        assertEquals(0, engine.score(Stream(url = ""), t0))
        assertEquals(0, engine.score(Stream(), t0))
    }

    // -- batch acceptance -------------------------------------------------------

    @Test
    fun `a batch needs one playable not known bad source`() {
        val engine = ServerEngine()
        val good = stream()
        val bad = stream("https://cdn.example/other/master.m3u8")
        engine.noteNetworkFailure(bad, t0)

        assertFalse(engine.acceptBatch(emptyList(), t0))
        assertFalse(engine.acceptBatch(listOf(bad), t0))
        assertTrue(engine.acceptBatch(listOf(bad, good), t0))
        assertTrue(engine.acceptBatch(listOf(good), t0))
    }

    // -- lock -------------------------------------------------------------------

    @Test
    fun `lock holds for the exact request only`() {
        val engine = ServerEngine()
        val chosen = stream()
        val other = stream("https://cdn.example/other/master.m3u8")

        assertFalse(engine.hasLock)
        assertFalse(engine.isLocked(chosen))

        engine.lock(chosen)
        assertTrue(engine.hasLock)
        assertTrue(engine.isLocked(chosen))
        assertFalse(engine.isLocked(other))
        assertFalse(engine.isLocked(null))

        engine.unlock()
        assertFalse(engine.hasLock)
        assertFalse(engine.isLocked(chosen))
    }

    @Test
    fun `reset for a new title drops the lock but keeps health`() {
        val engine = ServerEngine()
        val s = stream()
        engine.lock(s)
        engine.noteNetworkFailure(s, t0)
        engine.resetForTitle()
        assertFalse(engine.hasLock)
        assertTrue(engine.isKnownBad(s, t0))
    }

    // -- stall adjudication -----------------------------------------------------

    @Test
    fun `stall blame needs a link that could have carried the stream`() {
        val engine = ServerEngine()
        // Unknown measurement keeps the blame-path (probed source, no evidence).
        assertTrue(engine.blameStall(0L, 8_000_000L))
        assertTrue(engine.blameStall(10_000_000L, 0L))
        // Measured link at/above 75% of the stream's need: the source is blamed.
        assertTrue(engine.blameStall(8_000_000L, 8_000_000L))
        assertTrue(engine.blameStall(6_000_000L, 8_000_000L))
        // Link too slow to carry it: not the source's fault.
        assertFalse(engine.blameStall(5_900_000L, 8_000_000L))
        assertFalse(engine.blameStall(1_000_000L, 8_000_000L))
    }

    @Test
    fun `only network reasons count as failures`() {
        val engine = ServerEngine()
        assertTrue(engine.isNetworkFailure(ServerEngine.REASON_NETWORK))
        assertTrue(engine.isNetworkFailure(ServerEngine.REASON_TIMEOUT))
        assertTrue(engine.isNetworkFailure(ServerEngine.REASON_BAD_HTTP))
        assertFalse(engine.isNetworkFailure("decode"))
        assertFalse(engine.isNetworkFailure(""))
    }


    // -- automatic failover options (§49) -----------------------------------

    @Test
    fun `auto failover budget covers the server roster`() {
        assertEquals(40, MAX_AUTO_FAILOVER_OPTIONS)
        assertTrue(autoFailoverAllowed(0))
        assertTrue(autoFailoverAllowed(39))
        assertFalse(autoFailoverAllowed(40))
        assertFalse(autoFailoverAllowed(99))
    }

    @Test
    fun `failover wraps to the top-ranked untried source`() {
        val streams = listOf(
            stream("https://a.example/1.m3u8"),
            stream("https://b.example/2.m3u8"),
            stream("https://c.example/3.m3u8")
        )
        // Last source failed: wrap to the top-ranked one.
        assertEquals(0, nextFailoverIndex(streams, failedIndex = 2, tried = setOf(2)))
        // Tried ones are skipped.
        assertEquals(2, nextFailoverIndex(streams, failedIndex = 0, tried = setOf(0, 1)))
        // Everything tried: nothing left to offer automatically.
        assertEquals(-1, nextFailoverIndex(streams, failedIndex = 0, tried = setOf(0, 1, 2)))
    }

}
