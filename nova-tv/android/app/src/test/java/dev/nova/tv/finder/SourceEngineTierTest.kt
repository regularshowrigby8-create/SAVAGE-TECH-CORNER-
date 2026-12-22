package dev.nova.tv.finder

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Servers (streams from the user's websites) are PRIMARY; addons secondary. */
class SourceEngineTierTest {

    private fun stream(url: String, group: String?) = Stream(
        url = url,
        behaviorHints = group?.let { StreamHints(bingeGroup = it) }
    )

    @Test
    fun `website streams are marked as the server tier`() {
        assertTrue(stream("https://cdn.example/a.m3u8", "website:example.com").isWebsiteServer)
        assertFalse(stream("https://cdn.example/a.m3u8", "addon-name").isWebsiteServer)
        assertFalse(stream("https://cdn.example/a.m3u8", null).isWebsiteServer)
    }

    @Test
    fun `serverFirstTier puts websites ahead, preserving in-tier order`() {
        val addon1 = stream("https://addon1.example/movie.mp4", "addon-a")
        val web1 = stream("https://cdn1.example/master.m3u8", "website:site-one.com")
        val addon2 = stream("https://addon2.example/movie.mp4", "addon-b")
        val web2 = stream("https://cdn2.example/master.m3u8", "website:site-two.com")
        val tiered = SourceEngine.serverFirstTier(listOf(addon1, web1, addon2, web2))
        assertEquals(listOf(web1, web2, addon1, addon2), tiered)
    }

    @Test
    fun `serverFirstTier leaves addon-only lists untouched`() {
        val a = stream("https://a.example/1.mp4", "addon-a")
        val b = stream("https://b.example/2.mp4", "addon-b")
        assertEquals(listOf(a, b), SourceEngine.serverFirstTier(listOf(a, b)))
    }
}
