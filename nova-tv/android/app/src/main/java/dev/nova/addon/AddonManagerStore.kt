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
    seedJson: String,
    /**
     * Second copy of the installed (non-seed) addons. SharedPreferences alone
     * lost the whole list when one decode failed, which read as "my addons
     * vanished after closing the tab". The file is the recovery path, and it is
     * only ever written from a list we successfully loaded or added to.
     */
    private val backupFile: java.io.File? = null
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val bundled: List<BundledAddon> = runCatching {
        val seeds = json.decodeFromString<SeedAddonsEnvelope>(seedJson).entries
            .filter { AddonTorrentGuard.isSafeManifestUrl(it.manifestUrl) }
        // The two hardcoded primaries lead the list: Eclipsia's own endpoint and
        // the auto-scraper that runs Eclipsia's bundle server-side. They are
        // prepended, never substituted, so the 100 seeded rows keep their ids.
        val primaryUrls = PrimaryAddons.pinned.map { it.manifestUrl.lowercase() }.toSet()
        PrimaryAddons.pinned + seeds.filterNot { it.manifestUrl.lowercase() in primaryUrls }
    }.getOrDefault(PrimaryAddons.pinned)

    /**
     * Where the installed list was loaded from ("prefs", "file", "none").
     * Declared before the flow below: property initialisers run in order, and
     * loadCustom() sets this.
     */
    @Volatile
    private var customSource: String = "none"

    private val _removedIds = MutableStateFlow(loadRemoved())
    val removedIds: StateFlow<Set<String>> = _removedIds.asStateFlow()

    private val _customAddons = MutableStateFlow(loadCustom())
    val customAddons: StateFlow<List<BundledAddon>> = _customAddons.asStateFlow()

    fun bundledCount(): Int = bundled.size

    fun allBundledAndCustom(): List<BundledAddon> = bundled + _customAddons.value

    fun activeAddons(): List<BundledAddon> {
        val removed = _removedIds.value
        // A stored removal of a pin (an older build could write one) is ignored:
        // primaries are always active.
        return allBundledAndCustom()
            .filter { it.id !in removed || PrimaryAddons.isPinned(it.id, it.manifestUrl) }
    }

    fun removedAddons(): List<BundledAddon> {
        val removed = _removedIds.value
        return allBundledAndCustom().filter { it.id in removed }
    }

    fun activeStreamAddons(): List<BundledAddon> =
        activeAddons().filter { it.providesStreams }

    fun isRemoved(id: String): Boolean = id in _removedIds.value

    fun remove(id: String) {
        // A primary source cannot be removed: Eclipsia and the auto-scraper are
        // the only two rows that produced first frames without a native
        // extractor in the 21:15 trace, so a reset must not take them away.
        if (id in PrimaryAddons.pinnedIds) return
        // Keep custom rows in the persisted list as tombstones. Besides making
        // removal immediately effective, this prevents the continuous harvester
        // from discovering and reinstalling the same addon on its next cycle.
        val next = loadRemoved() + id
        _removedIds.value = next
        prefs.edit().putStringSet(KEY_REMOVED, next).apply()
    }

    fun restore(id: String) {
        val next = loadRemoved() - id
        _removedIds.value = next
        prefs.edit().putStringSet(KEY_REMOVED, next).apply()
    }

    fun restoreAll() {
        // Pinned primaries are restored even when a previous build removed them.
        _removedIds.value = emptySet()
        prefs.edit().remove(KEY_REMOVED).apply()
    }

    fun installFromDirectory(addon: BundledAddon): Result<BundledAddon> {
        refreshPersistedState()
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
        val existingCustom = _customAddons.value.firstOrNull {
            it.id == addon.id || it.manifestUrl.equals(url, ignoreCase = true)
        }
        if (existingCustom != null) {
            // Installing a row the user previously removed is an explicit
            // restore, not a duplicate installation.
            restore(existingCustom.id)
            return Result.success(existingCustom)
        }
        val clean = addon.copy(
            manifestUrl = url,
            base = url.substringBefore('?').removeSuffix("/manifest.json"),
            isCustom = true,
            torrentFree = true,
            removable = true
        )
        persistCustom(listOf(clean) + _customAddons.value)
        return Result.success(clean)
    }

    fun installBatch(addons: List<BundledAddon>): Int {
        if (addons.isEmpty()) return 0
        refreshPersistedState()
        val current = _customAddons.value
        val knownKeys = (bundled + current).map { canonicalUrlKey(it.manifestUrl) }.toMutableSet()
        val additions = mutableListOf<BundledAddon>()
        for (a in addons) {
            val url = a.manifestUrl.trim()
            if (!AddonTorrentGuard.isSafeManifestUrl(url)) continue
            if (!AddonTorrentGuard.isNonTorrentMetadata(a.name, a.description, url)) continue
            val key = canonicalUrlKey(url)
            if (a.id in _removedIds.value || key in knownKeys) continue
            knownKeys += key
            additions += a.copy(
                manifestUrl = url,
                base = url.substringBefore('?').removeSuffix("/manifest.json"),
                isCustom = true,
                torrentFree = true,
                removable = true
            )
        }
        if (additions.isNotEmpty()) persistCustom(additions + current)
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
            val torrents = o.optInt("torrents", 0)
            val liveStreams = o.optInt("streams", 0)
            // Configurable addons keep their stub manifest and are installed
            // instead of being discarded when /configure serves an HTML page.
            val needsConfig = o.optBoolean("needsConfig", false)
            // Keep the existing torrent-only rejection, but do not require a
            // stream resource: catalog, metadata and subtitle addons are useful
            // installations too and must not be silently discarded.
            if (torrents > 0 && liveStreams == 0) continue
            val manifestUrl = "$base/manifest.json"
            if (!AddonTorrentGuard.isSafeManifestUrl(manifestUrl)) continue
            val name = o.optString("name").ifBlank { base.removePrefix("https://").substringBefore('/') }
            if (!AddonTorrentGuard.isNonTorrentMetadata(name, "", manifestUrl)) continue
            val rawId = o.optString("id").ifBlank { manifestUrl.lowercase().hashCode().toUInt().toString(16) }
            val score = o.optInt("score", 70).coerceIn(1, 100)
            val providesStreams = AddonTorrentGuard.isWatchableStreamAddon(resources, types) ||
                (resources.any { it.equals("stream", true) } && types.any { it.equals("live_tv", true) })
            val category = when {
                resources.any { it.equals("subtitles", true) } -> "subtitles"
                resources.any { it.equals("catalog", true) || it.equals("meta", true) } -> "catalog"
                providesStreams && types.any { it.equals("anime", true) } -> "anime"
                providesStreams && types.any { it.equals("live_tv", true) } -> "live_tv"
                else -> "http_streams"
            }
            candidates += BundledAddon(
                id = "pool-" + rawId.lowercase().replace(Regex("[^a-z0-9._-]"), "-").take(48) +
                    "-" + manifestUrl.lowercase().hashCode().toUInt().toString(16).take(4),
                name = name.take(60),
                category = category,
                manifestUrl = manifestUrl,
                base = base,
                description = when {
                    providesStreams && liveStreams > 0 -> "Verified by AddonFinder ($liveStreams live streams)"
                    needsConfig -> "Configurable addon — configure inside the addon to unlock streams"
                    else -> "Discovered by AddonFinder"
                },
                providesStreams = providesStreams,
                source = "addon-pool",
                score = if (providesStreams && liveStreams > 0) maxOf(score, 90) else score,
                torrentFree = true,
                removable = true,
                isCustom = true
            )
        }
        // `installed` is what this sync ADDED. Reporting it alone made every
        // later sync look like a regression ("installed=0" during playback
        // right after "installed=27"), so the total is reported beside it.
        val installed = installBatch(candidates)
        val installedTotal = runCatching { activeAddons().size }.getOrDefault(installed)
        val syncAudit = org.json.JSONObject().apply {
            put("pool", arr.length())
            put("eligible", candidates.size)
            put("installed", installed)
            put("installedTotal", installedTotal)
            put("at", System.currentTimeMillis())
        }
        runCatching {
            val dir = java.io.File(context.filesDir, "handoff").apply { mkdirs() }
            java.io.File(dir, "funnel-sync.json").writeText(syncAudit.toString(2))
        }
        dev.nova.tv.data.repo.DiagTrace.log(
            "ADDON_FINDER",
            "sync pool=${arr.length()} eligible=${candidates.size} installed=$installed total=$installedTotal"
        )
        installed
    }.getOrDefault(0)

    fun removeAll(ids: Set<String>) {
        if (ids.isEmpty()) return
        // Batch removal uses the same persistent tombstones as single removal;
        // custom rows remain available for an explicit restore.
        val nextRemoved = loadRemoved() + ids
        _removedIds.value = nextRemoved
        prefs.edit().putStringSet(KEY_REMOVED, nextRemoved).apply()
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
        refreshPersistedState()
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
        val existing = allBundledAndCustom().firstOrNull {
            it.id == id || it.manifestUrl.equals(url, ignoreCase = true)
        }
        if (existing != null) {
            if (existing.id in _removedIds.value) {
                restore(existing.id)
                return Result.success(existing)
            }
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
        persistCustom(listOf(entry) + _customAddons.value)
        return Result.success(entry)
    }

    private fun refreshPersistedState() {
        // Activities and the application harvester can own different store
        // instances over the same preferences file. Merge the latest persisted
        // state before a write so one instance cannot erase another's tombstone.
        _removedIds.value = loadRemoved()
        _customAddons.value = loadCustom()
    }

    private fun loadRemoved(): Set<String> =
        prefs.getStringSet(KEY_REMOVED, emptySet())?.toSet().orEmpty()

    private fun loadCustom(): List<BundledAddon> {
        val fromPrefs = prefs.getString(KEY_CUSTOM, null)
        if (fromPrefs != null) {
            val decoded = runCatching { json.decodeFromString<List<BundledAddon>>(fromPrefs) }.getOrNull()
            if (decoded != null) {
                customSource = "prefs"
                // Keep the file copy in sync so a wiped preference file is recoverable.
                if (decoded.isNotEmpty()) writeBackup(decoded)
                return decoded
            }
            dev.nova.tv.data.repo.DiagTrace.log(
                "ADDONS",
                "custom addon list in preferences did not decode; recovering from file copy"
            )
        }
        val recovered = readBackup()
        if (recovered.isNotEmpty()) {
            customSource = "file"
            prefs.edit().putString(KEY_CUSTOM, json.encodeToString(recovered)).apply()
            dev.nova.tv.data.repo.DiagTrace.log(
                "ADDONS",
                "custom addons recovered=" + recovered.size + " from file copy"
            )
        }
        return recovered
    }

    private fun writeBackup(list: List<BundledAddon>) {
        val file = backupFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = java.io.File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(list))
            if (!tmp.renameTo(file)) {
                file.writeText(json.encodeToString(list))
                tmp.delete()
            }
        }
    }

    private fun readBackup(): List<BundledAddon> {
        val file = backupFile ?: return emptyList()
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<BundledAddon>>(file.readText())
        }.getOrDefault(emptyList())
    }

    /** Single writer for the installed list: preferences *and* the file copy. */
    private fun persistCustom(list: List<BundledAddon>) {
        _customAddons.value = list
        prefs.edit().putString(KEY_CUSTOM, json.encodeToString(list)).apply()
        if (list.isNotEmpty() || customSource == "prefs") writeBackup(list)
    }

    /** True for rows the app installs itself and the viewer may not delete. */
    fun isPinned(addon: BundledAddon): Boolean = PrimaryAddons.isPinned(addon.id, addon.manifestUrl)

    companion object {
        private const val PREFS_NAME = "nova_addons_lane"
        private const val KEY_REMOVED = "removed_ids"
        private const val KEY_CUSTOM = "custom_addons"

        @Volatile
        private var instance: AddonManagerStore? = null

        /**
         * The process-wide store. Four screens and the app used to build their own
         * copy over the same preferences, so a write from one could overwrite a
         * list another had just loaded — one more way installed addons "vanished".
         * Everyone now reads and writes a single instance.
         */
        fun shared(context: Context): AddonManagerStore =
            instance ?: synchronized(this) {
                instance ?: create(context.applicationContext).also { instance = it }
            }

        /** Test/QA hook: forget the singleton (the next [shared] rebuilds it). */
        fun resetShared() {
            synchronized(this) { instance = null }
        }

        fun create(context: Context): AddonManagerStore {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val seedJson = runCatching {
                context.assets.open("nova/seed-addons.json").bufferedReader().use { it.readText() }
            }.getOrDefault("""{"schema":3,"torrentFree":true,"count":0,"entries":[]}""")
            return AddonManagerStore(
                prefs = prefs,
                seedJson = seedJson,
                backupFile = java.io.File(context.filesDir, "finder-addon/custom-addons.json")
            ).apply {
                // Never drop the primaries, no matter what an older build wrote.
                _removedIds.value = loadRemoved() - PrimaryAddons.pinnedIds
                syncFromFinderPool(context)
                dev.nova.tv.data.repo.DiagTrace.log(
                    "ADDONS",
                    "lane store: bundled=" + bundled.size + " custom=" + _customAddons.value.size +
                        " source=" + customSource + " pinned=" + PrimaryAddons.pinnedIds.size
                )
            }
        }
    }
}
