package dev.nova.tv.data.repo

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One captured crash: when, on which thread, what blew up, the full trace. */
data class CrashReport(
    val atMs: Long,
    val thread: String,
    val summary: String,
    val stackTrace: String
)

/**
 * Persistent crash capture. NovaApplication installs this first thing in
 * onCreate; every uncaught exception is written to filesDir/crashes
 * (newest 5 kept) BEFORE the previous handler runs, so the trace
 * survives the restart and can be read back in Sources -> Diagnostics
 * (and quoted by the assistant's diagnostics answer). Formatting and
 * parsing are pure and unit-tested; only record/reports touch disk.
 */
object CrashLog {

    private const val DIR_NAME = "crashes"
    private const val MAX_REPORTS = 5
    private const val FILE_PREFIX = "crash_"

    @Volatile
    private var dir: File? = null

    /** Optional last-actions dump appended to every crash (set by the app). */
    @Volatile
    var contextSupplier: (() -> String)? = null

    fun install(filesDir: File) {
        val crashDir = File(filesDir, DIR_NAME).apply { runCatching { mkdirs() } }
        dir = crashDir
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { record(thread.name, error) }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    fun record(threadName: String, error: Throwable) {
        val target = dir ?: return
        val report = CrashReport(
            atMs = System.currentTimeMillis(),
            thread = threadName,
            summary = summaryOf(error),
            stackTrace = traceOf(error)
        )
        val text = buildString {
            append(formatReport(report))
            val extra = runCatching { contextSupplier?.invoke() }.getOrNull()
            if (!extra.isNullOrBlank()) {
                append("\n--- last actions ---\n")
                append(extra)
                append("\n")
            }
        }
        runCatching {
            File(target, "$FILE_PREFIX${report.atMs}.txt").writeText(text)
            prune(target)
        }
    }

    /** Newest first. Empty when nothing has crashed (or no disk yet). */
    fun reports(): List<CrashReport> {
        val target = dir ?: return emptyList()
        return runCatching {
            target.listFiles()
                ?.filter { it.isFile && it.name.startsWith(FILE_PREFIX) }
                ?.sortedByDescending { it.name }
                ?.take(MAX_REPORTS)
                ?.mapNotNull { f -> runCatching { parseReport(f.readText()) }.getOrNull() }
                ?: emptyList()
        }.getOrDefault(emptyList())
    }

    private fun prune(target: File) {
        val files = target.listFiles()
            ?.filter { it.isFile && it.name.startsWith(FILE_PREFIX) }
            ?.sortedByDescending { it.name }
            ?: return
        files.drop(MAX_REPORTS).forEach { runCatching { it.delete() } }
    }

    // -- pure formatting (unit-tested) ----------------------------------------

    fun summaryOf(error: Throwable): String {
        val message = error.message
            ?.replace('\n', ' ')
            ?.replace('\r', ' ')
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        return if (message != null) "${error.javaClass.name}: $message" else error.javaClass.name
    }

    fun traceOf(error: Throwable): String {
        val sw = StringWriter()
        error.printStackTrace(PrintWriter(sw))
        return sw.toString().trimEnd()
    }

    fun formatReport(report: CrashReport): String =
        "time=${report.atMs}\nthread=${report.thread}\nsummary=${report.summary}\nstack:\n${report.stackTrace}\n"

    fun parseReport(text: String): CrashReport? {
        val lines = text.lineSequence().toList()
        if (lines.size < 4) return null
        val time = lines.getOrNull(0)?.removePrefix("time=")?.toLongOrNull() ?: return null
        val thread = lines.getOrNull(1)?.removePrefix("thread=") ?: return null
        val summary = lines.getOrNull(2)?.removePrefix("summary=") ?: return null
        if (lines.getOrNull(3) != "stack:") return null
        val stack = lines.drop(4).joinToString("\n").trimEnd()
        return CrashReport(time, thread, summary, stack)
    }

    /** Everything, ready to paste into a bug report. */
    fun fullText(reports: List<CrashReport>): String =
        reports.joinToString("\n\n---\n\n") { formatReport(it).trimEnd() }

    fun timeLabel(atMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(atMs))
}
