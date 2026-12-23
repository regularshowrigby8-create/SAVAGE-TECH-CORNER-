package dev.nova.tv.data.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Crash report format/parse round-trip (the on-disk layout Diagnostics reads). */
class CrashLogTest {

    private val sample = CrashReport(
        atMs = 1_700_000_000_000L,
        thread = "main",
        summary = "java.lang.IllegalStateException: boom",
        stackTrace = "java.lang.IllegalStateException: boom\n\tat dev.nova.tv.Foo.bar(Foo.kt:42)"
    )

    @Test
    fun `format then parse round-trips`() {
        assertEquals(sample, CrashLog.parseReport(CrashLog.formatReport(sample)))
    }

    @Test
    fun `fullText joins reports with separators`() {
        val older = sample.copy(atMs = sample.atMs - 60_000)
        val text = CrashLog.fullText(listOf(sample, older))
        assertTrue(text.contains("time=${sample.atMs}"))
        assertTrue(text.contains("---"))
        assertTrue(text.contains("time=${older.atMs}"))
    }

    @Test
    fun `summary names null-message exceptions by class`() {
        val summary = CrashLog.summaryOf(IllegalStateException())
        assertTrue(summary.startsWith("java.lang.IllegalStateException"))
    }

    @Test
    fun `summary strips newlines so the header stays one line`() {
        val summary = CrashLog.summaryOf(RuntimeException("line1\nline2"))
        assertTrue(!summary.contains("\n"))
        assertTrue(summary.contains("line1 line2"))
    }

    @Test
    fun `parse rejects garbage`() {
        assertNull(CrashLog.parseReport("not a crash"))
        assertNull(CrashLog.parseReport("time=abc\nthread=main\nsummary=x\nstack:\ny"))
        assertNull(CrashLog.parseReport("time=1\nthread=main\nsummary=x\nnope:\ny"))
    }

    @Test
    fun `timeLabel renders a readable stamp`() {
        val label = CrashLog.timeLabel(1_700_000_000_000L)
        assertTrue(label.contains("2023"))
        assertEquals(19, label.length)
    }
}
