package dev.nova.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.OkHttpClient
import java.util.Base64

class HlsVariantProbeTest {

    @Test
    fun parsesMultiQualityMasterAndResolvesUrls() {
        val manifest = """
            #EXTM3U
            #EXT-X-VERSION:4
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,AVERAGE-BANDWIDTH=1200000,RESOLUTION=854x480,CODECS="avc1.4d401f,mp4a.40.2"
            480p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1280x720,FRAME-RATE=30.000
            /hls/720p/stream.m3u8?token=abc
            #EXT-X-STREAM-INF:BANDWIDTH=9200000,AVERAGE-BANDWIDTH=8000000,RESOLUTION=1920x1080,FRAME-RATE=60.000
            //cdn.example.org/movie/1080p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=20000000,RESOLUTION=3840x2160
            https://other.cdn.org/uhd/master.m3u8
        """.trimIndent()

        assertTrue(HlsManifestParser.isMasterPlaylist(manifest))
        val variants = HlsManifestParser.parseVariants(
            manifest,
            "https://video.example.com/titles/123/master.m3u8?sig=1"
        )
        assertEquals(4, variants.size)
        // Sorted highest-to-lowest resolution.
        assertEquals("4K", variants[0].resolutionLabel())
        assertEquals("https://other.cdn.org/uhd/master.m3u8", variants[0].url)

        assertEquals("1080p", variants[1].resolutionLabel())
        assertEquals("https://cdn.example.org/movie/1080p.m3u8", variants[1].url)
        assertEquals("1080p 60fps · 8.0 Mbps", variants[1].displayLabel())

        assertEquals("720p", variants[2].resolutionLabel())
        assertEquals("https://video.example.com/hls/720p/stream.m3u8?token=abc", variants[2].url)

        assertEquals("480p", variants[3].resolutionLabel())
        assertEquals("https://video.example.com/titles/123/480p/index.m3u8", variants[3].url)
        assertEquals("480p · 1.2 Mbps", variants[3].displayLabel())
    }

    @Test
    fun parsesBandwidthOnlyVariantsWhenResolutionMissing() {
        val manifest = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000
            low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5200000
            high.m3u8
        """.trimIndent()

        val variants = HlsManifestParser.parseVariants(manifest, "https://cdn.test/master.m3u8")
        assertEquals(2, variants.size)
        assertEquals("Stream · 5.2 Mbps", variants[0].displayLabel())
        assertEquals("Stream · 800 kbps", variants[1].displayLabel())
    }

    @Test
    fun deduplicatesIdenticalVariants() {
        val manifest = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080
            a.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080
            b.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
            c.m3u8
        """.trimIndent()

        val variants = HlsManifestParser.parseVariants(manifest, "https://cdn.test/master.m3u8")
        assertEquals(2, variants.size)
        assertEquals(1080, variants[0].height)
        assertEquals(720, variants[1].height)
    }

    @Test
    fun ignoresMediaPlaylistAndHtmlErrorPage() {
        val mediaPlaylist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.000,
            seg_000.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        assertFalse(HlsManifestParser.isMasterPlaylist(mediaPlaylist))
        assertTrue(HlsManifestParser.parseVariants(mediaPlaylist, "https://cdn.test/720p.m3u8").isEmpty())

        val htmlPage = "<!DOCTYPE html><html><body>403 Forbidden</body></html>"
        assertFalse(HlsManifestParser.isMasterPlaylist(htmlPage))
        assertTrue(HlsManifestParser.parseVariants(htmlPage, "https://cdn.test/master.m3u8").isEmpty())
    }

    @Test
    fun decodesBase64InlineHlsMasterPlaylist() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720
            https://cdn.test/720.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080
            https://cdn.test/1080.m3u8
        """.trimIndent()
        val encoded = Base64.getEncoder().encodeToString(master.toByteArray(Charsets.UTF_8))
        val dataUri = "data:application/vnd.apple.mpegurl;base64,$encoded"

        val decoded = HlsManifestParser.decodeInlineHlsText(dataUri)
        assertNotNull(decoded)
        val variants = HlsManifestParser.parseVariants(decoded!!, dataUri)
        assertEquals(2, variants.size)
        assertEquals(1080, variants[0].height)
        assertEquals(720, variants[1].height)

        assertNull(HlsManifestParser.decodeInlineHlsText("data:text/html,<h1>nope</h1>"))
    }

    @Test
    fun mediaPlaylistMasterCandidatesStaySameOrigin() {
        val original = "https://cdn.test/hls/123/720/index.m3u8?sig=1"
        val candidates = hlsMasterCandidates(original)
        assertTrue(candidates.contains("https://cdn.test/hls/123/master.m3u8?sig=1"))
        assertTrue(candidates.contains("https://cdn.test/hls/123/720/master.m3u8?sig=1"))
        assertFalse(candidates.contains(original))
        assertTrue(candidates.all { it.startsWith("https://cdn.test/") })

        val root = hlsMasterCandidates("https://cdn.test/index.m3u8")
        assertTrue(root.contains("https://cdn.test/master.m3u8"))
        assertFalse(root.any { it.contains("//master") })
    }

    @Test
    fun dashParserReadsQuotedAttributesAndRepresentationUrls() {
        val mpd = """
            <MPD><Period><AdaptationSet contentType="video" width='1920' height='1080'>
              <Representation id='hd' bandwidth='8000000'><BaseURL>hd/index.mpd</BaseURL></Representation>
              <Representation id='uhd' width="3840" height="2160" bandwidth="20000000"><BaseURL>https://cdn.test/uhd/index.mpd</BaseURL></Representation>
            </AdaptationSet></Period></MPD>
        """.trimIndent()
        val variants = StreamProbe(OkHttpClient()).parseDashVariants(mpd, "https://cdn.test/hls/master.mpd")
        assertEquals(2, variants.size)
        assertEquals(2160, variants[0].height)
        assertEquals("https://cdn.test/uhd/index.mpd", variants[0].url)
        assertEquals(1080, variants[1].height)
        assertEquals("https://cdn.test/hls/hd/index.mpd", variants[1].url)
    }
}
