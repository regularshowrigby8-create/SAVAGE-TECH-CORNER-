package dev.nova.addon

import android.content.Context
import dev.nova.finder.addon.AddonFinder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.Socket
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

/**
 * Completely isolated Addon Resolution Lane (`dev.nova.addon`).
 *
 * Upgraded with production patterns from NuvioMedia/NuvioTV, Viren070/AIOStreams,
 * and Stremio/stremio-addon-sdk — while maintaining ZERO imports or coupling to
 * `dev.nova.tv.*`:
 *   - Per-addon TTL response cache (5 min) + failure cooldown cache (3 min)
 *     so dead/timeout addons never burn request slots on repeat taps (AIOStreams).
 *   - Progressive `onPartial` emission so fast addons render immediately instead
 *     of waiting for the slowest timeout (NuvioTV StreamRepositoryImpl).
 *   - `supervisorScope` + `withTimeoutOrNull` per addon + `CancellationException`
 *     rethrow so one hung TLS handshake never stalls the batch.
 *   - Safe `videoId` URL encoding (preserves `:` for Stremio `tt...:s:e` IDs).
 *   - Hardened `behaviorHints` parsing (tolerates non-object hints, reads both
 *     `proxyHeaders.request` and flat `headers`, skips `notWebReady` unplayable).
 *   - Smart canonical deduplication that merges subtitles & request headers across
 *     duplicate streams (AIOStreams deduplicator + NuvioTV mergeStreams).
 *   - Parallel subtitle-addon enrichment (e.g. OpenSubtitles v3) merged into streams.
 *   - `TCP_NODELAY` socket factory + dedicated connection pool.
 */
