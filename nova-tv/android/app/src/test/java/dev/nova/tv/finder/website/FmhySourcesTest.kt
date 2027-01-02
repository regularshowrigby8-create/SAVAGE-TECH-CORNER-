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
    fun `no non-english or dead pruned sources remain in native roster`() {
        val forbiddenNonEn = listOf("viet", "hindi", "bengali", "tamil", "telugu", "malayalam", "killjoy", "frembed")
        val removedDeadIds = setOf(
            "vidflix", "vidora", "videasy", "videasy-yoru", "videasy-cypher",
            "videasy-sage", "videasy-breach", "videasy-vyse", "primesrc",
            "2embed", "vidsrc-ru", "smashy", "smashystream",
            "moviesrc", "vidsrc-to", "vidnest", "hexa", "vidcore",
            "autoembed", "cineby", "embedmaster", "vidpro",
            "moviesapi-club", "vidsrc-net",
            // Confirmed dead / parked-ad / CF in 2026-12-26 live Actions + Chromium labs:
            "vidspark", "net27", "bingebox", "vidify", "vidking", "chq",
            "xprime", "embed-su", "vidqueen", "afterdusk", "vidfast"
        )
        for (provider in NativeServers.ALL) {
            val idLow = provider.id.lowercase()
            val nameLow = provider.name.lowercase()
            for (token in forbiddenNonEn) {
                assertFalse("unexpected non-English provider id=${provider.id}", token in idLow)
                assertFalse("unexpected non-English provider name=${provider.name}", token in nameLow)
            }
            assertFalse("removed dead provider still present: ${provider.id}", idLow in removedDeadIds)
        }
        val movie = Video.Type.Movie(id = "550", title = "Fight Club", releaseDate = "1999-10-15", imdbId = "tt0137523")
        val vidzeeNames = VidzeeExtractor(HttpClient()).servers(movie).map { it.name.lowercase() }
        for (token in forbiddenNonEn) {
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
        assertTrue("expected expanded verified English roster (25..50), got ${ids.size}", ids.size in 25..50)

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
    fun `vidmoly_vidcore_vidfast_1movies_123series_vidsrcme_registered`() {
        val ids = NativeServers.ALL.map { it.id }.toSet()
        for (expected in listOf(
            "1movies-stream", "123serieshd", "vidfast-vc",
            "vidcore-net", "vidcore-org", "vidmoly-to",
            "vidsrcme-ru", "vidsrc-in"
        )) {
            assertTrue("Expected hardcoded server $expected in NativeServers.ALL", expected in ids)
        }
    }

    @Test
    fun `fmhy 2027 01 02 server updates registered as sniff hosts`() {
        // Current FMHY 7Movies mirrors (7movies.ws is no longer listed upstream)
        // plus top-graded starred English hosts from the FMHY update check.
        for (host in listOf(
            "7movies.la", "7shows.st", "7movies.mn", "arrowtv.st",
            "cinezo.st", "cno.to", "fli.cx", "moovie.fun", "nepu.io",
            "zetmoon.live", "histream.dpdns.org", "netshows.xyz"
        )) {
            assertTrue("FMHY update host missing from FmhySniffHosts: $host",
                dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.supportsHost(host))
        }
    }

    @Test
    fun `fmhy sniff hosts match domains and subdomains safely`() {
        assertTrue(FmhySniffHosts.supportsHost("www.vidking.net"))
        assertTrue(FmhySniffHosts.supportsHost("cinemaos.live"))
        assertTrue(FmhySniffHosts.supportsHost("vidsrc.pm"))
        assertTrue(FmhySniffHosts.supportsHost("vidsrc.sh"))
        assertTrue(FmhySniffHosts.supportsHost("vidspark.to"))
        assertFalse(FmhySniffHosts.supportsHost("evil-example.com"))
    }
}
