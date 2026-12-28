package dev.nova.tv.finder.website

import dev.nova.tv.data.model.CatalogDef
import dev.nova.tv.data.model.Manifest
import dev.nova.tv.data.model.NovaAddon
import dev.nova.tv.data.remote.AddonClient
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.CatalogRepository
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.engines.RecipePackEngine
import dev.nova.tv.player.exoplayer.AdBlockHlsPlaylistParserFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for 3.27.0 Swiss-Army-Knife upgrades & hardwired public
 * catalogue addons (HeaderPolicy, NativeServers metadata URLs, WebsiteRules
 * livesearch/episode patterns, ani-next CSS-lite rules, Aniyomi HLS master
 * playlist parser, and FinderRules/CatalogRepository catalog addons).
 */
class SwissArmyKnifeAndCatalogsTest {

    @Test
    fun `header policy builds exact trailing-slash referer origin and ajax headers`() {
        assertEquals("https://1movies.stream", HeaderPolicy.originOf("https://1movies.stream/livesearch?q=sopranos"))
        assertEquals("https://1movies.stream/", HeaderPolicy.originRefererOf("https://1movies.stream/watch/123"))

        val ajax = HeaderPolicy.buildBrowserHeaders(
            targetUrl = "https://1movies.stream/livesearch?q=sopranos",
            ajax = true
        )
        assertEquals("https://1movies.stream/", ajax["Referer"])
        assertEquals("https://1movies.stream", ajax["Origin"])
        assertEquals("XMLHttpRequest", ajax["X-Requested-With"])
        assertTrue(ajax["Accept"].orEmpty().contains("application/json"))

        val nav = HeaderPolicy.buildBrowserHeaders("https://123serieshd.org/movie/focker-in-law-76071/")
        assertEquals("https://123serieshd.org/", nav["Referer"])
        assertEquals("https://123serieshd.org", nav["Origin"])
        assertFalse(nav.containsKey("X-Requested-With"))
    }

    @Test
    fun `header policy sniffs media extension from MIME when URL has no suffix`() {
        assertEquals("m3u8", HeaderPolicy.sniffMediaExtFromMime("application/vnd.apple.mpegurl", "https://cdn.example/opaque"))
        assertEquals("mpd", HeaderPolicy.sniffMediaExtFromMime("application/dash+xml", "https://cdn.example/opaque"))
        assertEquals("mp4", HeaderPolicy.sniffMediaExtFromMime("video/mp4; codecs=avc1", "https://cdn.example/opaque"))
        assertEquals("m3u8", HeaderPolicy.sniffMediaExtFromMime("application/octet-stream", "https://cdn.example/master.m3u8?tok=1"))
        assertEquals("application/x-mpegURL", HeaderPolicy.canonicalMimeHint("https://cdn.example/opaque", "application/vnd.apple.mpegurl"))
    }

    @Test
    fun `native servers pass imdbId and title text via meta URLs while keeping backup URLs`() {
        val zero123 = NativeServers.ALL.first { it.id == "0123movie-space" }
        assertEquals(
            "https://0123movie.space/mv/tt34966140/1400336/",
            HeaderPolicy.resolveProviderUrl(zero123, tmdbId = 1400336L, title = "Focker in Law", imdbId = "tt34966140")
        )
        assertEquals(
            "https://0123movie.space/mv/1400336/1400336/",
            HeaderPolicy.resolveProviderUrl(zero123, tmdbId = 1400336L, title = "Focker in Law", imdbId = "")
        )
        assertEquals("https://0123movie.space/mv/1400336/1400336/", zero123.movieUrl(1400336L))

        val oneMovies = NativeServers.ALL.first { it.id == "1movies-stream" }
        assertEquals(
            "https://1movies.stream/search?keyword=The+Sopranos",
            HeaderPolicy.resolveProviderUrl(oneMovies, tmdbId = 1398L, title = "The Sopranos")
        )
        assertEquals(
            "https://1movies.stream/search?keyword=The+Sopranos&s=1&e=2",
            HeaderPolicy.resolveProviderUrl(oneMovies, tmdbId = 1398L, title = "The Sopranos", isSeries = true, season = 1, episode = 2)
        )
        assertEquals("https://1movies.stream/search?keyword=1398", oneMovies.movieUrl(1398L))

        val series123 = NativeServers.ALL.first { it.id == "123serieshd" }
        assertEquals(
            "https://123serieshd.org/search?keyword=MobLand&s=2&e=10",
            HeaderPolicy.resolveProviderUrl(series123, tmdbId = 247718L, title = "MobLand", isSeries = true, season = 2, episode = 10)
        )
    }

