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
    fun torrentAndDebridUrls_areBlocked_andProseDoesNotFalsePositive() {
        assertFalse(AddonTorrentGuard.isPlayableNonTorrentUrl("https://cdn.example/video", infoHash = "abcdef123456"))
        assertFalse(AddonTorrentGuard.isPlayableNonTorrentUrl("magnet:?xt=urn:btih:1234"))
        assertFalse(AddonTorrentGuard.isPlayableNonTorrentUrl("https://torrentio.strem.fun/stream/movie/tt0137523.json"))
        assertFalse(AddonTorrentGuard.isSafeManifestUrl("http://insecure.example/manifest.json"))
        assertFalse(AddonTorrentGuard.isSafeManifestUrl("https://localhost/manifest.json"))
        assertFalse(AddonTorrentGuard.isSafeManifestUrl("https://real-debrid.example/manifest.json"))
        assertTrue(AddonTorrentGuard.isPlayableNonTorrentUrl("https://cdn.example/master.m3u8"))
        assertTrue(AddonTorrentGuard.isSafeManifestUrl("https://v3-cinemeta.strem.io/manifest.json"))
        // Description prose mentioning "no torrents" / "torrent-free" must NOT drop a clean addon
        assertTrue(
            AddonTorrentGuard.isNonTorrentMetadata(
                name = "DirectFlix",
                description = "Fast HTTPS streams, completely torrent-free with no torrents!",
                url = "https://directflix.example.com/manifest.json"
            )
        )
        assertFalse(
            AddonTorrentGuard.isNonTorrentMetadata(
                name = "Torrentio",
                description = "Movies",
                url = "https://example.com/manifest.json"
            )
        )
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
    fun stremioDirectoryParser_keepsOnlyWatchableStreamAddonsAndExpandsInstances() {
        val sample = """
            {
              "addons": [
                {
                  "transportUrl": "https://good-streams.example.com/manifest.json",
                  "manifest": {
                    "id": "org.example.good",
                    "name": "Good HTTP Streams",
                    "description": "Direct HTTPS movie streams (no torrents)",
                    "resources": ["stream"],
                    "types": ["movie", "series"]
                  },
                  "instances": [
                    { "manifestUrl": "https://mirror1.example.com/manifest.json" }
                  ]
                },
                {
                  "transportUrl": "https://torrentio.strem.fun/manifest.json",
                  "manifest": {
                    "id": "com.stremio.torrentio",
                    "name": "Torrentio",
                    "description": "Torrent streams",
                    "resources": ["stream"],
                    "types": ["movie"]
                  }
                },
                {
                  "transportUrl": "https://catalog-only.example.com/manifest.json",
                  "manifest": {
                    "id": "org.example.catalog",
                    "name": "IMDb Ratings Catalog",
                    "description": "Ratings and metadata only",
                    "resources": ["catalog", "meta"],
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
            }
        """.trimIndent()
        val (parsed, blocked) = StremioAddonDirectory.parseDirectoryJsonWithStats(sample, "test")
        assertEquals(2, parsed.size) // primary + hosted mirror1 instance
        assertEquals(3, blocked)     // torrentio + catalog-only + subs-only
        assertTrue(parsed.all { it.providesStreams })
        assertTrue(parsed.any { it.manifestUrl == "https://good-streams.example.com/manifest.json" })
        assertTrue(parsed.any { it.manifestUrl == "https://mirror1.example.com/manifest.json" })
    }

    @Test
    fun extractManifestUrls_readsHttpsAndStremioLinksFromGithubReadme() {
        val readme = """
            Install directly: [Click here](stremio://my-addon.example.org/manifest.json)
            Or copy: https://backup-addon.example.org/manifest.json.
            Skip local: http://127.0.0.1:7000/manifest.json
        """.trimIndent()
        val found = StremioAddonDirectory.extractManifestUrls(readme)
        assertEquals(
            listOf(
                "https://my-addon.example.org/manifest.json",
                "https://backup-addon.example.org/manifest.json"
            ),
            found
        )
    }

    @Test
    fun groupByAddonSource_collapsesDuplicateQualityRowsIntoOneCard() {
        val streams = listOf(
            AddonStream("latam", "Addon Latam", "Opción 1", "https://a.example/1.m3u8", qualityHint = "1080P"),
            AddonStream("abyssus", "Abyssus", "Hindi, EN", "https://b.example/1.m3u8", qualityHint = "1080P"),
            AddonStream("latam", "Addon Latam", "Opción 2", "https://a.example/2.m3u8", qualityHint = "720P"),
            AddonStream("latam", "Addon Latam", "Opción 3", "https://a.example/3.m3u8", qualityHint = "480P")
        )
        val groups = streams.groupByAddonSource()
        assertEquals(2, groups.size)
        val latam = groups.first { it.addonId == "latam" }
        assertEquals("1080P", latam.bestQuality)
        assertEquals(3, latam.streams.size)
        assertEquals(0, latam.bestStreamIndex)
        assertTrue(latam.qualitySummary.contains("3 options"))
        assertTrue(latam.qualitySummary.contains("1080P"))
    }

    @Test
    fun fakeNoticeStreams_areBlocked() {
        assertTrue(AddonTorrentGuard.isFakeNoticeStream("PenguPlay", "You must sign in"))
        assertTrue(AddonTorrentGuard.isFakeNoticeStream("Foo", "Login required to stream"))
        assertTrue(AddonTorrentGuard.isFakeNoticeStream("Bar", "API key required"))
        assertFalse(AddonTorrentGuard.isFakeNoticeStream("HDHub", "1080p Direct HLS"))
    }
}
