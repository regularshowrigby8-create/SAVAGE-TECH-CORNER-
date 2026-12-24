package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §55/§56: Playerjs decrypt variants (Streamflix-verified vectors) + embed-service host dispatch. */
class EmbedServicesTest {

    @Test
    fun `chunk reversal rejoins backwards`() {
        assertEquals("defabc", PlayerjsDecrypt.decrypt("NdonQLf1Tzyx7bMG", "abcdef"))
        assertEquals("ghidefabc", PlayerjsDecrypt.decrypt("NdonQLf1Tzyx7bMG", "abcdefghi"))
    }

    @Test
    fun `letter caesar wraps both cases and keeps digits`() {
        // Streamflix o2VSUnjnZl: -3 within each case, wraparound, rest kept.
        assertEquals("Hello", PlayerjsDecrypt.decrypt("o2VSUnjnZl", "Khoor"))
        assertEquals("Xyz9", PlayerjsDecrypt.decrypt("o2VSUnjnZl", "Abc9"))
        assertEquals("Abc", PlayerjsDecrypt.decrypt("o2VSUnjnZl", "Def"))
    }

    @Test
    fun `rot13 reversed variant base64 decodes`() {
        // Streamflix IhWrImMIGL: reverse -> rot13 -> reverse -> base64.
        assertEquals("player", PlayerjsDecrypt.decrypt("IhWrImMIGL", "pTkurJIl"))
    }

    @Test
    fun `even chars of reversed variant base64 decode`() {
        // Streamflix xTyBxQyGTA: reverse -> even-index chars -> base64.
        assertEquals("embed!", PlayerjsDecrypt.decrypt("xTyBxQyGTA", "xhxQxWxZxix1xWxZ"))
    }

    @Test
    fun `reversed base64 shift variants`() {
        // Streamflix: reverse -> urlsafe-fix -> base64 -> char shift.
        assertEquals("hello!", PlayerjsDecrypt.decrypt("JoAHUMCLXV", "kI3bvh2a"))
        assertEquals("stream", PlayerjsDecrypt.decrypt("Oi3v1dAlaM", "yZma3lHe"))
        assertEquals("vidsrc", PlayerjsDecrypt.decrypt("TsA2KGDGux", "qlnerBXf"))
    }

    @Test
    fun `unknown player id yields null not garbage`() {
        assertNull(PlayerjsDecrypt.decrypt("NoSuchPlayer", "abcdef"))
    }

    @Test
    fun `dispatch covers the protocol hosts and not the webview ones`() {
        val svc = EmbedServices(HttpClient())
        assertTrue(svc.supports("https://vidsrc-embed.ru/embed/movie?tmdb=1"))
        assertTrue(svc.supports("https://vidsrc.xyz/embed/movie?tmdb=1"))
        assertTrue(svc.supports("https://www.2embed.cc/embed/1"))
        assertTrue(svc.supports("https://vidsrc.to/embed/movie/1"))
        assertTrue(svc.supports("https://vixsrc.to/api/movie/1"))
        assertTrue(svc.supports("https://vidrock.net/api/movie/abc"))
        assertTrue(svc.supports("https://player.vidzee.wtf/api/server?id=1&sr=0"))
        assertTrue(svc.supports("https://primesrc.me/api/v1/s?tmdb=1&type=movie"))
        assertTrue(svc.supports("https://moviesapi.club/movie/1"))
        assertTrue(svc.supports("https://api.videasy.net/mb-flix/sources-with-title?title=x&mediaType=movie&year=2024&tmdbId=1&imdbId=tt1"))
        assertTrue(svc.supports("https://vidora.stream/e/abc"))
        // WebView-only services stay out of the HTTP protocol set.
        assertFalse(svc.supports("https://vidlink.pro/movie/1"))
        assertFalse(svc.supports("https://vidsrc.ru/movie/1"))
        assertFalse(svc.supports("https://example.com/movie/1"))
    }
}
