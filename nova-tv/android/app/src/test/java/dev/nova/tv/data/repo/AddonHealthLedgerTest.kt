package dev.nova.tv.data.repo

import dev.nova.addon.PrimaryAddons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule the viewer stated: "if they're checked then they should never leave".
 *
 * These pin the two halves of it — a slow launch can never pause an addon, and a
 * pause is never a deletion — plus the pinned primaries, which no code path is
 * allowed to remove.
 */
class AddonHealthLedgerTest {

    private class FakePrefs {
        var blob: String? = null
        val ledger = AddonHealthLedger({ blob }, { blob = it })
    }

    private val hour = 60L * 60 * 1000

    @Test
    fun `one missed check never pauses an addon`() {
        val f = FakePrefs()
        f.ledger.record("https://a.example/manifest.json", alive = false, nowMs = 1_000L)
        assertFalse(f.ledger.shouldPause("https://a.example/manifest.json", nowMs = 1_000L))
    }

    @Test
    fun `three misses inside the quiet window still keep the addon`() {
        val f = FakePrefs()
        val url = "https://b.example/manifest.json"
        f.ledger.record(url, alive = true, nowMs = hour)
        repeat(3) { i -> f.ledger.record(url, alive = false, nowMs = hour * (2 + i)) }
        // It answered three hours ago: a flaky network is not addon rot.
        assertFalse(f.ledger.shouldPause(url, nowMs = 4 * hour))
        assertEquals(3, f.ledger.strike(url).failures)
    }

    @Test
    fun `three misses over six hours pause the addon`() {
        val f = FakePrefs()
        val url = "https://c.example/manifest.json"
        f.ledger.record(url, alive = true, nowMs = hour)
        repeat(3) { i -> f.ledger.record(url, alive = false, nowMs = hour * (4 + i)) }
        assertTrue(f.ledger.shouldPause(url, nowMs = 10 * hour))
    }

    @Test
    fun `an addon that never answered is paused after three checks`() {
        val f = FakePrefs()
        val url = "https://d.example/manifest.json"
        repeat(3) { i -> f.ledger.record(url, alive = false, nowMs = 1_000L + i) }
        assertTrue(f.ledger.shouldPause(url, nowMs = 2_000L))
    }

    @Test
    fun `a single answer clears every strike`() {
        val f = FakePrefs()
        val url = "https://e.example/manifest.json"
        repeat(5) { i -> f.ledger.record(url, alive = false, nowMs = i.toLong()) }
        f.ledger.record(url, alive = true, nowMs = 10L)
        assertEquals(0, f.ledger.strike(url).failures)
        assertFalse(f.ledger.shouldPause(url, nowMs = 10_000L))
    }

    @Test
    fun `strikes survive a relaunch because they live in the blob`() {
        val f = FakePrefs()
        val url = "https://f.example/manifest.json"
        repeat(3) { i -> f.ledger.record(url, alive = false, nowMs = i.toLong()) }
        // New instance over the same storage == app restarted.
        val again = AddonHealthLedger({ f.blob }, { f.blob = it })
        assertEquals(3, again.strike(url).failures)
    }

    @Test
    fun `query strings and trailing slashes are the same addon`() {
        val f = FakePrefs()
        f.ledger.record("https://G.example/manifest.json/?x=1", alive = false, nowMs = 5L)
        assertEquals(1, f.ledger.strike("https://g.example/manifest.json").failures)
    }

    @Test
    fun `forgetAll clears the restore path`() {
        val f = FakePrefs()
        f.ledger.record("https://h.example", alive = false, nowMs = 1L)
        f.ledger.forgetAll()
        assertEquals(0, f.ledger.strike("https://h.example").failures)
        assertTrue(f.blob == null)
    }

    @Test
    fun `pinned primaries can never be removed or paused by url`() {
        val scraper = "https://nuvio-stremio-addon-nine.vercel.app/manifest.json"
        val eclipsia = "https://eclipsia.dpdns.org/manifest.json"
        assertTrue(PrimaryAddons.isPinned("", scraper))
        assertTrue(PrimaryAddons.isPinned("", eclipsia))
        assertTrue(
            PrimaryAddons.isPinned(
                "",
                "https://nuvio-bridge-omega.vercel.app/manifest.json"
            )
        )
        // A random harvested addon stays removable.
        assertFalse(PrimaryAddons.isPinned("", "https://random-harvest.example/manifest.json"))
    }
}
