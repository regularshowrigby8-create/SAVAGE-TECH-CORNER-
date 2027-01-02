package dev.nova.tv.finder.engines

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.finder.website.WebsiteRules
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Engine 7 — High-Scale Persisted Server Pool (15,000+ catalog capacity).
 *
 * Replaces ad-hoc 26-entry static caps with a unified, host-deduplicated,
 * score-ranked, disk-persisted index fed by:
 *   - Bundled JSON packs (`assets/nova_recipe_pack.json`)
 *   - User-added HTTPS Source Registries ([SourceRegistryEngine])
 *
 * Proven winners (`hits > 0`) are ranked first and protected from eviction;
 * lowest-scoring dead/unproven entries are evicted first when at capacity.
 * Every candidate must still pass [StreamValidatorEngine] before appearing
 * as a playable source — the pool tracks potential servers, never fake counts.
 */
class ServerPoolEngine(
    private val store: PoolEngineStore = InMemoryPoolEngineStore(),
    val capacity: Int = DEFAULT_CAPACITY,
    val maxPerHost: Int = MAX_PER_HOST,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    @Serializable
    data class Entry(
        val id: String,
        val name: String,
        val homeUrl: String,
        val movieUrl: String = "",
        val tvUrl: String = "",
        val tier: Int = 2,
        val registryId: String = "bundled",
        val enabled: Boolean = true,
        val hits: Int = 0,
        val misses: Int = 0,
        val lastSeenMs: Long = 0L,
        val lastOutcomeMs: Long = 0L
    ) {
        val host: String get() = hostOf(homeUrl.ifBlank { movieUrl.ifBlank { tvUrl } })

        val score: Double
            get() {
                val reliability = when {
                    hits + misses == 0 -> 0.35 // untried gets fair chance
                    else -> hits.toDouble() / (hits + misses).toDouble()
                }
                val provenBonus = if (hits > 0) 2.0 + kotlin.math.ln1p(hits.toDouble()) else 0.0
                val tierBonus = if (tier <= 1) 0.75 else 0.0
                val missPenalty = if (hits == 0) misses * 0.4 else 0.0
                return reliability + provenBonus + tierBonus - missPenalty
            }

        fun buildUrl(tmdbId: Long, isSeries: Boolean, season: Int, episode: Int): String {
            val tpl = if (isSeries) tvUrl else movieUrl
            if (tpl.isBlank()) return ""
            return tpl
                .replace("{tmdb}", tmdbId.toString())
                .replace("{s}", season.coerceAtLeast(1).toString())
                .replace("{e}", episode.coerceAtLeast(1).toString())
        }

        fun toStreamEntry(tmdbId: Long, isSeries: Boolean, season: Int, episode: Int): Stream? {
            val url = buildUrl(tmdbId, isSeries, season, episode)
            if (url.isBlank() || (!url.startsWith("https://") && !url.startsWith("http://"))) return null
            return Stream(
                url = url,
                name = name,
                title = name,
                behaviorHints = StreamHints(
                    proxyHeaders = ProxyHeaders(
                        request = mapOf(
                            "Referer" to homeUrl.ifBlank { url },
                            "User-Agent" to WebsiteRules.BROWSER_UA
                        )
                    ),
                    bingeGroup = "website:native:$id"
                ),
                sourceName = name
            )
        }
    }

    @Serializable
    private data class Snapshot(
        val version: Int = 1,
        val entries: List<Entry> = emptyList()
    )

    data class Stats(
        val total: Int,
        val enabled: Int,
        val proven: Int,
        val uniqueHosts: Int,
        val capacity: Int,
        val registryCount: Int
    )

    interface PoolEngineStore {
        fun read(): String?
        fun write(text: String)
    }

    class InMemoryPoolEngineStore : PoolEngineStore {
        @Volatile private var data: String? = null
        override fun read(): String? = data
        override fun write(text: String) { data = text }
    }

    class FilePoolEngineStore(private val file: File) : PoolEngineStore {
        override fun read(): String? = runCatching { if (file.exists()) file.readText() else null }.getOrNull()
        override fun write(text: String) {
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(file)) {
                    file.writeText(text)
                    tmp.delete()
                }
            }
        }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val byKey = ConcurrentHashMap<String, Entry>()
    private val lastPersistMs = AtomicLong(0L)
    @Volatile private var dirty = false

    init {
        load()
    }

    val size: Int get() = byKey.size

    fun stats(): Stats {
        val snap = byKey.values
        val hosts = HashSet<String>(minOf(snap.size, 4096))
        val registries = HashSet<String>(16)
        var enabled = 0
        var proven = 0
        for (e in snap) {
            if (e.enabled) enabled++
            if (e.hits > 0) proven++
            val h = e.host
            if (h.isNotEmpty()) hosts.add(h)
            registries.add(e.registryId)
        }
        return Stats(
            total = snap.size,
            enabled = enabled,
            proven = proven,
            uniqueHosts = hosts.size,
            capacity = capacity,
            registryCount = registries.size
        )
    }

    /**
     * Merges [incoming] entries into the pool with O(1) key dedupe and per-host
     * caps. When at [capacity], evicts the lowest-scoring unproven entries first
     * so proven working servers are never displaced by bulk imports.
     *
     * Returns the number of newly inserted entries.
     */
    fun upsertAll(incoming: List<Entry>, persistNow: Boolean = false): Int {
        if (incoming.isEmpty()) return 0
        val now = clock()
        val added: Int
        synchronized(lock) {
            val hostCounts = HashMap<String, Int>(minOf(byKey.size + incoming.size, 4096))
            for (e in byKey.values) {
                val h = e.host
                if (h.isNotEmpty()) hostCounts[h] = (hostCounts[h] ?: 0) + 1
            }

            var newCount = 0
            for (raw in incoming) {
                val key = canonicalKey(raw)
                if (key.isEmpty()) continue
                val existing = byKey[key]
                if (existing != null) {
                    // Refresh metadata while preserving accumulated hit/miss history.
                    val merged = existing.copy(
                        name = raw.name.ifBlank { existing.name },
                        homeUrl = raw.homeUrl.ifBlank { existing.homeUrl },
                        movieUrl = raw.movieUrl.ifBlank { existing.movieUrl },
                        tvUrl = raw.tvUrl.ifBlank { existing.tvUrl },
                        tier = minOf(existing.tier, raw.tier),
                        enabled = existing.enabled || raw.enabled,
                        lastSeenMs = now
                    )
                    byKey[key] = merged
                    dirty = true
                    continue
                }

                val h = raw.host
                val hostCap = if (h in PLUGIN_REPO_HOSTS) MAX_PER_PLUGIN_HOST else maxPerHost
                if (h.isNotEmpty() && (hostCounts[h] ?: 0) >= hostCap) continue

                if (byKey.size >= capacity) {
                    val victim = findEvictionVictim(raw.score) ?: continue
                    val vh = victim.value.host
                    byKey.remove(victim.key)
                    if (vh.isNotEmpty()) {
                        val c = (hostCounts[vh] ?: 1) - 1
                        if (c <= 0) hostCounts.remove(vh) else hostCounts[vh] = c
                    }
                }

                val stored = raw.copy(
                    id = normalizeId(raw.id, key),
                    lastSeenMs = now
                )
                byKey[key] = stored
                if (h.isNotEmpty()) hostCounts[h] = (hostCounts[h] ?: 0) + 1
                newCount++
                dirty = true
            }
            added = newCount
        }
        if (persistNow) flush() else maybeFlush()
        return added
    }

    /**
     * Convenience wrapper to ingest templates parsed by [RecipePackEngine].
     */
    fun upsertTemplates(
        templates: List<RecipePackEngine.DirectServerTemplate>,
        registryId: String,
        persistNow: Boolean = false
    ): Int = upsertAll(
        templates.map { tpl ->
            Entry(
                id = tpl.id,
                name = tpl.name,
                homeUrl = tpl.homeUrl,
                movieUrl = tpl.movieUrl,
                tvUrl = tpl.tvUrl,
                tier = tpl.tier,
                registryId = registryId,
                enabled = tpl.enabled
            )
        },
        persistNow = persistNow
    )

    /**
     * Selects the next ranked batch of candidate streams for a title,
     * prioritizing proven servers and Tier-1 direct APIs, then untried entries.
     */
    fun nextBatch(
        maxCount: Int,
        isSeries: Boolean,
        excludeIds: Set<String> = emptySet(),
        isOpen: (String) -> Boolean = { false },
        isAbsent: (String) -> Boolean = { false }
    ): List<Entry> {
        if (maxCount <= 0 || byKey.isEmpty()) return emptyList()
        return byKey.values
            .asSequence()
            .filter { it.enabled }
            .filter { if (isSeries) it.tvUrl.isNotBlank() else it.movieUrl.isNotBlank() }
            .filter { it.id !in excludeIds }
            .filter { !isOpen(it.id) && !isAbsent(it.id) }
            .sortedByDescending { it.score }
            .take(maxCount)
            .toList()
    }

    /** Selects the next ranked batch of Nuvio-compatible `.js` provider entries. */
    fun nextJsBatch(
        maxCount: Int,
        excludeIds: Set<String> = emptySet(),
        isOpen: (String) -> Boolean = { false },
        isAbsent: (String) -> Boolean = { false }
    ): List<Entry> {
        if (maxCount <= 0 || byKey.isEmpty()) return emptyList()
        return byKey.values
            .asSequence()
            .filter { it.enabled }
            .filter { NuvioJsPluginRuntime.isAllowedScriptUrl(it.homeUrl) }
            .filter { !SourceRegistryEngine.isNonEnglishSource("${it.id} ${it.name} ${it.homeUrl}") }
            .filter { it.id !in excludeIds }
            .filter { !isOpen(it.id) && !isAbsent(it.id) }
            .sortedByDescending { it.score }
            .take(maxCount)
            .toList()
    }

    /** Records a verified hit or miss against any pool entry matching [providerId]. */
    fun recordOutcome(providerId: String, hit: Boolean) {
        if (providerId.isBlank()) return
        val now = clock()
        var touched = false
        for ((k, e) in byKey) {
            if (e.id == providerId) {
                byKey[k] = if (hit) {
                    e.copy(hits = e.hits + 1, lastOutcomeMs = now)
                } else {
                    e.copy(misses = e.misses + 1, lastOutcomeMs = now)
                }
                touched = true
            }
        }
        if (touched) {
            dirty = true
            maybeFlush()
        }
    }

    fun snapshotAll(): List<Entry> = byKey.values.sortedByDescending { it.score }

    fun flush() {
        val text: String
        synchronized(lock) {
            if (!dirty) return
            text = json.encodeToString(Snapshot(entries = byKey.values.toList()))
            dirty = false
            lastPersistMs.set(clock())
        }
        store.write(text)
    }

    private fun maybeFlush() {
        if (!dirty) return
        val now = clock()
        if (now - lastPersistMs.get() >= PERSIST_THROTTLE_MS) {
            flush()
        }
    }

    private fun load() {
        val raw = store.read() ?: return
        val snap = runCatching { json.decodeFromString<Snapshot>(raw) }.getOrNull() ?: return
        synchronized(lock) {
            byKey.clear()
            for (e in snap.entries.take(capacity)) {
                val k = canonicalKey(e)
                if (k.isNotEmpty()) byKey[k] = e
            }
            dirty = false
        }
    }

    private fun findEvictionVictim(incomingScore: Double): Map.Entry<String, Entry>? {
        var worst: Map.Entry<String, Entry>? = null
        var worstScore = Double.POSITIVE_INFINITY
        for (entry in byKey.entries) {
            val s = entry.value.score
            if (s < worstScore) {
                worstScore = s
                worst = entry
            }
        }
        return if (worst != null && worstScore < incomingScore) worst else null
    }

    companion object {
        const val DEFAULT_CAPACITY = 15_000
        const val MAX_PER_HOST = 12
        const val MAX_PER_PLUGIN_HOST = 1_500
        val PLUGIN_REPO_HOSTS = setOf(
            "raw.githubusercontent.com",
            "codeberg.org",
            "cdn.jsdelivr.net",
            "gist.githubusercontent.com"
        )
        private const val PERSIST_THROTTLE_MS = 5_000L

        fun hostOf(url: String): String = runCatching {
            val clean = url.trim()
            val uri = URI(if ("://" in clean) clean else "https://$clean")
            uri.host?.lowercase()?.removePrefix("www.").orEmpty()
        }.getOrDefault("")

        fun canonicalKey(entry: Entry): String {
            val h = entry.host
            val id = entry.id.trim().lowercase()
            if (h.isNotEmpty() && id.isNotEmpty()) return "$h|$id"
            val path = entry.movieUrl.ifBlank { entry.tvUrl }.trim().lowercase()
                .substringAfter("://").substringBefore('?').trimEnd('/')
            return if (path.isNotEmpty()) path else id
        }

        private fun normalizeId(rawId: String, fallbackKey: String): String {
            val cleaned = rawId.trim().lowercase().replace(Regex("[^a-z0-9._-]+"), "-").trim('-')
            return cleaned.ifEmpty {
                "pool-" + fallbackKey.hashCode().toUInt().toString(16)
            }
        }
    }
}
