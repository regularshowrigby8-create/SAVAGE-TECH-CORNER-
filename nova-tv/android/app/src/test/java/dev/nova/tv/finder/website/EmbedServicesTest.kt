package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §55: Playerjs decrypt variants + embed-service host dispatch. */
class EmbedServicesTest {

    @Test
    fun `chunk reversal rejoins backwards`() {
        assertEquals("defabc", PlayerjsDecrypt.decrypt("NdonQLf1Tzyx7bMG", "abcdef"))
        assertEquals("ghidefabc", PlayerjsDecrypt.decrypt("NdonQLf1Tzyx7bMG", "abcdefghi"))
    }

    @Test
    fun `caesar minus three shifts letters`() {
        assertEquals("Hello", PlayerjsDecrypt.decrypt("o2VSUnjnZl", "Khoor"))
        assertEquals("Hello", PlayerjsDecrypt.decrypt("JoAHUMCLXV", "Khoor"))
    }

    @Test
    fun `rot13 variant maps letters and keeps digits`() {
        assertEquals("Uryyb", PlayerjsDecrypt.decrypt("IhWrImMIGL", "Hello"))
        assertEquals("Uryyb123", PlayerjsDecrypt.decrypt("IhWrImMIGL", "Hello123"))
    }

    @Test
    fun `even chars variant base64 decodes the kept half`() {
        // even-position chars of axGxkx= are a,G,k,= -> base64 "aGk=" -> "hi"
        assertEquals("hi", PlayerjsDecrypt.decrypt("TsA2KGDGux", "axGxkx="))
        assertEquals("hi", PlayerjsDecrypt.decrypt("xTyBxQyGTA", "axGxkx="))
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
        assertTrue(svc.supports("https://vidora.stream/e/abc"))
        // WebView-only services stay out of the HTTP protocol set.
        assertFalse(svc.supports("https://vidlink.pro/movie/1"))
        assertFalse(svc.supports("https://vidsrc.ru/movie/1"))
        assertFalse(svc.supports("https://example.com/movie/1"))
    }
}
