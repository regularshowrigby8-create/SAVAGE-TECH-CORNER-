package dev.nova.tv.player.exoplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockHlsPlaylistParserFactoryTest {

    @Test
    fun masterPlaylist_isLeftUntouched() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080
            https://cdn.example/1080p.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
            https://cdn.example/720p.m3u8
        """.trimIndent()
        val (cleaned, removed) = AdBlockHlsPlaylistParserFactory.filterHlsAdBlocks(master)
        assertEquals(0, removed)
        assertEquals(master, cleaned)
    }

    @Test
    fun blacklistedDiscontinuityBlock_isRemovedAndEndlistPreserved() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            https://cdn.example/main/seg1.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:5.0,
            https://ads.doubleclick.net/preroll/ad1.ts
            #EXTINF:5.0,
            https://ads.doubleclick.net/preroll/ad2.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:6.0,
            https://cdn.example/main/seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val (cleaned, removed) = AdBlockHlsPlaylistParserFactory.filterHlsAdBlocks(playlist)
        assertEquals(2, removed)
        assertFalse(cleaned.contains("doubleclick.net"))
        assertTrue(cleaned.contains("seg1.ts"))
        assertTrue(cleaned.contains("seg2.ts"))
        assertTrue(cleaned.trimEnd().endsWith("#EXT-X-ENDLIST"))
    }

    @Test
    fun shortDivergingHostAdSplice_isRemoved() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            https://cdn.main.example/v/1.ts
            #EXTINF:6.0,
            https://cdn.main.example/v/2.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:10.0,
            https://splice.other.example/promo.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:6.0,
            https://cdn.main.example/v/3.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val (cleaned, removed) = AdBlockHlsPlaylistParserFactory.filterHlsAdBlocks(playlist)
        assertEquals(1, removed)
        assertFalse(cleaned.contains("splice.other.example"))
        assertTrue(cleaned.contains("cdn.main.example/v/3.ts"))
    }

    @Test
    fun cleanPlaylist_reportsZeroRemoved() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            https://cdn.example/seg1.ts
            #EXTINF:6.0,
            https://cdn.example/seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val (_, removed) = AdBlockHlsPlaylistParserFactory.filterHlsAdBlocks(playlist)
        assertEquals(0, removed)
    }
}
