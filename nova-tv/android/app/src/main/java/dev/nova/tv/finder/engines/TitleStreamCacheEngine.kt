package dev.nova.tv.finder.engines

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.finder.FinderRules
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Engine 6 — Expiry-Aware Title Stream Cache (Positive + Negative)
 *
 * Modeled on `hjelev/webstreamr`'s multi-layer cache:
 *   - Caches verified playable streams per title (`identity.canonicalKey`),
 *     shortening TTL automatically to the shortest signed `exp=` / `expires=`
 *     epoch query parameter minus a 60s safety margin so expired links are
 *     NEVER served.
 *   - Re-opening a recently checked title answers in <5ms with ZERO network calls.
 *   - Caches per-title negative hits (HTTP 404 / title-absent) for 1 hour so
 *     providers that do not carry a title are skipped immediately on revisit.
 */
class TitleStreamCacheEngine(
    private val store: CacheStore = InMemoryCacheStore(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    @Serializable
    data class CachedStream(
        val providerId: String,
        val name: String,
        val url: String,
        val kind: String,
        val headers: Map<String, String> = emptyMap(),
        val bingeGroup: String = "",
        val score: Int = 0,
        val latencyMs: Long = 0L,
        val expiresAtMs: Long = 0L
    )

    @Serializable
    data class TitleEntry(
        val titleKey: String,
        val streams: List<CachedStream> = emptyList(),
        val absentProviders: Map<String, Long> = emptyMap(),
        val updatedAtMs: Long = 0L
    )

    interface CacheStore {
        fun load(): Map<String, TitleEntry>
        fun save(entries: Map<String, TitleEntry>)
    }

    class InMemoryCacheStore : CacheStore {
        private var data: Map<String, TitleEntry> = emptyMap()
        override fun load(): Map<String, TitleEntry> = data
        override fun save(entries: Map<String, TitleEntry>) {
            data = entries.toMap()
        }
    }

    class FileCacheStore(private val file: File) : CacheStore {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        override fun load(): Map<String, TitleEntry> = runCatching {
            if (!file.exists()) return emptyMap()
            json.decodeFromString<Map<String, TitleEntry>>(file.readText(Charsets.UTF_8))
        }.getOrDefault(emptyMap())

        override fun save(entries: Map<String, TitleEntry>) {
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(json.encodeToString(entries), Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(json.encodeToString(entries), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    private val entries = ConcurrentHashMap<String, TitleEntry>().apply {
        putAll(store.load())
    }

    /** Returns non-expired verified streams for [titleKey], sorted best-first. */
    fun getValidStreams(titleKey: String): List<Stream> {
        if (titleKey.isBlank()) return emptyList()
        val entry = entries[titleKey] ?: return emptyList()
        val now = clock()
        val alive = entry.streams.filter { it.expiresAtMs > now }.sortedByDescending { it.score }
        if (alive.size != entry.streams.size) {
            entries[titleKey] = entry.copy(streams = alive)
        }
        return alive.map { cs ->
            Stream(
                url = cs.url,
                name = cs.name,
                behaviorHints = StreamHints(
                    proxyHeaders = ProxyHeaders(request = cs.headers),
                    bingeGroup = cs.bingeGroup.ifBlank { "website:direct:checked" }
                ),
                sourceName = cs.name
            )
        }
    }

    /** Replaces cached verified streams for [titleKey] with fresh validated winners. */
    fun putStreams(titleKey: String, ranked: List<StreamDedupeRankEngine.RankedStream>) {
        if (titleKey.isBlank() || ranked.isEmpty()) return
        val now = clock()
        val cached = ranked.mapNotNull { r ->
            val url = r.stream.url?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val ttlMs = computeTtlMs(url, now)
            CachedStream(
                providerId = r.providerId,
                name = r.stream.name ?: r.providerId,
                url = url,
                kind = r.kind.name,
                headers = r.stream.requestHeaders,
                bingeGroup = r.stream.behaviorHints?.bingeGroup.orEmpty(),
                score = r.score,
                latencyMs = r.latencyMs,
                expiresAtMs = now + ttlMs
            )
        }
        if (cached.isEmpty()) return
        entries.compute(titleKey) { _, prev ->
            val keepAbsent = prev?.absentProviders?.filterValues { it > now }.orEmpty()
            TitleEntry(
                titleKey = titleKey,
                streams = cached,
                absentProviders = keepAbsent,
                updatedAtMs = now
            )
        }
        pruneAndSave(now)
    }

    /** Marks [providerId] as definitely missing [titleKey] (e.g. HTTP 404). */
    fun markAbsent(titleKey: String, providerId: String) {
        if (titleKey.isBlank() || providerId.isBlank()) return
        val now = clock()
        entries.compute(titleKey) { _, prev ->
            val base = prev ?: TitleEntry(titleKey = titleKey)
            val nextAbsent = base.absentProviders
                .filterValues { it > now }
                .toMutableMap()
                .apply { put(providerId, now + ABSENT_TTL_MS) }
            base.copy(absentProviders = nextAbsent, updatedAtMs = now)
        }
        pruneAndSave(now)
    }

    fun isAbsent(titleKey: String, providerId: String): Boolean {
        if (titleKey.isBlank() || providerId.isBlank()) return false
        val until = entries[titleKey]?.absentProviders?.get(providerId) ?: return false
        return until > clock()
    }

    fun clearTitle(titleKey: String) {
        entries.remove(titleKey)
        store.save(entries.toMap())
    }

    fun clear() {
        entries.clear()
        store.save(emptyMap())
    }

    /**
     * Parses `exp=` or `expires=` epoch timestamps (seconds or millis) from
     * signed CDN URLs so cached links expire 60s before the upstream signature.
     */
    internal fun computeTtlMs(url: String, nowMs: Long): Long {
        if (url.startsWith("data:application/vnd.apple.mpegurl", ignoreCase = true)) {
            return INLINE_HLS_TTL_MS
        }
        val query = runCatching { URI(url).rawQuery.orEmpty() }.getOrDefault("")
        val parsedEpochMs = Regex("""(?:^|&)(?:expires|exp|e)=(\d{10,13})(?:&|$)""", RegexOption.IGNORE_CASE)
            .find(query)?.groupValues?.get(1)?.toLongOrNull()
            ?.let { raw -> if (raw < 10_000_000_000L) raw * 1_000L else raw }
        if (parsedEpochMs != null && parsedEpochMs > nowMs + SAFETY_MARGIN_MS) {
            val remaining = parsedEpochMs - nowMs - SAFETY_MARGIN_MS
            return remaining.coerceIn(MIN_TTL_MS, MAX_TTL_MS)
        }
        return DEFAULT_TTL_MS
    }

    private fun pruneAndSave(nowMs: Long) {
        if (entries.size > MAX_CACHED_TITLES) {
            val oldest = entries.values
                .sortedBy { it.updatedAtMs }
                .take(entries.size - MAX_CACHED_TITLES)
            for (e in oldest) entries.remove(e.titleKey)
        }
        // Drop completely empty/expired entries
        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            val v = iter.next().value
            val hasStreams = v.streams.any { it.expiresAtMs > nowMs }
            val hasAbsent = v.absentProviders.any { it.value > nowMs }
            if (!hasStreams && !hasAbsent) iter.remove()
        }
        store.save(entries.toMap())
    }

    companion object {
        const val INLINE_HLS_TTL_MS = 5L * 60 * 1000L
        const val DEFAULT_TTL_MS = 15L * 60 * 1000L
        const val MAX_TTL_MS = 60L * 60 * 1000L
        const val MIN_TTL_MS = 60L * 1000L
        const val SAFETY_MARGIN_MS = 60L * 1000L
        const val ABSENT_TTL_MS = 60L * 60 * 1000L
        private const val MAX_CACHED_TITLES = 200
    }
}
