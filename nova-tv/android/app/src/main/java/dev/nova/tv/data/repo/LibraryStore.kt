package dev.nova.tv.data.repo

import android.content.SharedPreferences
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.finder.CatalogueIdentity
import dev.nova.tv.finder.DirectoryKind
import dev.nova.tv.finder.ServerDirectoryBuilder
import dev.nova.tv.finder.ServerDirectoryEntry
import dev.nova.tv.finder.ServerDirectorySnapshot
import dev.nova.tv.finder.plugin.PluginRegistry
import dev.nova.tv.finder.website.SiteHost
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.NativeServers
import dev.nova.tv.finder.website.ServerEntry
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
    val referer: String? = null,
    /** Epoch ms of last verified import; 0 on pre-existing entries (treated stale). */
    val createdAt: Long = 0,
    /** Full playback headers from the resolving extractor (§58);
     *  empty on legacy imports (referer + UA are synthesized instead). */
    val headers: Map<String, String> = emptyMap(),
    /** Subtitles the resolving extractor carried with the media (§58). */
    val subtitles: List<SubtitleRef> = emptyList(),
    /** Consecutive playback/probe failures since verification (§51). */
    val failures: Int = 0,
    val lastFailureAt: Long = 0
)

/**
 * A remembered verdict for one (title, server) pair (§51): the matched
 * title page is the durable asset — direct media links expire, pages are
 * re-checked on open. Status: bound, page_no_media, miss, timeout, failed.
 */
@Serializable
data class ServerBinding(
    val identityKey: String,
    val serverKey: String,
    val pageUrl: String? = null,
    val score: Int = 0,
    val status: String = "miss",
    val checkedAt: Long = 0,
    val expiresAt: Long = 0,
    val failures: Int = 0
)

/** Per-host track record feeding wave ordering (§51). */
@Serializable
data class SiteYield(
    val hostKey: String,
    val attempts: Int = 0,
    val matches: Int = 0,
    val playable: Int = 0,
    val lastSuccessAt: Long = 0
)

@Serializable
private data class IdRecord(val id: String)

@Serializable
private data class NativeHealthRecord(val id: String, val strikes: Int, val lastCheckedMs: Long)

@Serializable
private data class SiteHealthRecord(val hostKey: String, val strikes: Int, val lastCheckedMs: Long)

