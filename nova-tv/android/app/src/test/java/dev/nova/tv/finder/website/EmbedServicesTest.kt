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
        // §57: VidLink joined the HTTP registry (AES API protocol);
        // its WebView extractor is now only the stage-0b fallback.
        assertTrue(svc.supports("https://vidlink.pro/movie/1"))
        assertTrue(svc.supports("https://vidfast.pro/movie/1"))
        assertTrue(svc.supports("https://multiembed.mov/?video_id=1&tmdb=1"))
        assertTrue(svc.supports("https://embed.smashystream.com/playere.php?tmdb=1"))
        // WebView-only services stay out of the HTTP protocol set.
        assertFalse(svc.supports("https://vidsrc.ru/movie/1"))
        assertFalse(svc.supports("https://example.com/movie/1"))
    }

    @Test
    fun `vidlink body decrypts iv colon ct hex to playlist`() {
        // Fixed-IV vector generated independently (openssl AES-256-CBC).
        assertEquals(
            "https://cdn.example.com/vidlink/master.m3u8",
            vidlinkPlaylistFromBody("000102030405060708090a0b0c0d0e0f:09b8f52c4bc1090edd796a06e9ebd2218de464622f13ececfc57b5e94b2a09cc7fb78a33ad01656f63c712007e7d64db3d6c3cd3b6599ade4d1213ea921b24327e3bcc3272a57807c5d824d4aa4dafc464529bd9eb455a1324844943bba47cab")
        )
    }

    @Test
    fun `hunter decode reverses token cipher`() {
        val decoded = hunterDecode(
            encoded = "3a|3d|3g|39|2u|26|3c|3o|3o|3k|3n|2u|2j|2j|37|38|3i|2i|39|3s|35|3h|3k|3g|39|2i|37|3j|3h|2j|3c|3p|3i|3o|39|3m|2j|3h|3j|3q|3d|39|2i|3h|2n|3p|2s|26",
            separator = 124,
            charset = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ+/=",
            offset = 100,
            base1 = 64
        )
        assertEquals("file:\"https://cdn.example.com/hunter/movie.m3u8\"", decoded)
    }

    @Test
    fun `smashy decode strips markers and base64 decodes`() {
        assertEquals(
            "https://cdn.example.com/smashy/index.m3u8",
            smashyDecode("XYaHR0cHM6L//U0ZML2RVN0IvR//MGNhL0JWb0kvTlM5Gx4y//Ym94LzJTSS9aU0Zj9jZG4uZXh//SGJ0L1dGakIvN0dXhbXBsZS5jb20vc2//eE52L1QwOC96N0Yz1hc2h5L2luZGV4Lm0zdTg=")
        )
    }
}
