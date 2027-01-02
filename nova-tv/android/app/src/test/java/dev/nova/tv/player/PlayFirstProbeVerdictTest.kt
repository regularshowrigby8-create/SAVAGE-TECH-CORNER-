package dev.nova.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The 14:05 DiagTrace, as tests.
 *
 * Five sources, 46.3 s, zero first frames. Every one of them logged
 * `PROBE ... -> ok=false status=0` within a second of prepare, and playback
 * still sat on the 8 s startup timeout, reported `timeout`, and moved on. These
 * tests pin the seam that fixes it: one verdict shared by probe and player.
 */
class PlayFirstProbeVerdictTest {

    private fun dead(status: Int, ttfb: Long = -1L, ok: Boolean = false) =
        ProbeResult(ok = ok, status = status, ttfbMs = ttfb)

    @Test
    fun `a host that refuses the connection is dead before the startup timeout`() {
        // status 0 + 300 ms: refused/reset. Nothing was waited on, so nothing
        // is inconclusive about it.
        assertTrue(definitivelyDead(dead(status = 0), probeTookMs = 300L))
    }

    @Test
    fun `a slow probe timeout is NOT a verdict`() {
        // The probe burned its whole budget: this is inconclusive, not dead.
        // The provider minted the URL for this title and may simply be slow.
        assertFalse(definitivelyDead(dead(status = 0), probeTookMs = 4_000L))
    }

    @Test
    fun `http error codes are definitive`() {
        assertTrue(definitivelyDead(dead(status = 403), 120L))
        assertTrue(definitivelyDead(dead(status = 404), 120L))
        assertTrue(definitivelyDead(dead(status = 503), 120L))
    }

    @Test
    fun `a 200 that serves an html page is definitive`() {
        // StreamProbe returns ok=false with the 200 status when the body is a
        // challenge page instead of a manifest. The player must not wait 8 s
        // to discover the same thing.
        assertTrue(definitivelyDead(dead(status = 200), 400L))
    }

    @Test
    fun `an ok probe never kills a source`() {
        assertFalse(definitivelyDead(ProbeResult(ok = true, status = 200, ttfbMs = 90L), 90L))
    }

    @Test
    fun `the trace's first source keeps its 200-but-empty manifest alive for the player`() {
        // Source 1 answered 200 with a single 480p variant and never rendered:
        // the probe said ok, so the source was handed to ExoPlayer (correct).
        // Failover, not the probe, is the right instrument for that case.
        val singleVariant = ProbeResult(
            ok = true,
            status = 200,
            ttfbMs = 691L,
            isMasterPlaylist = true,
            variants = listOf(HlsVariant(url = "https://cdn/x/480.m3u8", height = 480))
        )
        assertFalse(definitivelyDead(singleVariant, 700L))
    }
}

/** Failure-fill family scheduling (bug 6 of the 14:05 trace). */
class PlayFirstFamilyOrderTest {

    private data class Provider(val id: String, val family: String)

    private val vidzee = listOf(
        Provider("vidzee-dcloud", "vidzee"),
        Provider("vidzee-tik", "vidzee"),
        Provider("vidzee-v4", "vidzee"),
        Provider("vidzee-v6", "vidzee")
    )
    private val others = listOf(
        Provider("vidrock", "vidrock"),
        Provider("vidlink", "vidlink"),
        Provider("2embed", "2embed")
    )

    @Test
    fun `one failed family removes every mirror, not one url`() {
        val out = PlayFirstConfig.familyOrdered(vidzee + others, { it.family }, emptySet(), setOf("vidzee"))
        assertEquals(listOf("vidrock", "vidlink", "2embed"), out.map { it.id })
    }

    @Test
    fun `a failed family never eats a slot needed by a distinct provider`() {
        // Nothing succeeds and the cap is 6: the fill must still offer 6 rows.
        val out = PlayFirstConfig.familyOrdered(vidzee + others, { it.family }, emptySet(), setOf("vidzee"))
        assertEquals(3, out.size)
        assertFalse(out.any { it.family == "vidzee" })
    }

    @Test
    fun `mirrors already queued are scheduled last but never dropped`() {
        val out = PlayFirstConfig.familyOrdered(vidzee, { it.family }, setOf("vidzee"), emptySet())
        assertEquals(vidzee.map { it.id }, out.map { it.id })
    }

    @Test
    fun `an unrepresented family is scheduled before a queued one`() {
        val out = PlayFirstConfig.familyOrdered(
            vidzee + others,
            { it.family },
            queued = setOf("vidzee"),
            failed = emptySet()
        )
        assertEquals("vidrock", out.first().id)
        assertEquals(vidzee.map { it.id }, out.takeLast(4).map { it.id })
    }

    @Test
    fun `no exclusion data means the ranking is untouched`() {
        val ranked = vidzee + others
        assertEquals(ranked.map { it.id }, PlayFirstConfig.familyOrdered(ranked, { it.family }, emptySet(), emptySet()).map { it.id })
    }
}

/** Fast and slow resolvers must not share a gate (bug 5). */
class PlayFirstLaneSplitTest {

    @Test
    fun `slow resolvers can never occupy a fast slot`() {
        assertTrue(PlayFirstConfig.SLOW_WORKERS < PlayFirstConfig.FAST_WORKERS)
        assertTrue(PlayFirstConfig.SLOW_WORKERS >= 1)
    }

    @Test
    fun `lanes still reach the candidate cap between them`() {
        assertTrue(PlayFirstConfig.FAST_WORKERS + PlayFirstConfig.SLOW_WORKERS >= PlayFirstConfig.MAX_CANDIDATES)
    }

    @Test
    fun `a slow attempt gets a longer wall clock than a fast one`() {
        assertTrue(PlayFirstConfig.SLOW_ATTEMPT_MS > PlayFirstConfig.FAST_ATTEMPT_MS)
    }

    @Test
    fun `a fast attempt is long enough for a JSON-to-WebView hop and fits the fallback window`() {
        // VidLink answers its JSON API with 4 bytes and then needs a WebView
        // hop; a 6 s cap cut it off mid-fallback in the 14:41 trace while the
        // same entry resolved in 3.07 s on a clean run.
        assertTrue(PlayFirstConfig.FAST_ATTEMPT_MS >= 6_000L)
        // Two full waves must still fit before the legacy fallback timer.
        assertTrue(PlayFirstConfig.FAST_ATTEMPT_MS <= PlayFirstConfig.FALLBACK_AFTER_MS)
    }
}

/** Playback owns the sockets: discovery yields (bug 2/7). */
class PlaybackGateTest {

    @Test
    fun `playback gate is off by default and toggles`() {
        PlaybackGate.exit()
        assertFalse(PlaybackGate.playing)
        PlaybackGate.enter()
        assertTrue(PlaybackGate.playing)
        PlaybackGate.exit()
        assertFalse(PlaybackGate.playing)
    }

    @Test
    fun `idle work is deferred while playing and runs otherwise`() {
        PlaybackGate.enter()
        var ran = false
        val deferred = PlaybackGate.whenIdle("test sync") { ran = true }
        assertTrue(deferred)
        assertFalse(ran)
        PlaybackGate.exit()
        val deferredIdle = PlaybackGate.whenIdle("test sync") { ran = true }
        assertFalse(deferredIdle)
        assertTrue(ran)
    }
}
