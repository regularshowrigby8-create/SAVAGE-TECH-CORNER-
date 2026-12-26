package dev.nova.tv.finder.engines

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.DiagTrace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URI

/**
 * Engine 8 — Multi-Registry Direct-Server HTTPS Index Loader & Live Discovery.
 *
 * Strictly **direct-server providers only** — NO Stremio addons, NO torrents,
 * NO magnet/infohash/P2P/debrid sources are ever registered or ingested.
 *
 * Supported manifest formats:
 *   - Nova `RecipePackEngine.Pack` JSON (`{ "directServers": [...] }`)
 *   - Nuvio provider manifest (`{ "scrapers": [...] }`)
 *   - CloudStream meta-repo (`{ "pluginLists": ["https://.../plugins.json"] }`)
 *   - CloudStream `plugins.json` flat array
 *   - Generic `{ "providers" | "servers" | "sources" | "sites": [...] }` or raw array
 *
 * Safety & resilience:
 *   - HTTPS-only remote fetches (rejects http://, file://, localhost/private IPs)
 *   - Hard payload size cap ([MAX_REGISTRY_BYTES])
 *   - Retains last-good pool entries when a remote registry is unreachable
 *   - Automatic GitHub repo discovery on manual Refresh (`refreshAndDiscover`)
 */