@Serializable
private data class ServerHealthRecord(val domain: String, val strikes: Int, val lastCheckedMs: Long)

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

    private val _userWebsites = MutableStateFlow(
        read(KEY_SITES, WebsiteRecord.serializer()).map { SavedWebsite(it.url, it.name, it.templates) }
    )
    /** Built-in sites the viewer has removed, by host key. */
    private val _removedBuiltins = MutableStateFlow(
        read(KEY_BUILTIN_REMOVED, IdRecord.serializer()).map { it.id }.toSet()
    )
    private val _deadSites = MutableStateFlow(
        read(KEY_SITES_DEAD, IdRecord.serializer()).map { it.id }.toSet()
    )
    private val siteHealth = read(KEY_SITES_HEALTH, SiteHealthRecord.serializer())
        .associateBy { it.hostKey }.toMutableMap()
    // What the engine searches: user-added sites only (§58 B2 removed the
    // bundled website directory; do not fabricate entries here).
    private val _websites = MutableStateFlow(mergedWebsites())
    val websites: StateFlow<List<SavedWebsite>> = _websites.asStateFlow()

    private fun mergedWebsites(): List<SavedWebsite> {
        return _userWebsites.value
    }

    private fun syncWebsites() {
        _websites.value = mergedWebsites()
        refreshServerDirectory()
    }

    /** Sites the viewer added themselves. */
    fun userWebsites(): List<SavedWebsite> = _userWebsites.value

    /** Active built-in sites (not removed, not shadowed by a user site). */
    fun builtinWebsites(): List<SavedWebsite> =
        _websites.value.filter { site ->
            _userWebsites.value.none { it.url == site.url } &&
                SiteHost.hostKey(site.url) !in _deadSites.value
        }

    /** What a resolve searches: the viewer's sites, then built-ins up to the cap. */
    fun searchableWebsites(titleKey: String? = null): List<SavedWebsite> {
        val alive = builtinWebsites()
        val picked = if (alive.size <= MAX_BUILTIN_SEARCH) {
            alive
        } else {
            // The FMHY top always goes first; the rest rotate by title so
            // different titles search different slices of the long tail
            // instead of the same first sixty forever.
            val head = alive.take(BUILTIN_HEAD)
            val rest = alive.drop(BUILTIN_HEAD)
            val want = (MAX_BUILTIN_SEARCH - head.size).coerceAtLeast(0)
            val start = if (titleKey == null || rest.isEmpty()) 0 else Math.floorMod(titleKey.hashCode(), rest.size)
            head + (0 until want).map { rest[(start + it) % rest.size] }
        }
        return (_userWebsites.value + picked).distinctBy { it.url }
    }

    // -- title-to-server bindings + site yield (§51) -------------------------
    // The matched title page is the durable asset: direct media expires,
    // the page binding lets the next open re-check one known page instead
    // of re-searching 120 sites, and fresh misses keep fast opens fast.

    fun bindingsFor(identity: CatalogueIdentity): List<ServerBinding> =
        _serverBindings.value.filter { it.identityKey in identity.legacyKeys }

    fun positiveBindings(identity: CatalogueIdentity): List<ServerBinding> {
        val now = System.currentTimeMillis()
        return bindingsFor(identity).filter {
            it.status == "bound" ||
                (it.status == "page_no_media" && (it.expiresAt <= 0L || it.expiresAt > now))
        }
    }

    fun freshMissServerKeys(
        identity: CatalogueIdentity,
        nowMs: Long = System.currentTimeMillis()
    ): Set<String> = bindingsFor(identity)
        .filter {
            it.status in setOf("miss", "timeout", "failed") &&
                it.expiresAt > nowMs
        }
        .mapTo(HashSet()) { it.serverKey }

    fun recordServerBindings(incoming: List<ServerBinding>) {
        if (incoming.isEmpty()) return
        val byKey = _serverBindings.value.associateBy {
            it.identityKey + "|" + it.serverKey
        }.toMutableMap()

        incoming.forEach { binding ->
            byKey[binding.identityKey + "|" + binding.serverKey] = binding
        }

        _serverBindings.value = byKey.values
            .sortedBy { it.checkedAt }
            .takeLast(MAX_SERVER_BINDINGS)
        write(KEY_SERVER_BINDINGS, ServerBinding.serializer(), _serverBindings.value)
    }

    fun recordSiteOutcomes(outcomes: List<SiteYield>) {
        if (outcomes.isEmpty()) return
        val byHost = _siteYields.value.associateBy { it.hostKey }.toMutableMap()

        outcomes.forEach { outcome ->
            val old = byHost[outcome.hostKey] ?: SiteYield(outcome.hostKey)
            byHost[outcome.hostKey] = old.copy(
                attempts = old.attempts + outcome.attempts,
                matches = old.matches + outcome.matches,
                playable = old.playable + outcome.playable,
                lastSuccessAt = maxOf(old.lastSuccessAt, outcome.lastSuccessAt)
            )
        }

        _siteYields.value = byHost.values.toList()
        write(KEY_SITE_YIELDS, SiteYield.serializer(), _siteYields.value)
    }

    fun siteYieldScore(hostKey: String): Double {
        val yield = _siteYields.value.firstOrNull { it.hostKey == hostKey }
            ?: return 0.0
        return (yield.playable * 3.0 + yield.matches + 1.0) /
            (yield.attempts + 4.0)
    }

    /**
     * Ordered searchable-site waves (§51): user sites first, then proven
     * sites (yield-ranked), catalogue order as tie-breaker. Bound hosts and
     * fresh misses are excluded (a deep sweep with forceRetry ignores fresh
     * misses but still skips bound hosts — their exact pages already ran).
     * Disabled plugins never enter a wave. Fast = two waves of 24; deep =
     * the whole ordered list in waves of 24.
     */
    fun serverSiteWaves(
        identity: CatalogueIdentity,
        deep: Boolean,
        forceRetry: Boolean
    ): List<List<SavedWebsite>> {
        val freshMisses = if (forceRetry) {
            emptySet()
        } else {
            freshMissServerKeys(identity)
        }
        val boundHosts = positiveBindings(identity)
            .map { it.serverKey.removePrefix("site:") }
            .toSet()

        val builtins = builtinWebsites()
            .withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<SavedWebsite>> {
                    siteYieldScore(SiteHost.hostKey(it.value.url))
                }.thenBy { it.index }
            )
            .map { it.value }

        val ordered = (_userWebsites.value + builtins)
            .distinctBy { SiteHost.hostKey(it.url) }
            .filter { site ->
                val host = SiteHost.hostKey(site.url)
                host !in boundHosts &&
                    PluginRegistry.sitePluginId(site.url) !in freshMisses &&
                    !isPluginDisabled(PluginRegistry.sitePluginId(site.url))
            }

        return if (deep) {
            ordered.chunked(24)
        } else {
            listOf(ordered.take(24), ordered.drop(24).take(24))
                .filter { it.isNotEmpty() }
        }
    }

    // -- unified server directory (§53 hybrid wiring) -----------------------
    // Generated locally from the fleet (natives + sites + embed hosts),
    // merged over the persisted snapshot doc-style: tombstones delete,
    // incoming wins, version advances only on real change. Instant
    // publish on startup comes from the persisted copy; refresh runs
    // behind it whenever the fleet mutates.

    fun refreshServerDirectory() {
        val incoming = ServerDirectoryBuilder.fromFleet(
            natives = effectiveNativeProviders(),
            userSites = userWebsites(),
            builtinSites = builtinWebsites(),
            embedHosts = effectiveServers()
        )
        val deleted = buildSet {
            _removedNative.value.forEach { add("native:$it") }
            _deadNative.value.forEach { add("native:$it") }
            _removedBuiltins.value.forEach { add("site:$it") }
            _deadSites.value.forEach { add("site:$it") }
            _removedServers.value.forEach { add("embed:$it") }
            _deadServers.value.forEach { add("embed:$it") }
        }
        val merged = ServerDirectoryBuilder.merge(_serverDirectory.value, incoming, deleted)
        val current = _serverDirectory.value
        if (merged.entries == current.entries && merged.version == current.version) return
        _serverDirectory.value = merged
        write(KEY_DIRECTORY, ServerDirectoryEntry.serializer(), merged.entries)
        prefs.edit()
            .putLong(KEY_DIRECTORY_VERSION, merged.version)
            .putLong(KEY_DIRECTORY_AT, merged.generatedAtEpochMs)
            .apply()
    }

    /** (native, site, embed-host) enabled counts for diagnostics (§53). */
    fun directoryCounts(): Triple<Int, Int, Int> {
        val e = _serverDirectory.value.entries
        return Triple(
            e.count { it.kind == DirectoryKind.NATIVE && it.enabled },
            e.count { it.kind == DirectoryKind.SITE && it.enabled },
            e.count { it.kind == DirectoryKind.EMBED_HOST && it.enabled }
        )
    }

    private val _directSources = MutableStateFlow(read(KEY_DIRECT, DirectSource.serializer()))
    val directSources: StateFlow<List<DirectSource>> = _directSources.asStateFlow()

    private val _serverBindings = MutableStateFlow(
        read(KEY_SERVER_BINDINGS, ServerBinding.serializer())
    )
    val serverBindings: StateFlow<List<ServerBinding>> = _serverBindings.asStateFlow()

    private val _siteYields = MutableStateFlow(
        read(KEY_SITE_YIELDS, SiteYield.serializer())
    )

    // §53 hybrid directory: persisted instantly, refreshed from the
    // fleet behind the first paint (versioned merge, §53 doc).
    private val _serverDirectory = MutableStateFlow(
        ServerDirectorySnapshot(
            version = prefs.getLong(KEY_DIRECTORY_VERSION, 0L),
            generatedAtEpochMs = prefs.getLong(KEY_DIRECTORY_AT, 0L),
            entries = read(KEY_DIRECTORY, ServerDirectoryEntry.serializer())
        )
    )
    val serverDirectory: StateFlow<ServerDirectorySnapshot> = _serverDirectory.asStateFlow()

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

    // Embed servers (ServerRegistry): tombstones + dead set + strikes,
    // same lifecycle as providers above (see ServerHealth).
    private val _removedServers = MutableStateFlow(
        read(KEY_SERVER_REMOVED, IdRecord.serializer()).map { it.id }.toSet()
    )
    private val _deadServers = MutableStateFlow(
        read(KEY_SERVER_DEAD, IdRecord.serializer()).map { it.id }.toSet()
    )
    private val serverHealth = read(KEY_SERVER_HEALTH, ServerHealthRecord.serializer())
        .associateBy { it.domain }.toMutableMap()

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
        _userWebsites.value = _userWebsites.value.filterNot { sameHost(it.url, site.url) } + site
        persistSites()
        syncWebsites()
    }

    fun removeWebsite(url: String) {
        _userWebsites.value = _userWebsites.value.filterNot { it.url == url }
        persistSites()
        syncWebsites()
    }

    fun removeBuiltinWebsite(url: String) {
        _removedBuiltins.value = _removedBuiltins.value + SiteHost.hostKey(url)
        write(KEY_BUILTIN_REMOVED, IdRecord.serializer(), _removedBuiltins.value.map { IdRecord(it) })
        syncWebsites()
    }

    fun lastSiteSweepMs(): Long = prefs.getLong(KEY_SITES_SWEEP, 0L)

    /** Active built-in sites (empty since §58 B2 removed the bundled fleet). */
    fun builtInSiteSweepTargets(): List<SavedWebsite> = emptyList()

    /** One health sweep: alive clears strikes; two consecutive dead sweeps mark dead. */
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
        write(KEY_BUILTIN_REMOVED, IdRecord.serializer(), _removedBuiltins.value.map { IdRecord(it) })
        write(KEY_SITES_DEAD, IdRecord.serializer(), _deadSites.value.map { IdRecord(it) })
        write(KEY_SITES_HEALTH, SiteHealthRecord.serializer(), siteHealth.values.toList())
    }

    /** A built-in just served a real stream for a title: clear its dead mark. */
    fun reviveBuiltinSite(url: String) {
        val key = SiteHost.hostKey(url)
        if (key !in _deadSites.value) return
        _deadSites.value = _deadSites.value - key
        siteHealth[key]?.let { siteHealth[key] = it.copy(strikes = 0) }
        persistSiteState()
    }

    private fun persistSites() =
        write(KEY_SITES, WebsiteRecord.serializer(), _userWebsites.value.map { WebsiteRecord(it.url, it.name, it.templates) })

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
        // TMDB-first + media type: TMDB movie IDs and TV IDs live in separate
        // namespaces, so always scope by type to prevent cross-title collisions.
        val base = meta.moviedbId?.toString() ?: meta.id.removePrefix("tmdb:")
        return if (meta.isSeries) {
            "series:$base:s${season.coerceAtLeast(1)}e${episode.coerceAtLeast(1)}"
        } else {
            "movie:$base"
        }
    }

    fun directSourcesFor(key: String): List<DirectSource> =
        _directSources.value.filter { it.titleKey == key }

    /** Imports [incoming] for [key] (deduped by URL); returns the new count. */
    fun addDirectSources(key: String, incoming: List<DirectSource>): Int {
        val now = System.currentTimeMillis()
        val stamped = incoming.map { it.copy(createdAt = now) }.distinctBy { it.url }
        val existingUrls = _directSources.value
            .filter { it.titleKey == key }
            .mapTo(HashSet()) { it.url }
        val freshCount = stamped.count { it.url !in existingUrls }
        // Re-stamp refreshed links: staleness measures time since last
        // VERIFICATION, not first import (see SourceEngine LINK_REFRESH).
        val stampedUrls = stamped.mapTo(HashSet()) { it.url }
        val kept = _directSources.value.filter { !(it.titleKey == key && it.url in stampedUrls) }
        _directSources.value = (kept + stamped).takeLast(MAX_DIRECT)
        write(KEY_DIRECT, DirectSource.serializer(), _directSources.value)
        return freshCount
    }

    /** Alias-aware linked directs (§51): migrates legacy keys on read. */
    fun linkedDirectSources(identity: CatalogueIdentity): List<DirectSource> {
        migrateDirectSources(identity)
        val exact = identity.canonicalKey
        val accepted = directKeyAliases(identity)
        // "Most of the sources stored are never installed" in the trace was one
        // line: `RESOLVE step0 linked directs=0 []` on a title that had stored
        // rows. The old filter was one exact string, so a row written under any
        // earlier id form (bare `tt…`, `tmdb:123`, an addon-style id, or a
        // series key without the episode suffix) was invisible forever. Match on
        // the alias set instead, and prefer the canonical rows first.
        val matched = _directSources.value.filter { it.titleKey in accepted }
        if (matched.isEmpty()) return emptyList()
        return matched
            .sortedByDescending { it.titleKey == exact }
            .distinctBy { it.url }
    }

    /**
     * Every id form a stored row may have been written under for this title:
     * the canonical key, the identity's own legacy keys, and the bare ids with
     * and without the `tmdb:`/`imdb:`/`raw:` prefixes and the episode suffix.
     */
    private fun directKeyAliases(identity: CatalogueIdentity): Set<String> = buildSet {
        add(identity.canonicalKey)
        addAll(identity.legacyKeys)
        val bare = listOfNotNull(
            identity.tmdbId?.toString(),
            identity.imdbId,
            identity.rawId,
            identity.rawId.removePrefix("tmdb:"),
            identity.rawId.removePrefix("imdb:"),
            identity.rawId.removePrefix("raw:")
        )
        for (id in bare) {
            if (id.isBlank()) continue
            add(id)
            add("tmdb:$id")
            add("imdb:$id")
            add("raw:$id")
            for (type in listOf("movie", "series", "tv")) {
                add("$type:$id")
                add("raw:$type:$id")
                add("tmdb:$type:$id")
            }
            if (identity.isSeries) {
                for (s in 1..identity.season.coerceAtLeast(1)) {
                    for (e in 1..identity.episode.coerceAtLeast(1)) {
                        add(id + ":s${s}e$e")
                        add("tmdb:$id:s${s}e$e")
                    }
                }
            }
        }
        add(identity.canonicalKey.substringBefore(":s"))
    }

    fun addDirectSources(
        identity: CatalogueIdentity,
        incoming: List<DirectSource>
    ): Int = addDirectSources(
        identity.canonicalKey,
        incoming.map { it.copy(titleKey = identity.canonicalKey) }
    )

    private fun migrateDirectSources(identity: CatalogueIdentity) {
        if (_directSources.value.none {
                it.titleKey in identity.legacyKeys &&
                    it.titleKey != identity.canonicalKey
            }
        ) return

        _directSources.value = _directSources.value
            .map { source ->
                if (source.titleKey in identity.legacyKeys) {
                    source.copy(titleKey = identity.canonicalKey)
                } else {
                    source
                }
            }
            .distinctBy { it.titleKey + "|" + it.url }
            .takeLast(MAX_DIRECT)

        write(KEY_DIRECT, DirectSource.serializer(), _directSources.value)
    }

    /** Record a playback failure against a linked direct (best-effort). */
    fun markDirectFailed(key: String, url: String): Boolean {
        val now = System.currentTimeMillis()
        var hit = false
        _directSources.value = _directSources.value.map { d ->
            if (d.titleKey == key && d.url == url) {
                hit = true
                d.copy(failures = d.failures + 1, lastFailureAt = now)
            } else d
        }
        if (hit) write(KEY_DIRECT, DirectSource.serializer(), _directSources.value)
        return hit
    }

    fun removeDirectSource(key: String, url: String) {
        _directSources.value = _directSources.value.filterNot { it.titleKey == key && it.url == url }
        write(KEY_DIRECT, DirectSource.serializer(), _directSources.value)
    }

    // Plugin-engine toggles (finder/plugin, §48): plugin ids the viewer
    // turned off ("site:<host>" / "native:<id>"). Site/server *removal*
    // keeps its existing tombstones above; this is only the engine's
    // enable/disable layer, respected by every SourceEngine leg.
    private val _disabledPlugins = MutableStateFlow(
        read(KEY_PLUGINS_DISABLED, IdRecord.serializer()).map { it.id }.toSet()
    )
    val disabledPlugins: StateFlow<Set<String>> = _disabledPlugins.asStateFlow()

    fun isPluginDisabled(pluginId: String): Boolean = pluginId in _disabledPlugins.value

    fun setPluginEnabled(pluginId: String, enabled: Boolean) {
        _disabledPlugins.value =
            if (enabled) _disabledPlugins.value - pluginId else _disabledPlugins.value + pluginId
        write(KEY_PLUGINS_DISABLED, IdRecord.serializer(), _disabledPlugins.value.map { IdRecord(it) })
    }

    // -- native servers (hardcoded providers) -----------------------------

    /** User-added custom template servers (persisted in SharedPreferences). */
    @kotlinx.serialization.Serializable
    data class CustomNativeRecord(
        val id: String,
        val name: String,
        val homeUrl: String,
        val movieTemplate: String,
        val tvTemplate: String,
        val family: String = "custom",
        val tier: String = "A",
        val subServers: List<String> = emptyList()
    ) {
        fun toNativeProvider(): NativeProvider = NativeProvider(
            id = id,
            name = name,
            homeUrl = homeUrl,
            movieUrl = { tmdb -> movieTemplate.replace("{tmdb}", tmdb.toString()) },
            tvUrl = { tmdb, s, e ->
                tvTemplate
                    .replace("{tmdb}", tmdb.toString())
                    .replace("{s}", s.coerceAtLeast(1).toString())
                    .replace("{e}", e.coerceAtLeast(1).toString())
            },
            delivery = dev.nova.tv.finder.website.SourceDelivery.EMBED_ONLY,
            tier = runCatching { dev.nova.tv.finder.website.SourceTier.valueOf(tier) }
                .getOrDefault(dev.nova.tv.finder.website.SourceTier.A),
            family = family,
            subServers = subServers
        )
    }

    private val _customNative = MutableStateFlow(
        read(KEY_CUSTOM_NATIVE, CustomNativeRecord.serializer())
    )

    fun customNativeRecords(): List<CustomNativeRecord> = _customNative.value

    fun removedNativeIds(): Set<String> = _removedNative.value

    private fun allNativeCandidates(): List<NativeProvider> {
        val seen = HashSet<String>()
        val out = ArrayList<NativeProvider>()
        for (p in NativeServers.ALL) {
            if (seen.add(p.id)) out += p
        }
        for (c in _customNative.value) {
            if (seen.add(c.id)) out += c.toNativeProvider()
        }
        return out
    }

    /** Providers currently offered: built-in + custom, not user-removed, not auto-dead. */
    fun effectiveNativeProviders(): List<NativeProvider> =
        allNativeCandidates().filter { it.id !in _removedNative.value && it.id !in _deadNative.value }

    /** Providers the health sweep should probe (all but user-removed). */
    fun nativeSweepTargets(): List<NativeProvider> =
        allNativeCandidates().filter { it.id !in _removedNative.value }

    fun removeNativeProvider(id: String) {
        _removedNative.value = _removedNative.value + id
        persistNativeState()
    }

    /** Re-enables a single removed or dead native/custom server without resetting the whole list. */
    fun enableNativeProvider(id: String) {
        _removedNative.value = _removedNative.value - id
        _deadNative.value = _deadNative.value - id
        nativeHealth[id]?.let { nativeHealth[id] = it.copy(strikes = 0) }
        persistNativeState()
    }

    fun addCustomNativeProvider(record: CustomNativeRecord) {
        val next = listOf(record) + _customNative.value.filterNot { it.id == record.id }
        _customNative.value = next
        _removedNative.value = _removedNative.value - record.id
        _deadNative.value = _deadNative.value - record.id
        write(KEY_CUSTOM_NATIVE, CustomNativeRecord.serializer(), next)
        persistNativeState()
    }

    /**
     * Installs a harvester-discovered server without clearing a user's removal
     * tombstone. Explicit Add actions use [addCustomNativeProvider] instead.
     */
    fun installDiscoveredNativeProvider(record: CustomNativeRecord): Boolean {
        if (record.id in _removedNative.value) return false
        if (_customNative.value.any { it.id == record.id }) return false
        if (allNativeCandidates().any { it.id == record.id }) return false
        val next = listOf(record) + _customNative.value
        _customNative.value = next
        write(KEY_CUSTOM_NATIVE, CustomNativeRecord.serializer(), next)
        persistNativeState()
        return true
    }

    fun removeCustomNativeProvider(id: String) {
        // Keep the custom row as a tombstone so automatic harvests cannot
        // reinstall it; an explicit Add or Restore can revive it later.
        _removedNative.value = _removedNative.value + id
        persistNativeState()
    }

    fun restoreAllRemovedNative(): Int {
        val count = _removedNative.value.size + _deadNative.value.size
        _removedNative.value = emptySet()
        _deadNative.value = emptySet()
        nativeHealth.keys.toList().forEach { id ->
            nativeHealth[id]?.let { nativeHealth[id] = it.copy(strikes = 0) }
        }
        persistNativeState()
        return count
    }

    fun lastNativeSweepMs(): Long = prefs.getLong(KEY_NATIVE_SWEEP, 0L)

    /**
     * Records one health sweep: alive clears strikes (and any dead mark);
     * three consecutive dead sweeps auto-remove the provider. If every
     * probed provider failed in the same sweep (with >1 target), treat it
     * as an offline/VPN/captive-portal outage and strike nobody.
     */
    fun recordNativeSweep(alive: Map<String, Boolean>, nowMs: Long) {
        if (alive.size > 1 && alive.values.none { it }) {
            prefs.edit().putLong(KEY_NATIVE_SWEEP, nowMs).apply()
            return
        }
        val dead = _deadNative.value.toMutableSet()
        for ((id, ok) in alive) {
            val strikes = if (ok) 0 else (nativeHealth[id]?.strikes ?: 0) + 1
            nativeHealth[id] = NativeHealthRecord(id, strikes, nowMs)
            if (ok) dead -= id else if (strikes >= 3) dead += id
        }
        _deadNative.value = dead
        prefs.edit().putLong(KEY_NATIVE_SWEEP, nowMs).apply()
        persistNativeState()
    }

    /** Expire stale tombstones after [NATIVE_TOMBSTONE_TTL_MS] so no provider stays dead forever. */
    private fun expireStaleNativeTombstones(nowMs: Long = System.currentTimeMillis()) {
        val expired = _deadNative.value.filter { id ->
            val last = nativeHealth[id]?.lastCheckedMs ?: 0L
            last <= 0L || nowMs - last > NATIVE_TOMBSTONE_TTL_MS
        }.toSet()
        if (expired.isEmpty()) return
        _deadNative.value = _deadNative.value - expired
        expired.forEach { id -> nativeHealth[id]?.let { nativeHealth[id] = it.copy(strikes = 0, lastCheckedMs = nowMs) } }
        persistNativeState()
    }

    /** Provider ids currently marked dead by the health sweep. */
    fun deadNativeIds(): Set<String> = _deadNative.value

    /**
     * §54: a user pick of this server failed to resolve/play. Real-use
     * ground truth (the 3-day homepage sweep alone let dead mirrors
     * stay listed forever): three consecutive pick failures tombstone
     * the provider so title sheets stop offering it. A sweep or a
     * Title-finder run can still revive it by serving a stream.
     */
    fun noteNativeResolveFailure(id: String) {
        if (id.isBlank() || id in _removedNative.value) return
        val nowMs = System.currentTimeMillis()
        val strikes = (nativeHealth[id]?.strikes ?: 0) + 1
        nativeHealth[id] = NativeHealthRecord(id, strikes, nowMs)
        if (strikes >= 3 && id !in _deadNative.value) {
            _deadNative.value = _deadNative.value + id
        }
        persistNativeState()
    }

    /** §54: a user pick of this server resolved and played: clear strikes. */
    fun noteNativeResolveSuccess(id: String) {
        if (id.isBlank()) return
        val had = nativeHealth[id]?.strikes ?: 0
        if (had == 0 && id !in _deadNative.value) return
        nativeHealth[id]?.let { nativeHealth[id] = it.copy(strikes = 0) }
        if (id in _deadNative.value) _deadNative.value = _deadNative.value - id
        persistNativeState()
    }

    /** A provider just served a real stream for a title: clear its dead mark. */
    fun reviveNativeProvider(id: String) {
        if (id !in _deadNative.value) return
        _deadNative.value = _deadNative.value - id
        nativeHealth[id]?.let { nativeHealth[id] = it.copy(strikes = 0) }
        persistNativeState()
    }

    /** Manually restore every tombstoned native provider and reset strikes. */
    fun reviveAllDeadNative(): Int {
        val dead = _deadNative.value
        if (dead.isEmpty()) return 0
        _deadNative.value = emptySet()
        dead.forEach { id ->
            nativeHealth[id]?.let { nativeHealth[id] = it.copy(strikes = 0) }
        }
        persistNativeState()
        return dead.size
    }

    private fun persistNativeState() {
        write(KEY_NATIVE_REMOVED, IdRecord.serializer(), _removedNative.value.map { IdRecord(it) })
        write(KEY_NATIVE_DEAD, IdRecord.serializer(), _deadNative.value.map { IdRecord(it) })
        write(KEY_NATIVE_HEALTH, NativeHealthRecord.serializer(), nativeHealth.values.toList())
        refreshServerDirectory()
    }

    // -- embed servers (§58: fleet dropped, stubs remain) ------------------------------------

    /** Registry servers currently offered: not user-removed, not auto-dead. */
    fun effectiveServers(): List<ServerEntry> = emptyList()

    /** Registry domains the health sweep should probe (all but user-removed). */
    fun embedServerSweepTargets(): List<ServerEntry> = emptyList()

    /** Removes one embed server from the listing (tombstone by domain). */
    fun removeEmbedServer(domain: String) {
        _removedServers.value = _removedServers.value + domain
        persistServerState()
    }

    fun lastServerSweepMs(): Long = prefs.getLong(KEY_SERVER_SWEEP, 0L)

    /**
     * Records one embed-server sweep: alive clears strikes (and any dead
     * mark); two consecutive dead sweeps auto-remove the server.
     */
    fun recordServerSweep(alive: Map<String, Boolean>, nowMs: Long) {
        val dead = _deadServers.value.toMutableSet()
        for ((domain, ok) in alive) {
            val strikes = if (ok) 0 else (serverHealth[domain]?.strikes ?: 0) + 1
            serverHealth[domain] = ServerHealthRecord(domain, strikes, nowMs)
            if (ok) dead -= domain else if (strikes >= 2) dead += domain
        }
        _deadServers.value = dead
        prefs.edit().putLong(KEY_SERVER_SWEEP, nowMs).apply()
        persistServerState()
    }

    private fun persistServerState() {
        write(KEY_SERVER_REMOVED, IdRecord.serializer(), _removedServers.value.map { IdRecord(it) })
        write(KEY_SERVER_DEAD, IdRecord.serializer(), _deadServers.value.map { IdRecord(it) })
        write(KEY_SERVER_HEALTH, ServerHealthRecord.serializer(), serverHealth.values.toList())
        refreshServerDirectory()
    }

    fun clear() {
        prefs.edit().remove(KEY_PROGRESS).remove(KEY_LIST).remove(KEY_LAST).remove(KEY_SITES).remove(KEY_DIRECT)
            .remove(KEY_NATIVE_REMOVED).remove(KEY_NATIVE_DEAD).remove(KEY_NATIVE_HEALTH).remove(KEY_NATIVE_SWEEP)
            .remove(KEY_SERVER_REMOVED).remove(KEY_SERVER_DEAD).remove(KEY_SERVER_HEALTH).remove(KEY_SERVER_SWEEP)
            .remove(KEY_BUILTIN_REMOVED).remove(KEY_SITES_DEAD).remove(KEY_SITES_HEALTH).remove(KEY_SITES_SWEEP).remove(KEY_PLUGINS_DISABLED).remove(KEY_SERVER_BINDINGS).remove(KEY_SITE_YIELDS).remove(KEY_DIRECTORY).remove(KEY_DIRECTORY_VERSION).remove(KEY_DIRECTORY_AT).apply()
        _progress.value = emptyList(); _myList.value = emptyList(); _userWebsites.value = emptyList(); _removedBuiltins.value = emptySet(); _deadSites.value = emptySet(); siteHealth.clear(); syncWebsites(); _directSources.value = emptyList(); lastSources.clear()
        _removedNative.value = emptySet(); _deadNative.value = emptySet(); nativeHealth.clear()
        _removedServers.value = emptySet(); _deadServers.value = emptySet(); serverHealth.clear(); _disabledPlugins.value = emptySet(); _serverBindings.value = emptyList(); _siteYields.value = emptyList(); _serverDirectory.value = ServerDirectorySnapshot()
    }

    private fun <T> read(key: String, serializer: kotlinx.serialization.KSerializer<T>): List<T> =
        prefs.getString(key, null)?.let { runCatching { json.decodeFromString(ListSerializer(serializer), it) }.getOrNull() }.orEmpty()

    private fun <T> write(key: String, serializer: kotlinx.serialization.KSerializer<T>, value: List<T>) {
        prefs.edit().putString(key, json.encodeToString(ListSerializer(serializer), value)).apply()
    }

    init {
        // One-time migration when shipping the browser-UA + cookie-jar client:
        // clear tombstones created by the old cookieless "NovaTV/1.0" client so
        // previously hidden native servers are visible again.
        if (!prefs.getBoolean(KEY_NATIVE_CLIENT_FIX_V1, false)) {
            _deadNative.value = emptySet()
            nativeHealth.clear()
            prefs.edit().putBoolean(KEY_NATIVE_CLIENT_FIX_V1, true).apply()
            persistNativeState()
        } else {
            expireStaleNativeTombstones()
        }
        // Publish the instant directory from cache, then refresh it
        // from the fleet behind the first paint (§53).
        refreshServerDirectory()
    }

    companion object {
        private const val KEY_NATIVE_CLIENT_FIX_V1 = "library_native_client_fix_v1"
        private const val NATIVE_TOMBSTONE_TTL_MS = 7L * 24 * 60 * 60 * 1000L
        private const val KEY_PROGRESS = "library_progress"
        private const val KEY_LIST = "library_my_list"
        private const val KEY_LAST = "library_last_source"
        private const val KEY_SITES = "library_websites"
        private const val KEY_BUILTIN_REMOVED = "library_builtin_removed"
        private const val KEY_SITES_DEAD = "library_sites_dead"
        private const val KEY_SITES_HEALTH = "library_sites_health"
        private const val KEY_SITES_SWEEP = "library_sites_sweep"
        private const val KEY_DIRECT = "library_direct_sources"
        private const val KEY_SERVER_BINDINGS = "library_server_bindings"
        private const val KEY_SITE_YIELDS = "library_site_yields"
        private const val KEY_DIRECTORY = "library_server_directory"
        private const val KEY_DIRECTORY_VERSION = "library_server_directory_version"
        private const val KEY_DIRECTORY_AT = "library_server_directory_at"
        private const val KEY_NATIVE_REMOVED = "library_native_removed"
        private const val KEY_NATIVE_DEAD = "library_native_dead"
        private const val KEY_NATIVE_HEALTH = "library_native_health"
        private const val KEY_NATIVE_SWEEP = "library_native_sweep"
        private const val KEY_CUSTOM_NATIVE = "library_custom_native_servers"
        private const val KEY_SERVER_REMOVED = "library_server_removed"
        private const val KEY_SERVER_DEAD = "library_server_dead"
        private const val KEY_SERVER_HEALTH = "library_server_health"
        private const val KEY_SERVER_SWEEP = "library_server_sweep"
        private const val KEY_PLUGINS_DISABLED = "library_plugins_disabled"

        private const val MAX_PROGRESS = 60
        private const val MAX_BUILTIN_SEARCH = 120
        private const val BUILTIN_HEAD = 32
        private const val MAX_DIRECT = 200
        private const val MAX_SERVER_BINDINGS = 1_500
        private const val MIN_POSITION_MS = 30_000L
    }
}
