package dev.nova.tv.finder.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReservoirTest {

    private fun candidate(url: String, family: String, system: String = "S25-archive", verified: Boolean = false) =
        MeshCandidate(
            url = url,
            system = SystemId(system),
            familyKey = family,
            label = url.substringAfterLast('/'),
            verified = verified
        )

    @Test
    fun `canonical drops tracking params, case in host and the trailing slash`() {
        assertEquals(
            "https://archive.org/download/x/ep1.mp4",
            Reservoir.canonical("HTTPS://Archive.org/download/x/ep1.mp4/?utm_source=feed&si=abc")
        )
    }

    @Test
    fun `the same url from two systems is stored once`() {
        val r = Reservoir()
        assertTrue(r.add(candidate("https://a.test/x.mp4", "a", system = "S25-archive")))
        assertFalse(r.add(candidate("https://a.test/x.mp4", "a", system = "S26-commons")))
        assertEquals(1, r.size())
    }

    @Test
    fun `one family cannot own the list`() {
        val r = Reservoir()
        repeat(6) { r.add(candidate("https://big.test/$it.mp4", "big")) }
        r.add(candidate("https://small.test/one.mp4", "small"))
        val order = r.snapshot().map { it.familyKey }
        // Round-robin: the single small-family row appears before the second big one.
        assertTrue(order.indexOf("small") < order.lastIndexOf("big"))
    }

    @Test
    fun `a family is capped but the cap does not drop the family`() {
        val r = Reservoir(maxPerFamily = 2)
        r.add(candidate("https://f.test/1.mp4", "f"))
        r.add(candidate("https://f.test/2.mp4", "f"))
        assertFalse(r.add(candidate("https://f.test/3.mp4", "f")))
        assertEquals(2, r.size())
        assertEquals(1, r.familyCount())
    }

    @Test
    fun `verified rows sort first inside a family`() {
        val r = Reservoir()
        r.add(candidate("https://f.test/a.mp4", "f", verified = false))
        r.add(candidate("https://f.test/z.mp4", "f", verified = true))
        assertEquals("https://f.test/z.mp4", r.snapshot().first().url)
    }

    @Test
    fun `a dead verdict removes the row and blocks re-emission`() {
        val r = Reservoir()
        r.add(candidate("https://f.test/dead.mp4", "f"))
        r.markDead("https://f.test/dead.mp4")
        assertEquals(0, r.size())
        assertFalse(r.add(candidate("https://f.test/dead.mp4", "f", system = "S27-peertube")))
    }

    @Test
    fun `host family falls back to the registrable host`() {
        assertEquals("example.com", Reservoir.hostFamily("https://cdn1.example.com/a/b.mp4"))
    }
}