class SourceRegistryEngine(
    private val http: HttpClient? = null,
    private val pool: ServerPoolEngine,
    private val store: RegistryStore = InMemoryRegistryStore(),
    private val maxBytes: Long = MAX_REGISTRY_BYTES,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    @Serializable
    data class RegistryRecord(
        val id: String,
        val url: String,
        val label: String = "",
        val enabled: Boolean = true,
        val entryCount: Int = 0,
        val addedLastSync: Int = 0,
        val lastSyncMs: Long = 0L,
        val lastError: String = ""
    )

    @Serializable
    private data class Persisted(
        val version: Int = 1,
        val registries: List<RegistryRecord> = emptyList()
    )

    data class SyncOutcome(
        val registryId: String,
        val ok: Boolean,
        val parsedCount: Int,
        val addedCount: Int,
        val error: String = ""
    )

    data class RefreshSummary(
        val reposDiscovered: Int,
        val reposSynced: Int,
        val reposFailed: Int,
        val entriesParsed: Int,
        val newlyAdded: Int,
        val poolTotal: Int
    )

    interface RegistryStore {
        fun read(): String?
        fun write(text: String)
    }

    class InMemoryRegistryStore : RegistryStore {
        @Volatile private var data: String? = null
        override fun read(): String? = data
        override fun write(text: String) { data = text }
    }

    class FileRegistryStore(private val file: File) : RegistryStore {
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

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val lock = Any()
    private val records = LinkedHashMap<String, RegistryRecord>()
    @Volatile private var lastGitHubDiscoveryMs: Long = 0L

    init {
        load()
    }

    fun listRegistries(): List<RegistryRecord> = synchronized(lock) { records.values.toList() }

    /**
     * Registers a new HTTPS direct-server registry URL.
     * Rejects non-HTTPS URLs, private hosts, and any Stremio addon / torrent URL.
     */
    fun addRegistry(rawUrl: String, label: String = ""): RegistryRecord? {
        val url = rawUrl.trim()
        if (!isAllowedRegistryUrl(url)) return null
        if (isAddonOrTorrent("$url $label")) return null
        val id = registryIdFor(url)
        val record = synchronized(lock) {
            val existing = records[id]
            val rec = existing?.copy(url = url, label = label.ifBlank { existing.label }, enabled = true)
                ?: RegistryRecord(id = id, url = url, label = label.ifBlank { ServerPoolEngine.hostOf(url) })
            records[id] = rec
            saveLocked()
            rec
        }
        return record
    }

    fun removeRegistry(id: String): Boolean = synchronized(lock) {
        val removed = records.remove(id) != null
        if (removed) saveLocked()
        removed
    }

    /** Ingests the bundled JSON pack text (e.g. `assets/nova_recipe_pack.json`). */
    fun ingestBundledPack(packJson: String, registryId: String = "bundled"): SyncOutcome {
        val parsed = parseEntries(packJson, registryId, sourceUrl = "")
        val added = pool.upsertAll(parsed, persistNow = true)
        DiagTrace.log("REGISTRY", "bundled ingested parsed=${parsed.size} added=$added pool=${pool.size}")
        return SyncOutcome(registryId = registryId, ok = true, parsedCount = parsed.size, addedCount = added)
    }

    /** Fetches and merges one remote HTTPS registry, auto-following CloudStream `pluginLists` meta-repos. */
    suspend fun syncOne(id: String): SyncOutcome = withContext(Dispatchers.IO) {
        val record = synchronized(lock) { records[id] }
            ?: return@withContext SyncOutcome(id, ok = false, parsedCount = 0, addedCount = 0, error = "unknown registry")
        if (!record.enabled) {
            return@withContext SyncOutcome(id, ok = false, parsedCount = 0, addedCount = 0, error = "disabled")
        }
        if (!isAllowedRegistryUrl(record.url) || isAddonOrTorrent("${record.url} ${record.label}")) {
            return@withContext updateFailure(id, "blocked URL (must be public HTTPS direct-server repo)")
        }
        val client = http ?: return@withContext updateFailure(id, "no HTTP client configured")

        val body = try {
            client.get(record.url, attempts = 1, limitBytes = maxBytes)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext updateFailure(id, e.message ?: e.javaClass.simpleName)
        }

        if (body.length.toLong() > maxBytes) {
            return@withContext updateFailure(id, "registry exceeds size cap ($maxBytes bytes)")
        }

        // Handle CloudStream `repo.json` meta-repo (`pluginLists: ["https://.../plugins.json"]`).
        val subLists = parsePluginLists(body)
        val entries = try {
            if (subLists.isNotEmpty()) {
                val combined = ArrayList<ServerPoolEngine.Entry>()
                coroutineScope {
                    subLists.take(MAX_SUB_LISTS_PER_META_REPO).map { subUrl ->
                        async {
                            if (!isAllowedRegistryUrl(subUrl) || isAddonOrTorrent(subUrl)) return@async emptyList()
                            runCatching {
                                val subBody = client.get(subUrl, attempts = 1, limitBytes = maxBytes)
                                parseEntries(subBody, record.id, sourceUrl = subUrl)
                            }.getOrDefault(emptyList())
                        }
                    }.awaitAll().forEach { combined.addAll(it) }
                }
                combined
            } else {
                parseEntries(body, record.id, sourceUrl = record.url)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext updateFailure(id, "invalid JSON: ${e.message}")
        }

        val added = pool.upsertAll(entries, persistNow = true)
        val now = clock()
        synchronized(lock) {
            records[id] = record.copy(
                entryCount = entries.size,
                addedLastSync = added,
                lastSyncMs = now,
                lastError = ""
            )
            saveLocked()
        }
        DiagTrace.log("REGISTRY", "synced $id parsed=${entries.size} added=$added pool=${pool.size}")
        SyncOutcome(id, ok = true, parsedCount = entries.size, addedCount = added)
    }

    /** Syncs every enabled remote HTTPS registry sequentially to avoid spiking bandwidth. */
    suspend fun syncAll(minRefreshIntervalMs: Long = 0L): List<SyncOutcome> {
        val now = clock()
        val due = synchronized(lock) {
            records.values.filter { r ->
                r.enabled && (minRefreshIntervalMs <= 0L || now - r.lastSyncMs >= minRefreshIntervalMs)
            }.map { it.id }
        }
        return due.map { syncOne(it) }
    }

    /**
     * Queries GitHub's public repository search API for direct-server provider
     * manifest repositories (NO Stremio addons, NO torrents), auto-registers
     * discovered HTTPS manifest/repo/plugins URLs, and returns how many new
     * repos were added.
     */
    suspend fun discoverFromGitHub(maxReposPerQuery: Int = 50): Int = withContext(Dispatchers.IO) {
        val client = http ?: return@withContext 0
        var discovered = 0
        val headers = mapOf(
            "Accept" to "application/vnd.github+json",
            "User-Agent" to "NovaTV/2.5"
        )
        for (rawQuery in GITHUB_DISCOVERY_QUERIES) {
            val q = java.net.URLEncoder.encode(rawQuery, "UTF-8")
            val url = "https://api.github.com/search/repositories?q=$q&sort=updated&order=desc&per_page=${maxReposPerQuery.coerceIn(10, 100)}"
            val body = try {
                client.get(url, headers = headers, attempts = 1, limitBytes = MAX_SEARCH_BYTES)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagTrace.log("REGISTRY", "github discovery failed query='$rawQuery' err=${e.message ?: e.javaClass.simpleName}")
                continue
            }
            val candidates = parseGitHubDiscoveryResponse(body)
            DiagTrace.log("REGISTRY", "github query='$rawQuery' candidates=${candidates.size}")
            for ((manifestUrl, label) in candidates) {
                val existed = synchronized(lock) { records.containsKey(registryIdFor(manifestUrl)) }
                if (!existed && addRegistry(manifestUrl, label) != null) {
                    discovered++
                }
            }
        }
        DiagTrace.log("REGISTRY", "github discovery added=$discovered totalRegistries=${listRegistries().size}")
        discovered
    }

    /**
     * Full user-triggered Refresh: discovers direct-server manifest repos from
     * GitHub, syncs every enabled registry into [pool], and returns counts.
     */
    suspend fun refreshAndDiscover(): RefreshSummary {
        val now = clock()
        val shouldDiscover = lastGitHubDiscoveryMs == 0L || (now - lastGitHubDiscoveryMs >= GITHUB_DISCOVERY_COOLDOWN_MS)
        val discovered = if (shouldDiscover) {
            lastGitHubDiscoveryMs = now
            runCatching { discoverFromGitHub() }.getOrDefault(0)
        } else 0
        val outcomes = syncAll(minRefreshIntervalMs = if (shouldDiscover) 0L else DEFAULT_REFRESH_INTERVAL_MS)
        return RefreshSummary(
            reposDiscovered = discovered,
            reposSynced = outcomes.count { it.ok },
            reposFailed = outcomes.count { !it.ok },
            entriesParsed = outcomes.sumOf { it.parsedCount },
            newlyAdded = outcomes.sumOf { it.addedCount },
            poolTotal = pool.size
        )
    }

    /** Extracts CloudStream `repo.json` `pluginLists` HTTPS URLs if present. */
    fun parsePluginLists(rawJson: String): List<String> {
        val obj = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return emptyList()
        val lists = obj["pluginLists"] as? JsonArray ?: return emptyList()
        return lists.mapNotNull { el ->
            runCatching { el.jsonPrimitive.contentOrNull?.trim() }.getOrNull()
                ?.takeIf { it.isNotEmpty() && isAllowedRegistryUrl(it) && !isAddonOrTorrent(it) }
        }.distinct()
    }

    /**
     * Extracts candidate direct-server manifest URLs (`manifest.json`, `repo.json`,
     * `plugins.json`) from a GitHub `/search/repositories` JSON payload.
     * Strictly rejects Stremio addons, torrents, magnet, debrid, and P2P repos.
     */
    fun parseGitHubDiscoveryResponse(rawJson: String): List<Pair<String, String>> {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return emptyList()
        val items = root["items"] as? JsonArray ?: return emptyList()
        val found = LinkedHashMap<String, String>()
        for (el in items) {
            val repo = el as? JsonObject ?: continue
            val fullName = repo.str("full_name")
            val desc = repo.str("description")
            val homepage = repo.str("homepage")
            val branch = repo.str("default_branch").ifBlank { "main" }
            if (repo["archived"]?.jsonPrimitive?.booleanOrNull == true) continue
            val haystack = "$fullName $desc $homepage"
            if (isAddonOrTorrent(haystack)) continue
            if (isNonEnglishSource(haystack)) continue

            // Prefer explicit HTTPS manifest/repo/plugins URL in homepage or description.
            val explicitUrl = MANIFEST_URL_REGEX.find("$homepage $desc")?.value
            val manifestUrl = when {
                explicitUrl != null && isAllowedRegistryUrl(explicitUrl) -> explicitUrl
                fullName.contains("nuvio", ignoreCase = true) &&
                    (fullName.contains("provider", ignoreCase = true) ||
                        fullName.contains("plugin", ignoreCase = true) ||
                        fullName.contains("repo", ignoreCase = true) ||
                        fullName.contains("aio", ignoreCase = true) ||
                        fullName.contains("all-in-one", ignoreCase = true)) ->
                    "https://raw.githubusercontent.com/$fullName/$branch/manifest.json"
                fullName.contains("cloudstream", ignoreCase = true) &&
                    (fullName.contains("ext", ignoreCase = true) || fullName.contains("repo", ignoreCase = true) || fullName.contains("plugin", ignoreCase = true)) ->
                    "https://raw.githubusercontent.com/$fullName/$branch/repo.json"
                else -> null
            } ?: continue
            if (!isAllowedRegistryUrl(manifestUrl) || isAddonOrTorrent(manifestUrl)) continue
            found.putIfAbsent(manifestUrl, fullName.ifBlank { ServerPoolEngine.hostOf(manifestUrl) })
        }
        return found.entries.map { it.key to it.value }
    }

    /**
     * Parses any supported direct-server catalog JSON format into normalized
     * [ServerPoolEngine.Entry] items, excluding Stremio addons & torrent sources:
     *   - `{ "directServers": [...] }` (Nova Recipe Pack)
     *   - `{ "scrapers": [...] }` (Nuvio provider manifest)
     *   - `{ "providers" | "servers" | "sources" | "sites": [...] }`
     *   - `[ { ... }, ... ]` (CloudStream `plugins.json` or raw array)
     */
    fun parseEntries(rawJson: String, registryId: String, sourceUrl: String = ""): List<ServerPoolEngine.Entry> {
        val root = json.parseToJsonElement(rawJson)
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> {
                (root["directServers"] as? JsonArray)
                    ?: (root["scrapers"] as? JsonArray)
                    ?: (root["providers"] as? JsonArray)
                    ?: (root["servers"] as? JsonArray)
                    ?: (root["sources"] as? JsonArray)
                    ?: (root["sites"] as? JsonArray)
                    ?: JsonArray(emptyList())
            }
            else -> JsonArray(emptyList())
        }
        val baseDir = sourceUrl.substringBeforeLast('/', "").takeIf { it.startsWith("https://") }.orEmpty()
        val out = ArrayList<ServerPoolEngine.Entry>(arr.size)
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val movieUrl = obj.str("movieUrl").ifBlank { obj.str("movie_url") }
            val tvUrl = obj.str("tvUrl").ifBlank { obj.str("tv_url") }
            val filename = obj.str("filename")
            val rawHome = obj.str("homeUrl")
                .ifBlank { obj.str("home_url") }
                .ifBlank { obj.str("url") }
                .ifBlank { obj.str("repositoryUrl") }
                .ifBlank { movieUrl.ifBlank { tvUrl } }
                .ifBlank {
                    if (filename.isNotBlank() && baseDir.isNotBlank()) "$baseDir/${filename.trimStart('/')}" else ""
                }
            if (rawHome.isBlank() && movieUrl.isBlank() && tvUrl.isBlank()) continue
            val name = obj.str("name")
                .ifBlank { obj.str("internalName") }
                .ifBlank { obj.str("title") }
                .ifBlank { ServerPoolEngine.hostOf(rawHome) }
            val desc = obj.str("description")
            val id = obj.str("id")
                .ifBlank { obj.str("internalName").lowercase().replace(Regex("[^a-z0-9-]+"), "-").trim('-') }
                .ifBlank { ServerPoolEngine.hostOf(rawHome).replace('.', '-') }
            if (id.isBlank()) continue
            val rowText = "$id $name $desc $rawHome $movieUrl $tvUrl"
            if (isAddonOrTorrent(rowText)) continue
            // Reject unrunnable compiled CloudStream .cs3 binary plugins (DEX bytecode
            // cannot run in Kotlin/WebView and previously flooded the pool with 500+ dead rows).
            val urlLow = rawHome.substringBefore('?').substringBefore('#').lowercase()
            if (urlLow.endsWith(".cs3") || urlLow.endsWith(".dex") || urlLow.endsWith(".apk")) continue
            // Skip clearly non-English language packs so English JS plugins aren't starved.
            if (isNonEnglishSource(rowText) && movieUrl.isBlank() && tvUrl.isBlank()) continue
            val tier = obj["tier"]?.jsonPrimitive?.intOrNull ?: 2
            val enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
            out.add(
                ServerPoolEngine.Entry(
                    id = id,
                    name = name,
                    homeUrl = rawHome,
                    movieUrl = movieUrl,
                    tvUrl = tvUrl,
                    tier = tier,
                    registryId = registryId,
                    enabled = enabled
                )
            )
        }
        return out
    }

    private fun updateFailure(id: String, error: String): SyncOutcome {
        synchronized(lock) {
            records[id]?.let { existing ->
                records[id] = existing.copy(lastError = error.take(200))
                saveLocked()
            }
        }
        DiagTrace.log("REGISTRY", "sync failed $id err=$error")
        return SyncOutcome(id, ok = false, parsedCount = 0, addedCount = 0, error = error)
    }

    private fun load() {
        val raw = store.read() ?: return
        val persisted = runCatching { json.decodeFromString<Persisted>(raw) }.getOrNull() ?: return
        synchronized(lock) {
            records.clear()
            for (r in persisted.registries) {
                if (!isAddonOrTorrent("${r.url} ${r.label}")) {
                    records[r.id] = r
                }
            }
        }
    }

    private fun saveLocked() {
        val text = json.encodeToString(Persisted(registries = records.values.toList()))
        store.write(text)
    }

    private fun JsonObject.str(key: String): String =
        (this[key]?.jsonPrimitive?.contentOrNull).orEmpty().trim()

    companion object {
        const val MAX_REGISTRY_BYTES = 8L * 1024 * 1024 // 8 MB easily holds 15,000+ entries
        const val MAX_SEARCH_BYTES = 2L * 1024 * 1024
        const val MAX_SUB_LISTS_PER_META_REPO = 24
        const val DEFAULT_REFRESH_INTERVAL_MS = 6L * 60 * 60 * 1000L // 6h
        const val GITHUB_DISCOVERY_COOLDOWN_MS = 6L * 60 * 60 * 1000L // 6h

        // Direct-server provider discovery queries only — NEVER addons or torrents.
        // Prioritize English/global Nuvio JS provider repos over unrunnable .cs3 repos.
        private val GITHUB_DISCOVERY_QUERIES = listOf(
            "nuvio providers english in:name,description",
            "nuvio providers in:name,description",
            "nuvio manifest.json in:name,description"
        )

        private val MANIFEST_URL_REGEX = Regex(
            """https://[A-Za-z0-9._\-/]+/(manifest|repo|plugins)\.json"""
        )

        private val BLOCKED_KEYWORDS = listOf(
            "stremio", "addon", "torrent", "magnet", "infohash",
            "debrid", "realdebrid", "real-debrid", "alldebrid",
            "premiumize", "torbox", "webtorrent", "torrentio",
            "mediafusion", "annatar", "knightcrawler", "jackett",
            "prowlarr", "usenet", "nzb", "p2p"
        )

        private val NON_ENGLISH_KEYWORDS = listOf(
            "tamil", "hindi", "telugu", "malayalam", "bengali", "einthusan",
            "german", "deutsch", "kkiste", "kellerkino", "french", "vostfr",
            "vostfree", "turkanime", "turkish", "krmizi", "latino", "espanol",
            "spanish", "nuvio-providers-pl", "/pl/", "tvp_vod", "virpe",
            "ukrain", "uaserials", "kinostrain", "cikava", "kinovezha",
            "russian", "tmdbindo", "nguonc", "viet", "anime1", "cloudstream-asian",
            "italian", "italiano", "arab", "shoofmax", "neko-sama", "french-anime",
            "tamilmv", "tamilcrow", "thengamoodi"
        )

        /** True if the text/URL clearly targets a non-English regional catalog. */
        fun isNonEnglishSource(text: String): Boolean {
            if (text.isBlank()) return false
            val low = text.lowercase()
            return NON_ENGLISH_KEYWORDS.any { low.contains(it) }
        }

        /** True if the text/URL refers to a Stremio addon, torrent, debrid, or P2P source. */
        fun isAddonOrTorrent(text: String): Boolean {
            if (text.isBlank()) return false
            val low = text.lowercase()
            return BLOCKED_KEYWORDS.any { low.contains(it) }
        }

        fun isAllowedRegistryUrl(url: String): Boolean {
            val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
            if (host.isEmpty() || host == "localhost" || host.endsWith(".local")) return false
            if (host == "127.0.0.1" || host == "::1" || host.startsWith("10.") || host.startsWith("192.168.")) return false
            if (Regex("""^172\.(1[6-9]|2\d|3[01])\.""").containsMatchIn(host)) return false
            return true
        }

        fun registryIdFor(url: String): String {
            val host = ServerPoolEngine.hostOf(url).replace(Regex("[^a-z0-9-]+"), "-").trim('-')
            val hash = url.trim().lowercase().hashCode().toUInt().toString(16)
            return "${host.ifEmpty { "reg" }}-$hash"
        }
    }
}
