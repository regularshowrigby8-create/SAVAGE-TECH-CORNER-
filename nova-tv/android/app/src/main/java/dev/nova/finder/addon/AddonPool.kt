package dev.nova.finder.addon

class AddonPool(private val ctx: android.content.Context) {

    data class Entry(
        val base: String, val id: String, val name: String, val resources: List<String>,
        val types: List<String>, val catalogs: Int, val items: Int, val streams: Int,
        val score: Int, val torrents: Int, val needsConfig: Boolean,
        val addedAt: Long = System.currentTimeMillis() / 1000, val expiresAt: Long = System.currentTimeMillis() / 1000 + TTL, val health: Int = 2,
    )

    private val entries = java.util.concurrent.ConcurrentHashMap<String, Entry>()
    private val dir = java.io.File(ctx.filesDir, "finder-addon").apply { mkdirs() }
    private val file = java.io.File(dir, "addon-pool.json")

    @Volatile var capacity = 10_000

    init { runCatching { load() } }

    fun size() = entries.size
    fun contains(base: String) = entries.containsKey(key(base))
    fun top(n: Int) = entries.values.filter { it.expiresAt > now() && it.health > 0 }
        .sortedByDescending { it.score }.take(n)

    fun add(e: Entry): Boolean = synchronized(entries) {
        // Admission and the capacity check must be one atomic operation when
        // dozens of workers finish different manifests at the same time.
        val k = key(e.base)
        if (entries.containsKey(k) || entries.size >= capacity) return@synchronized false
        entries[k] = e
        true
    }

    fun decay(base: String) {
        val e = entries[key(base)] ?: return
        val h = e.health - 1
        if (h <= 0) entries.remove(key(base)) else entries[key(base)] = e.copy(health = h)
    }

    fun key(base: String): String {
        val clean = base.trim().substringBefore('?').substringBefore('#').trimEnd('/')
        val marker = "://"
        val schemeEnd = clean.indexOf(marker)
        if (schemeEnd < 0) return clean
        val scheme = clean.substring(0, schemeEnd).lowercase()
        val rest = clean.substring(schemeEnd + marker.length)
        val pathStart = rest.indexOf('/')
        val authority = (if (pathStart >= 0) rest.substring(0, pathStart) else rest).lowercase()
        val path = if (pathStart >= 0) rest.substring(pathStart) else ""
        return "$scheme://$authority$path"
    }

    private fun load() {
        val arr = org.json.JSONObject(file.readText()).optJSONArray("entries") ?: return
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val e = Entry(
                o.getString("base"), o.optString("id"), o.optString("name"),
                o.optJSONArray("resources")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
                o.optJSONArray("types")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
                o.optInt("catalogs"), o.optInt("items"), o.optInt("streams"), o.optInt("score"),
                o.optInt("torrents"), o.optBoolean("needsConfig"),
                o.optLong("addedAt", now()), o.optLong("expiresAt", now() + TTL), o.optInt("health", 2),
            )
            entries[key(e.base)] = e
        }
    }

    fun flush() {
        val arr = org.json.JSONArray()
        entries.values.forEach { e ->
            arr.put(org.json.JSONObject().apply {
                put("base", e.base); put("id", e.id); put("name", e.name)
                put("resources", org.json.JSONArray(e.resources)); put("types", org.json.JSONArray(e.types))
                put("catalogs", e.catalogs); put("items", e.items); put("streams", e.streams)
                put("score", e.score); put("torrents", e.torrents); put("needsConfig", e.needsConfig)
                put("addedAt", e.addedAt); put("expiresAt", e.expiresAt); put("health", e.health)
            })
        }
        atomicWrite(file, org.json.JSONObject().apply {
            put("schema", 3); put("epoch", now()); put("entries", arr)
        }.toString())
    }

    private fun now() = System.currentTimeMillis() / 1000

    private companion object { const val TTL = 86_400L }
}
