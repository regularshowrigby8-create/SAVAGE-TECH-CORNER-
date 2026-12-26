package dev.nova.tv.finder.website

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SniffMediaFilterTest {

    @Test
    fun `blocks exact pstream webcam ad mp4 from trace`() {
        val adUrl = "https://gallery.vcmdiawe.com/lpp/3/12345/7066f779-abcd-ef01-2345-67890abcdef0.20.mp4"
        assertTrue(SniffMediaFilter.isBlockedAdOrTracker(adUrl))
        assertFalse(SniffMediaFilter.isCandidateStream(adUrl))
    }

    @Test
    fun `rejects raw mp4 even on unknown host`() {
        assertFalse(SniffMediaFilter.isCandidateStream("https://random-cdn.example/video/clip.mp4"))
        assertFalse(SniffMediaFilter.isCandidateStream("https://random-cdn.example/video/clip.mp4?token=abc"))
    }

    @Test
    fun `accepts legitimate hls dash and api playlist urls`() {
        assertTrue(SniffMediaFilter.isCandidateStream("https://cdn.example.net/stream/master.m3u8?token=xyz"))
        assertTrue(SniffMediaFilter.isCandidateStream("https://cdn.example.net/low/480p/index.mpd"))
        assertTrue(SniffMediaFilter.isCandidateStream("https://proxy.example.net/m3u8-proxy?url=https%3A%2F%2Ffoo.bar%2Findex.m3u8"))
        assertTrue(SniffMediaFilter.isCandidateStream("https://vidsrc.ru/file2/abc123"))
        assertTrue(SniffMediaFilter.isCandidateStream("https://player.example.net/hls/12345/playlist"))
    }

    @Test
    fun `rejects static assets noise and ad playlists`() {
        assertFalse(SniffMediaFilter.isCandidateStream("https://cdn.example.net/player.js"))
        assertFalse(SniffMediaFilter.isCandidateStream("https://cdn.example.net/thumb/master.m3u8"))
        assertFalse(SniffMediaFilter.isCandidateStream("https://cdn.example.net/segment-001.ts"))
        assertFalse(SniffMediaFilter.isCandidateStream("https://cdn.example.net/preroll/master.m3u8"))
        assertFalse(SniffMediaFilter.isCandidateStream("https://srv.exoclick.com/hls/master.m3u8"))
        assertFalse(SniffMediaFilter.isCandidateStream("https://cdn.example.net/live/preview/index.m3u8"))
    }

    @Test
    fun `blocks off-site navigation redirects and ad networks`() {
        assertTrue(SniffMediaFilter.isAllowedNavigation("https://iframe.pstream.org/embed/tmdb-tv-213375/1/1", "https://pstream.org/player"))
        assertFalse(SniffMediaFilter.isAllowedNavigation("https://iframe.pstream.org/embed/tmdb-tv-213375/1/1", "https://gallery.vcmdiawe.com/lpp/3/ad"))
        assertFalse(SniffMediaFilter.isAllowedNavigation("https://iframe.pstream.org/embed/tmdb-tv-213375/1/1", "https://evil-popunder.example/offer"))
    }
}
