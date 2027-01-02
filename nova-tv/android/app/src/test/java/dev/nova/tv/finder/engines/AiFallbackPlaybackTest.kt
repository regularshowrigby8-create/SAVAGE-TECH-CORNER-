package dev.nova.tv.finder.engines

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.finder.CatalogueIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiFallbackPlaybackTest {

    @Test
    fun `homepage only backup is not offered as playback`() {
        val server = fallback(
            id = "sweetfox",
            name = "SweetFox",
            url = "https://sweetfox.tv/",
            homeUrl = "https://sweetfox.tv/"
        )

        assertNull(AiFallbackPlayback.resolve(server, movieIdentity()))
    }

    @Test
    fun `known native homepage becomes the movie embed route`() {
        val server = fallback(
            id = "vidsrc-sh",
            name = "VidSrc.sh",
            url = "https://vidsrc.sh/",
            homeUrl = "https://vidsrc.sh/"
        )

        val resolved = AiFallbackPlayback.resolve(server, movieIdentity())

        assertNotNull(resolved)
        assertEquals("https://vidsrc.sh/embed/movie/27205", resolved!!.targetUrl)
        assertTrue(resolved.stream.isNativeServerEntry)
        assertTrue(resolved.webFallback)
        assertNull(resolved.dynamicRecord)
    }

    @Test
    fun `standby native homepage becomes the exact tv episode route`() {
        val server = fallback(
            id = "vidsrc-to",
            name = "VidSrc.to",
            url = "https://vidsrc.to/",
            homeUrl = "https://vidsrc.to/"
        )

        val resolved = AiFallbackPlayback.resolve(server, seriesIdentity())

        assertNotNull(resolved)
        assertEquals("https://vidsrc.to/embed/tv/1396/2/3", resolved!!.targetUrl)
        assertTrue(resolved.stream.isNativeServerEntry)
    }

    @Test
    fun `explicit backup templates are expanded and persisted`() {
        val server = fallback(
            id = "sweetfox",
            name = "SweetFox",
            url = "https://sweetfox.tv/",
            homeUrl = "https://sweetfox.tv/",
            movieTemplate = "https://sweetfox.tv/embed/movie/{tmdb}",
            tvTemplate = "https://sweetfox.tv/embed/tv/{tmdb}/{s}/{e}"
        )

        val resolved = AiFallbackPlayback.resolve(server, seriesIdentity())

        assertNotNull(resolved)
        assertEquals("https://sweetfox.tv/embed/tv/1396/2/3", resolved!!.targetUrl)
        assertNotNull(resolved.dynamicRecord)
        assertTrue(resolved.webFallback)
    }

    @Test
    fun `title specific backup url is retained for embed fallback`() {
        val server = fallback(
            id = "backup",
            name = "Backup",
            url = "https://backup.example/embed/movie/27205",
            homeUrl = "https://backup.example/"
        )

        val resolved = AiFallbackPlayback.resolve(server, movieIdentity())

        assertNotNull(resolved)
        assertEquals("https://backup.example/embed/movie/27205", resolved!!.targetUrl)
        assertTrue(resolved.stream.isNativeServerEntry)
        assertTrue(resolved.webFallback)
    }

    @Test
    fun `bundled dynamic feed supplies sweetfox watch routes`() {
        val sweetfox = DynamicServerPoolEngine.DynamicServerRecord(
            id = "sweetfox",
            name = "SweetFox",
            homeUrl = "https://sweetfox.st",
            movieTemplate = "https://sweetfox.st/watch/movie/{tmdb}",
            tvTemplate = "https://sweetfox.st/watch/tv/{tmdb}/{s}/{e}",
            family = "sweetfox"
        ).toNativeProvider()
        val server = fallback(
            id = "sweetfox",
            name = "SweetFox",
            url = "https://sweetfox.st/",
            homeUrl = "https://sweetfox.st/"
        )

        val resolved = AiFallbackPlayback.resolve(
            server = server,
            identity = movieIdentity(),
            extraProviders = listOf(sweetfox)
        )

        assertNotNull(resolved)
        assertEquals("https://sweetfox.st/watch/movie/27205", resolved!!.targetUrl)
        assertTrue(resolved.stream.isNativeServerEntry)
        assertTrue(resolved.webFallback)
    }

    @Test
    fun `direct media stays on the native media player`() {
        val server = fallback(
            id = "cdn",
            name = "CDN",
            url = "https://cdn.example/video.m3u8",
            homeUrl = "https://cdn.example/"
        )

        val resolved = AiFallbackPlayback.resolve(server, movieIdentity())

        assertNotNull(resolved)
        assertEquals("https://cdn.example/video.m3u8", resolved!!.targetUrl)
        assertFalse(resolved.stream.isNativeServerEntry)
        assertFalse(resolved.webFallback)
        assertEquals("supabase-ai:cdn", resolved.stream.behaviorHints?.bingeGroup)
    }

    @Test
    fun `json api failure cannot fall back to a raw api page`() {
        val server = fallback(
            id = "vixsrc",
            name = "VixSrc",
            url = "https://vixsrc.to/",
            homeUrl = "https://vixsrc.to/"
        )

        val resolved = AiFallbackPlayback.resolve(server, movieIdentity())

        assertNotNull(resolved)
        assertEquals("https://vixsrc.to/api/movie/27205", resolved!!.targetUrl)
        assertFalse(resolved.webFallback)
    }

    private fun fallback(
        id: String,
        name: String,
        url: String,
        homeUrl: String,
        movieTemplate: String? = null,
        tvTemplate: String? = null
    ) = SupabaseSourcesClient.FallbackServer(
        id = id,
        name = name,
        url = url,
        homeUrl = homeUrl,
        movieTemplate = movieTemplate,
        tvTemplate = tvTemplate
    )

    private fun movieIdentity() = CatalogueIdentity.from(
        MetaPreview(id = "tmdb:27205", type = "movie", name = "Example Movie", moviedbId = 27205),
        season = 1,
        episode = 1
    )

    private fun seriesIdentity() = CatalogueIdentity.from(
        MetaPreview(id = "tmdb:1396", type = "series", name = "Example Series", moviedbId = 1396),
        season = 2,
        episode = 3
    )
}
