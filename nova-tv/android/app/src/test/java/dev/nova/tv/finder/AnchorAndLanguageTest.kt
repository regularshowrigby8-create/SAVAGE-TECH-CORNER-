package dev.nova.tv.finder

import dev.nova.tv.finder.website.AnchorFleet
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.SourceDelivery
import dev.nova.tv.finder.website.SourceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnchorAndLanguageTest {

    private fun provider(id: String, family: String = id.substringBefore('-')) = NativeProvider(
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
    fun `the anchor fleet is exactly ten families`() {
        assertEquals(10, AnchorFleet.FAMILIES.size)
        assertEquals(AnchorFleet.FAMILIES.size, AnchorFleet.FAMILIES.distinct().size)
    }

    @Test
    fun `anchors come first and one mirror per family leads`() {
        val roster = listOf(
            provider("unknown-a"),
            provider("vidsrc-net"),
            provider("vidsrc-sh"),
            provider("vixsrc"),
            provider("vidzee-dcloud"),
            provider("unknown-b")
        )
        val ordered = AnchorFleet.order(roster)
        // First two slots are two different anchor families, never two vidsrc
        // mirrors, and they follow the 21:15 trace order: vidzee outranks vixsrc,
        // which outranks vidsrc, because that is the order they answered in.
        assertEquals("vidzee", ordered[0].family)
        assertEquals("vixsrc", ordered[1].family)
        assertEquals("vidsrc", ordered[2].family)
        assertEquals(roster.size, ordered.size)
        // Nothing is dropped: the non-anchors are still behind the fleet.
        assertTrue(ordered.takeLast(2).all { it.id.startsWith("unknown") })
    }

    @Test
    fun `family aliases resolve to their anchor`() {
        assertEquals("vidsrc", AnchorFleet.normalize("vidsrc-me"))
        assertEquals("vidcore", AnchorFleet.normalize("vidnest"))
        assertEquals("2embed", AnchorFleet.normalize("multiembed"))
        assertTrue(AnchorFleet.isAnchor(provider("vidsrc-me")))
        assertFalse(AnchorFleet.isAnchor(provider("not-real")))
    }

    @Test
    fun `non-English labels are refused and English ones are kept`() {
        assertTrue(LanguageFilter.announcesOtherLanguage("VidSrc [Multi-Lang]"))
        assertTrue(LanguageFilter.announcesOtherLanguage("VOSTFR 1080p"))
        assertTrue(LanguageFilter.announcesOtherLanguage("VidRock RU"))
        assertTrue(LanguageFilter.announcesOtherLanguage("Hindi Dubbed"))
        assertTrue(LanguageFilter.announcesOtherLanguage("Dublado HD"))
        assertFalse(LanguageFilter.announcesOtherLanguage("VixSrc 1080p HLS"))
        assertFalse(LanguageFilter.announcesOtherLanguage("VidLink Orion 720p"))
        // Whole-token matching: no English word may trigger a marker.
        assertFalse(LanguageFilter.announcesOtherLanguage("Trusted Stream"))
        assertFalse(LanguageFilter.announcesOtherLanguage("Brush HD"))
    }

    @Test
    fun `a non-Latin title keeps every row`() {
        assertTrue(LanguageFilter.accepts("Hindi", null, null, "पानी", englishOnly = true))
        assertTrue(LanguageFilter.accepts("VO", null, null, "君の名は", englishOnly = true))
    }

    @Test
    fun `english only can be switched off`() {
        assertTrue(LanguageFilter.accepts("VOSTFR", null, null, "Alien", englishOnly = false))
        assertFalse(LanguageFilter.accepts("VOSTFR", null, null, "Alien", englishOnly = true))
    }
}
