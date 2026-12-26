package dev.nova.tv.finder.engines

import dev.nova.tv.finder.website.WebsiteRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalWebsiteEngineTest {

    @Test
    fun commonSearchTemplates_prioritisesWordPressQueryFirst() {
        val templates = WebsiteRules.commonSearchTemplates("https://wlext.is/")
        assertTrue(templates.isNotEmpty())
        assertEquals("https://wlext.is/?s={q}", templates.first())
        assertTrue(templates.contains("https://wlext.is/explore?q={q}"))
        assertTrue(templates.contains("https://wlext.is/filter?keyword={q}"))
    }

    @Test
    fun isFakeHomepageEcho_detectsIdenticalOrSameTitleResponse() {
        val home = "<html><head><title>WLEXT - Watch</title></head><body>" + "a".repeat(2000) + "</body></html>"
        val echo = "<html><head><title>WLEXT - Watch</title></head><body>" + "a".repeat(2000) + "</body></html>"
        val realSearch = "<html><head><title>Search results for Lola</title></head><body><a href='/series/lola'>Lola</a></body></html>"
        assertTrue(WebsiteRules.isFakeHomepageEcho(home, echo))
        assertFalse(WebsiteRules.isFakeHomepageEcho(home, realSearch))
    }

    @Test
    fun parseServerSwitchLinks_extractsOptionAndQuerySwitchers() {
        val html = """
            <select>
              <option value="?server=cajitatop&episode=001">Cajita</option>
              <option value="https://wlext.is/series/x/?server=omma&episode=002">Omma</option>
            </select>
            <a href="/series/x/?server=romantica&episode=001">Romantica</a>
        """.trimIndent()
        val links = WebsiteRules.parseServerSwitchLinks(html, "https://wlext.is/series/x/")
        assertEquals(3, links.size)
        assertTrue(links.any { it.contains("server=cajitatop") })
        assertTrue(links.any { it.contains("server=omma") })
        assertTrue(links.any { it.contains("server=romantica") })
    }

    @Test
    fun classifyPlatform_detectsMajorFmhyClasses() {
        assertEquals(
            UniversalWebsiteEngine.Platform.WORDPRESS,
            UniversalWebsiteEngine.classifyPlatform("<link href='/wp-content/theme.css'>", "https://wlext.is/")
        )
        assertEquals(
            UniversalWebsiteEngine.Platform.NEXTJS_SPA,
            UniversalWebsiteEngine.classifyPlatform("<script id='__NEXT_DATA__'>{}</script>", "https://7movies.mn/")
        )
        assertEquals(
            UniversalWebsiteEngine.Platform.VITE_REACT_SPA,
            UniversalWebsiteEngine.classifyPlatform("<html><div id=\"root\"></div><script type=\"module\" src=\"/assets/index-abc.js\"></script></html>", "https://aether.st/")
        )
        assertEquals(
            UniversalWebsiteEngine.Platform.ANIME_CMS,
            UniversalWebsiteEngine.classifyPlatform("<html><body>anime</body></html>", "https://anisuge.tv/")
        )
    }

    @Test
    fun detectBotWall_identifiesTurnstileAndCloudflare() {
        assertEquals(
            "CF_TURNSTILE",
            UniversalWebsiteEngine.detectBotWall("<html>challenges.cloudflare.com turnstile</html>")
        )
        assertEquals(
            "CLOUDFLARE_CHALLENGE",
            UniversalWebsiteEngine.detectBotWall("<html><title>Just a moment...</title></html>")
        )
        assertEquals("", UniversalWebsiteEngine.detectBotWall("<html><body>Hello</body></html>"))
    }

    @Test
    fun matchExtractorName_mapsKnownNovaExtractors() {
        assertEquals("FilemoonExtractor", UniversalWebsiteEngine.matchExtractorName("https://byse.sx/e/abc"))
        assertEquals("StreamWishExtractor", UniversalWebsiteEngine.matchExtractorName("https://wishembed.pro/e/123"))
        assertEquals("VidsrcNetExtractor", UniversalWebsiteEngine.matchExtractorName("https://vidsrc.net/embed/movie/1"))
        assertEquals("DoodLaExtractor", UniversalWebsiteEngine.matchExtractorName("https://playmogo.com/e/xyz"))
        assertNull(UniversalWebsiteEngine.matchExtractorName("https://unknown-example-host.invalid/v/1"))
    }
}
