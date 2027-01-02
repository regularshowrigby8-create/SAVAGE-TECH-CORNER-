package dev.nova.tv.data.repo

import dev.nova.tv.data.model.Manifest
import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.NovaAddon
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.data.remote.AddonClient
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.mergeIdentityAware
import dev.nova.tv.finder.rankSubtitles
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Owns the addon list and merges catalogues across all of them.
 *
 * Three deliberate choices:
 *  - one addon failing must not empty the shelf, so errors are collected per
 *    addon rather than thrown;
 *  - duplicates across addons are merged by id, keeping the better rating;
 *  - the user's addons are persisted. Previously [SettingsStore.saveAddons]
 *    was never called and nothing read `addonUrls`, so every addon the user
 *    added was gone on the next launch.
 */
class CatalogRepository(
    private val client: AddonClient,
    private val store: AddonUrlStore? = null
) {
    /** The persistence half of [SettingsStore], so tests can pass a fake. */
    interface AddonUrlStore {
        fun savedAddonUrls(): List<String>
        fun saveAddonUrls(urls: List<String>)
        /** Installed but switched off after repeated failures; kept, not deleted. */
        fun pausedAddonUrls(): Set<String> = emptySet()
        fun pauseAddon(url: String) {}
        fun resumeAddons(urls: Collection<String>) {}
    }

    private val _addons = MutableStateFlow<List<NovaAddon>>(emptyList())
    val addons: StateFlow<List<NovaAddon>> = _addons.asStateFlow()

    private val _lastErrors = MutableStateFlow<List<String>>(emptyList())
    val lastErrors: StateFlow<List<String>> = _lastErrors.asStateFlow()

    private val installMutex = Mutex()
    private val manifestCache = java.util.concurrent.ConcurrentHashMap<String, NovaAddon>()

    suspend fun installDefaults() = installMutex.withLock {
        if (_addons.value.isNotEmpty()) return@withLock
        coroutineScope {
            val builtIns = FinderRules.DEFAULT_SOURCES
            val saved = store?.savedAddonUrls().orEmpty()
            // A paused addon comes back paused. It is installed, it keeps its URL
            // and its row; only its streams are switched off until restored.
            val paused = store?.pausedAddonUrls().orEmpty().map { it.lowercase().trimEnd('/') }
            fun isPaused(url: String) = url.trim().lowercase().trimEnd('/') in paused
            val loaded = (builtIns.map { it to true } + saved.map { it to false }).map { (url, builtIn) ->
                async {
                    val cacheKey = url.trim().lowercase()
                    manifestCache[cacheKey]?.let {
                        return@async it.copy(isBuiltIn = builtIn, enabled = !isPaused(url))
                    }
                    // One saved server that no longer answers must not hold the
                    // shelf hostage: each manifest gets its own fast deadline.
                    withTimeoutOrNull(INSTALL_TIMEOUT_MS) {
                        runCatching {
                            client.loadAddon(url)
                                .also { manifestCache[cacheKey] = it }
                                .copy(isBuiltIn = builtIn, enabled = !isPaused(url))
                        }.getOrNull()
                    }
                }
            }.awaitAll().filterNotNull()
            // "Addons reset each time" was this line: a saved addon whose
            // manifest missed the install deadline was simply absent from the
            // list, and the next `persist()` (triggered by any install or
            // removal) wrote the shorter list back to preferences — so a slow
            // network at launch permanently deleted the viewer's addons.
            //
            // A saved URL now always keeps a row. If the manifest has not
            // answered yet it is a placeholder that re-fetches on the next
            // launch (and immediately when opened), instead of vanishing.
            val answered = loaded.associateBy { it.baseUrl.lowercase() }
            val placeholders = (builtIns + saved)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
                .filter { it.lowercase() !in answered }
                .map { url ->
                    val builtIn = builtIns.any { it.trim().equals(url, ignoreCase = true) }
                    NovaAddon(
                        baseUrl = url.trim(),
                        manifest = Manifest(
                            id = url.trim(),
                            name = url.trim().removePrefix("https://").removePrefix("http://").substringBefore('/'),
                            description = "Waiting for this addon to answer; it stays installed."
                        ),
                        enabled = !isPaused(url),
                        isBuiltIn = builtIn
                    )
                }
            _addons.value = (loaded + placeholders)
                .distinctBy { it.baseUrl.lowercase() }
            if (placeholders.isNotEmpty()) {
                dev.nova.tv.data.repo.DiagTrace.log(
                    "ADDONS",
                    "installDefaults kept " + placeholders.size + " installed-but-unanswered addon(s) instead of dropping them"
                )
            }
        }
    }

    suspend fun add(baseUrl: String): Result<NovaAddon> = runCatching {
        val addon = client.loadAddon(baseUrl)
        // §51 capability split: addons are metadata/stream providers, not
        // server sources. A catalogue/meta of the same work still serves
        // as the title identity when merging.
        require(addon.supportsStreams()) {
            "${addon.name} offers no streams and cannot act as a source."
        }
        _addons.value = (_addons.value.filterNot { same(it.baseUrl, addon.baseUrl) } + addon)
        persist()
        addon
    }

    fun remove(baseUrl: String) {
        // The hardcoded primaries (Eclipsia, the auto-scraper) are sources, not
        // preferences: removing them leaves the app with nothing that answers.
        if (dev.nova.addon.PrimaryAddons.isPinned("", baseUrl)) return
        _addons.value = _addons.value.filterNot { same(it.baseUrl, baseUrl) && !it.isBuiltIn }
        persist()
    }

    /**
     * Pause, never delete. The row stays installed and enabled=false, and
     * [resumePaused] brings it back without the viewer re-typing a URL.
     */
    fun pause(baseUrl: String) {
        val target = baseUrl.trim()
        if (dev.nova.addon.PrimaryAddons.isPinned("", target)) return
        _addons.value = _addons.value.map {
            if (same(it.baseUrl, target)) it.copy(enabled = false) else it
        }
        store?.pauseAddon(target)
        persist()
    }

    fun resumePaused(urls: Collection<String> = store?.pausedAddonUrls().orEmpty()) {
        val wanted = urls.map { it.trim().lowercase().trimEnd('/') }.toSet()
        if (wanted.isEmpty()) return
        _addons.value = _addons.value.map {
            if (it.baseUrl.trim().lowercase().trimEnd('/') in wanted) it.copy(enabled = true) else it
        }
        store?.resumeAddons(urls)
        persist()
    }

    fun pausedUrls(): Set<String> = store?.pausedAddonUrls().orEmpty()

    fun isInstalled(baseUrl: String): Boolean = _addons.value.any { same(it.baseUrl, baseUrl) }

    private fun persist() {
        // Union with what is already saved: a row that failed to answer this
        // launch is still installed, and a removal must be the only thing that
        // shrinks this list.
        val known = store?.savedAddonUrls().orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
        val live = _addons.value.filterNot { it.isBuiltIn }.map { it.baseUrl.trim() }
        val merged = (known + live).distinctBy { it.lowercase() }
        store?.saveAddonUrls(merged)
    }

    suspend fun loadRow(type: String): List<MetaPreview> = coroutineScope {
        val enabled = _addons.value.filter { it.enabled && it.supportsCatalog(type) }
        val errors = mutableListOf<String>()
        val results = enabled.map { addon ->
            async {
                val catalog = addon.catalogDefs.firstOrNull { it.type == type && it.extra.none { e -> e.isRequired } }
                    ?: return@async emptyList<MetaPreview>()
                runCatching<List<MetaPreview>> { client.fetchCatalog(addon, catalog) }
                    .onFailure { synchronized(errors) { errors += "${addon.name}: ${it.message}" } }
                    .getOrElse { emptyList() }
            }
        }.awaitAll()
        _lastErrors.value = errors
        mergeIdentityAware(results.flatten())
    }

    /**
     * One page of one catalogue, for endless rows: Popular / Featured / New,
     * optionally narrowed to a genre. When [addonBaseUrl] is provided, targets
     * that exact addon (so Kitsu / IMDb Catalogs / Streaming Catalogs never
     * collide with Cinemeta on shared ids like `top`).
     */
    suspend fun loadPage(
        type: String,
        catalogId: String,
        genre: String? = null,
        skip: Int = 0,
        addonBaseUrl: String? = null
    ): List<MetaPreview> {
        val candidates = if (!addonBaseUrl.isNullOrBlank()) {
            _addons.value.filter { it.enabled && same(it.baseUrl, addonBaseUrl) }
        } else {
            _addons.value.filter { it.enabled }
        }
        val pair = candidates.firstNotNullOfOrNull { addon ->
            addon.catalogDefs.firstOrNull { it.type == type && it.id == catalogId }?.let { addon to it }
        } ?: return emptyList()
        val (addon, def) = pair
        if (genre == null && def.extra.any { it.isRequired && it.name == "genre" }) return emptyList()
        val extra = buildMap {
            if (genre != null) put("genre", genre)
            if (skip > 0) put("skip", skip.toString())
        }
        return withTimeoutOrNull(PAGE_TIMEOUT_MS) {
            runCatching { client.fetchCatalog(addon, def, extra) }.getOrDefault(emptyList())
        }.orEmpty().filter { it.id.isNotBlank() && it.name.isNotBlank() }
    }

    /** Descriptor for an extra browse shelf contributed by a non-Cinemeta catalog addon. */
    data class ExtraCatalogShelf(
        val key: String,
        val title: String,
        val type: String,
        val catalogId: String,
        val addonBaseUrl: String
    )

    /**
     * Lists ready-to-load shelves from all installed non-Cinemeta catalog addons
     * (Anime Kitsu, IMDb Catalogs, Streaming Catalogs, Music Concerts, Channels, etc.).
     * Skips catalogs with required extra filters so every shelf loads cleanly on scroll.
     */
    fun extraCatalogShelves(maxPerAddon: Int = 10, maxTotal: Int = 40): List<ExtraCatalogShelf> {
        val out = mutableListOf<ExtraCatalogShelf>()
        val seenKeys = HashSet<String>()
        val supportedTypes = setOf("movie", "series", "anime")
        for (addon in _addons.value) {
            if (!addon.enabled) continue
            if (addon.baseUrl.contains("v3-cinemeta.strem.io", ignoreCase = true)) continue
            val addonTag = addon.name.ifBlank { addon.manifest.id }.trim()
            var addedForAddon = 0
            for (def in addon.catalogDefs) {
                if (addedForAddon >= maxPerAddon || out.size >= maxTotal) break
                val t = def.type.lowercase()
                if (t !in supportedTypes) continue
                if (def.extra.any { it.isRequired }) continue
                val key = "cat:${addon.baseUrl.lowercase()}:$t:${def.id}"
                if (!seenKeys.add(key)) continue
                val rawName = def.name.trim().ifBlank { def.id.replace('-', ' ').replace('_', ' ') }
                val label = if (rawName.contains(addonTag, ignoreCase = true)) rawName else "$addonTag · $rawName"
                out += ExtraCatalogShelf(
                    key = key,
                    title = label,
                    type = def.type,
                    catalogId = def.id,
                    addonBaseUrl = addon.baseUrl
                )
                addedForAddon++
            }
        }
        return out
    }

    /** Genres the first matching catalogue offers ("Action", "Comedy", ...). */
    fun genres(type: String, catalogId: String = "top"): List<String> =
        _addons.value.firstNotNullOfOrNull { addon ->
            addon.catalogDefs.firstOrNull { it.type == type && it.id == catalogId }
                ?.extra?.firstOrNull { it.name == "genre" }?.options
        }.orEmpty()

    /** Full details with episodes, from the first addon that serves `meta` for this id. */
    suspend fun loadMeta(type: String, id: String): MetaPreview? {
        val addons = _addons.value.filter { it.enabled && it.supportsMeta() && it.acceptsId(id) }
        for (addon in addons) {
            val meta = withTimeoutOrNull(PAGE_TIMEOUT_MS) { client.fetchMeta(addon, type, id) }
            if (meta != null) return meta
        }
        return null
    }

    /** Ask every addon that declares a search catalogue. */
    suspend fun search(query: String): List<MetaPreview> = coroutineScope {
        if (query.isBlank()) return@coroutineScope emptyList()
        val calls = _addons.value.filter { it.enabled }.flatMap { addon ->
            addon.catalogDefs.filter { def -> def.extra.any { it.name == "search" } }
                .distinctBy { it.type }
                .map { addon to it }
        }
        val addonResults = calls.map { (addon, catalog) ->
            async {
                withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                    runCatching { client.searchCatalog(addon, catalog, query) }.getOrDefault(emptyList())
                }.orEmpty()
            }
        }.awaitAll().flatten()
        // Direct TMDB results fill gaps addon search misses; addon hits win
        // on id collisions because distinctBy keeps the first copy.
        val direct = withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
            runCatching { searchDirect(query) }.getOrDefault(emptyList())
        }.orEmpty()
        mergeIdentityAware(addonResults + direct)
    }

    /**
     * TMDB multi-search, used when no addon catalogue exposes search.
     * Dormant until [TMDB_API_KEY] is set (this build ships no key — paste a
     * free TMDB v3 key there to enable). Results use `tmdb:` ids, which
     * TMDB-catalogue addons resolve for streams.
     */
    suspend fun searchDirect(query: String): List<MetaPreview> {
        if (TMDB_API_KEY.isBlank() || query.isBlank()) return emptyList()
        val encoded = java.net.URLEncoder.encode(query.trim(), "UTF-8")
        val url = "https://api.themoviedb.org/3/search/multi?api_key=$TMDB_API_KEY&query=$encoded&include_adult=false&page=1"
        val body = client.fetchText(url)
        val results = Json.parseToJsonElement(body).jsonObject["results"]?.jsonArray ?: return emptyList()
        return results.mapNotNull { element ->
            val item = element.jsonObject
            val mediaType = item["media_type"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (mediaType != "movie" && mediaType != "tv") return@mapNotNull null
            val tmdbId = item["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = (item["title"] ?: item["name"])?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val posterPath = item["poster_path"]?.jsonPrimitive?.contentOrNull
            val backdropPath = item["backdrop_path"]?.jsonPrimitive?.contentOrNull
            val date = (item["release_date"] ?: item["first_air_date"])?.jsonPrimitive?.contentOrNull
            MetaPreview(
                id = "tmdb:$tmdbId",
                type = mediaType,
                name = name,
                poster = posterPath?.let { "https://image.tmdb.org/t/p/w342$it" },
                background = backdropPath?.let { "https://image.tmdb.org/t/p/w780$it" },
                year = date?.take(4),
                description = item["overview"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                moviedbId = tmdbId.toLongOrNull()
            )
        }
    }

    /**
     * Enabled addons whose manifest no longer answers (dead catalogue check).
     * Callers must not prune when every addon is dead — that means the
     * network is down, not that the addons are.
     */
    /**
     * One manifest probe per enabled addon, reported as a map. It changes no
     * state: deciding what a miss means belongs to [dev.nova.tv.data.repo.AddonHealthLedger],
     * and a miss is never a deletion.
     */
    suspend fun probeAddons(): Map<String, Boolean> = coroutineScope {
        _addons.value.filter { it.enabled }.map { addon ->
            async {
                val alive = withTimeoutOrNull(ADDON_CHECK_TIMEOUT_MS) {
                    runCatching { client.fetchText(addon.baseUrl.trimEnd('/') + "/manifest.json") }.isSuccess
                } ?: false
                addon.baseUrl to alive
            }
        }.awaitAll().toMap()
    }

    /** Kept for callers that only want the list; still non-destructive. */
    suspend fun deadAddons(): List<NovaAddon> {
        val results = probeAddons()
        return _addons.value.filter { results[it.baseUrl] == false }
    }

    suspend fun loadStreams(type: String, id: String): List<Stream> = coroutineScope {
        val enabled = _addons.value.filter { it.enabled && it.supportsStreams() && it.acceptsId(id) }
        val all = enabled.map { addon ->
            async {
                // One hung addon must not hold the fast path open: the caller
                // has no time bound of its own around this call.
                withTimeoutOrNull(STREAM_TIMEOUT_MS) {
                    runCatching { client.fetchStreams(addon, type, id) }.getOrDefault(emptyList())
                }.orEmpty()
            }
        }.awaitAll().flatten()
        AddonClient.rank(all)
    }

    /**
     * External subtitles from addons that declare a `subtitles` resource (OpenSubtitles v3).
     * Falls back directly to [FinderRules.OPENSUBTITLES_URL] when the built-in addon
     * wasn't loaded during startup (e.g. cold-start timeout), so subtitles always resolve.
     */
    suspend fun loadSubtitles(type: String, id: String): List<SubtitleRef> = coroutineScope {
        val normType = if (type.equals("series", true) || type.equals("tv", true)) "series" else "movie"
        val configured = _addons.value.filter { it.enabled && it.supportsSubtitles() }
        val hasOpenSubtitles = configured.any { it.baseUrl.contains("opensubtitles", ignoreCase = true) }
        val addonJobs = configured.map { addon ->
            async {
                withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                    runCatching { client.fetchSubtitles(addon, normType, id) }.getOrDefault(emptyList())
                }.orEmpty()
            }
        }
        val fallbackJobs = if (!hasOpenSubtitles) {
            listOf(
                async {
                    withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                        runCatching { client.fetchSubtitlesFromBase(FinderRules.OPENSUBTITLES_URL, normType, id) }
                            .getOrDefault(emptyList())
                    }.orEmpty()
                }
            )
        } else emptyList()
        (addonJobs + fallbackJobs).awaitAll().flatten().let { rankSubtitles(it) }
    }

    /** De-duplicate by id, preferring the higher-rated copy. */
    internal fun merge(items: List<MetaPreview>): List<MetaPreview> =
        items.groupBy { it.id }
            .mapNotNull { (_, copies) -> copies.maxByOrNull { it.rating } }
            .sortedByDescending { it.rating }

    private fun same(a: String, b: String): Boolean =
        a.trim().trimEnd('/').equals(b.trim().trimEnd('/'), ignoreCase = true)

    private companion object {
        /** Set a free TMDB v3 API key to enable direct search; blank = addon search only. */
        private const val TMDB_API_KEY = ""

        const val ADDON_CHECK_TIMEOUT_MS = 6_000L
        const val SEARCH_TIMEOUT_MS = 8_000L
        const val STREAM_TIMEOUT_MS = 10_000L
        const val PAGE_TIMEOUT_MS = 10_000L
        const val INSTALL_TIMEOUT_MS = 12_000L
    }
}
