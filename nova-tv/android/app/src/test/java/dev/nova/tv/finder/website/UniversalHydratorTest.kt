package dev.nova.tv.finder.website

import dev.nova.tv.finder.engines.UniversalWebsiteEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the 3.26.0 universal hydrator rules, verified against real
 * HTML/JSON/XHR payloads captured from `1movies.stream`, `123serieshd.org`,
 * `vidsrcme.ru`, `vidsrc.sh`, `qqqcdn.cloud`, and `vidnest.pro`.
 */
class UniversalHydratorTest {

    @Test
    fun `extractJsonEmbedUrls parses 1movies players_show array and vidsrc vs_src object`() {
        val oneMoviesJson = """
            [
              {"name":"1Movies","link":"https:\/\/ntwwju5fb.org\/e\/d7t6saamfhrx?sub.info=https:\/\/qqqcdn.cloud\/subtitles\/fm\/token\/2ux51mec208mm.json","en_sub":1},
              {"name":"Vidmoly","link":"https:\/\/kaembed.net\/embed-74iktmn8k965.html?subget=https%3A%2F%2Fqqqcdn.cloud%2Fsubtitles%2Ffm%2Ftoken%2F2ux51mec208mm.json"},
              {"name":"Vidcore","link":"https:\/\/player.videasy.net\/tv\/1398\/1\/1?color=ffa500&autoPlay=true"}
            ]
        """.trimIndent()
        val urls = SniffMediaFilter.extractJsonEmbedUrls(oneMoviesJson)
        assertEquals(3, urls.size)
        assertTrue(urls.any { it.startsWith("https://ntwwju5fb.org/e/d7t6saamfhrx") })
        assertTrue(urls.any { it.startsWith("https://kaembed.net/embed-74iktmn8k965.html") })
        assertTrue(urls.any { it.startsWith("https://player.videasy.net/tv/1398/1/1") })

        val vsSrcJson = """{"src":"https://stellarconductornexus.com/embed/movie/550?vs=token123"}"""
        val vsUrls = SniffMediaFilter.extractJsonEmbedUrls(vsSrcJson)
        assertEquals(listOf("https://stellarconductornexus.com/embed/movie/550?vs=token123"), vsUrls)
    }

    @Test
    fun `extractHtmlServerLinks and WebsiteRules parseWatch parse 123serieshd server buttons`() {
        val fragment = """
            <div class="server-select">
              <ul class="nav">
                <li class="nav-item"><a id="first" data-srv="UpCloud" data-id="https://0123movie.space/pl/247718/2/10/" class="sv-item" href="javascript:;">UpCloud</a></li>
                <li class="nav-item"><a data-srv="Vidsrc" data-id="https://vidsrc.sh/embed/tv/247718/2/10" class="sv-item" href="javascript:;">Vidsrc</a></li>
                <li class="nav-item"><a data-srv="Vidfast" data-id="https://vidfast.pro/tv/247718/2/10" class="sv-item" href="javascript:;">Vidfast</a></li>
              </ul>
            </div>
        """.trimIndent()
        val links = SniffMediaFilter.extractHtmlServerLinks(fragment, "https://123serieshd.org/series/mobland-50327/")
        assertEquals(3, links.size)
        assertEquals("UpCloud", links[0].first)
        assertEquals("https://0123movie.space/pl/247718/2/10/", links[0].second)

        val watch = WebsiteRules.parseWatch(fragment, "https://123serieshd.org/series/mobland-50327/")
        assertTrue(watch.embeds.contains("https://0123movie.space/pl/247718/2/10/"))
        assertTrue(watch.embeds.contains("https://vidsrc.sh/embed/tv/247718/2/10"))
        assertTrue(watch.embeds.contains("https://vidfast.pro/tv/247718/2/10"))
    }

    @Test
    fun `parseWatch ignores numeric data-id attributes while keeping url data-id`() {
        val html = """<div class="watch_block" data-id="8812" data-type="1"><iframe id="iframe-embed" src=""></iframe></div>"""
        val watch = WebsiteRules.parseWatch(html, "https://1movies.stream/watch-series/the-sopranos-1999-watch-online/")
        assertTrue(watch.embeds.isEmpty())
        assertTrue(WebsiteRules.isLazyAjaxShell(html))
    }

