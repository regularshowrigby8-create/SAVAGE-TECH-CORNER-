package dev.nova.tv.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import android.os.StatFs
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

enum class DownloadStatus { QUEUED, RUNNING, PAUSED, DONE, FAILED }

/**
 * One offline download. [connections] is how many HTTP range requests were
 * used; 1 means the server ignored ranges and the file came down in one piece.
 */
@Serializable
data class DownloadJob(
    val id: String,
    val title: String,
    val subtitle: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val path: String = "",
    val totalBytes: Long = 0,
    val bytes: Long = 0,
    val connections: Int = 1,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val error: String = "",
    /** Bytes already on disk per range slice, so a stopped download resumes. */
    val slices: List<Long> = emptyList(),
    /**
     * Range support is decided once per download and remembered: a later
     * attempt reuses this instead of re-probing, so one odd answer cannot
     * flip the plan and discard progress already on disk.
     */
    val rangeProbed: Boolean = false,
    val rangesSupported: Boolean = false,
    /** True when fetched via Media3 [HlsDownloadEngine] (segment-cached .m3u8). */
    val isHls: Boolean = false,
    /** Exact 0..1 progress reported by [HlsDownloadEngine] when known, else -1f. */
    val percent: Float = -1f
) {
    val progress: Float
        get() = when {
            status == DownloadStatus.DONE -> 1f
            isHls && percent >= 0f -> percent.coerceIn(0f, 1f)
            totalBytes <= 0 -> 0f
            else -> (bytes.toFloat() / totalBytes).coerceIn(0f, 1f)
        }
}

/**
 * Multithreaded downloader for direct HTTP sources, the only kind Nova plays.
 *
 * A file that advertises range support is fetched over [CONNECTIONS] parallel
 * requests, each writing its own slice of the same `.part` file, so a slow
 * single connection is not the ceiling. Servers that ignore ranges fall back
 * to one stream. Files are stored in app-specific external storage, which
 * needs no permission, and are only renamed into place when complete.
 */
