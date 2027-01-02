package dev.nova.tv.finder.engines

import android.content.Context
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.DiagTrace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Repo-backed server catalog coordinator (NOT a fourth scraping engine).
 *
 * Seeds instantly from the bundled FMHY catalog with zero network requests,
 * then keeps [DynamicServerPoolEngine] fresh via a single conditional raw
 * GitHub request (ETag / If-None-Match, 6h min interval, exponential backoff,
 * no retries). Raw CDN URLs are used instead of api.github.com so the app
 * never consumes the 60 req/hr GitHub API rate limit. When playback reports a
 * 404/410 or hard death, the dead provider is quarantined and a cooldown-gated
 * catalog refresh swaps in fresh replacements already in the standby pool.
 */
class FmhyServerOrchestrator(
    private val context: Context,
    private val http: HttpClient,
    private val dynamicPool: DynamicServerPoolEngine,
    private val clock: () -> Long = { System.currentTimeMillis() }
) : SourceEngineOrchestrator.ServerCatalogFeedback {
    data class RefreshResult(
        val added: Int = 0,
        val notModified: Boolean = false,
        val error: String = ""
    ) {
        val ok: Boolean get() = error.isEmpty()
    }

    private val prefs = context.getSharedPreferences("fmhy_server_catalog", Context.MODE_PRIVATE)
    private val cacheFile = java.io.File(context.filesDir, "fmhy-server-catalog.json")
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var lastRefreshAttemptMs = 0L
    @Volatile private var lastSuccessMs = 0L
    @Volatile private var consecutiveErrors = 0

    init {
        // Restore persisted timestamps so a restart does not re-hit the CDN.
        lastRefreshAttemptMs = prefs.getLong(KEY_LAST_ATTEMPT, 0L)
        lastSuccessMs = prefs.getLong(KEY_LAST_SUCCESS, 0L)
        consecutiveErrors = prefs.getInt(KEY_ERRORS, 0)
    }

    /**
     * Instant local seed: reads the bundled catalog (zero network), publishes
     * it to [dynamicPool] so play-first's rankSeeded can already see those
     * providers, and caches a local copy for ServerFinder expansion.
     */
    fun seedBundled(): Int = runCatching {
        val raw = context.assets.open(BUNDLED_ASSET).bufferedReader().use { it.readText() }
        if (!cacheFile.exists()) cacheFile.writeText(raw)
        val added = dynamicPool.ingestFeedJson(raw)
        val sniffHosts = registerSniffHosts(raw)
        DiagTrace.log(
            "FMHY_ORCHESTRATOR",
            "bundled seed ingested +$added sniffHosts=$sniffHosts ${dynamicPool.statusSummary()}"
        )
        added
    }.getOrDefault(0).also {
        if (lastSuccessMs == 0L) {
            lastSuccessMs = clock()
            prefs.edit().putLong(KEY_LAST_SUCCESS, lastSuccessMs).apply()
        }
    }

    /**
     * Extra verified FMHY hostnames carried by the catalog's `hosts` array.
     * They carry no templates (never bulk-added as fake servers) but they do
     * become embed-sniffable and seed ServerFinder's stem expansion.
     */
    private fun registerSniffHosts(raw: String): Int = runCatching {
        val arr = org.json.JSONObject(raw).optJSONArray("hosts") ?: return 0
        var n = 0
        for (i in 0 until arr.length()) {
            val host = arr.optString(i).trim().lowercase()
            if (host.isBlank() || '.' !in host) continue
            dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.registerDynamicHost(host)
            n++
        }
        n
    }.getOrDefault(0)

    /**
     * Conditional repo refresh. Safe to call from boot, title open, or a
     * death event: single-flight + min interval + exponential backoff + 1 attempt.
     */
    suspend fun refreshIfDue(force: Boolean = false): RefreshResult {
        val now = clock()
        val backoff = backoffMs()
        val interval = if (force) DEATH_REFRESH_COOLDOWN_MS else maxOf(MIN_REFRESH_INTERVAL_MS, backoff)
        if (now - lastRefreshAttemptMs < interval) return RefreshResult()
        return mutex.withLock {
            val t = clock()
            if (t - lastRefreshAttemptMs < interval) return@withLock RefreshResult()
            lastRefreshAttemptMs = t
            prefs.edit().putLong(KEY_LAST_ATTEMPT, t).apply()
            val etag = prefs.getString(KEY_ETAG, null)
            val builder = Request.Builder().url(RAW_CATALOG_URL)
                .header("Accept", "application/json")
            if (!etag.isNullOrBlank()) builder.header("If-None-Match", etag)
            // No tag: this fetch is never counted in play-first's request metric.
            try {
                val res = withContext(Dispatchers.IO) { http.okHttp.newCall(builder.build()).execute() }
                res.use { response ->
                    when (response.code) {
                        304 -> {
                            lastSuccessMs = clock()
                            consecutiveErrors = 0
                            persistSuccess(null)
                            DiagTrace.log("FMHY_ORCHESTRATOR", "repo catalog 304 not modified")
                            RefreshResult(notModified = true)
                        }
                        in 200..299 -> {
                            val body = response.body?.string().orEmpty()
                            if (body.isBlank() || !body.trimStart().startsWith("{")) {
                                noteError("empty catalog body")
                                RefreshResult(error = "empty body")
                            } else {
                                val added = dynamicPool.ingestFeedJson(body)
                                val sniffHosts = registerSniffHosts(body)
                                cacheFile.writeText(body)
                                lastSuccessMs = clock()
                                consecutiveErrors = 0
                                persistSuccess(response.header("ETag"))
                                DiagTrace.log(
                                    "FMHY_ORCHESTRATOR",
                                    "repo catalog refreshed +$added sniffHosts=$sniffHosts ${dynamicPool.statusSummary()}"
                                )
                                RefreshResult(added = added)
                            }
                        }
                        else -> {
                            noteError("HTTP ${response.code}")
                            RefreshResult(error = "HTTP ${response.code}")
                        }
                    }
                }
            } catch (e: Exception) {
                noteError(e.javaClass.simpleName)
                RefreshResult(error = e.javaClass.simpleName.orEmpty())
            }
        }
    }

    /**
     * Server health feedback: quarantine hard-dead hosts immediately, then
     * allow a cooldown-gated repo refresh to supply replacements.
     */
    fun onServerDeath(id: String, status: Int, reason: String) {
        val hard = status == 404 || status == 410 || status == 403 || status == 0
        dynamicPool.recordFailure(
            id = id,
            reason = "HTTP $status $reason".trim(),
            isHardDnsOrBlock = hard
        )
        if (hard) {
            DiagTrace.log("FMHY_ORCHESTRATOR", "death id=$id status=$status ${dynamicPool.statusSummary()}")
            scope.launch { runCatching { refreshIfDue(force = true) } }
        }
    }

    // ---- SourceEngineOrchestrator.ServerCatalogFeedback ----

    override fun onSuccess(providerId: String, latencyMs: Long) {
        runCatching { dynamicPool.recordSuccess(providerId, latencyMs, "playback ok") }
    }

    override fun onDeath(providerId: String, status: Int, reason: String) {
        onServerDeath(providerId, status, reason)
    }

    /**
     * A per-title 404 is not a dead host: keep the provider eligible and only
     * nudge a cooldown-gated catalog refresh so rotated hosts can arrive.
     */
    override fun onTitleMissing(providerId: String, reason: String) {
        DiagTrace.log("FMHY_ORCHESTRATOR", "title absent id=$providerId ($reason) catalog may have rotated")
        scope.launch { runCatching { refreshIfDue() } }
    }

    /**
     * Idle-time self-heal: gently re-probe a couple of expired quarantines.
     * Never called from the play-first detail/playback lane.
     */
    suspend fun reprobeQuarantined(limit: Int = 3) {
        val due = runCatching { dynamicPool.dueForReprobe(limit) }.getOrDefault(emptyList())
        if (due.isEmpty()) return
        var revived = 0
        for (record in due) {
            if (!record.homeUrl.startsWith("https://")) continue
            val started = clock()
            val code = withContext(Dispatchers.IO) {
                runCatching {
                    val req = Request.Builder().url(record.homeUrl)
                        .header("User-Agent", dev.nova.tv.finder.website.WebsiteRules.BROWSER_UA)
                        .header("Range", "bytes=0-0")
                        .build()
                    http.okHttp.newCall(req).execute().use { it.code }
                }.getOrDefault(0)
            }
            if (code in 200..399) {
                dynamicPool.recordSuccess(record.id, clock() - started, "reprobe HTTP $code")
                revived++
            } else {
                dynamicPool.recordFailure(record.id, "reprobe HTTP $code", isHardDnsOrBlock = code == 404 || code == 410)
            }
        }
        DiagTrace.log("FMHY_ORCHESTRATOR", "reprobe due=${due.size} revived=$revived ${dynamicPool.statusSummary()}")
    }

    fun status(): String =
        "seed=${cacheFile.exists()} lastSuccess=${lastSuccessMs} backoffMs=${backoffMs()} errors=$consecutiveErrors ${dynamicPool.statusSummary()}"

    private fun noteError(reason: String) {
        consecutiveErrors++
        DiagTrace.log("FMHY_ORCHESTRATOR", "refresh failed ($reason) backoffMs=${backoffMs()}")
    }

    private fun persistSuccess(etag: String?) {
        prefs.edit().apply {
            putLong(KEY_LAST_SUCCESS, lastSuccessMs)
            putInt(KEY_ERRORS, 0)
            if (etag != null) putString(KEY_ETAG, etag)
            apply()
        }
    }

    private fun backoffMs(): Long = when {
        consecutiveErrors <= 0 -> 0L
        else -> minOf(MAX_BACKOFF_MS, 15 * 60_000L * (1L shl (consecutiveErrors - 1).coerceAtMost(3)))
    }

    private companion object {
        const val BUNDLED_ASSET = "fmhy_server_catalog.json"
        const val RAW_CATALOG_URL =
            "https://raw.githubusercontent.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/arena/3fc7044e-savage-tech-corner/nova-tv/android/app/src/main/assets/fmhy_server_catalog.json"
        const val MIN_REFRESH_INTERVAL_MS = 6L * 60 * 60 * 1_000
        const val DEATH_REFRESH_COOLDOWN_MS = 15L * 60 * 1_000
        const val MAX_BACKOFF_MS = 6L * 60 * 60 * 1_000
        const val KEY_ETAG = "etag"
        const val KEY_LAST_ATTEMPT = "last_attempt"
        const val KEY_LAST_SUCCESS = "last_success"
        const val KEY_ERRORS = "errors"
    }
}