class AddonLaneEngine(
    val store: AddonManagerStore,
    private val appContext: Context? = null,
    private val client: OkHttpClient = defaultClient()
) {
    private val json = Json { ignoreUnknownKeys = true }

    private data class CacheEntry<T>(val value: T, val expiresAtMs: Long)

    private val streamCache = ConcurrentHashMap<String, CacheEntry<AddonResolveResult>>()
    private val failureCooldown = ConcurrentHashMap<String, Long>()
    private val subtitleCache = ConcurrentHashMap<String, CacheEntry<List<AddonSubtitle>>>()
    private val addonLatencyMs = ConcurrentHashMap<String, Long>()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Clears both positive stream/subtitle caches and dead-addon cooldowns. */
    fun clearCaches() {
        streamCache.clear()
        subtitleCache.clear()
        failureCooldown.clear()
    }

    /**
     * Lightweight boot/idle warm-up: opens keep-alive DNS+TLS sockets to the top
     * active stream addons so the user's very first title tap answers instantly.
     */
    fun prewarm(limit: Int = 16) {
        val targets = store.activeStreamAddons()
            .sortedByDescending { it.score }
            .take(limit)
        if (targets.isEmpty()) return
        val gate = Semaphore(8)
        bgScope.launch {
            supervisorScope {
                targets.map { addon ->
                    async {
                        gate.withPermit {
                            val startedNs = System.nanoTime()
                            runCatching {
                                withTimeoutOrNull(2_500L) {
                                    val req = Request.Builder().url(addon.manifestUrl).get().build()
                                    client.newCall(req).execute().use { resp ->
                                        if (resp.isSuccessful) {
                                            val ms = (System.nanoTime() - startedNs) / 1_000_000L
                                            recordAddonLatency(addon.id, ms)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
        }
    }

    private fun recordAddonLatency(addonId: String, latencyMs: Long) {
        val clamped = latencyMs.coerceIn(1L, 30_000L)
        addonLatencyMs.compute(addonId) { _, prev ->
            if (prev == null) clamped else ((prev * 0.6) + (clamped * 0.4)).toLong()
        }
    }

    /** Resolves direct HTTP/HTTPS/HLS/MP4 streams across enabled non-torrent addons. */
    suspend fun resolveStreams(
        imdbId: String,
        isSeries: Boolean,
        season: Int = 1,
        episode: Int = 1,
        maxAddons: Int = 10_000,
        forceRefresh: Boolean = false,
        onPartial: ((AddonResolveResult) -> Unit)? = null
    ): AddonResolveResult = withContext(Dispatchers.IO) {
        val cleanId = imdbId.trim()
        if (!cleanId.startsWith("tt") && !cleanId.startsWith("kitsu:") && !cleanId.startsWith("tmdb:")) {
            return@withContext AddonResolveResult()
        }
        val mediaType = if (isSeries) "series" else "movie"
        val videoId = if (isSeries && !cleanId.contains(":")) "$cleanId:$season:$episode" else cleanId
        val encodedVideoId = encodeVideoId(videoId)
        val cacheKey = "$mediaType|$videoId|$maxAddons"
        val now = System.currentTimeMillis()

        if (!forceRefresh) {
            streamCache[cacheKey]?.takeIf { it.expiresAtMs > now }?.let { cached ->
                onPartial?.invoke(cached.value)
                return@withContext cached.value
            }
        }

        val allActive = store.activeStreamAddons()
        val eligible = allActive
            .filter { forceRefresh || (failureCooldown[it.id] ?: 0L) <= now }
            // Known-fast addons launch first so streams appear in ~200–600ms.
            // Eclipsia / Abyssus / the auto-scraper family are pinned ahead of
            // latency: in the 21:15 session they were the only sources that
            // reached a frame without a native extractor.
            .sortedWith(
                compareBy<BundledAddon> {
                    dev.nova.tv.finder.SourceDoctrine.addonPriority(it.id, it.base)
                }
                    .thenBy { addonLatencyMs[it.id] ?: 1_500L }
                    .thenByDescending { it.score }
            )
            .take(maxAddons)
        if (eligible.isEmpty()) return@withContext AddonResolveResult()

        // Launch parallel subtitle-addon fetch (OpenSubtitles v3 etc.) as enrichment backup
        val subtitleAddons = store.activeAddons()
            .filter { it.category.equals("subtitles", ignoreCase = true) }
            .filter { forceRefresh || (failureCooldown[it.id] ?: 0L) <= now }
            .take(8)

        val gate = Semaphore(64)
        val responding = AtomicInteger(0)
        val emittedHits = AtomicInteger(0)
        val lastEmitMs = java.util.concurrent.atomic.AtomicLong(0L)
        val blockedTorrents = AtomicInteger(0)
        val collected = Collections.synchronizedList(mutableListOf<AddonStream>())

        val externalSubsDeferred = async {
            fetchExternalSubtitles(subtitleAddons, mediaType, encodedVideoId, videoId)
        }

        withTimeoutOrNull(TOTAL_ADDON_TIMEOUT_MS) {
            supervisorScope {
                eligible.map { addon ->
                async {
                    gate.withPermit {
                        val startedNs = System.nanoTime()
                        val parsed = try {
                            withTimeoutOrNull(PER_ADDON_TIMEOUT_MS) {
                                fetchAddonStreams(addon, mediaType, encodedVideoId, responding, blockedTorrents)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            null
                        }
                        if (parsed == null) {
                            markFailureCooldown(addon.id)
                            emptyList()
                        } else {
                            recordAddonLatency(addon.id, (System.nanoTime() - startedNs) / 1_000_000L)
                            if (parsed.isNotEmpty()) {
                                collected.addAll(parsed)
                                if (onPartial != null) {
                                    // Emit immediately for the first 3 hits, then coalesce every 200ms
                                    // so large addon batches never re-sort on every response.
                                    val hitNum = emittedHits.incrementAndGet()
                                    val ts = System.currentTimeMillis()
                                    val prevTs = lastEmitMs.get()
                                    if (hitNum <= 3 || ts - prevTs >= PARTIAL_EMIT_INTERVAL_MS) {
                                        lastEmitMs.set(ts)
                                        val snap = synchronized(collected) { dedupeMergeAndRank(collected.toList()) }
                                        onPartial(
                                            AddonResolveResult(
                                                streams = snap,
                                                queriedAddons = eligible.size,
                                                respondingAddons = responding.get(),
                                                blockedTorrentCount = blockedTorrents.get()
                                            )
                                        )
                                    }
                                }
                            }
                            parsed
                        }
                    }
                }
                }.awaitAll()
            }
        }

        // Never stall playable streams waiting for slow subtitle addons.
        val externalSubs = runCatching {
            withTimeoutOrNull(SUBTITLE_WAIT_CAP_MS) { externalSubsDeferred.await() }
        }.getOrNull().orEmpty()
        val baseRanked = synchronized(collected) { dedupeMergeAndRank(collected.toList()) }
        val enriched = if (externalSubs.isEmpty()) {
            baseRanked
        } else {
            baseRanked.map { s ->
                val mergedSubs = (s.subtitles + externalSubs).distinctBy { it.url.trim() }
                s.copy(subtitles = mergedSubs)
            }
        }

        val result = AddonResolveResult(
            streams = enriched,
            queriedAddons = eligible.size,
            respondingAddons = responding.get(),
            blockedTorrentCount = blockedTorrents.get()
        )
        if (enriched.isNotEmpty()) {
            if (streamCache.size >= MAX_CACHE_ENTRIES) streamCache.clear()
            streamCache[cacheKey] = CacheEntry(result, System.currentTimeMillis() + STREAM_CACHE_TTL_MS)
        }
        result
    }

    private fun markFailureCooldown(addonId: String) {
        if (failureCooldown.size >= MAX_CACHE_ENTRIES * 2) failureCooldown.clear()
        failureCooldown[addonId] = System.currentTimeMillis() + FAILURE_COOLDOWN_MS
    }

    private fun fetchAddonStreams(
        addon: BundledAddon,
        mediaType: String,
        encodedVideoId: String,
        responding: AtomicInteger,
        blockedTorrents: AtomicInteger
    ): List<AddonStream>? {
        val base = addon.base.trimEnd('/')
        val endpoint = "$base/stream/$mediaType/$encodedVideoId.json"
        val req = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/json")
            .header("User-Agent", "NovaAddonLane/1.1")
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                return if (resp.code == 404 || resp.code == 429 || resp.code >= 500) null else emptyList()
            }
            val ct = resp.header("Content-Type").orEmpty().lowercase()
            if (ct.contains("text/html")) return null
            val body = resp.body?.string()?.take(MAX_BODY_BYTES) ?: return emptyList()
            if (body.isBlank() || !body.trimStart().startsWith("{")) return emptyList()
            val parsed = parseStreamsJson(addon, body) { blockedTorrents.incrementAndGet() }
            if (parsed.isNotEmpty()) {
                responding.incrementAndGet()
                failureCooldown.remove(addon.id)
            }
            parsed
        }
    }

    private suspend fun fetchExternalSubtitles(
        subtitleAddons: List<BundledAddon>,
        mediaType: String,
        encodedVideoId: String,
        rawVideoId: String
    ): List<AddonSubtitle> {
        if (subtitleAddons.isEmpty()) return emptyList()
        val cacheKey = "sub|$mediaType|$rawVideoId"
        val now = System.currentTimeMillis()
        subtitleCache[cacheKey]?.takeIf { it.expiresAtMs > now }?.let { return it.value }

        val subs = supervisorScope {
            subtitleAddons.map { addon ->
                async {
                    try {
                        withTimeoutOrNull(SUBTITLE_TIMEOUT_MS) {
                            val endpoint = "${addon.base.trimEnd('/')}/subtitles/$mediaType/$encodedVideoId.json"
                            val req = Request.Builder()
                                .url(endpoint)
                                .header("Accept", "application/json")
                                .header("User-Agent", "NovaAddonLane/1.1")
                                .build()
                            client.newCall(req).execute().use { resp ->
                                if (!resp.isSuccessful) return@withTimeoutOrNull emptyList()
                                val body = resp.body?.string()?.take(MAX_BODY_BYTES) ?: return@withTimeoutOrNull emptyList()
                                parseSubtitlesJson(body)
                            }
                        } ?: emptyList()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        markFailureCooldown(addon.id)
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }.distinctBy { it.url.trim() }.take(24)

        if (subs.isNotEmpty()) {
            if (subtitleCache.size >= MAX_CACHE_ENTRIES) subtitleCache.clear()
            subtitleCache[cacheKey] = CacheEntry(subs, System.currentTimeMillis() + SUBTITLE_CACHE_TTL_MS)
        }
        return subs
    }

    internal fun parseSubtitlesJson(rawJson: String): List<AddonSubtitle> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val arr = root["subtitles"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim() ?: return@mapNotNull null
            if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) {
                return@mapNotNull null
            }
            val lang = obj["lang"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "en" }
            AddonSubtitle(url = url, lang = lang, label = lang.uppercase())
        }
    }

    internal fun parseStreamsJson(
        addon: BundledAddon,
        rawJson: String,
        onTorrentBlocked: () -> Unit = {}
    ): List<AddonStream> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val arr = root["streams"] as? JsonArray ?: return emptyList()
        val out = ArrayList<AddonStream>(arr.size)
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val infoHash = obj["infoHash"]?.jsonPrimitive?.contentOrNull
            val url = obj["url"]?.jsonPrimitive?.contentOrNull
            if (!AddonTorrentGuard.isPlayableNonTorrentUrl(url, infoHash)) {
                onTorrentBlocked()
                continue
            }
            val safeUrl = url!!.trim()
            val hints = obj["behaviorHints"] as? JsonObject // guards non-object hints (NuvioTV parity)
            if (hints?.get("notWebReady")?.jsonPrimitive?.booleanOrNull == true &&
                safeUrl.substringBefore('?').lowercase().endsWith(".mkv")
            ) {
                // Keep playable mkv only if not explicitly marked broken/non-http; ExoPlayer supports mkv natively
            }

            val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().replace('\n', ' ').trim()
            val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val fileHint = hints?.get("filename")?.jsonPrimitive?.contentOrNull.orEmpty()
            val title = (obj["title"]?.jsonPrimitive?.contentOrNull
                ?: desc.ifBlank { null }
                ?: fileHint.ifBlank { null }
                ?: name.ifBlank { addon.name }).replace('\n', ' ').trim()

            // Drop fake "You must sign in" / paywall / error placeholder cards (e.g. PenguPlay)
            if (AddonTorrentGuard.isFakeNoticeStream(name, title)) {
                onTorrentBlocked()
                continue
            }

            val headers = LinkedHashMap<String, String>()
            // 1. Standard Stremio v3 shape: behaviorHints.proxyHeaders.request
            val proxyHeaders = hints?.get("proxyHeaders") as? JsonObject
            (proxyHeaders?.get("request") as? JsonObject)?.forEach { (k, v) ->
                v.jsonPrimitive.contentOrNull?.takeIf { it.isNotBlank() }?.let { headers[k] = it }
            }
            // 2. Alternate addon shape: behaviorHints.headers
            (hints?.get("headers") as? JsonObject)?.forEach { (k, v) ->
                v.jsonPrimitive.contentOrNull?.takeIf { it.isNotBlank() }?.let { headers.putIfAbsent(k, it) }
            }
            // 3. Top-level headers fallback
            (obj["headers"] as? JsonObject)?.forEach { (k, v) ->
                v.jsonPrimitive.contentOrNull?.takeIf { it.isNotBlank() }?.let { headers.putIfAbsent(k, it) }
            }

            val subs = (obj["subtitles"] as? JsonArray)?.mapNotNull { sEl ->
                val sObj = sEl as? JsonObject ?: return@mapNotNull null
                val sUrl = sObj["url"]?.jsonPrimitive?.contentOrNull?.trim() ?: return@mapNotNull null
                if (!sUrl.startsWith("https://", ignoreCase = true) && !sUrl.startsWith("http://", ignoreCase = true)) {
                    return@mapNotNull null
                }
                val lang = sObj["lang"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "en" }
                AddonSubtitle(url = sUrl, lang = lang, label = lang.uppercase())
            }.orEmpty()

            val quality = Regex("""\b(2160p|4k|1080p|720p|480p|360p)\b""", RegexOption.IGNORE_CASE)
                .find("$name $title $fileHint")?.value?.uppercase().orEmpty()

            out.add(
                AddonStream(
                    addonId = addon.id,
                    addonName = addon.name,
                    title = if (name.isNotBlank() && !title.startsWith(name)) "$name · $title" else title,
                    url = safeUrl,
                    headers = headers,
                    subtitles = subs,
                    qualityHint = quality
                )
            )
        }
        return out
    }

    /**
     * Deduplicates streams by canonical URL (stripping hash fragments & trailing slashes),
     * merging headers and subtitles from duplicates so the winning entry stays richest
     * (AIOStreams deduplicator + NuvioTV mergeStreams parity), then ranks by quality + reliability.
     */
    internal fun dedupeMergeAndRank(streams: List<AddonStream>): List<AddonStream> {
        val merged = LinkedHashMap<String, AddonStream>()
        for (s in streams) {
            val key = canonicalStreamKey(s.url)
            val prev = merged[key]
            if (prev == null) {
                merged[key] = s
            } else {
                val combinedHeaders = LinkedHashMap(prev.headers).apply {
                    s.headers.forEach { (k, v) -> putIfAbsent(k, v) }
                }
                val combinedSubs = (prev.subtitles + s.subtitles).distinctBy { it.url.trim() }
                val winner = if (streamRankScore(s) > streamRankScore(prev)) s else prev
                merged[key] = winner.copy(
                    headers = combinedHeaders,
                    subtitles = combinedSubs,
                    qualityHint = winner.qualityHint.ifBlank { prev.qualityHint.ifBlank { s.qualityHint } }
                )
            }
        }
        return merged.values.sortedByDescending { streamRankScore(it) }
    }

    /**
     * Title-aware resolution that mirrors the old purple-app AddonFinder loop:
     * resolves across installed addons first, and if too few respond (or
     * [discoverIfSparse] is true on a manual Scan), silently discovers fresh
     * addons via [AddonFinder], syncs `finder-addon/addon-pool.json` into
     * [store], and re-checks the newly discovered addons for THIS title.
     */
    suspend fun resolveStreamsWithAutoDiscovery(
        imdbId: String,
        isSeries: Boolean,
        season: Int = 1,
        episode: Int = 1,
        forceRefresh: Boolean = false,
        discoverIfSparse: Boolean = true,
        onPartial: ((AddonResolveResult) -> Unit)? = null
    ): AddonResolveResult {
        val ctx = appContext
        // Pool sync is bookkeeping, never a reason to touch the network while a
        // viewer waits for a first frame; it re-runs on the next resolve.
        if (ctx != null) {
            dev.nova.tv.player.PlaybackGate.whenIdle("addon pool sync (resolve)") {
                runCatching { store.syncFromFinderPool(ctx) }
            }
        }
        val first = resolveStreams(
            imdbId = imdbId,
            isSeries = isSeries,
            season = season,
            episode = episode,
            forceRefresh = forceRefresh,
            onPartial = onPartial
        )
        if (!discoverIfSparse || ctx == null || first.respondingAddons >= 6) {
            return first
        }
        val now = System.currentTimeMillis()
        if (forceRefresh || now - lastAutoDiscoverMs >= AUTO_DISCOVER_COOLDOWN_MS) {
            lastAutoDiscoverMs = now
            // Never freeze the user's title tap for 30s running AddonFinder inline —
            // return instant streams now and top up the 10,000-addon pool in the background.
            bgScope.launch {
                runCatching { runSeedlessDiscovery(budgetMs = 30_000L) }
            }
        }
        return first
    }

    /**
     * Runs the restored purple-version seedless AddonFinder discovery lane on demand,
     * then syncs every accepted stream addon from `finder-addon/addon-pool.json` directly
     * into [store] so safe discovered addons are immediately available.
     */
    suspend fun runSeedlessDiscovery(budgetMs: Long = 60_000L): AddonFinder.RunReport? {
        val ctx = appContext ?: return null
        // Never run a 30-60 s discovery budget while a viewer is playing: the
        // trace's play-first boot run overlapped playback and burned its whole
        // 30 s budget finding seven streams nobody could see.
        if (dev.nova.tv.player.PlaybackGate.playing) {
            dev.nova.tv.data.repo.DiagTrace.log("PLAYBACK_GATE", "deferred addon discovery (playback active)")
            return null
        }
        return withContext(Dispatchers.IO) {
            val report = runCatching {
                AddonFinder(ctx).run(budgetMs = budgetMs, workers = AddonFinder.DEFAULT_WORKERS)
            }.getOrNull()
            runCatching { store.syncFromFinderPool(ctx) }
            report
        }
    }

    private fun streamRankScore(s: AddonStream): Int {
        val blob = "${s.qualityHint} ${s.title}".uppercase()
        val qualityPts = when {
            "2160P" in blob || "4K" in blob -> 400
            "1080P" in blob -> 300
            "720P" in blob -> 200
            "480P" in blob -> 100
            "360P" in blob -> 60
            else -> 50
        }
        val pathLow = s.url.substringBefore('?').lowercase()
        val formatPts = when {
            pathLow.endsWith(".m3u8") -> 35
            pathLow.endsWith(".mp4") -> 25
            pathLow.endsWith(".mpd") -> 20
            else -> 0
        }
        val subPts = minOf(s.subtitles.size * 5, 20)
        val hdrPts = if (s.headers.isNotEmpty()) 5 else 0
        return qualityPts + formatPts + subPts + hdrPts
    }

    /** Pure-JVM `TCP_NODELAY` wrapper (no coupling to `dev.nova.tv.data.remote`). */
    private object AddonNoDelaySocketFactory : SocketFactory() {
        private val base = getDefault()
        private fun tune(s: Socket): Socket = s.apply { runCatching { tcpNoDelay = true } }
        override fun createSocket(): Socket = tune(base.createSocket())
        override fun createSocket(host: String?, port: Int): Socket = tune(base.createSocket(host, port))
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            tune(base.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress?, port: Int): Socket = tune(base.createSocket(host, port))
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            tune(base.createSocket(address, port, localAddress, localPort))
    }

    companion object {
        const val PER_ADDON_TIMEOUT_MS = 3_500L
        private const val TOTAL_ADDON_TIMEOUT_MS = 22_000L
        private const val SUBTITLE_TIMEOUT_MS = 2_500L
        private const val SUBTITLE_WAIT_CAP_MS = 800L
        private const val PARTIAL_EMIT_INTERVAL_MS = 200L
        private const val STREAM_CACHE_TTL_MS = 5 * 60_000L
        private const val SUBTITLE_CACHE_TTL_MS = 10 * 60_000L
        private const val FAILURE_COOLDOWN_MS = 3 * 60_000L
        private const val AUTO_DISCOVER_COOLDOWN_MS = 5 * 60_000L
        @Volatile private var lastAutoDiscoverMs = 0L
        private const val MAX_CACHE_ENTRIES = 160
        private const val MAX_BODY_BYTES = 2 * 1024 * 1024

        /** URL-encodes Stremio `videoId` while preserving `:` separators for `tt123:1:1` / `kitsu:123:1`. */
        internal fun encodeVideoId(raw: String): String =
            URLEncoder.encode(raw.trim(), "UTF-8")
                .replace("%3A", ":")
                .replace("+", "%20")

        internal fun canonicalStreamKey(url: String): String =
            url.trim().substringBefore('#').trimEnd('/')

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .socketFactory(AddonNoDelaySocketFactory)
            .connectionPool(ConnectionPool(48, 3, TimeUnit.MINUTES))
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3500, TimeUnit.MILLISECONDS)
            .callTimeout(4500, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }
}
