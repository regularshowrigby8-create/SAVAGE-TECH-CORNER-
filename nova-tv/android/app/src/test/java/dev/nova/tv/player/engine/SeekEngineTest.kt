package dev.nova.tv.player.engine

import dev.nova.tv.data.model.Stream
import dev.nova.tv.player.HostHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SeekEngineTest {

    // Seek memory is process-wide (HostHealth); reset per test.
    @Before
    fun resetHostHealth() {
        HostHealth.reset()
    }

    private fun stream(url: String = "https://cdn.example/movie.mp4") = Stream(url = url)

    @Test
    fun `untested host simply seeks`() {
        val engine = SeekEngine()
        val d = engine.decide(stream(), targetMs = 60_000, deltaMs = 10_000, bufferedPositionMs = 0, sources = listOf(stream()), currentIndex = 0, tried = setOf(0))
        assertTrue(d is SeekEngine.Decision.SeekTo)
    }

    @Test
    fun `unseekable host seeks inside the buffer`() {
        val engine = SeekEngine()
        val s = stream()
        engine.noteSeek(s, honoured = false)
        val d = engine.decide(s, targetMs = 30_000, deltaMs = 10_000, bufferedPositionMs = 45_000, sources = listOf(s), currentIndex = 0, tried = setOf(0))
        assertTrue(d is SeekEngine.Decision.SeekTo)
    }

    @Test
    fun `unseekable host switches at target when another source can skip`() {
        val engine = SeekEngine()
        val bad = stream("https://bad.example/movie.mp4")
        val good = stream("https://good.example/movie.mp4")
        engine.noteSeek(bad, honoured = false)
        val d = engine.decide(bad, targetMs = 600_000, deltaMs = 10_000, bufferedPositionMs = 30_000, sources = listOf(bad, good), currentIndex = 0, tried = setOf(0))
        assertTrue(d is SeekEngine.Decision.SwitchTo)
        d as SeekEngine.Decision.SwitchTo
        assertEquals(1, d.index)
        assertEquals(600_000L, d.targetMs)
    }

    @Test
    fun `short hop fast-forwards when no source can skip`() {
        val engine = SeekEngine()
        val s = stream()
        engine.noteSeek(s, honoured = false)
        val d = engine.decide(s, targetMs = 40_000, deltaMs = 10_000, bufferedPositionMs = 30_000, sources = listOf(s), currentIndex = 0, tried = setOf(0))
        assertTrue(d is SeekEngine.Decision.FastForward)
    }

    @Test
    fun `long forward hop on unseekable host explains instead of restarting`() {
        val engine = SeekEngine()
        val s = stream()
        engine.noteSeek(s, honoured = false)
        val d = engine.decide(s, targetMs = 3_600_000, deltaMs = 3_600_000, bufferedPositionMs = 30_000, sources = listOf(s), currentIndex = 0, tried = setOf(0))
        assertTrue(d is SeekEngine.Decision.Notice)
    }

    @Test
    fun `backward skip beyond buffer on unseekable host explains`() {
        val engine = SeekEngine()
        val s = stream()
        engine.noteSeek(s, honoured = false)
        // Backwards target (50s) sits beyond anything buffered on a host
        // that cannot jump: explain, don't restart at zero.
        val d = engine.decide(s, targetMs = 50_000, deltaMs = -10_000, bufferedPositionMs = 0, sources = listOf(s), currentIndex = 0, tried = setOf(0))
        assertTrue(d is SeekEngine.Decision.Notice)
    }

    @Test
    fun `adjudicate honours landed seeks and catches restarts`() {
        val engine = SeekEngine()
        // Landed at target, played a little past it: honoured.
        assertTrue(engine.adjudicate(posMs = 121_000, targetMs = 120_000, expectedMs = 122_000))
        // Restarted from the beginning: not honoured.
        assertTrue(!engine.adjudicate(posMs = 1_000, targetMs = 120_000, expectedMs = 122_000))
        // Somehow far ahead of where playback could be: not trusted.
        assertTrue(!engine.adjudicate(posMs = 900_000, targetMs = 120_000, expectedMs = 122_000))
    }

    @Test
    fun `recovery switches at target only after a restart`() {
        val engine = SeekEngine()
        val bad = stream("https://bad.example/movie.mp4")
        val good = stream("https://good.example/movie.mp4")
        engine.noteSeek(bad, honoured = false)
        val sources = listOf(bad, good)
        assertEquals(1, engine.recoveryIndex(posMs = 500, targetMs = 600_000, sources, currentIndex = 0, tried = setOf(0)))
        assertEquals(-1, engine.recoveryIndex(posMs = 601_000, targetMs = 600_000, sources, currentIndex = 0, tried = setOf(0)))
    }

    @Test
    fun `probe-seeded HostHealth verdict applies before any skip`() {
        HostHealth.noteSeek("https://cdn.example/movie.mp4?token=zzz", honoured = false)
        val engine = SeekEngine()
        assertEquals(false, engine.seekable(stream("https://cdn.example/movie.mp4?token=aaa")))
        assertNull(engine.seekable(stream("https://other.example/movie.mp4")))
    }
}
