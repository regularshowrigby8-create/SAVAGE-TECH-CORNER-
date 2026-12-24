package dev.nova.tv.finder

import dev.nova.tv.data.model.SubtitleRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** §53: subtitle ranking (language prefs, then format) + url dedupe. */
class SubtitleRankTest {

    private fun sub(url: String, lang: String) = SubtitleRef(url = url, lang = lang)

    @Test
    fun `preferred language wins over better format in another language`() {
        val ranked = rankSubtitles(
            listOf(
                sub("https://subs.example/fr.ass", "fr"),
                sub("https://subs.example/en.srt", "en")
            )
        )
        assertEquals("en", ranked.first().lang)
    }

    @Test
    fun `within a language formats rank ass over vtt over srt`() {
        val ranked = rankSubtitles(
            listOf(
                sub("https://s.example/a.srt", "en"),
                sub("https://s.example/a.vtt", "en"),
                sub("https://s.example/a.ass", "eng")
            )
        )
        assertTrue(ranked[0].url.endsWith(".ass"))
        assertTrue(ranked[1].url.endsWith(".vtt"))
        assertTrue(ranked[2].url.endsWith(".srt"))
    }

    @Test
    fun `custom preferences reorder languages`() {
        val ranked = rankSubtitles(
            listOf(
                sub("https://s.example/en.srt", "en"),
                sub("https://s.example/fr.srt", "fr")
            ),
            preferredLanguages = listOf("fr", "en")
        )
        assertEquals("fr", ranked.first().lang)
    }

    @Test
    fun `duplicate urls collapse to one`() {
        val ranked = rankSubtitles(
            listOf(
                sub("https://s.example/a.srt", "en"),
                sub("https://s.example/a.srt", "en"),
                sub("https://s.example/b.srt", "en")
            )
        )
        assertEquals(2, ranked.size)
    }
}
