package dev.nova.tv.data.repo

import android.content.SharedPreferences
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.NativeServers
import dev.nova.tv.finder.website.BuiltInWebsites
import dev.nova.tv.finder.website.SavedWebsite
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** What a Continue Watching card needs, and where to resume. */
@Serializable
data class WatchProgress(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val background: String? = null,
    val season: Int = 0,
    val episode: Int = 0,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val updatedAt: Long = 0
) {
    val fraction: Float get() = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

    /** Within the last 5 % (credits) counts as finished. */
    val finished: Boolean get() = durationMs > 0 && positionMs >= durationMs * 0.95

    fun toMeta() = MetaPreview(id = id, type = type, name = name, poster = poster, background = background)
}

@Serializable
data class SavedTitle(val id: String, val type: String, val name: String, val poster: String? = null, val background: String? = null) {
    fun toMeta() = MetaPreview(id = id, type = type, name = name, poster = poster, background = background)
}

/** The source family that last played a series, so the next episode starts there. */
@Serializable
data class LastSource(val titleId: String, val bingeGroup: String? = null, val sourceBase: String = "")

/**
 * A direct-media source imported for one exact title/episode by the
 * Details Title finder (e.g. an m3u8 resolved from the locked TMDB id).
 * Persisted until the viewer removes it; resolves as a primary-tier
 * server stream for that title (see SourceEngine).
 */
@Serializable
data class DirectSource(
    val titleKey: String,
    val url: String,
    val label: String,
    val referer: String? = null
)

@Serializable
private data class IdRecord(val id: String)

@Serializable
private data class NativeHealthRecord(val id: String, val strikes: Int, val lastCheckedMs: Long)

@Serializable
private data class SiteHealthRecord(val hostKey: String, val strikes: Int, val lastCheckedMs: Long)

@Serializable
private data class WebsiteRecord(val url: String, val name: String, val templates: List<String> = emptyList())

/**
 * ZeroPlay's library features on the device: Continue Watching, My List, the
 * last good source per series, and the user's websites. One JSON value per
 * list in SharedPreferences; nothing here needs an account.
 */
class LibraryStore(private val prefs: SharedPreferences) {

    private val json = Json { ignoreUnknownKeys = true }

    private val _progress = MutableStateFlow(read(KEY_PROGRESS, WatchProgress.serializer()))
    val progress: StateFlow<List<WatchProgress>> = _progress.asStateFlow()

    private val _myList = MutableStateFlow(read(KEY_LIST, SavedTitle.serializer()))
    val myList: StateFlow<List<SavedTitle>> = _myList.asStateFlow()

    private val _websites = MutableStateFlow(
        read(KEY_SITES, WebsiteRecord.serializer()).map { SavedWebsite(it.url, it.name, it.templates) }
    )
    val websites: StateFlow<List<SavedWebsite>> = _websites.asStateFlow()

    private val _directSources = MutableStateFlow(read(KEY_DIRECT, DirectSource.serializer()))
    val directSources: StateFlow<List<DirectSource>> = _directSources.asStateFlow()

    // Native servers (hardcoded providers): removals tombstone by id and
    // the health sweep auto-removes ids that stay dead (see NativeServerHealth).
    private val _removedNative = MutableStateFlow(
        read(KEY_NATIVE_REMOVED, IdRecord.serializer()).map { it.id }.toSet()
    )
    private val _deadNative = MutableStateFlow(
        read(KEY_NATIVE_DEAD, IdRecord.serializer()).map { it.id }.toSet()
    )
    private val nativeHealth = read(KEY_NATIVE_HEALTH, NativeHealthRecord.serializer())
        .associateBy { it.id }.toMutableMap()

    // Built-in native SITES (FMHY directory): tombstones + dead set + strikes,
    // same lifecycle as providers above (see BuiltInHealth).
    private val _removedSites = MutableStateFlow(
        read(KEY_SITES_REMOVED, IdRecord.serializer()).map { it.id }.toSet()
    )
    private val _deadSites = MutableStateFlow(
        read(KEY_SITES_DEAD, IdRecord.serializer()).map { it.id }.toSet()
    )
    private val siteHealth = read(KEY_SITES_HEALTH, SiteHealthRecord.serializer())
        .associateBy { it.hostKey }.toMutableMap()

