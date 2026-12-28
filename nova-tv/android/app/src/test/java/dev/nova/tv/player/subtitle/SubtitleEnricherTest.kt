package dev.nova.tv.player.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class SubtitleEnricherTest {

    @Test
    fun extensionOverridesWrongHint() {
        assertEquals(
            SubtitleEnricher.MIME_SRT,
            SubtitleEnricher.subtitleMimeFor("https://subs.example/movie.srt?token=1", hint = "text/vtt")
        )
        assertEquals(
            SubtitleEnricher.MIME_VTT,
            SubtitleEnricher.subtitleMimeFor("https://subs.example/movie.webvtt#top", hint = "srt")
        )
        assertEquals(
            SubtitleEnricher.MIME_SSA,
            SubtitleEnricher.subtitleMimeFor("https://subs.example/ep1.ass")
        )
        assertEquals(
            SubtitleEnricher.MIME_TTML,
            SubtitleEnricher.subtitleMimeFor("https://subs.example/ep1.ttml")
        )
    }

    @Test
    fun hintUsedWhenExtensionAbsent() {
        assertEquals(
            SubtitleEnricher.MIME_SRT,
            SubtitleEnricher.subtitleMimeFor("https://subs.example/download?id=42", hint = "subrip")
        )
        assertEquals(
            SubtitleEnricher.MIME_VTT,
            SubtitleEnricher.subtitleMimeFor("https://subs.example/download?id=42", hint = "")
        )
    }

    @Test
    fun normalizeToUtf8_stripsUtf8BomAndDecodesUtf16AndLatin() {
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Hello".toByteArray(StandardCharsets.UTF_8)
        assertEquals("Hello", String(SubtitleEnricher.normalizeToUtf8(utf8Bom), StandardCharsets.UTF_8))

        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Café".toByteArray(Charsets.UTF_16LE)
        assertEquals("Café", String(SubtitleEnricher.normalizeToUtf8(utf16Le), StandardCharsets.UTF_8))

        val utf16Be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "Über".toByteArray(Charsets.UTF_16BE)
        assertEquals("Über", String(SubtitleEnricher.normalizeToUtf8(utf16Be), StandardCharsets.UTF_8))

        val win1252 = "naïve — résumé".toByteArray(Charset.forName("windows-1252"))
        val normalized = String(SubtitleEnricher.normalizeToUtf8(win1252), StandardCharsets.UTF_8)
        assertTrue(normalized.contains("naïve"))
        assertTrue(normalized.contains("résumé"))
    }
}