    @Test
    fun `website rules include livesearch ajax templates and s01-e05 episode patterns`() {
        val tpls = WebsiteRules.commonSearchTemplates("https://1movies.stream")
        assertTrue(tpls.contains("https://1movies.stream/?s={q}"))
        assertTrue(tpls.contains("https://1movies.stream/livesearch?q={q}"))
        assertTrue(tpls.contains("https://1movies.stream/ajax/search?q={q}"))
        assertTrue(tpls.contains("https://1movies.stream/api/search?q={q}"))

        val html = """
            <div>
              <a href="/series/mobland-s01-e03">Ep 3</a>
              <a href="/series/mobland-s01-e05">Ep 5</a>
            </div>
        """.trimIndent()
        assertEquals(
            "https://123serieshd.org/series/mobland-s01-e05",
            WebsiteRules.findEpisodeUrl(html, "https://123serieshd.org/series/mobland", season = 1, episode = 5)
        )

        assertEquals(
            "https://example.com/watch/show-s02-e07",
            WebsiteRules.adjustEpisodeInUrl("https://example.com/watch/show-s01-e01", season = 2, episode = 7)
        )
    }

    @Test
    fun `recipe pack engine supports ani-next css-lite fallback selectors and selectAll`() = runBlocking {
        val html = """
            <div class="servers">
              <div class="sv" data-embed="https://ntwwju5fb.org/e/abc"><span>1Movies</span></div>
              <div class="sv" data-src="/embed/fallback-2"><span>Vidmoly</span></div>
            </div>
        """.trimIndent()
        val picked = RecipePackEngine.selectCssLite(
            html,
            "div.missing @data-url | div.sv @data-embed",
            "https://1movies.stream/"
        )
        assertEquals("https://ntwwju5fb.org/e/abc", picked)

        val rows = RecipePackEngine.selectCssLiteAll(
            html,
            "div.servers div.sv",
            mapOf(
                "label" to "span ::text",
                "embed" to "@data-embed | @data-src"
            ),
            "https://1movies.stream/"
        )
        assertEquals(2, rows.size)
        val first = rows[0] as Map<*, *>
        val second = rows[1] as Map<*, *>
        assertEquals("1Movies", first["label"])
        assertEquals("https://ntwwju5fb.org/e/abc", first["embed"])
        assertEquals("Vidmoly", second["label"])
        assertEquals("https://1movies.stream/embed/fallback-2", second["embed"])

        val engine = RecipePackEngine()
        val pack = engine.parse(
            """
            {
              "version": "1",
              "recipes": [{
                "id": "css-test",
                "name": "CSS Test",
                "steps": [
                  { "op": "select", "from": "{{page}}", "selector": "a.missing @href | div.sv @data-embed", "as": "embed" },
                  { "op": "require", "value": "{{embed}}" },
                  { "op": "emit", "stream": { "title": "Found", "url": "{{embed}}", "format": "embed" } }
                ]
              }]
            }
            """.trimIndent()
        )
        val out = engine.runRecipe(pack.recipes.first(), mapOf("page" to html))
        assertEquals(1, out.size)
        assertEquals("https://ntwwju5fb.org/e/abc", out.first().url)
    }

