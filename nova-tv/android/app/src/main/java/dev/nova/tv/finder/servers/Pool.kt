package dev.nova.tv.finder.servers

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.PriorityBlockingQueue

/**
 * Capped, ranked, persisted. Cap 15000 across both natures; the lowest score
 * is evicted, never a random one. Recheck is two-strike.
 */
class Pool(private val file: File, private val cap: Int = 15_000) {

    private class Entry(val host: String, val nature: Nature, val score: Double, val record: Any, val at: Long)

    private val byHost = ConcurrentHashMap<String, Entry>()
    private val order = PriorityBlockingQueue(16, compareBy<Entry> { it.score })

    init { load() }

    val size: Int get() = byHost.size
    fun full(): Boolean = byHost.size >= cap
    fun known(host: String) = byHost.containsKey(host)
    fun all(): List<Any> = byHost.values.map { it.record }

    /** True when [host] is unknown or older than [ttlMs]. */
    fun needsRecheck(host: String, ttlMs: Long = DEFAULT_RECHECK_TTL_MS): Boolean {
        val e = byHost[host] ?: return true
        return System.currentTimeMillis() - e.at > ttlMs
    }

    /** Rebuild eviction heap from the single source of truth ([byHost]). */
    fun reindex() {
        order.clear()
        order.addAll(byHost.values)
    }

    fun putSite(r: SiteRecord): Boolean = insert(Entry(r.host, Nature.SITE, r.score, r, r.at))
    fun putAddon(r: AddonRecord): Boolean = insert(Entry(r.host, Nature.ADDON, r.score, r, r.at))

    private fun insert(e: Entry): Boolean {
        val existing = byHost[e.host]
        if (existing != null) {
            if (e.score <= existing.score) return false
            byHost[e.host] = e
            order.remove(existing)
            order.offer(e)
            return true
        }
        if (full()) {
            val worst = order.poll() ?: return false
            if (worst.score >= e.score) { order.offer(worst); return false }
            byHost.remove(worst.host)
        }
        byHost[e.host] = e
        order.offer(e)
        return true
    }

    /** Returns the hosts that survived; evicts the ones that did not. */
    suspend fun recheck(candidates: Int = 40): Pair<List<String>, List<String>> {
        val lowest = byHost.values.sortedBy { it.score }.take(candidates)
        val dead = mutableListOf<String>()
        val live = mutableListOf<String>()
        lowest.forEach { e ->
            if (violate(e.host)) {
                dead += e.host
                byHost.remove(e.host)?.let { order.remove(it) }
            } else {
                live += e.host
            }
        }
        return live to dead
    }

    private suspend fun violate(host: String): Boolean {
        val base = reachableBase(host) ?: return true
        return Net.get(base, 40_000)?.status?.let { it >= 400 } ?: true
    }

    fun save() {
        val arr = JSONArray()
        byHost.values.forEach { e ->
            val o = JSONObject()
                .put("host", e.host)
                .put("n", e.nature.name)
                .put("s", e.score)
            when (val r = e.record) {
                is SiteRecord -> o.put("cat", r.catalogue)
                    .put("emb", r.embeds)
                    .put("sea", r.searchable)
                    .put("src", r.source.name)
                    .put("at", r.at)
                is AddonRecord -> o.put("man", r.manifestUrl)
                    .put("cat", r.catalogue)
                    .put("str", r.streams)
                    .put("src", r.source.name)
                    .put("at", r.at)
            }
            arr.put(o)
        }
        file.parentFile?.mkdirs()
        file.writeText(arr.toString())
    }

    private fun load() {
        if (!file.exists()) return
        try {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val host = o.getString("host")
                val nature = Nature.valueOf(o.getString("n"))
                val score = o.getDouble("s")
                val source = Source.entries.firstOrNull { it.name == o.optString("src") } ?: Source.LISTICLE
                val at = o.optLong("at", System.currentTimeMillis())
                val record: Any = if (nature == Nature.SITE) {
                    SiteRecord(host, score, o.optInt("cat"), o.optInt("emb"), o.optBoolean("sea"), source, at)
                } else {
                    AddonRecord(host, o.optString("man"), score, o.optInt("cat"), o.optInt("str"), source, at)
                }
                val e = Entry(host, nature, score, record, at)
                byHost[host] = e
            }
            reindex()
        } catch (e: Exception) { }
    }

    companion object {
        const val DEFAULT_RECHECK_TTL_MS = 7L * 24 * 60 * 60 * 1000L
    }
}
