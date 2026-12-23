package dev.nova.tv.finder.website

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The dropdown/config embed sweep (Dooplay-style server selectors):
 * embed URLs that only exist as <option> values or JS config strings —
 * no iframe in static HTML for the classic stages to find.
 */
class WebsiteSweepTest {

    private fun supported(url: String): Boolean =
        "filemoon" in url || "streamwish" in url || "dood" in url

    @Test
    fun `sweep finds embed urls in select options and js config`() {
        val html = """
            <html><body>
            <select id="server">
              <option value="">Select Value</option>
              <option value="https://filemoon.sx/e/consuelo-s01e01">Server 1</option>
              <option value="https://streamwish.com/e/xyz789">Server 2</option>
            </select>
            <script>var backup = "https://dood.example/d/abc?x=1&amp;y=2";</script>
            <a href="https://example.com/nav">nav</a>
            <iframe src="https://www.youtube.com/embed/trailer"></iframe>
            </body></html>
        """.trimIndent()

        val found = WebsiteFinder.sweepEmbedUrls(html, "https://wlext.example/series/consuelo/") { supported(it) }

        assertEquals(
            listOf(
                "https://filemoon.sx/e/consuelo-s01e01",
                "https://streamwish.com/e/xyz789",
                "https://dood.example/d/abc?x=1&y=2"
            ),
            found
        )
    }

    @Test
    fun `sweep trims trailing punctuation and dedupes`() {
        val html = """<script>var u="https://filemoon.sx/e/dup", v='https://filemoon.sx/e/dup';</script>"""
        val found = WebsiteFinder.sweepEmbedUrls(html, "https://site.example/") { supported(it) }
        assertEquals(listOf("https://filemoon.sx/e/dup"), found)
    }

    @Test
    fun `sweep returns empty when nothing supported is present`() {
        val html = """<html><body><p>no players here</p><a href="https://example.com/x">x</a></body></html>"""
        assertTrue(WebsiteFinder.sweepEmbedUrls(html, "https://site.example/") { supported(it) }.isEmpty())
    }
}