    @Test
    fun `hls master playlist parser matches variant audio and subtitle groups and keeps signed urls byte-for-byte`() {
        val signed1080 = "https://cdn.example.net/v/1080.m3u8?sig=AbC%2B123%2F456==&exp=1999999999"
        val signed720 = "https://cdn.example.net/v/720.m3u8?sig=XyZ+999%3D&exp=1999999999"
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud-hi",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="https://cdn.example.net/a/en-hi.m3u8?tok=a%2Fb"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud-lo",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="audio/en-lo.m3u8"
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs-1",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="subs/en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2",AUDIO="aud-hi",SUBTITLES="subs-1"
            $signed1080
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,AUDIO="aud-lo"
            $signed720
        """.trimIndent()

        val info = AdBlockHlsPlaylistParserFactory.parseHlsMasterPlaylist(master, "https://cdn.example.net/v/master.m3u8")
        assertEquals(2, info.variants.size)
        assertEquals(1080, info.variants[0].height)
        assertEquals(signed1080, info.variants[0].url)
        assertEquals(1, info.variants[0].audioTracks.size)
        assertEquals("https://cdn.example.net/a/en-hi.m3u8?tok=a%2Fb", info.variants[0].audioTracks[0].url)
        assertEquals(1, info.variants[0].subtitleTracks.size)
        assertEquals("https://cdn.example.net/v/subs/en.m3u8", info.variants[0].subtitleTracks[0].url)

        assertEquals(720, info.variants[1].height)
        assertEquals(signed720, info.variants[1].url)
        assertEquals(1, info.variants[1].audioTracks.size)
        assertEquals("https://cdn.example.net/v/audio/en-lo.m3u8", info.variants[1].audioTracks[0].url)
        assertTrue(info.variants[1].subtitleTracks.isEmpty())
    }

    @Test
    fun `hardwired default catalog addons are public https non-torrent and include major catalogs`() {
        val urls = FinderRules.DEFAULT_CATALOG_ADDONS
        assertTrue(urls.size >= 6)
        assertEquals("https://v3-cinemeta.strem.io", urls.first())
        assertTrue(urls.contains("https://opensubtitles-v3.strem.io"))
        assertTrue(urls.contains("https://anime-kitsu.strem.fun"))
        assertTrue(urls.contains("https://1fe84bc728af-imdb-catalogs.baby-beamup.club"))
        assertTrue(urls.contains("https://7a82163c306e-stremio-netflix-catalog-addon.baby-beamup.club"))
        assertEquals(urls, FinderRules.DEFAULT_SOURCES)
        for (url in urls) {
            assertTrue("Expected public HTTPS URL: $url", FinderRules.publicHttpsUrl(url).isNotEmpty())
            assertFalse("Unexpected torrent keyword in default catalog addon: $url", url.contains("torrent", ignoreCase = true))
        }
    }

    @Test
    fun `catalog repository extraCatalogShelves skips cinemeta and avoids id collisions`() = runBlocking {
        val repo = CatalogRepository(AddonClient(HttpClient()))
        val field = CatalogRepository::class.java.getDeclaredField("_addons").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val state = field.get(repo) as kotlinx.coroutines.flow.MutableStateFlow<List<NovaAddon>>
        state.value = listOf(
            NovaAddon(
                baseUrl = "https://v3-cinemeta.strem.io",
                manifest = Manifest(
                    id = "com.linvo.cinemeta",
                    name = "Cinemeta",
                    catalogs = listOf(CatalogDef(type = "movie", id = "top", name = "Popular"))
                ),
                isBuiltIn = true
            ),
            NovaAddon(
                baseUrl = "https://anime-kitsu.strem.fun",
                manifest = Manifest(
                    id = "community.anime.kitsu",
                    name = "Anime Kitsu",
                    catalogs = listOf(
                        CatalogDef(type = "anime", id = "kitsu-anime-trending", name = "Trending"),
                        CatalogDef(type = "series", id = "top", name = "Popular Anime")
                    )
                ),
                isBuiltIn = true
            ),
            NovaAddon(
                baseUrl = "https://7a82163c306e-stremio-netflix-catalog-addon.baby-beamup.club",
                manifest = Manifest(
                    id = "pw.ers.netflix-catalog",
                    name = "Streaming Catalogs",
                    catalogs = listOf(CatalogDef(type = "movie", id = "nfx", name = "Netflix"))
                ),
                isBuiltIn = true
            )
        )
        val shelves = repo.extraCatalogShelves()
        assertEquals(3, shelves.size)
        assertTrue(shelves.none { it.addonBaseUrl.contains("cinemeta") })
        assertTrue(shelves.any { it.title.contains("Kitsu") && it.catalogId == "kitsu-anime-trending" })
        assertTrue(shelves.any { it.title.contains("Streaming Catalogs") && it.catalogId == "nfx" })
        assertEquals(shelves.size, shelves.map { it.key }.toSet().size)
    }
}