    @Test
    fun `subtitle sidecar extraction and json parsing handle qqqcdn and vidnest`() {
        val embed = "https://kaembed.net/embed-74iktmn8k965.html?subget=https%3A%2F%2Fqqqcdn.cloud%2Fsubtitles%2Ffm%2Ftoken%2F2ux51mec208mm.json"
        assertEquals(
            listOf("https://qqqcdn.cloud/subtitles/fm/token/2ux51mec208mm.json"),
            SniffMediaFilter.extractSubtitleSidecarUrls(embed)
        )

        val qqqJson = """[{"file":"https://qqqcdn.cloud/inters/en/1398-S01-E01-english.vtt","label":"English","kind":"captions"}]"""
        val parsed = SniffMediaFilter.parseSubtitleSidecarJson(qqqJson)
        assertEquals(1, parsed.size)
        assertEquals("English", parsed[0].label)

        val vidnestJson = """{"result":true,"tracks":[{"language":"en","languageName":"English","src":"https://vidnest.pro/subs/movie/550/en.vtt"}]}"""
        val vParsed = SniffMediaFilter.parseSubtitleSidecarJson(vidnestJson)
        assertEquals(1, vParsed.size)
        assertEquals("en", vParsed[0].lang)
    }

    @Test
    fun `parked domain and mime-type fallbacks work safely`() {
        val parkedHtml = """<html><body><div class="card"><h1>This domain is for sale</h1><p>Contact the Owner</p></div></body></html>"""
        assertTrue(SniffMediaFilter.isParkedOrForSaleHtml(parkedHtml))
        assertFalse(SniffMediaFilter.isParkedOrForSaleHtml("<html><title>Watch Movies Online</title></html>"))

        assertTrue(SniffMediaFilter.isCandidateStreamByMime("https://cdn.example.net/stream/opaque-id", "application/vnd.apple.mpegurl"))
        assertFalse(SniffMediaFilter.isCandidateStreamByMime("https://ads.exoclick.com/stream/opaque-id", "application/vnd.apple.mpegurl"))

        assertTrue(SniffMediaFilter.isNonAdProgressiveVideo("https://cdn.example.net/movie/1080p.mp4", "video/mp4", 40_000_000L))
        assertFalse(SniffMediaFilter.isNonAdProgressiveVideo("https://cdn.example.net/movie/preroll.mp4", "video/mp4", 40_000_000L))
        assertFalse(SniffMediaFilter.isNonAdProgressiveVideo("https://cdn.example.net/movie/short.mp4", "video/mp4", 500_000L))
    }

    @Test
    fun `isAllowedEmbedHop permits cross-origin https players while blocking ads and private hosts`() {
        assertTrue(SniffMediaFilter.isAllowedEmbedHop("https://ntwwju5fb.org/e/abc123", hopDepth = 1))
        assertTrue(SniffMediaFilter.isAllowedEmbedHop("https://0123movie.space/pl/247718/2/10/", hopDepth = 2))
        assertFalse(SniffMediaFilter.isAllowedEmbedHop("https://ntwwju5fb.org/e/abc123", hopDepth = 5))
        assertFalse(SniffMediaFilter.isAllowedEmbedHop("https://gallery.vcmdiawe.com/lpp/3/ad", hopDepth = 0))
        assertFalse(SniffMediaFilter.isAllowedEmbedHop("https://localhost/embed", hopDepth = 0))
        assertFalse(SniffMediaFilter.isAllowedEmbedHop("http://insecure.example/embed", hopDepth = 0))
    }

    @Test
    fun `universal website engine maps newly discovered mirrors and native roster includes 0123movie-space`() {
        assertEquals("VideasyExtractor", UniversalWebsiteEngine.matchExtractorName("https://player.videasy.net/tv/1398/1/1"))
        assertEquals("FmhyEmbedSniffExtractor", UniversalWebsiteEngine.matchExtractorName("https://ntwwju5fb.org/e/d7t6saamfhrx"))
        assertEquals("FmhyEmbedSniffExtractor", UniversalWebsiteEngine.matchExtractorName("https://kaembed.net/embed-74iktmn8k965.html"))
        assertEquals("FmhyEmbedSniffExtractor", UniversalWebsiteEngine.matchExtractorName("https://0123movie.space/pl/247718/2/10/"))
        assertEquals("VidsrcNetExtractor", UniversalWebsiteEngine.matchExtractorName("https://stellarconductornexus.com/embed/movie/550"))
        assertTrue(NativeServers.ALL.any { it.id == "0123movie-space" })
    }
}
