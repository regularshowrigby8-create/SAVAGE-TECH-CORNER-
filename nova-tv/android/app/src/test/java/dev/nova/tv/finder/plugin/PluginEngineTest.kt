package dev.nova.tv.finder.plugin

import dev.nova.tv.data.model.Stream
import dev.nova.tv.finder.website.NativeServers
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.WebsiteRules
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** §48 plugin engine: parallel fan-out, arrival-order emission, isolation. */
class PluginEngineTest {

    private class FakePlugin(
        private val id: String,
        private val delayMs: Long = 0,
        private val streamCount: Int = 1,
        private val fail: Boolean = false,
        timeoutMs: Long = 5_000L
    ) : NovaPlugin {
        override val manifest = PluginManifest(
            id = id,
            name = id,
            kind = PluginKind.SITE_SEARCH,
            timeoutMs = timeoutMs
        )

        override suspend fun getStreams(request: PluginRequest): List<Stream> {
            if (delayMs > 0) delay(delayMs)
            if (fail) throw IllegalStateException("boom")
            return (1..streamCount).map { Stream(url = "https://cdn.example/$id/$it.m3u8") }
        }
    }

    private val request = PluginRequest(
        tmdbId = 42,
        title = "Test",
        year = "2026",
        isSeries = false,
        season = 1,
        episode = 1,
        siteQuery = WebsiteRules.Query(titles = listOf("Test"))
    )

    @Test
    fun `hits emit in completion order, not list order`() = runBlocking {
        val hits = mutableListOf<PluginHit>()
        val summary = PluginEngine().run(
            plugins = listOf(
                FakePlugin("slow", delayMs = 250),
                FakePlugin("fast", delayMs = 20)
            ),
            request = request,
            concurrency = 10,
            onHit = { hits += it }
        )
        assertEquals(listOf("fast", "slow"), hits.map { it.plugin.id })
        assertEquals(2, summary.tried)
        assertEquals(2, summary.hits)
        assertEquals(2, summary.streams)
        assertFalse(summary.exitTriggered)
    }

    @Test
    fun `a throwing plugin never sinks the run`() = runBlocking {
        val hits = mutableListOf<PluginHit>()
        val summary = PluginEngine().run(
            plugins = listOf(FakePlugin("bad", fail = true), FakePlugin("good")),
            request = request,
            concurrency = 10,
            onHit = { hits += it }
        )
        assertEquals(listOf("good"), hits.map { it.plugin.id })
        assertEquals(2, summary.tried)
        assertEquals(1, summary.streams)
    }

    @Test
    fun `per-plugin timeout cuts a hung plugin`() = runBlocking {
        val hits = mutableListOf<PluginHit>()
        val summary = PluginEngine().run(
            plugins = listOf(FakePlugin("hung", delayMs = 5_000, timeoutMs = 60)),
            request = request,
            concurrency = 10,
            onHit = { hits += it }
        )
        assertEquals(1, summary.tried)
        assertEquals(0, summary.streams)
        assertTrue("elapsed was ${summary.elapsedMs}", summary.elapsedMs < 3_000)
    }

    @Test
    fun `dynamic exit stops waiting once enough streams landed`() = runBlocking {
        val hits = mutableListOf<PluginHit>()
        val summary = PluginEngine().run(
            plugins = listOf(
                FakePlugin("first", streamCount = 5),
                FakePlugin("slow-a", delayMs = 5_000),
                FakePlugin("slow-b", delayMs = 5_000)
            ),
            request = request,
            concurrency = 10,
            onHit = { hits += it },
            dynamicExit = PluginEngine.raceToStreams(5)
        )
        assertTrue(summary.exitTriggered)
        assertEquals(1, hits.size)
        assertEquals(5, summary.streams)
        assertTrue("elapsed was ${summary.elapsedMs}", summary.elapsedMs < 3_000)
    }

    @Test
    fun `empty fleet is a zero summary`() = runBlocking {
        val summary = PluginEngine().run(
            plugins = emptyList(),
            request = request,
            concurrency = 10,
            onHit = { }
        )
        assertEquals(0, summary.tried)
        assertEquals(0, summary.streams)
    }

    @Test
    fun `registry counts the fleet and exports a repo manifest`() {
        val sites = listOf(
            SavedWebsite("https://Example.COM/watch", "Example"),
            SavedWebsite("https://bingebox.st", "BingeBox \"HD\"")
        )
        assertEquals(sites.size + NativeServers.ALL.size, PluginRegistry.installedCount(sites))
        val json = PluginRegistry.manifestJson(sites)
        assertTrue(json.contains("\"site:example.com\""))
        assertTrue(json.contains("\"native:vidfast\""))
        assertTrue(json.contains("\"kind\":\"SITE_SEARCH\""))
        assertTrue(json.contains("BingeBox \\\"HD\\\""))
    }

    // §51: every result is reported with an outcome — empties included.

    @Test
    fun `onResult receives empty outcome for zero-stream plugins`() = runBlocking {
        val results = mutableListOf<PluginHit>()
        val hits = mutableListOf<PluginHit>()
        PluginEngine().run(
            plugins = listOf(FakePlugin("empty", streamCount = 0)),
            request = request,
            concurrency = 10,
            onHit = { hits += it },
            onResult = { results += it }
        )
        assertEquals(0, hits.size)
        assertEquals(1, results.size)
        assertEquals(PluginOutcome.EMPTY, results.single().result.outcome)
    }

    @Test
    fun `onResult receives timeout outcome`() = runBlocking {
        val results = mutableListOf<PluginHit>()
        PluginEngine().run(
            plugins = listOf(FakePlugin("slowpoke", delayMs = 400, timeoutMs = 60)),
            request = request,
            concurrency = 10,
            onHit = { },
            onResult = { results += it }
        )
        assertEquals(PluginOutcome.TIMEOUT, results.single().result.outcome)
    }

    @Test
    fun `onResult receives failed outcome`() = runBlocking {
        val results = mutableListOf<PluginHit>()
        PluginEngine().run(
            plugins = listOf(FakePlugin("broken", fail = true)),
            request = request,
            concurrency = 10,
            onHit = { },
            onResult = { results += it }
        )
        assertEquals(PluginOutcome.FAILED, results.single().result.outcome)
    }

    @Test
    fun `native plugin without tmdb id is not eligible`() = runBlocking {
        val provider = NativeServers.ALL.first()
        val plugin = NativeStreamPlugin(
            provider = provider,
            extract = { emptyList() },
            toStream = { p, hit -> Stream(url = hit.url, name = p.name) }
        )
        val noTmdb = request.copy(tmdbId = null)
        assertEquals(PluginOutcome.NOT_ELIGIBLE, plugin.resolve(noTmdb).outcome)
    }

    @Test
    fun `server capabilities split the three classes`() {
        val native = NativeServers.ALL.first().descriptor()
        assertEquals(ServerCapability.ID_ADDRESSED, native.capability)
        assertEquals("native:" + NativeServers.ALL.first().id, native.id)

        val site = SavedWebsite("https://Example.com/x", "Example").descriptor()
        assertEquals(ServerCapability.SITE_SEARCH, site.capability)
        assertEquals("site:example.com", site.id)

        val embed = dev.nova.tv.finder.website.ServerEntry(
            domain = "streamwish.com", family = "streamwish"
        ).descriptor()
        assertEquals(ServerCapability.EMBED_HOST_ONLY, embed.capability)
    }
}
