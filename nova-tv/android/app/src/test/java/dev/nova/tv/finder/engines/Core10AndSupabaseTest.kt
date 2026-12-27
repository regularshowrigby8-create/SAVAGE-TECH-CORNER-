package dev.nova.tv.finder.engines

import dev.nova.tv.player.SegmentUnwrap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Core10AndSupabaseTest {

    @Test
    fun core10Defaults_containsExactlyTenDistinctServersAcrossCategories() {
        val core = SupabaseSourcesClient.core10Defaults()
        assertEquals(10, core.size)
        assertEquals(10, core.map { it.id }.toSet().size)
        val categories = core.map { it.category }.toSet()
        assertTrue(categories.contains("meta"))
        assertTrue(categories.contains("movies_tv"))
        assertTrue(categories.contains("anime"))
        assertTrue(categories.contains("telenovela_niche"))
        assertTrue(categories.contains("classic"))
    }

    @Test
    fun coreServerConfig_expandsMovieTvAnimeAndSearchTemplates() {
        val core = SupabaseSourcesClient.core10Defaults().associateBy { it.id }

        val vidrockMovie = core.getValue("vidrock").urlFor("movie", tmdbId = 27205)
        assertEquals("https://vidrock.net/api/movie/27205", vidrockMovie)

        val vidnestTv = core.getValue("vidnest").urlFor("series", tmdbId = 1396, season = 1, episode = 2)
        assertEquals("https://new.vidnest.fun/tv/1396/1/2", vidnestTv)

        val megaplayDub = core.getValue("megaplay").urlFor("anime", anilistId = 16498, episode = 1, audio = "dub")
        assertEquals("https://megaplay.buzz/stream/ani/16498/1/dub", megaplayDub)

        val wlextSearch = core.getValue("wlext").urlFor("telenovela", query = "La Reina del Sur")
        assertTrue(wlextSearch!!.contains("La+Reina+del+Sur"))

        val archiveSearch = core.getValue("internet-archive").urlFor("classic", query = "Dragnet")
        assertTrue(archiveSearch!!.startsWith("https://archive.org/advancedsearch.php"))
    }

    @Test
    fun supabaseClient_parsesConfigAndZeroSourceFallbackPayload() {
        val client = SupabaseSourcesClient()
        val cfgRaw = """
            {"ok":true,"version":2,"reserveCount":126,"core":[
              {"id":"vidrock","name":"VidRock","slot":1,"category":"meta","mirrors":["https://vidrock.net"],"movie_template":"{mirror}/api/movie/{tmdb}","tv_template":"{mirror}/api/tv/{tmdb}/{s}/{e}","health_score":0.99}
            ]}
        """.trimIndent()
        val cfg = client.parseConfig(cfgRaw)
        assertNotNull(cfg)
        assertTrue(cfg!!.ok)
        assertEquals(126, cfg.reserveCount)
        assertEquals("vidrock", cfg.core.first().id)

        val fbRaw = """
            {"ok":true,"fromCache":false,"probedCount":20,"durationMs":4200,"suggestion":"Tap to play now.","found":[
              {"id":"vidsrc-su","name":"VidSrc.su","category":"movies_tv","url":"https://vidsrc.su/embed/movie/27205","homeUrl":"https://vidsrc.su","latencyMs":310,"reason":"live_player_page","autoInstall":true}
            ]}
        """.trimIndent()
        val fb = client.parseFallbackResponse(fbRaw)
        assertNotNull(fb)
        assertEquals(1, fb!!.found.size)
        val rec = fb.found.first().toDynamicRecord()
        assertEquals("vidsrc-su", rec.id)
        assertEquals(DynamicServerPoolEngine.State.ACTIVE.name, rec.state)
    }

    @Test
    fun segmentUnwrap_stripsMegaPlay252BytePngPrefix() {
        val buf = ByteArray(264) { 0x11 }
        // PNG magic header
        buf[0] = 0x89.toByte(); buf[1] = 0x50; buf[2] = 0x4E; buf[3] = 0x47
        buf[4] = 0x0D; buf[5] = 0x0A; buf[6] = 0x1A; buf[7] = 0x0A
        // MPEG-TS sync byte at offset 252
        buf[252] = 0x47
        val unwrapped = SegmentUnwrap.unwrap(buf)
        assertEquals(12, unwrapped.size)
        assertEquals(0x47.toByte(), unwrapped[0])
    }

    @Test
    fun dynamicPool_installActiveMakesSupabaseBackupImmediatelyActive() {
        val pool = DynamicServerPoolEngine()
        val rec = SupabaseSourcesClient.FallbackServer(
            id = "wco", name = "WCO", category = "classic",
            url = "https://www.wco.tv/search", homeUrl = "https://www.wco.tv",
            latencyMs = 400, reason = "live_player_page"
        ).toDynamicRecord()
        pool.installActive(rec)
        assertEquals(DynamicServerPoolEngine.State.ACTIVE, pool.allRecords().first { it.id == "wco" }.parsedState())
    }
}
