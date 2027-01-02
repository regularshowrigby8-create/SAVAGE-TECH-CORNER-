package dev.nova.tv.finder

import dev.nova.addon.PrimaryAddons
import dev.nova.tv.finder.mesh.systems.TitleMatch
import dev.nova.tv.finder.website.AnchorFleet
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.SourceDelivery
import dev.nova.tv.finder.website.SourceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The 21:15 trace, pinned as tests.
 *
 * Every assertion here exists because the trace contradicted an assumption the
 * fleet was built on. If one of them fails, the app has quietly gone back to the
 * order that spent wave one on families that answer 403.
 */
class SourceDoctrineTest {

    private fun provider(id: String, family: String) = NativeProvider(
        id = id,
        name = id,
        homeUrl = "https://$id.test",
        movieUrl = { "https://$id.test/movie/$it" },
        tvUrl = { i, s, e -> "https://$id.test/tv/$i/$s/$e" },
        delivery = SourceDelivery.EMBED_ONLY,
        tier = SourceTier.B,
        family = family
    )

    @Test
    fun `the families that played lead the fleet`() {
        assertEquals(listOf("vidrock", "vidzee", "vidlink"), AnchorFleet.FAMILIES.take(3))
    }

    @Test
    fun `the fleet is still ten families and still holds the dead ones`() {
        assertEquals(10, AnchorFleet.FAMILIES.size)
        assertEquals(AnchorFleet.FAMILIES.size, AnchorFleet.FAMILIES.distinct().size)
        // Refuted, not deleted: a family that recovers must be able to climb.
        assertTrue("vixsrc" in AnchorFleet.FAMILIES)
        assertTrue("vidsrc" in AnchorFleet.FAMILIES)
    }

    @Test
    fun `a proven family outranks a dead one in the race order`() {
        val ordered = AnchorFleet.order(
            listOf(
                provider("vidsrc-net", "vidsrc"),
                provider("vixsrc", "vixsrc"),
                provider("vidrock", "vidrock")
            )
        )
        assertEquals(listOf("vidrock", "vixsrc", "vidsrc-net"), ordered.map { it.id })
    }

    @Test
    fun `eclipsia and the auto-scraper are pinned ahead of every other addon`() {
        assertEquals(0, SourceDoctrine.addonPriority("auto-scraper", "https://nuvio-stremio-addon-nine.vercel.app"))
        assertEquals(0, SourceDoctrine.addonPriority("eclipsia", "https://eclipsia.dpdns.org"))
        assertEquals(0, SourceDoctrine.addonPriority("org.eclipsia.addon"))
        assertEquals(1, SourceDoctrine.addonPriority("some-random-addon", "https://example.test"))
    }

    @Test
    fun `the primaries cannot be removed`() {
        for (row in PrimaryAddons.pinned) {
            assertTrue(row.id, PrimaryAddons.isPinned(row.id, row.manifestUrl))
            assertFalse(row.id, row.removable)
        }
        assertTrue(PrimaryAddons.registries.any { it.first == PrimaryAddons.ECLIPSIA_REPO })
    }

    @Test
    fun `obfuscated vfm containers never reach the player`() {
        assertTrue(SourceDoctrine.isBannedContainer("https://cdn.example/v/abc/manifest.vfm"))
        assertTrue(SourceDoctrine.isBannedContainer("https://cdn.example/v/abc/manifest.vfm?token=1"))
        assertFalse(SourceDoctrine.isBannedContainer("https://cdn.example/v/abc/master.m3u8"))
        assertFalse(SourceDoctrine.isBannedContainer(null))
    }

    @Test
    fun `a mesh candidate has to share the title`() {
        assertTrue(TitleMatch.shares("A Knight of the Seven Kingdoms", "knight_of_the_seven_kingdoms_1080p.mp4"))
        assertFalse(TitleMatch.shares("A Knight of the Seven Kingdoms", "vietnam_emmy_awards_1995.mp4"))
        assertFalse(TitleMatch.shares("Dune", "promo_clip_final.mp4"))
        assertTrue(TitleMatch.shares("Dune", "Dune.Part.Two.2024.mkv"))
    }

    @Test
    fun `the five research options are switches with honest defaults`() {
        assertEquals(5, ResearchOption.entries.size)
        assertEquals(setOf("vidsrc_decoders", "addon_list_seed"), ResearchOption.defaults)
        // A flag flip is visible to the engine immediately, and reversible.
        val previous = ResearchFlags.snapshot()
        try {
            ResearchFlags.set(previous.filterValues { it }.keys + ResearchOption.TUNNEL_SPOUT.id)
            assertTrue(SourceDoctrine.Options.tunnelSpout())
            assertFalse(ResearchFlags.isOn(ResearchOption.RANK_PRESETS))
        } finally {
            ResearchFlags.set(previous.filterValues { it }.keys)
        }
    }
}
