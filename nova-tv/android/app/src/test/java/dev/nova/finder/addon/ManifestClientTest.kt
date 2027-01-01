package dev.nova.finder.addon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestClientTest {
    private fun manifest(types: List<String>, resourceTypes: List<String> = types) = Manifest(
        id = "test",
        name = "Test",
        version = "1",
        resources = listOf(Resource("stream", resourceTypes, emptyList())),
        types = types,
        idPrefixes = emptyList(),
        catalogs = emptyList(),
        configurable = false
    )

    @Test
    fun `series only manifest never probes a movie sample`() {
        val samples = ManifestClient().sampleIds(manifest(listOf("series")))
        assertTrue(samples.isNotEmpty())
        assertTrue(samples.all { it.first == "series" })
    }

    @Test
    fun `mixed manifest tries both stream types`() {
        val samples = ManifestClient().sampleIds(manifest(listOf("movie", "series")))
        assertEquals(setOf("movie", "series"), samples.map { it.first }.toSet())
    }

    @Test
    fun `torrent-only sample does not stop the remaining media-type probes`() {
        val torrent = ManifestClient.Stream(
            source = ManifestClient.Source.TORRENT,
            infoHash = "0123456789abcdef0123456789abcdef01234567"
        )
        assertFalse(hasPlayableSample(listOf(torrent)))
        assertTrue(hasPlayableSample(listOf(torrent, ManifestClient.Stream(
            source = ManifestClient.Source.URL,
            url = "https://cdn.example/video.m3u8"
        ))))
    }
}
