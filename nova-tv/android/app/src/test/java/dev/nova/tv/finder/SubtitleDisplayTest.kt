package dev.nova.tv.finder

import dev.nova.tv.data.model.SubtitleRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleDisplayTest {

    @Test
    fun displayLabelPrefersExplicitLabelThenLanguageThenFallback() {
        val labeled = SubtitleRef(url = "https://subs.example/a.srt", lang = "eng", label = "English (SDH)")
        assertEquals("English (SDH)", labeled.displayLabel)

        val langOnly = SubtitleRef(url = "https://subs.example/b.vtt", lang = "en")
        assertEquals("EN", langOnly.displayLabel)

        val blank = SubtitleRef(url = "https://subs.example/c.srt", lang = "")
        assertEquals("Subtitle", blank.displayLabel)
    }

    @Test
    fun defaultSourcesIncludeOpenSubtitlesFallback() {
        assertEquals("https://opensubtitles-v3.strem.io", FinderRules.OPENSUBTITLES_URL)
        assertTrue(FinderRules.DEFAULT_SOURCES.any { it.contains("opensubtitles-v3.strem.io") })
    }
}
