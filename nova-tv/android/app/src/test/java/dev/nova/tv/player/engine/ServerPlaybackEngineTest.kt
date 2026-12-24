package dev.nova.tv.player.engine

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.remote.SF_BROWSER_UA
import dev.nova.tv.finder.streamflix.extractors.ExtractorRegistry
import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Contract tests for ServerPlaybackEngine failure classification, strike
 * gating, and ExtractorRegistry host matching / miss diagnostics.
 */
class ServerPlaybackEngineTest {

    private fun testClient() = HttpClient(
        userAgent = SF_BROWSER_UA,
        maxBytes = 1024L * 1024L,
        urlGuard = { true },
        dns = Dns.SYSTEM
    )

    @Test
    fun `unmatched host surfaces host name and never strikes provider`() = runTest {
        val registry = ExtractorRegistry(testClient())
        val engine = ServerPlaybackEngine(registry)
        val url = "https://unmatched-provider.example.test/embed/99"
        val entry = Stream(url = url)

        val result = engine.resolve(entry)
        assertNull(result)

        val err = engine.lastError(url)
        assertNotNull(err)
        assertTrue("expected unmatched host in error: $err", err!!.contains("unmatched-provider.example.test"))
        assertEquals(ServerPlaybackEngine.FailureKind.NO_EXTRACTOR, engine.lastFailure(url)?.kind)
        assertFalse(engine.shouldStrike(entry))
    }

    @Test
    fun `classifyFailure distinguishes title absence from client and bot-wall errors`() {
        val engine = ServerPlaybackEngine(ExtractorRegistry(testClient()))
        val url = "https://host.example/embed/1"

        assertEquals(
            ServerPlaybackEngine.FailureKind.TIMEOUT,
            engine.classifyFailure(url, null).kind
        )
        assertEquals(
            ServerPlaybackEngine.FailureKind.BOT_WALL,
            engine.classifyFailure(url, HttpClient.HttpFailure("forbidden", 403)).kind
        )
        assertEquals(
            ServerPlaybackEngine.FailureKind.BOT_WALL,
            engine.classifyFailure(url, HttpClient.HttpFailure("too many", 429)).kind
        )
        assertEquals(
            ServerPlaybackEngine.FailureKind.BOT_WALL,
            engine.classifyFailure(url, HttpClient.HttpFailure("unavailable", 503)).kind
        )
        assertEquals(
            ServerPlaybackEngine.FailureKind.TRANSPORT,
            engine.classifyFailure(url, IOException("reset by peer")).kind
        )
        assertEquals(
            ServerPlaybackEngine.FailureKind.TITLE_ABSENT,
            engine.classifyFailure(url, HttpClient.HttpFailure("not found", 404)).kind
        )
        assertEquals(
            ServerPlaybackEngine.FailureKind.TITLE_ABSENT,
            engine.classifyFailure(url, HttpClient.HttpFailure("gone", 410)).kind
        )
    }

    @Test
    fun `extractor registry enforces dot boundary on host matching`() {
        val registry = ExtractorRegistry(testClient())
        assertTrue(registry.supports("https://voe.sx/e/abc123"))
        assertFalse("prefix collision must not match voe.sx", registry.supports("https://notvoe.sx/e/abc123"))
        assertFalse("unrelated host must not match", registry.supports("https://definitely-unknown.example.test/e/1"))
    }
}
