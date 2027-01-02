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

    @Test
    fun `shownStreams caps a long server tier but keeps secondaries reachable`() {
        // Cap is 250 (raised from 144 in 3.29.0): 300 servers fill it. The tail
        // was 12; it is 40 now, because a stored secondary that never reaches
        // the sheet is a source the viewer already has and cannot see.
        val servers = (0 until 300).map { stream("https://cdn$it.example/master.m3u8", "website:site.com") }
        val addons = (0 until 45).map { stream("https://addon$it.example/movie.mp4", "addon-$it") }
        val tiered = servers + addons
        val shown = SourceEngine.shownStreams(tiered, tiered)
        assertEquals(290, shown.size)
        assertEquals(servers.take(250), shown.take(250))
        assertEquals(addons.take(40), shown.drop(250))
    }

    @Test
    fun `shownStreams without working probes shows the tiered cap`() {
        val tiered = (0 until 300).map { stream("https://cdn$it.example/master.m3u8", "website:site.com") }
        assertEquals(tiered.take(250), SourceEngine.shownStreams(tiered, emptyList()))
    }

    @Test
    fun `shownStreams always lists servers even when their probes failed`() {
        val servers = (0 until 3).map { stream("https://cdn$it.example/master.m3u8", "website:site.com") }
        val addons = (0 until 2).map { stream("https://addon$it.example/movie.mp4", "addon-$it") }
        val tiered = servers + addons
        // Only addons probed ok — servers must still be listed (100% option).
        assertEquals(servers + addons, SourceEngine.shownStreams(tiered, addons))
    }

    @Test
    fun `shownStreams demotes probe-failed addons instead of hiding them`() {
        // §52 probe demotion: servers lead, then working addons, then
        // unprobed, then probe-failed — everything stays listed.
        val srv = stream("https://cdn.example/master.m3u8", "website:site.com")
        val ok = stream("https://ok.example/movie.mp4", "addon-ok")
        val unprobed = stream("https://slow.example/movie.mp4", "addon-slow")
        val failed = stream("https://dead.example/movie.mp4", "addon-dead")
        val tiered = listOf(srv, failed, unprobed, ok)
        val probes = mapOf(failed.url!! to dev.nova.tv.player.ProbeResult(ok = false))
        val shown = SourceEngine.shownStreams(tiered, listOf(ok), probes)
        assertEquals(listOf(srv, ok, unprobed, failed), shown)
    }

    @Test
    fun `shownStreams under the cap returns the working list untouched`() {
        val working = listOf(stream("https://a.example/1.mp4", "addon-a"))
        assertEquals(working, SourceEngine.shownStreams(working, working))
    }
}
