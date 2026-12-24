package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.extractors.ExtractorRegistry
import dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts
import dev.nova.tv.finder.streamflix.extractors.VideasyExtractor
import dev.nova.tv.finder.streamflix.extractors.VidzeeExtractor
import dev.nova.tv.finder.streamflix.models.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FmhySourcesTest {

    private val registry = ExtractorRegistry(HttpClient())

    @Test
    fun `no non-english sources remain in native roster or extractors`() {
        val forbidden = listOf("viet", "hindi", "bengali", "tamil", "telugu", "malayalam", "killjoy", "frembed")
        for (provider in NativeServers.ALL) {
            val idLow = provider.id.lowercase()
            val nameLow = provider.name.lowercase()
            for (token in forbidden) {
                assertFalse("unexpected non-English provider id=${provider.id}", token in idLow)
                assertFalse("unexpected non-English provider name=${provider.name}", token in nameLow)
            }
        }
        val movie = Video.Type.Movie(id = "550", title = "Fight Club", releaseDate = "1999-10-15", imdbId = "tt0137523")
        val vidzeeNames = VidzeeExtractor(HttpClient()).servers(movie).map { it.name.lowercase() }
        for (token in forbidden) {
            assertFalse("unexpected non-English Vidzee server matching $token", vidzeeNames.any { token in it })
        }
        assertTrue(VideasyExtractor(HttpClient()).servers(movie, "de").isEmpty())
        assertTrue(VideasyExtractor(HttpClient()).servers(movie, "fr").isEmpty())
        assertFalse(VideasyExtractor(HttpClient()).servers(movie, "en").isEmpty())
    }

    @Test
    fun `every native server has unique id and matches a registered extractor`() {
        val ids = NativeServers.ALL.map { it.id }
        assertEquals("duplicate ids in NativeServers.ALL", ids.size, ids.toSet().size)

        for (provider in NativeServers.ALL) {
            val movieUrl = provider.movieUrl(550L)
            assertTrue("${provider.id} movieUrl invalid: $movieUrl", movieUrl.startsWith("https://"))
            assertTrue("${provider.id} movieUrl has no extractor: $movieUrl", registry.supports(movieUrl))

            val tvUrl = provider.tvUrl(1396L, 1, 1)
            if (tvUrl.isNotBlank()) {
                assertTrue("${provider.id} tvUrl invalid: $tvUrl", tvUrl.startsWith("https://"))
                assertTrue("${provider.id} tvUrl has no extractor: $tvUrl", registry.supports(tvUrl))
            }
        }
    }

    @Test
    fun `fmhy sniff hosts match domains and subdomains safely`() {
        assertTrue(FmhySniffHosts.supportsHost("www.vidking.net"))
        assertTrue(FmhySniffHosts.supportsHost("cinemaos.live"))
        assertTrue(FmhySniffHosts.supportsHost("vidsrc.pm"))
        assertTrue(FmhySniffHosts.supportsHost("player.autoembed.cc"))
        assertFalse(FmhySniffHosts.supportsHost("evil-example.com"))
    }
}
