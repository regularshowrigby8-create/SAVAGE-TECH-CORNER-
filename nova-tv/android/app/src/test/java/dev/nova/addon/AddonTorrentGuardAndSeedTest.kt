package dev.nova.addon

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AddonTorrentGuardAndSeedTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun torrentAndDebridUrls_areBlocked() {
        assertFalse(AddonTorrentGuard.isPlayableNonTorrentUrl("https://cdn.example/video", infoHash = "abcdef123456"))
        assertFalse(AddonTorrentGuard.isPlayableNonTorrentUrl("magnet:?xt=urn:btih:1234"))
        assertFalse(AddonTorrentGuard.isPlayableNonTorrentUrl("https://torrentio.strem.fun/stream/movie/tt0137523.json"))
        assertFalse(AddonTorrentGuard.isSafeManifestUrl("http://insecure.example/manifest.json"))
        assertFalse(AddonTorrentGuard.isSafeManifestUrl("https://localhost/manifest.json"))
        assertFalse(AddonTorrentGuard.isSafeManifestUrl("https://real-debrid.example/manifest.json"))
        assertTrue(AddonTorrentGuard.isPlayableNonTorrentUrl("https://cdn.example/master.m3u8"))
        assertTrue(AddonTorrentGuard.isSafeManifestUrl("https://v3-cinemeta.strem.io/manifest.json"))
    }

    @Test
    fun bundledSeedAddons_areCuratedUniqueNonTorrentHttpsManifests() {
        val candidates = listOf(
            File("src/main/assets/nova/seed-addons.json"),
            File("app/src/main/assets/nova/seed-addons.json"),
            File("nova-tv/android/app/src/main/assets/nova/seed-addons.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("seed-addons.json not found from cwd=${File(".").absolutePath}")
        val envelope = json.decodeFromString(SeedAddonsEnvelope.serializer(), file.readText())
        assertTrue(envelope.torrentFree)
        assertTrue("Expected lean curated seed list (10..30), got ${envelope.entries.size}", envelope.entries.size in 10..30)
        assertEquals(envelope.entries.size, envelope.count)
        assertEquals(envelope.entries.size, envelope.entries.map { it.id }.toSet().size)
        assertEquals(envelope.entries.size, envelope.entries.map { it.manifestUrl }.toSet().size)
        envelope.entries.forEach { a ->
            assertTrue("Unsafe manifest for ${a.name}: ${a.manifestUrl}", AddonTorrentGuard.isSafeManifestUrl(a.manifestUrl))
            assertTrue("Expected removable addon ${a.name}", a.removable)
            assertTrue("Expected torrentFree addon ${a.name}", a.torrentFree)
            assertTrue(
                "Addon metadata looks torrent/debrid-based: ${a.name} / ${a.manifestUrl}",
                AddonTorrentGuard.isNonTorrentMetadata(a.name, a.description, a.manifestUrl)
            )
        }
    }

    @Test
    fun stremioDirectoryParser_acceptsHttpsNonTorrentAndBlocksTorrents() {
        val sample = """
            [
              {
                "transportUrl": "https://good-streams.example.com/manifest.json",
                "manifest": {
                  "id": "org.example.good",
                  "name": "Good HTTP Streams",
                  "description": "Direct HTTPS movie streams",
                  "resources": ["stream"],
                  "types": ["movie", "series"]
                }
              },
              {
                "transportUrl": "https://torrentio.strem.fun/manifest.json",
                "manifest": {
                  "id": "com.stremio.torrentio",
                  "name": "Torrentio",
                  "description": "Provides torrent streams",
                  "resources": ["stream"],
                  "types": ["movie"]
                }
              },
              {
                "transportUrl": "stremio://subs.example.com/manifest.json",
                "manifest": {
                  "id": "org.example.subs",
                  "name": "Example Subs",
                  "description": "Multilingual captions",
                  "resources": ["subtitles"],
                  "types": ["movie", "series"]
                }
              }
            ]
        """.trimIndent()
        val (parsed, blocked) = StremioAddonDirectory.parseDirectoryJsonWithStats(sample, "test")
        assertEquals(2, parsed.size)
        assertEquals(1, blocked)
        assertEquals("http_streams", parsed[0].category)
        assertTrue(parsed[0].providesStreams)
        assertEquals("subtitles", parsed[1].category)
        assertFalse(parsed[1].providesStreams)
        assertTrue(parsed[1].manifestUrl.startsWith("https://"))
    }
}
