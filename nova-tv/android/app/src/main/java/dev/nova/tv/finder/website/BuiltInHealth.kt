package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.LibraryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Periodic health sweep for the hardcoded native SITE sources
 * ([BuiltInWebsites]). At most once every [INTERVAL_MS] each listed
 * site gets one guarded GET of its home page; any HTTP response counts
 * as alive (a bot-wall 403 still proves the server is there),
 * connection/DNS/timeout failures count dead. With several hundred
 * sites this runs fully in the background at app start; two
 * consecutive dead sweeps auto-remove a site (LibraryStore), so one
 * bad network day never drops a working server.
 */
object BuiltInHealth {

    private const val INTERVAL_MS = 3L * 24 * 60 * 60 * 1000
    private const val HOST_TIMEOUT_MS = 6_000L
    private const val CONCURRENCY = 16

    suspend fun sweepIfDue(http: HttpClient, library: LibraryStore) {
        val now = System.currentTimeMillis()
        val last = library.lastSiteSweepMs()
        if (last > 0 && now - last < INTERVAL_MS) return
        val targets = library.builtInSiteSweepTargets()
        if (targets.isEmpty()) {
            library.recordSiteSweep(emptyMap(), now)
            return
        }
        val client = http.okHttp.newBuilder()
            .callTimeout(HOST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
        val gate = Semaphore(CONCURRENCY)
        val results = coroutineScope {
            targets.map { site ->
                async {
                    gate.withPermit {
                        BuiltInWebsites.hostKey(site.url) to alive(client, site.url)
                    }
                }
            }.awaitAll()
        }.toMap()
        library.recordSiteSweep(results, now)
    }

    private suspend fun alive(client: OkHttpClient, url: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                WebsiteRules.guardUrl(url) ?: return@runCatching false
                val request = Request.Builder().url(url)
                    .header("User-Agent", WebsiteRules.BROWSER_UA)
                    .header("Accept", "text/html,*/*;q=0.8")
                    .build()
                client.newCall(request).execute().use { it.code in 100..599 }
            }.getOrDefault(false)
        }
}
