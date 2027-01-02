package dev.nova.addon

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Watchable-sources-only Stremio + GitHub Addon Directory Provider.
 *
 * Restores the exact old purple-app harvesting architecture (`ServerHarvester.kt`
 * + `StremioFinder.kt`) inside the isolated `dev.nova.addon` lane:
 *  1. `stremio-addons.net/api/v0/addons` (pages 1..6, 700+ addons + hosted `instances`)
 *  2. `api.strem.io/addonscollection.json`
 *  3. Cinemeta `addon_catalog` BFS graph (depth 2: community/official -> nested addon catalogs)
 *  4. GitHub Search API (`topic:stremio-addon` + `stremio addon`), reading `description`,
 *     `homepage`, and `README.md` manifest links
 *
 * Strictly filters to **watchable stream addons** (`resources` includes `"stream"` AND
 * video types match movie/series/tv/anime), blocking torrent/P2P/debrid hosts and
 * dropping catalog/metadata/ratings/watchlist/subtitle-only Stremio clutter.
 *
 * ZERO imports from `dev.nova.tv.*`.
 */
data class DirectoryFetchResult(
    val addons: List<BundledAddon>,
    val sourceLabel: String,
    val isLive: Boolean,
    val blockedCount: Int = 0
)

class StremioAddonDirectory(
    private val client: OkHttpClient = defaultClient()
) {
    suspend fun fetchCatalog(includeGithub: Boolean = true): DirectoryFetchResult = withContext(Dispatchers.IO) {
        val merged = LinkedHashMap<String, BundledAddon>()
        var blockedTotal = 0
        val hitSources = mutableListOf<String>()

        val (dirRes, graphRes, ghRes) = supervisorScope {
            val d = async { withTimeoutOrNull(25_000L) { fetchStremioAddonsNetV0() } }
            val g = async { withTimeoutOrNull(25_000L) { fetchAddonCatalogGraph() } }
            val h = if (includeGithub) {
                async { withTimeoutOrNull(30_000L) { fetchGithubAddons() } }
            } else null
            Triple(d.await(), g.await(), h?.await())
        }

        if (dirRes != null && dirRes.first.isNotEmpty()) {
            hitSources += "stremio-addons.net (${dirRes.first.size})"
            blockedTotal += dirRes.second
            dirRes.first.forEach { merged.putIfAbsent(canonicalManifestKey(it.manifestUrl), it) }
        }
        if (graphRes != null && graphRes.first.isNotEmpty()) {
            hitSources += "Stremio Graph (${graphRes.first.size})"
            blockedTotal += graphRes.second
            graphRes.first.forEach { merged.putIfAbsent(canonicalManifestKey(it.manifestUrl), it) }
        }
        if (ghRes != null && ghRes.first.isNotEmpty()) {
            hitSources += "GitHub (${ghRes.first.size})"
            blockedTotal += ghRes.second
            ghRes.first.forEach { merged.putIfAbsent(canonicalManifestKey(it.manifestUrl), it) }
        }

        // Only add curated watchable fallback entries if nothing live came back.
        if (merged.isEmpty()) {
            CURATED_FALLBACK.forEach { merged.putIfAbsent(canonicalManifestKey(it.manifestUrl), it) }
        }

        val sorted = merged.values.sortedWith(
            compareByDescending<BundledAddon> { it.score }
                .thenBy { it.name.lowercase() }
        )

        if (hitSources.isNotEmpty()) {
            DirectoryFetchResult(
                addons = sorted,
                sourceLabel = "${sorted.size} watchable stream addons · ${hitSources.joinToString(" + ")}",
                isLive = true,
                blockedCount = blockedTotal
            )
        } else {
            DirectoryFetchResult(
                addons = sorted,
                sourceLabel = "Offline fallback · ${sorted.size} stream addons",
                isLive = false,
                blockedCount = blockedTotal
            )
        }
    }

    /** Probe a batch of addons' `/manifest.json` concurrently and return the set of live manifestUrls. */
    suspend fun checkLiveBatch(addons: List<BundledAddon>, maxCheck: Int = 60): Set<String> = withContext(Dispatchers.IO) {
        val gate = Semaphore(12)
        val targets = addons.take(maxCheck)
        coroutineScope {
            targets.map { addon ->
                async {
                    gate.withPermit {
                        if (isManifestLive(addon.manifestUrl)) addon.manifestUrl else null
                    }
                }
            }.awaitAll().filterNotNull().toSet()
        }
    }

    private fun isManifestLive(manifestUrl: String): Boolean = runCatching {
        val req = Request.Builder()
            .url(manifestUrl)
            .header("Accept", "application/json")
            .header("User-Agent", "NovaAddonDirectory/2.0")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use false
            val body = resp.body?.string()?.take(200_000) ?: return@use false
            val trimmed = body.trimStart()
            trimmed.startsWith("{") && trimmed.contains("\"stream\"")
        }
    }.getOrDefault(false)

    /** Source 1: stremio-addons.net v0 API (pages 1..6, expanding hosted `instances`). */
    private suspend fun fetchStremioAddonsNetV0(): Pair<List<BundledAddon>, Int> = coroutineScope {
        val pages = (1..STREMIO_PAGES).map { page ->
            async {
                val url = "https://stremio-addons.net/api/v0/addons?limit=100&nsfw=exclude&sort_by=stars&order=desc&page=$page"
                val raw = httpGet(url) ?: return@async emptyList<BundledAddon>() to 0
                parseDirectoryJsonWithStats(raw, "stremio-addons.net")
            }
        }.awaitAll()
        val out = LinkedHashMap<String, BundledAddon>()
        var blocked = 0
        pages.forEach { (list, b) ->
            blocked += b
            list.forEach { out.putIfAbsent(canonicalManifestKey(it.manifestUrl), it) }
        }
        out.values.toList() to blocked
    }

    /** Source 2: Stremio official collection + Cinemeta `addon_catalog` BFS graph (depth 2). */
    private suspend fun fetchAddonCatalogGraph(): Pair<List<BundledAddon>, Int> = coroutineScope {
        val visited = HashSet<String>()
        val out = LinkedHashMap<String, BundledAddon>()
        var blocked = 0
        var frontier = listOf(
            "https://api.strem.io/addonscollection.json",
            "https://v3-cinemeta.strem.io/addon_catalog/all/community.json",
            "https://v3-cinemeta.strem.io/addon_catalog/all/official.json"
        )
        var depth = 0
        val gate = Semaphore(8)
        while (frontier.isNotEmpty() && depth <= GRAPH_DEPTH) {
            visited += frontier
            val nextFrontier = LinkedHashSet<String>()
            val results = frontier.map { endpoint ->
                async {
                    gate.withPermit {
                        val raw = httpGet(endpoint) ?: return@withPermit null
                        raw
                    }
                }
            }.awaitAll().filterNotNull()

            for (raw in results) {
                val (parsed, b) = parseDirectoryJsonWithStats(raw, "Stremio Graph")
                blocked += b
                parsed.forEach { out.putIfAbsent(canonicalManifestKey(it.manifestUrl), it) }
                // Discover nested addon_catalog endpoints for depth+1
                if (depth < GRAPH_DEPTH) {
                    extractAddonCatalogEndpoints(raw).forEach { next ->
                        if (next !in visited && nextFrontier.size < MAX_GRAPH_FRONTIER) {
                            nextFrontier += next
                        }
                    }
                }
            }
            frontier = nextFrontier.toList()
            depth++
        }
        out.values.toList() to blocked
    }

    /** Source 3: GitHub Search API (`topic:stremio-addon` + `stremio addon`), reading README.md manifests. */
    private suspend fun fetchGithubAddons(): Pair<List<BundledAddon>, Int> = coroutineScope {
        val repos = GITHUB_QUERIES.map { q ->
            async {
                val encoded = URLEncoder.encode(q, "UTF-8")
                val url = "https://api.github.com/search/repositories?q=$encoded&sort=updated&order=desc&per_page=80"
                val raw = httpGet(url, mapOf("Accept" to "application/vnd.github+json")) ?: return@async emptyList<JsonObject>()
                val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return@async emptyList<JsonObject>()
                (root["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            }
        }.awaitAll().flatten().distinctBy { it["full_name"]?.str().orEmpty() }

        val gate = Semaphore(8)
        var readmesUsed = 0
        val lock = Any()
        val manifestCandidates = repos.map { repo ->
            async {
                gate.withPermit {
                    val desc = repo["description"]?.str().orEmpty()
                    val hp = repo["homepage"]?.str().orEmpty()
                    val inline = extractManifestUrls("$desc $hp")
                    if (inline.isNotEmpty()) return@withPermit inline.map { it to repo }
                    val takeReadme = synchronized(lock) { if (readmesUsed < MAX_GITHUB_READMES) { readmesUsed++; true } else false }
                    val full = repo["full_name"]?.str().orEmpty()
                    if (!takeReadme || !Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(full)) return@withPermit emptyList<Pair<String, JsonObject>>()
                    val branch = repo["default_branch"]?.str().orEmpty().ifBlank { "main" }
                        .replace(Regex("[^A-Za-z0-9_.-]"), "")
                    val readme = httpGet("https://raw.githubusercontent.com/$full/$branch/README.md") ?: return@withPermit emptyList<Pair<String, JsonObject>>()
                    extractManifestUrls(readme).map { it to repo }
                }
            }
        }.awaitAll().flatten().distinctBy { canonicalManifestKey(it.first) }.take(MAX_GITHUB_MANIFESTS)

        val out = LinkedHashMap<String, BundledAddon>()
        var blocked = 0
        manifestCandidates.map { (url, repo) ->
            async {
                gate.withPermit {
                    withTimeoutOrNull(6_000L) {
                        val raw = httpGet(url) ?: return@withTimeoutOrNull null
                        val manifestObj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                            ?: return@withTimeoutOrNull null
                        val entry = buildWatchableAddon(manifestObj, url, "GitHub")
                        if (entry == null) {
                            blocked++
                            null
                        } else {
                            entry
                        }
                    }
                }
            }
        }.awaitAll().filterNotNull().forEach { out.putIfAbsent(canonicalManifestKey(it.manifestUrl), it) }
        out.values.toList() to blocked
    }

    private fun httpGet(url: String, extraHeaders: Map<String, String> = emptyMap()): String? = runCatching {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "NovaAddonDirectory/2.0")
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            resp.body?.string()?.take(2_500_000)
        }
    }.getOrNull()

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private const val STREMIO_PAGES = 6
        private const val GRAPH_DEPTH = 2
        private const val MAX_GRAPH_FRONTIER = 12
        private const val MAX_GITHUB_READMES = 40
        private const val MAX_GITHUB_MANIFESTS = 80
        private val GITHUB_QUERIES = listOf("topic:stremio-addon", "stremio addon")

        private fun canonicalManifestKey(url: String): String =
            url.trim().substringBefore('?').lowercase().trimEnd('/')

        fun extractManifestUrls(text: String?): List<String> {
            val urls = LinkedHashSet<String>()
            val pattern = Regex("""(?:https?|stremio)://[^\s"'<>()\[\]{}]+""", RegexOption.IGNORE_CASE)
            for (match in pattern.findAll(text.orEmpty())) {
                val raw = match.value.trimEnd('.', ',', ';', '!', '?')
                    .replace("&amp;", "&")
                    .replaceFirst(Regex("^stremio://", RegexOption.IGNORE_CASE), "https://")
                if (!Regex("""manifest\.json(?:[?#].*)?$""", RegexOption.IGNORE_CASE).containsMatchIn(raw)) continue
                val url = normalizeManifestUrl(raw)
                if (AddonTorrentGuard.isSafeManifestUrl(url)) urls += url
                if (urls.size >= 10) break
            }
            return urls.toList()
        }

        fun extractAddonCatalogEndpoints(raw: String): List<String> {
            val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
            val arr = when (root) {
                is JsonArray -> root
                is JsonObject -> root["addons"] as? JsonArray
                else -> null
            } ?: return emptyList()
            val out = LinkedHashSet<String>()
            for (el in arr) {
                val entry = el as? JsonObject ?: continue
                val manifest = entry["manifest"] as? JsonObject ?: continue
                val resources = extractStringTokens(manifest["resources"])
                if (resources.none { it.equals("addon_catalog", ignoreCase = true) }) continue
                val transport = entry["transportUrl"]?.str() ?: entry["manifestUrl"]?.str() ?: continue
                val base = normalizeManifestUrl(transport).substringBefore('?').removeSuffix("/manifest.json").trimEnd('/')
                if (!base.startsWith("https://")) continue
                val cats = manifest["addonCatalogs"] as? JsonArray ?: continue
                for (cEl in cats) {
                    val c = cEl as? JsonObject ?: continue
                    val type = c["type"]?.str() ?: continue
                    val id = c["id"]?.str() ?: continue
                    if (Regex("^[A-Za-z0-9_.-]{1,60}$").matches(type) &&
                        Regex("^[A-Za-z0-9_.-]{1,60}$").matches(id)
                    ) {
                        out += "$base/addon_catalog/$type/$id.json"
                    }
                    if (out.size >= 4) break
                }
            }
            return out.toList()
        }

        fun parseDirectoryJson(raw: String, sourceLabel: String = "stremio"): List<BundledAddon> =
            parseDirectoryJsonWithStats(raw, sourceLabel).first

        /**
         * Parses directory JSON (including `stremio-addons.net` v0 `instances[]`
         * arrays) and keeps **ONLY watchable non-torrent stream addons**.
         */
        fun parseDirectoryJsonWithStats(
            raw: String,
            sourceLabel: String = "stremio"
        ): Pair<List<BundledAddon>, Int> {
            val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList<BundledAddon>() to 0
            val baseArray: JsonArray = when (root) {
                is JsonArray -> root
                is JsonObject -> {
                    listOf("addons", "items", "data", "results")
                        .firstNotNullOfOrNull { k -> root[k] as? JsonArray }
                        ?: return emptyList<BundledAddon>() to 0
                }
                else -> return emptyList<BundledAddon>() to 0
            }

            // Expand hosted `instances[]` inside each stremio-addons.net v0 entry!
            val expanded = ArrayList<JsonObject>(baseArray.size * 2)
            for (el in baseArray) {
                val obj = el as? JsonObject ?: continue
                expanded += obj
                val instances = obj["instances"] as? JsonArray ?: continue
                val parentManifest = obj["manifest"] as? JsonObject
                for (instEl in instances) {
                    val inst = instEl as? JsonObject ?: continue
                    if (inst["manifest"] == null && parentManifest != null) {
                        expanded += JsonObject(inst + ("manifest" to parentManifest))
                    } else {
                        expanded += inst
                    }
                }
            }

            val out = LinkedHashMap<String, BundledAddon>()
            var blocked = 0
            for (obj in expanded) {
                val manifest = (obj["manifest"] as? JsonObject) ?: obj
                val transport = (obj["transport"] as? JsonObject)?.get("url")?.str().orEmpty()
                val transportUrl = listOf(
                    obj["manifestUrl"]?.str().orEmpty(),
                    obj["transportUrl"]?.str().orEmpty(),
                    transport,
                    obj["url"]?.str().orEmpty()
                ).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                if (transportUrl.isEmpty()) continue
                val manifestUrl = normalizeManifestUrl(transportUrl)
                val entry = buildWatchableAddon(manifest, manifestUrl, sourceLabel)
                if (entry == null) {
                    blocked++
                    continue
                }
                val key = canonicalManifestKey(entry.manifestUrl)
                out.putIfAbsent(key, entry)
            }
            return out.values.toList() to blocked
        }

        private fun buildWatchableAddon(
            manifest: JsonObject,
            manifestUrl: String,
            sourceLabel: String
        ): BundledAddon? {
            if (!AddonTorrentGuard.isSafeManifestUrl(manifestUrl)) return null
            val resources = extractStringTokens(manifest["resources"])
            val types = extractStringTokens(manifest["types"])
            // Strict filter: ONLY addons that can actually be used to watch stuff as sources!
            if (!AddonTorrentGuard.isWatchableStreamAddon(resources, types)) return null

            val name = manifest["name"]?.str()?.trim().orEmpty().ifBlank {
                manifestUrl.removePrefix("https://").substringBefore('/')
            }
            val description = manifest["description"]?.str()?.trim().orEmpty()
            if (!AddonTorrentGuard.isNonTorrentMetadata(name, description, manifestUrl)) return null

            val lowText = "$name $description ${types.joinToString(" ")}".lowercase()
            val hasMovieOrSeries = types.any { it.equals("movie", true) || it.equals("series", true) }
            val category = when {
                ("live" in lowText || "iptv" in lowText || "channel" in lowText) && !hasMovieOrSeries -> "live_tv"
                "anime" in lowText || "kitsu" in lowText || "anilist" in lowText -> "anime"
                else -> "http_streams"
            }
            val rawId = manifest["id"]?.str()?.trim().orEmpty()
                .ifBlank { "dir-" + manifestUrl.lowercase().hashCode().toUInt().toString(16) }
            val safeId = rawId.lowercase().replace(Regex("[^a-z0-9._-]"), "-").take(64)
            return BundledAddon(
                id = "stremio-$safeId-${manifestUrl.lowercase().hashCode().toUInt().toString(16).take(4)}",
                name = name.take(60),
                category = category,
                manifestUrl = manifestUrl,
                base = manifestUrl.substringBefore('?').removeSuffix("/manifest.json"),
                description = description.replace('\n', ' ').take(140),
                providesStreams = true,
                source = sourceLabel,
                score = if (hasMovieOrSeries) 90 else 78,
                torrentFree = true,
                removable = true,
                isCustom = true
            )
        }

        private fun normalizeManifestUrl(raw: String): String {
            val trimmed = raw.trim().replaceFirst(Regex("^stremio://", RegexOption.IGNORE_CASE), "https://")
            val noQuery = trimmed.substringBefore('?')
            return if (noQuery.endsWith("/manifest.json", ignoreCase = true)) {
                trimmed
            } else {
                trimmed.trimEnd('/') + "/manifest.json"
            }
        }

        private fun extractStringTokens(elem: JsonElement?): List<String> {
            val arr = elem as? JsonArray ?: return emptyList()
            return arr.mapNotNull { item ->
                when (item) {
                    is JsonObject -> item["name"]?.str()
                    else -> item.str()
                }
            }
        }

        private fun JsonElement.str(): String? = runCatching { jsonPrimitive.contentOrNull }.getOrNull()

        /** Lean watchable-only fallback synced with curated 2026 live non-torrent seeds. */
        val CURATED_FALLBACK: List<BundledAddon> = listOf(
            BundledAddon("hdhub-http", "HDHub", "http_streams", "https://hdhub.thevolecitor.qzz.io/eyJ0b3Jib3giOiJ1bnNldCIsInF1YWxpdGllcyI6IjIxNjBwLDEwODBwLDcyMHAsNDgwcCIsInNvcnQiOiJhc2MiLCJtcSI6MSwibXAiOjEwLCJjYXRhbG9ncyI6IiJ9/manifest.json", description = "4K, 1080p & 720p direct movie and series streams", providesStreams = true, score = 100),
            BundledAddon("flix-streams", "Flix-Streams", "http_streams", "https://flixnest.app/flix-streams/manifest.json", description = "HD movies, series, anime and K-drama streams", providesStreams = true, score = 98),
            BundledAddon("sootio-http", "Sootio", "http_streams", "https://sootiofortheweebs.midnightignite.me/manifest.json", description = "Multi-provider HD streams for movies, series & anime", providesStreams = true, score = 96),
            BundledAddon("animestream-http", "AnimeStream", "anime", "https://animestream-addon.keypop3750.workers.dev/manifest.json", description = "7,000+ HD anime series and movies", providesStreams = true, score = 95),
            BundledAddon("aniliststream", "AnilistStream", "anime", "https://aniliststream.edmit.in/manifest.json", description = "Direct HD anime streams (sub & dub)", providesStreams = true, score = 94),
            BundledAddon("ggplay-http", "GGPlay", "http_streams", "https://ggplay-gf.vercel.app/manifest.json", description = "4K & 1080p direct movie and series streams", providesStreams = true, score = 92),
            BundledAddon("stremify-http", "Stremify", "http_streams", "https://stremify.elfhosted.com/manifest.json", description = "Multi-host direct movie and TV streams", providesStreams = true, score = 90),
            BundledAddon("vidsrc-strem", "VidSrc Strem", "http_streams", "https://vidsrc-api-stremio.vercel.app/manifest.json", description = "Fast HTTPS movie and series streams", providesStreams = true, score = 88),
            BundledAddon("cncverse-http", "CNCVerse", "http_streams", "https://cncverse.dpdns.org/u/p_aqtldsy1hn6o/manifest.json", description = "Direct streams for movies, series & anime", providesStreams = true, score = 86),
            BundledAddon("pluto-tv-live", "Pluto TV", "live_tv", "https://dev.nebulawp.org/stremio/pluto-tv-addon/manifest.json", description = "Free live TV channels", providesStreams = true, score = 84)
        )

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