    private val lastSources = read(KEY_LAST, LastSource.serializer()).associateBy { it.titleId }.toMutableMap()

    // -- continue watching -------------------------------------------------

    fun continueWatching(): List<WatchProgress> =
        _progress.value.filter { !it.finished && it.positionMs > MIN_POSITION_MS }.sortedByDescending { it.updatedAt }

    fun progressFor(id: String, season: Int = 0, episode: Int = 0): WatchProgress? =
        _progress.value.firstOrNull { it.id == id && it.season == season && it.episode == episode }

    fun saveProgress(p: WatchProgress) {
        if (p.positionMs < MIN_POSITION_MS && !p.finished) return
        // One entry per title: a series shows its latest episode.
        val next = listOf(p.copy(updatedAt = System.currentTimeMillis())) + _progress.value.filterNot { it.id == p.id }
        _progress.value = next.take(MAX_PROGRESS)
        write(KEY_PROGRESS, WatchProgress.serializer(), _progress.value)
    }

    fun removeProgress(id: String) {
        _progress.value = _progress.value.filterNot { it.id == id }
        write(KEY_PROGRESS, WatchProgress.serializer(), _progress.value)
    }

    // -- my list -------------------------------------------------------------

    fun inList(id: String) = _myList.value.any { it.id == id }

    fun toggleList(meta: MetaPreview): Boolean {
        val present = inList(meta.id)
        _myList.value = if (present) _myList.value.filterNot { it.id == meta.id }
        else listOf(SavedTitle(meta.id, meta.type, meta.name, meta.poster, meta.background)) + _myList.value
        write(KEY_LIST, SavedTitle.serializer(), _myList.value)
        return !present
    }

    // -- last source -----------------------------------------------------------

    fun lastSource(titleId: String): LastSource? = lastSources[titleId.substringBefore(':')]

    fun saveLastSource(titleId: String, bingeGroup: String?, sourceBase: String) {
        val key = titleId.substringBefore(':')
        lastSources[key] = LastSource(key, bingeGroup, sourceBase)
        write(KEY_LAST, LastSource.serializer(), lastSources.values.toList().takeLast(MAX_PROGRESS))
    }

    // -- websites --------------------------------------------------------------

    fun addWebsite(site: SavedWebsite) {
        _websites.value = _websites.value.filterNot { sameHost(it.url, site.url) } + site
        persistSites()
        // Manually (re-)adding a built-in host lifts its removal/dead marks.
        val key = BuiltInWebsites.hostKey(site.url)
        if (key in _removedSites.value || key in _deadSites.value) {
            _removedSites.value = _removedSites.value - key
            _deadSites.value = _deadSites.value - key
            siteHealth.remove(key)
            persistSiteState()
        }
    }

    fun removeWebsite(url: String) {
        _websites.value = _websites.value.filterNot { it.url == url }
        persistSites()
    }

    private fun persistSites() =
        write(KEY_SITES, WebsiteRecord.serializer(), _websites.value.map { WebsiteRecord(it.url, it.name, it.templates) })

    private fun sameHost(a: String, b: String) = runCatching {
        java.net.URI(a).host.removePrefix("www.").equals(java.net.URI(b).host.removePrefix("www."), true)
    }.getOrDefault(false)

    // -- imported direct sources (Details Title finder) --------------------

    /**
     * Stable key for one title/episode: the TMDB id when the meta carries
     * one, else the meta id as-is. Series keys pin season+episode because
     * imported URLs resolve one exact episode.
     */
    fun directKey(meta: MetaPreview, season: Int, episode: Int): String {
        val base = meta.moviedbId?.toString() ?: meta.id
        return if (meta.isSeries) {
            "$base:s${season.coerceAtLeast(1)}e${episode.coerceAtLeast(1)}"
        } else {
            base
        }
    }