class DownloadManager(
    private val dir: File,
    private val client: OkHttpClient,
    private val scope: CoroutineScope,
    /** Supplied by the app (it owns connectivity), never reached for directly. */
    private val meteredProvider: () -> Boolean = { false },
    /** Real Media3 HLS/M3U8 offline downloader (null in pure JVM tests). */
    private val hlsEngine: HlsDownloadEngine? = null
) {

    /** Paused because the connection is metered; distinct from a user pause. */
    private class MeteredPause : Exception("Paused on mobile data")

    /** No progress for [STALL_MS]; retried once from the resume point. */
    private class StallException(message: String) : Exception(message)
    private val _jobs = MutableStateFlow<List<DownloadJob>>(emptyList())
    val jobs: StateFlow<List<DownloadJob>> = _jobs.asStateFlow()

    /** Touched from the main thread and from IO; completed entries remove themselves. */
    private val tasks = java.util.concurrent.ConcurrentHashMap<String, Job>()

    /**
     * The job list outlives the process. Without this file a relaunch showed an
     * empty Downloads screen and the partial bytes sat on disk with no record.
     */
    private val json = Json { ignoreUnknownKeys = true }
    private val storeFile = File(dir, "downloads.json")
    private val saveLock = Any()
    @Volatile private var lastSave = 0L

    /** Jobs the viewer explicitly resumed on a metered connection. */
    private val meteredAllowed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var lastMeteredCheckMs = 0L

    init { restore() }

    /** Returns the new job id, or null for a duplicate or non-HTTP url. */
    fun start(title: String, subtitle: String, url: String, headers: Map<String, String>): String? {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        if (_jobs.value.any { it.url == url && it.status != DownloadStatus.DONE }) return null
        val id = UUID.randomUUID().toString().take(8)
        val isHls = HlsDownloadEngine.isHlsUrl(url)
        val job = DownloadJob(
            id = id,
            title = title.ifBlank { "Nova download" },
            subtitle = subtitle,
            url = url,
            headers = headers,
            path = if (isHls) "" else File(dir, fileName(title, url, id)).absolutePath,
            isHls = isHls,
            percent = if (isHls) 0f else -1f,
            connections = if (isHls) 4 else 1
        )
        _jobs.update { it + job }
        save(force = true)
        launch(job)
        return id
    }

    fun pause(id: String) {
        val job = _jobs.value.firstOrNull { it.id == id } ?: return
        if (job.status == DownloadStatus.DONE) return
        if (job.isHls) hlsEngine?.cancel(id)
        tasks[id]?.cancel()
        update(id, force = true) { it.copy(status = DownloadStatus.PAUSED) }
    }

    fun resume(id: String) {
        val job = _jobs.value.firstOrNull { it.id == id } ?: return
        if (job.status == DownloadStatus.RUNNING || job.status == DownloadStatus.QUEUED) return
        // An explicit tap is consent to spend metered data on this job.
        meteredAllowed.add(id)
        launch(job)
    }

    /** Mobile-data pauses resume by themselves back on unmetered Wi-Fi. */
    fun resumeMeteredPaused() {
        _jobs.value.filter { it.status == DownloadStatus.PAUSED && it.error == METERED_ERROR }
            .forEach { launch(it) }
    }

    fun remove(id: String) {
        meteredAllowed.remove(id)
        tasks.remove(id)?.cancel()
        val job = _jobs.value.firstOrNull { it.id == id }
        if (job != null) {
            if (job.isHls) {
                hlsEngine?.remove(id, job.url, job.headers)
            } else {
                runCatching { File(job.path).delete() }
                runCatching { File(job.path + ".part").delete() }
            }
        }
        _jobs.update { list -> list.filterNot { it.id == id } }
        save(force = true)
    }

    private fun launch(job: DownloadJob) {
        tasks[job.id]?.cancel()
        val task = scope.launch(Dispatchers.IO) { download(job) }
        tasks[job.id] = task
        // Only drop the entry if it is still this attempt: pause + resume can
        // start the next attempt before the cancelled one finishes unwinding,
        // and its exit used to disconnect the live job from [pause].
        task.invokeOnCompletion { if (tasks[job.id] === task) tasks.remove(job.id) }
    }

    private suspend fun download(job: DownloadJob) {
        // A trickling connection that makes no progress for a while is
        // retried once from the resume point instead of crawling forever.
        var stallRetries = 0
        while (true) {
            try {
                downloadOnce(_jobs.value.firstOrNull { it.id == job.id } ?: job)
                meteredAllowed.remove(job.id)
                return
            } catch (paused: MeteredPause) {
                update(job.id, force = true) {
                    it.copy(status = DownloadStatus.PAUSED, error = METERED_ERROR)
                }
                return
            } catch (stall: StallException) {
                stallRetries++
                if (stallRetries > 1) {
                    update(job.id, force = true) {
                        it.copy(status = DownloadStatus.FAILED, error = stall.message?.take(140) ?: "Download stalled")
                    }
                    return
                }
            }
        }
    }

    private suspend fun downloadOnce(job: DownloadJob) {
        if (job.isHls) {
            downloadHlsOnce(job)
            return
        }
        val target = File(job.path)
        val part = File(job.path + ".part")
        // Resume where the previous attempt stopped instead of restarting at 0.
        val onDisk = bytesOnDisk(job, part)
        update(job.id, force = true) {
            it.copy(status = DownloadStatus.RUNNING, error = "", bytes = onDisk)
        }
        try {
            dir.mkdirs()
            checkMetered(job.id)
            // Range support was decided once (first attempt) and remembered
            // on the job; later attempts reuse it rather than re-probing.
            val (total, ranges) = if (job.rangeProbed) {
                job.totalBytes to job.rangesSupported
            } else {
                val probed = probe(job)
                update(job.id, force = true) {
                    it.copy(rangeProbed = true, rangesSupported = probed.second)
                }
                probed
            }
            if (total > 0) checkFreeSpace(part, total)
            val connections = if (ranges && total > 0) CONNECTIONS else 1
            // Slice offsets only describe this attempt if its shape did not
            // change; a host that stopped honouring ranges starts over.
            val slices = if (connections > 1 && job.slices.size == connections) job.slices else emptyList()
            update(job.id, force = true) {
                it.copy(
                    totalBytes = if (total > 0) total else it.totalBytes,
                    connections = connections,
                    slices = slices,
                    bytes = if (slices.isNotEmpty()) slices.sum() else onDisk
                )
            }
            if (connections > 1) {
                rangeDownload(job, part, total, slices)
            } else {
                // A previous ranged attempt pre-allocated the file to its full
                // length; a single stream must resume from the real bytes.
                if (job.connections > 1 && part.isFile) {
                    RandomAccessFile(part, "rw").use { it.setLength(job.slices.sum()) }
                }
                streamDownload(job, part)
            }
            // Finished means the bytes written match the expected size.
            // A short or holed file is failed for retry, never shown done.
            val written = _jobs.value.firstOrNull { it.id == job.id }?.let { current ->
                if (connections > 1) current.slices.sum() else current.bytes
            } ?: part.length()
            if (total > 0 && written != total) {
                throw IOException("Incomplete download ($written of $total bytes)")
            }
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            update(job.id, force = true) {
                it.copy(status = DownloadStatus.DONE, bytes = maxOf(it.bytes, it.totalBytes), slices = emptyList())
            }
        } catch (cancelled: CancellationException) {
            update(job.id, force = true) { it.copy(status = DownloadStatus.PAUSED) }
            throw cancelled
        } catch (e: SocketTimeoutException) {
            throw StallException("Download stalled — retrying")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (e is MeteredPause || e is StallException) throw e
            update(job.id, force = true) {
                it.copy(status = DownloadStatus.FAILED, error = e.message?.take(140) ?: "Download failed")
            }
        }
    }

    private suspend fun downloadHlsOnce(job: DownloadJob) {
        val engine = hlsEngine ?: run {
            update(job.id, force = true) {
                it.copy(status = DownloadStatus.FAILED, error = "HLS download engine unavailable")
            }
            return
        }
        update(job.id, force = true) {
            it.copy(status = DownloadStatus.RUNNING, error = "", isHls = true)
        }
        try {
            dir.mkdirs()
            checkMetered(job.id)
            var lastPublishMs = 0L
            engine.download(job.id, job.url, job.headers) { bytes, total, pct ->
                checkMetered(job.id)
                val now = System.currentTimeMillis()
                if (now - lastPublishMs >= PROGRESS_MS || pct >= 1f) {
                    lastPublishMs = now
                    update(job.id) {
                        it.copy(
                            bytes = bytes,
                            totalBytes = if (total > 0) total else it.totalBytes,
                            percent = if (pct >= 0f) pct else it.percent
                        )
                    }
                }
            }
            update(job.id, force = true) {
                it.copy(
                    status = DownloadStatus.DONE,
                    percent = 1f,
                    totalBytes = maxOf(it.bytes, it.totalBytes)
                )
            }
        } catch (cancelled: CancellationException) {
            engine.cancel(job.id)
            update(job.id, force = true) { it.copy(status = DownloadStatus.PAUSED) }
            throw cancelled
        } catch (e: MeteredPause) {
            engine.cancel(job.id)
            throw e
        } catch (e: InterruptedException) {
            update(job.id, force = true) { it.copy(status = DownloadStatus.PAUSED) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            update(job.id, force = true) {
                it.copy(status = DownloadStatus.FAILED, error = e.message?.take(140) ?: "HLS download failed")
            }
        }
    }

    /** How far a previous attempt got, before any network call. */
    private fun bytesOnDisk(job: DownloadJob, part: File): Long {
        if (!part.isFile) return 0L
        return if (job.slices.isNotEmpty()) job.slices.sum() else if (job.connections <= 1) part.length() else 0L
    }

    /** Total size and whether the server honours Range requests. */
    private fun probe(job: DownloadJob): Pair<Long, Boolean> {
        val request = request(job).header("Range", "bytes=0-0").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val fromRange = totalFrom(response.header("Content-Range"))
            val total = fromRange ?: response.body?.contentLength() ?: -1L
            // 206 means the range was honoured; a 200 means it was not.
            return (if (total > 0) total else 0L) to (response.code == 206 && total > 0)
        }
    }

    private suspend fun rangeDownload(
        job: DownloadJob,
        part: File,
        total: Long,
        slices: List<Long> = emptyList()
    ) = coroutineScope {
        val written = AtomicLongArray(CONNECTIONS)
        slices.forEachIndexed { i, done -> if (i < CONNECTIONS) written.set(i, done.coerceAtLeast(0)) }
        val lastPublish = AtomicLong(0)
        RandomAccessFile(part, "rw").use { file ->
            if (file.length() != total) file.setLength(total)
            val chunk = (total + CONNECTIONS - 1) / CONNECTIONS
            (0 until CONNECTIONS).map { i ->
                async(Dispatchers.IO) {
                    val start = i * chunk
                    val end = minOf(total - 1, start + chunk - 1)
                    if (start > end) return@async
                    // Resume this slice where the previous attempt stopped.
                    val from = resumeOffset(start, end, written.get(i))
                    if (from > end) return@async
                    val request = request(job).header("Range", "bytes=$from-$end").build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                        // The probe saw 206 for bytes=0-0, but a host may answer a
                        // later range with the whole file. Writing that body here
                        // would corrupt the download and still mark it DONE.
                        if (response.code != 206) throw IOException("Range ignored (HTTP ${response.code})")
                        val body = response.body ?: throw IOException("Empty body")
                        val expected = end - from + 1
                        body.byteStream().use { input ->
                            val buffer = ByteArray(BUFFER_BYTES)
                            var offset = from
                            while (offset <= end) {
                                checkMetered(job.id)
                                // Never write past this slice, however much the
                                // server sends.
                                val room = (end - offset + 1).coerceAtMost(buffer.size.toLong()).toInt()
                                val readStartedMs = System.currentTimeMillis()
                                val read = input.read(buffer, 0, room)
                                if (read < 0) break
                                synchronized(file) {
                                    file.seek(offset)
                                    file.write(buffer, 0, read)
                                }
                                offset += read
                                written.addAndGet(i, read.toLong())
                                publishProgress(job, written, lastPublish)
                                if (System.currentTimeMillis() - readStartedMs > STALL_MS) {
                                    publishProgress(job, written, lastPublish, force = true)
                                    throw StallException("Download stalled — retrying")
                                }
                            }
                            // A body that ends early leaves a zero-filled tail. Fail
                            // so the job is retried instead of renamed into place.
                            if (offset != end + 1) {
                                throw IOException("Short range response (${offset - from}/$expected bytes)")
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        publishProgress(job, written, lastPublish, force = true)
    }

    private fun streamDownload(job: DownloadJob, part: File) {
        // A single stream has no slice map: its length on disk is the resume point.
        val have = if (part.isFile) part.length() else 0L
        val builder = request(job)
        if (have > 0) builder.header("Range", "bytes=$have-")
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty body")
            // 206 means the bytes on disk were kept; 200 means the host ignored
            // the range and the file starts again from zero.
            val resuming = have > 0 && response.code == 206
            val total = totalFrom(response.header("Content-Range"))
                ?: body.contentLength().takeIf { it > 0 }?.plus(if (resuming) have else 0L)
                ?: -1L
            if (total > 0) update(job.id) { it.copy(totalBytes = total) }
            // Appending keeps the bytes a previous attempt already wrote;
            // not resuming truncates the file back to zero.
            java.io.FileOutputStream(part, resuming).use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    var bytes = if (resuming) have else 0L
                    var last = 0L
                    while (true) {
                        checkMetered(job.id)
                        val readStartedMs = System.currentTimeMillis()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        bytes += read
                        if (System.currentTimeMillis() - readStartedMs > STALL_MS) {
                            update(job.id) { it.copy(bytes = bytes) }
                            throw StallException("Download stalled — retrying")
                        }
                        val now = System.currentTimeMillis()
                        if (now - last > PROGRESS_MS) {
                            last = now
                            update(job.id) { it.copy(bytes = bytes) }
                        }
                    }
                    update(job.id) { it.copy(bytes = bytes) }
                }
            }
        }
    }

    private fun publishProgress(job: DownloadJob, written: AtomicLongArray, lastPublish: AtomicLong, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPublish.get() < PROGRESS_MS) return
        lastPublish.set(now)
        var sum = 0L
        val slices = ArrayList<Long>(written.length())
        for (i in 0 until written.length()) {
            val done = written.get(i)
            sum += done
            slices += done
        }
        update(job.id) { it.copy(bytes = sum, slices = slices) }
    }

    /** Throws [MeteredPause] on a metered connection (unless the viewer
     *  explicitly resumed this job there). Checked at most once a second. */
    private fun checkMetered(id: String) {
        if (id in meteredAllowed) return
        val now = System.currentTimeMillis()
        if (now - lastMeteredCheckMs < 1_000L) return
        lastMeteredCheckMs = now
        if (runCatching { meteredProvider() }.getOrDefault(false)) throw MeteredPause()
    }

    private fun checkFreeSpace(part: File, totalBytes: Long) {
        val parent = part.parentFile ?: return
        val available = runCatching { StatFs(parent.path).availableBytes }.getOrDefault(Long.MAX_VALUE)
        if (available < totalBytes + SPACE_SLACK_BYTES) {
            throw IOException("Not enough free space for this download")
        }
    }

    private fun request(job: DownloadJob): Request.Builder {
        // OkHttp refuses non-http(s) schemes (e.g. data: patched playlists);
        // fail the job cleanly instead of throwing IllegalArgumentException.
        if (!job.url.startsWith("http://", ignoreCase = true) &&
            !job.url.startsWith("https://", ignoreCase = true)
        ) {
            throw IOException("unsupported url scheme for download")
        }
        val builder = Request.Builder().url(job.url).header("User-Agent", USER_AGENT)
        job.headers.forEach { (key, value) -> runCatching { builder.header(key, value) } }
        return builder
    }

    private fun update(id: String, force: Boolean = false, block: (DownloadJob) -> DownloadJob) {
        _jobs.update { list -> list.map { if (it.id == id) block(it) else it } }
        save(force)
    }

    /** Reload the job list from disk. Nothing resumes until the viewer asks. */
    private fun restore() {
        val stored = runCatching {
            if (storeFile.isFile) json.decodeFromString(ListSerializer(DownloadJob.serializer()), storeFile.readText()) else null
        }.getOrNull().orEmpty()
        if (stored.isEmpty()) return
        _jobs.value = stored.map { job ->
            val target = File(job.path)
            when {
                // HLS jobs persist into Media3's cache dir with path="" — do not falsely
                // mark completed HLS downloads as "File removed" on relaunch (fixes N-D4).
                job.isHls && job.status == DownloadStatus.DONE -> job
                // A finished file that the viewer deleted is not still finished.
                job.status == DownloadStatus.DONE && !target.isFile ->
                    job.copy(status = DownloadStatus.FAILED, error = "File removed")
                job.status == DownloadStatus.DONE -> job.copy(bytes = maxOf(job.bytes, job.totalBytes))
                else -> {
                    // Bytes only exist while the .part file does, and a job that
                    // was mid-flight when the process died comes back paused.
                    val part = File(job.path + ".part")
                    val slices = if (part.isFile) job.slices else emptyList()
                    job.copy(
                        status = when (job.status) {
                            DownloadStatus.RUNNING, DownloadStatus.QUEUED -> DownloadStatus.PAUSED
                            else -> job.status
                        },
                        slices = slices,
                        bytes = when {
                            slices.isNotEmpty() -> slices.sum()
                            !part.isFile -> 0L
                            else -> job.bytes
                        }
                    )
                }
            }
        }
    }

    /** Persist the list, throttled so progress updates do not hammer the disk. */
    private fun save(force: Boolean = false) {
        val now = System.currentTimeMillis()
        synchronized(saveLock) {
            if (!force && now - lastSave < SAVE_MS) return
            lastSave = now
            val text = runCatching {
                json.encodeToString(ListSerializer(DownloadJob.serializer()), _jobs.value)
            }.getOrNull() ?: return
            runCatching {
                dir.mkdirs()
                val tmp = File(storeFile.path + ".tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(storeFile)) {
                    storeFile.writeText(text)
                    tmp.delete()
                }
            }
        }
    }

    private fun fileName(title: String, url: String, id: String): String {
        val cleaned = title.replace(Regex("[^A-Za-z0-9._ -]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(70)
            .ifBlank { "nova-download" }
        val extension = url.substringBefore('?').substringBefore('#')
            .substringAfterLast('/')
            .substringAfterLast('.', "")
            .lowercase()
            .takeIf { it in EXTENSIONS } ?: "mp4"
        return "$cleaned-$id.$extension"
    }

    companion object {
        /** Parallel range requests per file. Four saturates a typical phone link. */
        const val CONNECTIONS = 4
        private const val BUFFER_BYTES = 256 * 1024
        private const val PROGRESS_MS = 250L
        /** No bytes for this long while reading counts as stalled. */
        private const val STALL_MS = 12_000L
        private const val SPACE_SLACK_BYTES = 16L * 1024 * 1024
        const val METERED_ERROR = "Paused on mobile data"
        /** Progress writes are throttled to this; state changes are not. */
        private const val SAVE_MS = 1_500L
        private const val USER_AGENT = "Nova/1.0 (Android)"
        private val EXTENSIONS = setOf("mp4", "mkv", "webm", "m4v", "mov", "avi", "ts")

        /**
         * Where slice [sliceStart]..[sliceEnd] must restart, given [done] bytes
         * already written. [sliceEnd] + 1 means the slice is complete.
         */
        fun resumeOffset(sliceStart: Long, sliceEnd: Long, done: Long): Long =
            sliceStart + done.coerceIn(0L, sliceEnd - sliceStart + 1)

        /** "bytes 0-0/12345" -> 12345. */
        fun totalFrom(contentRange: String?): Long? =
            contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()?.takeIf { it > 0 }
    }
}
