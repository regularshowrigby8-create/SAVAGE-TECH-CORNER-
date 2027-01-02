package dev.nova.tv.data.repo

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-fidelity diagnostic trace (§58 follow-up): every hop of a title
 * click — ViewModel request, resolve legs, registry dispatch, extractor
 * outcomes, probe/light-check verdicts, check-on-click and player
 * failover — timestamped into one ordered stream.
 *
 * Two sinks, both written under one lock: an in-memory ring (read back
 * via [lines], shown in Sources -> Diagnostics) and a rolling file at
 * filesDir/traces/resolve-trace.log (2 MB, one predecessor kept).
 * Logging never throws: diagnostics must not break the resolve it
 * observes.
 */
object DiagTrace {

    private const val DIR_NAME = "traces"
    private const val FILE_NAME = "resolve-trace.log"
    private const val MAX_BYTES = 2L * 1024 * 1024
    private const val MAX_RING = 5000

    private val ring = ArrayDeque<String>(MAX_RING)
    private val _liveLines = MutableStateFlow<List<String>>(emptyList())
    /** Live stream of trace lines; diagnostics UI collects this so logs appear as they happen. */
    val liveLines: StateFlow<List<String>> = _liveLines.asStateFlow()
    private val _liveCount = MutableStateFlow(0L)
    val liveCount: StateFlow<Long> = _liveCount.asStateFlow()
    private var writer: FileWriter? = null
    private var traceFile: File? = null
    private var bytesWritten = 0L
    private var startMs = System.currentTimeMillis()
    private val stampFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** App start: open the trace file (created lazily is fine too). */
    @Synchronized
    fun install(filesDir: File) {
        runCatching {
            val dir = File(filesDir, DIR_NAME).apply { mkdirs() }
            traceFile = File(dir, FILE_NAME)
            openWriter()
            startMs = System.currentTimeMillis()
            logLocked("BOOT", "trace installed")
        }
    }

    private fun openWriter() {
        val f = traceFile ?: return
        writer = FileWriter(f, true)
        bytesWritten = f.length()
    }

    private fun rotateLocked() {
        runCatching {
            writer?.close()
            val f = traceFile
            if (f != null) {
                val prev = File(f.parentFile, "$FILE_NAME.1")
                prev.delete()
                f.renameTo(prev)
            }
            openWriter()
            bytesWritten = 0L
        }
    }

    /**
     * Append one trace line. [tag] is a short category (RESOLVE, REG,
     * CHECK, PROBE, PLAY, HTTP, SITE, OPEN…). Never throws.
     */
    fun log(tag: String, message: String) {
        synchronized(this) {
            runCatching { logLocked(tag, message) }
        }
    }

    /**
     * Structured forensic trace helper so every engine logs WHAT happened,
     * WHY it happened, and what ACTION Nova took next.
     */
    fun logStage(
        engine: String,
        target: String,
        status: String,
        why: String,
        action: String,
        extra: String = ""
    ) {
        val msg = buildString {
            append("target=").append(target)
            append(" status=").append(status)
            append(" why=\"").append(why.replace('"', '\'').take(180)).append('"')
            append(" action=").append(action)
            if (extra.isNotBlank()) append(' ').append(extra.take(180))
        }
        log(engine, msg)
    }

    private fun logLocked(tag: String, message: String) {
        val now = System.currentTimeMillis()
        val line = "${stampFormat.format(Date(now))} +${now - startMs}ms $tag $message"
        ring.addLast(line)
        while (ring.size > MAX_RING) ring.removeFirst()
        _liveLines.value = ring.takeLast(MAX_LIVE_SNAPSHOT)
        _liveCount.value = _liveCount.value + 1L
        runCatching {
            val w = writer
            if (w != null) {
                w.write(line)
                w.write("\n")
                w.flush()
                bytesWritten += line.length + 1
                if (bytesWritten > MAX_BYTES) rotateLocked()
            }
        }
    }

    /** Clear the in-memory ring & live diagnostics view. */
    @Synchronized
    fun clear() {
        ring.clear()
        _liveLines.value = emptyList()
        _liveCount.value = 0L
        logLocked("TRACE", "cleared")
    }

    private const val MAX_LIVE_SNAPSHOT = 300

    /** Everything currently in the ring, oldest first. */
    @Synchronized
    fun lines(): List<String> = ring.toList()

    /** The most recent [n] lines (diagnostics surfaces / crash context). */
    @Synchronized
    fun tail(n: Int = 200): List<String> = ring.takeLast(n)

    /**
     * Compact, safe rendering of a URL for logs: scheme + host + path,
     * query keys only (values can be tokens), length-capped. data: URIs
     * (patched playlists) collapse to their media type + size.
     */
    fun urlPreview(url: String?): String {
        if (url.isNullOrBlank()) return "<blank>"
        if (url.startsWith("data:", ignoreCase = true)) {
            val type = url.substring(5).substringBefore(';').substringBefore(',')
            return "data:$type…[${url.length} chars]"
        }
        return runCatching {
            val u = java.net.URI(url)
            val query = u.rawQuery?.split('&')
                ?.joinToString(",") { it.substringBefore('=') + "=…" }
                .orEmpty()
            val base = "${u.scheme ?: "?"}://${u.host ?: "?"}${u.path ?: ""}"
            (if (query.isNotEmpty()) "$base?$query" else base).take(160)
        }.getOrDefault(url.take(160))
    }
}