    fun directSourcesFor(key: String): List<DirectSource> =
        _directSources.value.filter { it.titleKey == key }

    /** Imports [incoming] for [key] (deduped by URL); returns the new count. */
    fun addDirectSources(key: String, incoming: List<DirectSource>): Int {
        val existing = _directSources.value
            .filter { it.titleKey == key }
            .mapTo(HashSet()) { it.url }
        val fresh = incoming.filter { it.url !in existing }.distinctBy { it.url }
        if (fresh.isEmpty()) return 0
        _directSources.value = (_directSources.value + fresh).takeLast(MAX_DIRECT)
        write(KEY_DIRECT, DirectSource.serializer(), _directSources.value)
        return fresh.size
    }

    fun removeDirectSource(key: String, url: String) {
        _directSources.value = _directSources.value.filterNot { it.titleKey == key && it.url == url }
        write(KEY_DIRECT, DirectSource.serializer(), _directSources.value)
    }

    // -- native servers (hardcoded providers) -----------------------------

    /** Providers currently offered: not user-removed, not auto-dead. */
    fun effectiveNativeProviders(): List<NativeProvider> =
        NativeServers.ALL.filter { it.id !in _removedNative.value && it.id !in _deadNative.value }

    /** Providers the health sweep should probe (all but user-removed). */
    fun nativeSweepTargets(): List<NativeProvider> =
        NativeServers.ALL.filter { it.id !in _removedNative.value }

    fun removeNativeProvider(id: String) {
        _removedNative.value = _removedNative.value + id
        persistNativeState()
    }

    fun lastNativeSweepMs(): Long = prefs.getLong(KEY_NATIVE_SWEEP, 0L)

    /**
     * Records one health sweep: alive clears strikes (and any dead mark);
     * two consecutive dead sweeps auto-remove the provider.
     */
    fun recordNativeSweep(alive: Map<String, Boolean>, nowMs: Long) {
        val dead = _deadNative.value.toMutableSet()
        for ((id, ok) in alive) {
            val strikes = if (ok) 0 else (nativeHealth[id]?.strikes ?: 0) + 1
            nativeHealth[id] = NativeHealthRecord(id, strikes, nowMs)
            if (ok) dead -= id else if (strikes >= 2) dead += id
        }
        _deadNative.value = dead
        prefs.edit().putLong(KEY_NATIVE_SWEEP, nowMs).apply()
        persistNativeState()
    }

    private fun persistNativeState() {
        write(KEY_NATIVE_REMOVED, IdRecord.serializer(), _removedNative.value.map { IdRecord(it) })
        write(KEY_NATIVE_DEAD, IdRecord.serializer(), _deadNative.value.map { IdRecord(it) })
        write(KEY_NATIVE_HEALTH, NativeHealthRecord.serializer(), nativeHealth.values.toList())
    }

    // -- built-in native sites (FMHY directory) ---------------------------

    /** Hardcoded sites currently offered: not removed, not auto-dead, not shadowed by a user site. */
    fun builtInSites(): List<SavedWebsite> {
        val userHosts = _websites.value.mapTo(HashSet()) { BuiltInWebsites.hostKey(it.url) }
        return BuiltInWebsites.sites().filter { site ->
            val key = BuiltInWebsites.hostKey(site.url)
            key !in userHosts && key !in _removedSites.value && key !in _deadSites.value
        }
    }

    /** Everything searched/listed as a website server: yours first, then built-ins. */
    fun effectiveWebsites(): List<SavedWebsite> = _websites.value + builtInSites()

    /** Built-in sites the health sweep should probe (all but user-removed). */
    fun builtInSiteSweepTargets(): List<SavedWebsite> =
        BuiltInWebsites.sites().filter { BuiltInWebsites.hostKey(it.url) !in _removedSites.value }

