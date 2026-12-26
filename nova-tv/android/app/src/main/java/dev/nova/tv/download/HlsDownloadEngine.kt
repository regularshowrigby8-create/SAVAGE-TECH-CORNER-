@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.nova.tv.download

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.hls.offline.HlsDownloader
import androidx.media3.exoplayer.offline.Downloader
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Real M3U8 / HLS offline download engine powered by Media3's official [HlsDownloader].
 *
 * Uses a dedicated non-evicting [SimpleCache] (`<dir>/hls_cache`) separate from
 * the streaming player's LRU cache so downloaded episodes are never evicted by
 * normal streaming (and clear-cache never wipes offline downloads).
 *
 * Supports:
 *  - Multivariant master playlists (video + audio + subtitle renditions)
 *  - AES-128 encrypted segments, byte-range segments, `#EXT-X-MAP` init sections
 *  - Per-stream HTTP request headers (`Referer`, `User-Agent`, `Origin`, etc.)
 *  - Real segment-level pause/resume (completed segments persist in SimpleCache)
 *  - Offline playback via [readOnlyCacheDataSourceFactory]
 */
class HlsDownloadEngine(
    context: Context,
    private val cacheDir: File,
    private val httpClient: OkHttpClient,
    private val defaultUserAgent: String = "Nova/1.0 (Android)"
) {
    private val appContext = context.applicationContext
    private val databaseProvider by lazy { StandaloneDatabaseProvider(appContext) }
    private val cacheLock = Any()
    @Volatile private var cacheInstance: SimpleCache? = null

    private val executor: ExecutorService = Executors.newFixedThreadPool(MAX_PARALLEL_SEGMENTS)
    private val active = ConcurrentHashMap<String, Downloader>()

    private fun cache(): SimpleCache {
        cacheInstance?.let { return it }
        return synchronized(cacheLock) {
            cacheInstance ?: run {
                val root = File(cacheDir, CACHE_SUBDIR).apply { mkdirs() }
                SimpleCache(root, NoOpCacheEvictor(), databaseProvider).also { cacheInstance = it }
            }
        }
    }

    private fun upstreamFactory(headers: Map<String, String>): OkHttpDataSource.Factory =
        OkHttpDataSource.Factory(httpClient)
            .setUserAgent(headers["User-Agent"] ?: defaultUserAgent)
            .setDefaultRequestProperties(headers)

    private fun writeCacheFactory(headers: Map<String, String>): CacheDataSource.Factory =
        CacheDataSource.Factory()
            .setCache(cache())
            .setUpstreamDataSourceFactory(upstreamFactory(headers))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /** Read-only cache factory for playing completed HLS downloads offline. */
    fun readOnlyCacheDataSourceFactory(headers: Map<String, String> = emptyMap()): CacheDataSource.Factory =
        CacheDataSource.Factory()
            .setCache(cache())
            .setUpstreamDataSourceFactory(upstreamFactory(headers))
            .setCacheWriteDataSinkFactory(null)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /**
     * Blocking HLS download loop — call on `Dispatchers.IO`.
     * Resumes automatically from any segments already stored in [cache].
     */
    fun download(
        jobId: String,
        url: String,
        headers: Map<String, String>,
        onProgress: (bytesDownloaded: Long, contentLength: Long, percent: Float) -> Unit
    ) {
        val mediaItem = buildMediaItem(jobId, url)
        val downloader = HlsDownloader.Factory(writeCacheFactory(headers))
            .setExecutor(executor)
            .create(mediaItem)
        active[jobId] = downloader
        try {
            downloader.download { contentLength, bytesDownloaded, percentDownloaded ->
                val pct = if (percentDownloaded.isFinite() && percentDownloaded >= 0f) {
                    (percentDownloaded / 100f).coerceIn(0f, 1f)
                } else -1f
                onProgress(bytesDownloaded.coerceAtLeast(0L), contentLength.coerceAtLeast(0L), pct)
            }
        } finally {
            if (active[jobId] === downloader) active.remove(jobId)
        }
    }

    /** Stops an in-flight HLS download; completed segments stay cached for resume. */
    fun cancel(jobId: String) {
        active.remove(jobId)?.cancel()
    }

    /** Cancels and removes all cached segments belonging to [url] / [jobId]. */
    fun remove(jobId: String, url: String, headers: Map<String, String> = emptyMap()) {
        cancel(jobId)
        runCatching {
            val mediaItem = buildMediaItem(jobId, url)
            val downloader = HlsDownloader.Factory(writeCacheFactory(headers))
                .setExecutor(executor)
                .create(mediaItem)
            downloader.remove()
        }
    }

    /** Releases the underlying SimpleCache; call only on app shutdown. */
    fun release() {
        active.values.forEach { runCatching { it.cancel() } }
        active.clear()
        executor.shutdownNow()
        synchronized(cacheLock) {
            runCatching { cacheInstance?.release() }
            cacheInstance = null
        }
    }

    companion object {
        private const val CACHE_SUBDIR = "hls_cache"
        private const val MAX_PARALLEL_SEGMENTS = 4

        /** Pure JVM detector for HLS playlist URLs (safe for unit tests). */
        fun isHlsUrl(url: String): Boolean {
            val trimmed = url.trim()
            if (!trimmed.startsWith("http://", ignoreCase = true) &&
                !trimmed.startsWith("https://", ignoreCase = true)
            ) return false
            val noFragment = trimmed.substringBefore('#')
            val path = noFragment.substringBefore('?').lowercase()
            if (path.endsWith(".m3u8") || path.endsWith(".m3u")) return true
            val query = noFragment.substringAfter('?', "").lowercase()
            return query.contains(".m3u8") ||
                query.contains("format=m3u8") ||
                query.contains("type=hls") ||
                query.contains("mime=application/x-mpegurl")
        }

        private fun buildMediaItem(jobId: String, url: String): MediaItem =
            MediaItem.Builder()
                .setMediaId("hls:$jobId")
                .setUri(Uri.parse(url))
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .build()
    }
}
