package dev.nova.tv.data

import dev.nova.tv.finder.website.ResolvedMedia
import dev.nova.tv.finder.website.ResolvedSubtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoDelaySocketAndStreamTypesTest {

    @Test
    fun resolvedMedia_keepsBackwardsCompatibleTwoArgConstructor() {
        val simple = ResolvedMedia("https://cdn.example/master.m3u8", "https://embed.example/movie/1")
        assertEquals("https://cdn.example/master.m3u8", simple.url)
        assertEquals("https://embed.example/movie/1", simple.referer)
        assertTrue(simple.headers.isEmpty())
        assertTrue(simple.subtitles.isEmpty())
    }

    @Test
    fun resolvedMedia_carriesHeadersAndSubtitles() {
        val rich = ResolvedMedia(
            url = "https://cdn.example/master.m3u8",
            referer = "https://vidlink.pro/movie/550",
            headers = mapOf(
                "Referer" to "https://vidlink.pro/movie/550",
                "Cookie" to "cf_clearance=abc"
            ),
            subtitles = listOf(
                ResolvedSubtitle("https://subs.example/en.vtt", "English", "en")
            ),
            qualityHint = "1080p"
        )
        assertEquals("cf_clearance=abc", rich.headers["Cookie"])
        assertEquals(1, rich.subtitles.size)
        assertEquals("English", rich.subtitles[0].label)
        assertEquals("1080p", rich.qualityHint)
    }
}
