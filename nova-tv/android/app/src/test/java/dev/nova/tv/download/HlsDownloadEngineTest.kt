package dev.nova.tv.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsDownloadEngineTest {

    @Test
    fun detectsStandardAndSignedM3u8Urls() {
        assertTrue(HlsDownloadEngine.isHlsUrl("https://cdn.example.com/master.m3u8"))
        assertTrue(HlsDownloadEngine.isHlsUrl("https://cdn.example.com/video/index.m3u8?token=abc&exp=123"))
        assertTrue(HlsDownloadEngine.isHlsUrl("https://cdn.example.com/play.M3U8#frag"))
        assertTrue(HlsDownloadEngine.isHlsUrl("https://cdn.example.com/stream?format=m3u8"))
        assertTrue(HlsDownloadEngine.isHlsUrl("https://cdn.example.com/stream?type=hls"))
        assertTrue(HlsDownloadEngine.isHlsUrl("http://cdn.example.com/live/playlist.m3u8"))
    }

    @Test
    fun rejectsNonHlsAndNonHttpUrls() {
        assertFalse(HlsDownloadEngine.isHlsUrl("https://cdn.example.com/movie.mp4"))
        assertFalse(HlsDownloadEngine.isHlsUrl("https://cdn.example.com/episode.mkv?q=1080"))
        assertFalse(HlsDownloadEngine.isHlsUrl("data:application/vnd.apple.mpegurl;base64,I0VYVE0zVQ=="))
        assertFalse(HlsDownloadEngine.isHlsUrl("magnet:?xt=urn:btih:0123456789abcdef"))
        assertFalse(HlsDownloadEngine.isHlsUrl(""))
    }

    @Test
    fun downloadJobProgressUsesPercentForHlsAndDoneAlwaysOne() {
        val hlsJob = DownloadJob(
            id = "h1",
            title = "Test",
            subtitle = "",
            url = "https://cdn.example.com/master.m3u8",
            path = "",
            status = DownloadStatus.RUNNING,
            bytes = 500,
            totalBytes = 0,
            isHls = true,
            percent = 0.42f
        )
        assertEquals(0.42f, hlsJob.progress, 0.001f)

        val doneHls = hlsJob.copy(status = DownloadStatus.DONE, percent = 0.99f)
        assertEquals(1f, doneHls.progress, 0.001f)

        val progressive = DownloadJob(
            id = "p1",
            title = "Prog",
            subtitle = "",
            url = "https://cdn.example.com/file.mp4",
            path = "/tmp/p.mp4",
            status = DownloadStatus.RUNNING,
            bytes = 250,
            totalBytes = 1000
        )
        assertEquals(0.25f, progressive.progress, 0.001f)
    }
}