    /**
     * Removes a website listing entry: built-ins are tombstoned by host
     * (they live in code, so removal is remembered state); user sites
     * are deleted outright.
     */
    fun removeServer(url: String) {
        if (BuiltInWebsites.isBuiltIn(url)) {
            _removedSites.value = _removedSites.value + BuiltInWebsites.hostKey(url)
            persistSiteState()
        }
        removeWebsite(url)
    }

    fun lastSiteSweepMs(): Long = prefs.getLong(KEY_SITES_SWEEP, 0L)

    /**
     * Records one site health sweep: alive clears strikes (and any dead
     * mark); two consecutive dead sweeps auto-remove the site.
     */
    fun recordSiteSweep(alive: Map<String, Boolean>, nowMs: Long) {
        val dead = _deadSites.value.toMutableSet()
        for ((key, ok) in alive) {
            val strikes = if (ok) 0 else (siteHealth[key]?.strikes ?: 0) + 1
            siteHealth[key] = SiteHealthRecord(key, strikes, nowMs)
            if (ok) dead -= key else if (strikes >= 2) dead += key
        }
        _deadSites.value = dead
        prefs.edit().putLong(KEY_SITES_SWEEP, nowMs).apply()
        persistSiteState()
    }

    private fun persistSiteState() {
        write(KEY_SITES_REMOVED, IdRecord.serializer(), _removedSites.value.map { IdRecord(it) })
        write(KEY_SITES_DEAD, IdRecord.serializer(), _deadSites.value.map { IdRecord(it) })
        write(KEY_SITES_HEALTH, SiteHealthRecord.serializer(), siteHealth.values.toList())
    }

    fun clear() {
        prefs.edit().remove(KEY_PROGRESS).remove(KEY_LIST).remove(KEY_LAST).remove(KEY_SITES).remove(KEY_DIRECT)
            .remove(KEY_NATIVE_REMOVED).remove(KEY_NATIVE_DEAD).remove(KEY_NATIVE_HEALTH).remove(KEY_NATIVE_SWEEP)
            .remove(KEY_SITES_REMOVED).remove(KEY_SITES_DEAD).remove(KEY_SITES_HEALTH).remove(KEY_SITES_SWEEP).apply()
        _progress.value = emptyList(); _myList.value = emptyList(); _websites.value = emptyList(); _directSources.value = emptyList(); lastSources.clear()
        _removedNative.value = emptySet(); _deadNative.value = emptySet(); nativeHealth.clear()
        _removedSites.value = emptySet(); _deadSites.value = emptySet(); siteHealth.clear()
    }

    private fun <T> read(key: String, serializer: kotlinx.serialization.KSerializer<T>): List<T> =
        prefs.getString(key, null)?.let { runCatching { json.decodeFromString(ListSerializer(serializer), it) }.getOrNull() }.orEmpty()

    private fun <T> write(key: String, serializer: kotlinx.serialization.KSerializer<T>, value: List<T>) {
        prefs.edit().putString(key, json.encodeToString(ListSerializer(serializer), value)).apply()
    }

    companion object {
        private const val KEY_PROGRESS = "library_progress"
        private const val KEY_LIST = "library_my_list"
        private const val KEY_LAST = "library_last_source"
        private const val KEY_SITES = "library_websites"
        private const val KEY_DIRECT = "library_direct_sources"
        private const val KEY_NATIVE_REMOVED = "library_native_removed"
        private const val KEY_NATIVE_DEAD = "library_native_dead"
        private const val KEY_NATIVE_HEALTH = "library_native_health"
        private const val KEY_NATIVE_SWEEP = "library_native_sweep"
        private const val KEY_SITES_REMOVED = "library_sites_removed"
        private const val KEY_SITES_DEAD = "library_sites_dead"
        private const val KEY_SITES_HEALTH = "library_sites_health"
        private const val KEY_SITES_SWEEP = "library_sites_sweep"

        private const val MAX_PROGRESS = 60
        private const val MAX_DIRECT = 200
        private const val MIN_POSITION_MS = 30_000L
    }
}
