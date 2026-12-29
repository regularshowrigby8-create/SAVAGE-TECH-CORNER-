package dev.nova.addon

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Isolated persistence for the 100 hardcoded removable non-torrent addons
 * (`assets/nova/seed-addons.json`) plus user-added custom HTTPS manifest URLs.
 *
 * Uses its own `nova_addons_lane` preferences file — ZERO shared state with
 * `LibraryStore`, `DynamicServerPoolEngine`, or `SupabaseSourcesClient`.
 */
class AddonManagerStore(
    private val prefs: SharedPreferences,
    seedJson: String
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val bundled: List<BundledAddon> = runCatching {
        json.decodeFromString<SeedAddonsEnvelope>(seedJson).entries
            .filter { AddonTorrentGuard.isSafeManifestUrl(it.manifestUrl) }
    }.getOrDefault(emptyList())

    private val _removedIds = MutableStateFlow(loadRemoved())
    val removedIds: StateFlow<Set<String>> = _removedIds.asStateFlow()

    private val _customAddons = MutableStateFlow(loadCustom())
    val customAddons: StateFlow<List<BundledAddon>> = _customAddons.asStateFlow()

    fun bundledCount(): Int = bundled.size

    fun allBundledAndCustom(): List<BundledAddon> = bundled + _customAddons.value

    fun activeAddons(): List<BundledAddon> {
        val removed = _removedIds.value
        return allBundledAndCustom().filter { it.id !in removed }
    }

    fun removedAddons(): List<BundledAddon> {
        val removed = _removedIds.value
        return bundled.filter { it.id in removed }
    }

    fun activeStreamAddons(): List<BundledAddon> =
        activeAddons().filter { it.providesStreams }

    fun isRemoved(id: String): Boolean = id in _removedIds.value

    fun remove(id: String) {
        val customList = _customAddons.value
        if (customList.any { it.id == id }) {
            val next = customList.filterNot { it.id == id }
            _customAddons.value = next
            prefs.edit().putString(KEY_CUSTOM, json.encodeToString(next)).apply()
            return
        }
        val next = _removedIds.value + id
        _removedIds.value = next
        prefs.edit().putStringSet(KEY_REMOVED, next).apply()
    }

    fun restore(id: String) {
        val next = _removedIds.value - id
        _removedIds.value = next
        prefs.edit().putStringSet(KEY_REMOVED, next).apply()
    }

    fun restoreAll() {
        _removedIds.value = emptySet()
        prefs.edit().remove(KEY_REMOVED).apply()
    }

    fun installFromDirectory(addon: BundledAddon): Result<BundledAddon> {
        val url = addon.manifestUrl.trim()
        if (!AddonTorrentGuard.isSafeManifestUrl(url)) {
            return Result.failure(IllegalArgumentException("Only HTTPS non-torrent /manifest.json URLs are allowed."))
        }
        if (!AddonTorrentGuard.isNonTorrentMetadata(addon.name, addon.description, url)) {
            return Result.failure(IllegalArgumentException("Torrent/debrid addons are blocked."))
        }
        // If it's a bundled addon that was removed, simply restore it.
        if (bundled.any { it.id == addon.id || it.manifestUrl.equals(url, ignoreCase = true) }) {
            val match = bundled.first { it.id == addon.id || it.manifestUrl.equals(url, ignoreCase = true) }
            restore(match.id)
            return Result.success(match)
        }
        if (_customAddons.value.any { it.id == addon.id || it.manifestUrl.equals(url, ignoreCase = true) }) {
            return Result.failure(IllegalArgumentException("Addon already installed."))
        }
        val clean = addon.copy(
            manifestUrl = url,
            base = url.substringBefore('?').removeSuffix("/manifest.json"),
            isCustom = true,
            torrentFree = true,
            removable = true
        )
        val next = listOf(clean) + _customAddons.value
        _customAddons.value = next
        prefs.edit().putString(KEY_CUSTOM, json.encodeToString(next)).apply()
        return Result.success(clean)
    }

    fun installBatch(addons: List<BundledAddon>): Int {
        if (addons.isEmpty()) return 0
        val current = _customAddons.value
        val knownKeys = (bundled + current).map { canonicalUrlKey(it.manifestUrl) }.toMutableSet()
        val additions = mutableListOf<BundledAddon>()
        for (a in addons) {
            val url = a.manifestUrl.trim()
            if (!AddonTorrentGuard.isSafeManifestUrl(url)) continue
            if (!AddonTorrentGuard.isNonTorrentMetadata(a.name, a.description, url)) continue
            val key = canonicalUrlKey(url)
            if (key in knownKeys) continue
            knownKeys += key
            additions += a.copy(
                manifestUrl = url,
                base = url.substringBefore('?').removeSuffix("/manifest.json"),
                isCustom = true,
                torrentFree = true,
                removable = true
            )
        }
        if (additions.isNotEmpty()) {
            val next = additions + current
            _customAddons.value = next
            prefs.edit().putString(KEY_CUSTOM, json.encodeToString(next)).apply()
        }
        return additions.size
    }

    /**
     * Imports live, verified stream addons discovered by the old purple-app
     * `dev.nova.finder.addon.AddonFinder` from `filesDir/finder-addon/addon-pool.json`.
     * Without this bridge, harvested pool entries were never queried on titles.
     */
    fun syncFromFinderPool(context: Context): Int = runCatching {
        val poolFile = java.io.File(context.filesDir, "finder-addon/addon-pool.json")
        if (!poolFile.exists()) return@runCatching 0
        val root = org.json.JSONObject(poolFile.readText())
        val arr = root.optJSONArray("entries") ?: return@runCatching 0
        val candidates = mutableListOf<BundledAddon>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val base = o.optString("base").trim().trimEnd('/')
            if (!base.startsWith("https://")) continue
            val resArr = o.optJSONArray("resources")
            val resources = if (resArr != null) {
                (0 until resArr.length()).map { resArr.optString(it) }
            } else emptyList()
            val typesArr = o.optJSONArray("types")
            val types = if (typesArr != null) {
                (0 until typesArr.length()).map { typesArr.optString(it) }
            } else emptyList()
            if (!AddonTorrentGuard.isWatchableStreamAddon(resources, types)) continue
            val torrents = o.optInt("torrents", 0)
            val liveStreams = o.optInt("streams", 0)
            if (torrents > 0 && liveStreams == 0) continue
            val manifestUrl = "$base/manifest.json"
            val name = o.optString("name").ifBlank { base.removePrefix("https://").substringBefore('/') }
            val rawId = o.optString("id").ifBlank { manifestUrl.lowercase().hashCode().toUInt().toString(16) }
            val score = o.optInt("score", 70).coerceIn(1, 100)
            candidates += BundledAddon(
                id = "pool-" + rawId.lowercase().replace(Regex("[^a-z0-9._-]"), "-").take(48) +
                    "-" + manifestUrl.lowercase().hashCode().toUInt().toString(16).take(4),
                name = name.take(60),
                category = if (types.any { it.equals("anime", true) }) "anime" else "http_streams",
                manifestUrl = manifestUrl,
                base = base,
                description = if (liveStreams > 0) "Verified by AddonFinder ($liveStreams live streams)" else "Discovered by AddonFinder",
                providesStreams = true,
                source = "addon-pool",
                score = if (liveStreams > 0) maxOf(score, 90) else score,
                torrentFree = true,
                removable = true,
                isCustom = true
            )
        }
        installBatch(candidates)
    }.getOrDefault(0)

    fun removeAll(ids: Set<String>) {
        if (ids.isEmpty()) return
        val nextCustom = _customAddons.value.filterNot { it.id in ids }
        if (nextCustom.size != _customAddons.value.size) {
            _customAddons.value = nextCustom
            prefs.edit().putString(KEY_CUSTOM, json.encodeToString(nextCustom)).apply()
        }
        val bundledIds = bundled.map { it.id }.toSet()
        val toMarkRemoved = ids.intersect(bundledIds)
        if (toMarkRemoved.isNotEmpty()) {
            val nextRemoved = _removedIds.value + toMarkRemoved
            _removedIds.value = nextRemoved
            prefs.edit().putStringSet(KEY_REMOVED, nextRemoved).apply()
        }
    }

    private fun canonicalUrlKey(url: String): String =
        url.trim().substringBefore('?').lowercase().trimEnd('/')

    /**
     * Installation state for a directory row. The optional snapshots are important:
     * Compose must read the collected StateFlow values as inputs, rather than
     * reading StateFlow.value inside a lazy item and missing the recomposition.
     */
    fun isInstalled(
        manifestUrl: String,
        custom: List<BundledAddon> = _customAddons.value,
        removed: Set<String> = _removedIds.value
    ): Boolean {
        val target = canonicalUrlKey(manifestUrl)
        return (bundled + custom).any {
            it.id !in removed && canonicalUrlKey(it.manifestUrl) == target
        }
    }

    fun addCustom(name: String, rawManifestUrl: String): Result<BundledAddon> {
        val url = rawManifestUrl.trim()
        if (!AddonTorrentGuard.isSafeManifestUrl(url)) {
            return Result.failure(IllegalArgumentException("Only HTTPS non-torrent /manifest.json URLs are allowed."))
        }
        val cleanName = name.trim().ifBlank {
            url.removePrefix("https://").substringBefore('/').take(32)
        }
        if (!AddonTorrentGuard.isNonTorrentMetadata(cleanName, "", url)) {
            return Result.failure(IllegalArgumentException("Torrent/debrid addons are blocked."))
        }
        val id = "custom-" + url.lowercase().hashCode().toUInt().toString(16)
        if (allBundledAndCustom().any { it.id == id || it.manifestUrl.equals(url, ignoreCase = true) }) {
            return Result.failure(IllegalArgumentException("Addon already installed."))
        }
        val entry = BundledAddon(
            id = id,
            name = cleanName,
            category = "http_streams",
            manifestUrl = url,
            base = url.removeSuffix("/manifest.json"),
            description = "Custom non-torrent HTTPS addon",
            providesStreams = true,
            source = "custom",
            score = 80,
            torrentFree = true,
            removable = true,
            isCustom = true
        )
        val next = listOf(entry) + _customAddons.value
        _customAddons.value = next
        prefs.edit().putString(KEY_CUSTOM, json.encodeToString(next)).apply()
        return Result.success(entry)
    }

    private fun loadRemoved(): Set<String> =
        prefs.getStringSet(KEY_REMOVED, emptySet())?.toSet().orEmpty()

    private fun loadCustom(): List<BundledAddon> {
        val raw = prefs.getString(KEY_CUSTOM, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<BundledAddon>>(raw) }.getOrDefault(emptyList())
    }

    companion object {
        private const val PREFS_NAME = "nova_addons_lane"
        private const val KEY_REMOVED = "removed_ids"
        private const val KEY_CUSTOM = "custom_addons"

        fun create(context: Context): AddonManagerStore {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val seedJson = runCatching {
                context.assets.open("nova/seed-addons.json").bufferedReader().use { it.readText() }
            }.getOrDefault("""{"schema":3,"torrentFree":true,"count":0,"entries":[]}""")
            return AddonManagerStore(prefs, seedJson).apply {
                syncFromFinderPool(context)
            }
        }
    }
}
