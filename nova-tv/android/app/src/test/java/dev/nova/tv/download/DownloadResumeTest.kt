package dev.nova.tv.download

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files

/** A download that stops must continue from where it stopped, not from zero. */
class DownloadResumeTest {

    @Test
    fun `a slice resumes after the bytes already written`() {
        assertEquals(1000L, DownloadManager.resumeOffset(1000L, 1999L, 0L))
        assertEquals(1250L, DownloadManager.resumeOffset(1000L, 1999L, 250L))
    }

    @Test
    fun `a completed slice restarts past its end`() {
        assertEquals(2000L, DownloadManager.resumeOffset(1000L, 1999L, 1_000L))
    }

    @Test
    fun `offsets outside the slice are clamped`() {
        assertEquals(1000L, DownloadManager.resumeOffset(1000L, 1999L, -5L))
        assertEquals(2000L, DownloadManager.resumeOffset(1000L, 1999L, 99_999L))
    }

    @Test
    fun `storage preflight includes a reserve and known remaining size`() {
        val reserve = 64L * 1024 * 1024
        assertTrue(DownloadManager.hasStorageHeadroom(reserve, 0L))
        assertTrue(DownloadManager.hasStorageHeadroom(reserve + 1_000L, 1_000L))
        assertEquals(false, DownloadManager.hasStorageHeadroom(reserve + 999L, 1_000L))
        assertEquals(false, DownloadManager.hasStorageHeadroom(reserve - 1L, 0L))
        assertEquals(false, DownloadManager.hasStorageHeadroom(Long.MAX_VALUE, Long.MAX_VALUE))
    }

    @Test
    fun `content range parser rejects inconsistent and unknown totals`() {
        assertEquals(DownloadManager.ByteRange(0L, 0L, 12345L), DownloadManager.parseContentRange("bytes 0-0/12345"))
        assertEquals(DownloadManager.ByteRange(100L, 199L, 1000L), DownloadManager.parseContentRange("Bytes 100-199/1000"))
        assertEquals(null, DownloadManager.parseContentRange("bytes 0-0/*"))
        assertEquals(null, DownloadManager.parseContentRange("bytes 5-4/10"))
        assertEquals(null, DownloadManager.parseContentRange("bytes 0-10/10"))
        assertEquals(null, DownloadManager.parseContentRange("bytes 100-199/1000, 0-99/1000"))
    }

    @Test
    fun `positional writes preserve both disjoint slice offsets`() {
        val path = Files.createTempFile("nova-range-write", ".bin")
        try {
            RandomAccessFile(path.toFile(), "rw").use { file ->
                DownloadManager.writeFullyAt(file.channel, ByteBuffer.wrap(byteArrayOf(4, 5, 6)), 4L)
                DownloadManager.writeFullyAt(file.channel, ByteBuffer.wrap(byteArrayOf(1, 2)), 0L)
                file.seek(0L)
                val actual = ByteArray(7)
                file.readFully(actual)
                assertArrayEquals(byteArrayOf(1, 2, 0, 0, 4, 5, 6), actual)
            }
        } finally {
            Files.deleteIfExists(path)
        }
    }

    @Test
    fun `retry backoff grows and is capped`() {
        assertEquals(1_000L, DownloadManager.retryDelayMs(1))
        assertEquals(2_000L, DownloadManager.retryDelayMs(2))
        assertEquals(8_000L, DownloadManager.retryDelayMs(4))
        assertEquals(30_000L, DownloadManager.retryDelayMs(9))
        assertTrue(DownloadManager.MAX_ATTEMPTS > 1)
    }

    @Test
    fun `jobs and their slice offsets survive a round trip to disk`() {
        val json = Json { ignoreUnknownKeys = true }
        val job = DownloadJob(
            id = "abcd1234",
            title = "Some Film",
            subtitle = "1080p",
            url = "https://example.com/film.mp4",
            headers = mapOf("Referer" to "https://example.com"),
            path = "/tmp/film.mp4.part",
            totalBytes = 10_000L,
            bytes = 4_500L,
            connections = 4,
            status = DownloadStatus.PAUSED,
            slices = listOf(1_500L, 1_000L, 2_000L, 0L)
        )
        val text = json.encodeToString(ListSerializer(DownloadJob.serializer()), listOf(job))
        val back = json.decodeFromString(ListSerializer(DownloadJob.serializer()), text).single()
        assertEquals(job, back)
    }
}
