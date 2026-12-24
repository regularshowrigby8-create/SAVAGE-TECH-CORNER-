package dev.nova.tv.finder.engines

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.DiagTrace
import kotlinx.coroutines.Dispatchers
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
 * Engine 8 — Multi-Registry HTTPS Index Loader.
 *
 * Allows Nova to ingest large external server catalogs (100s–15,000+ entries)
 * from user-added HTTPS JSON registries as well as the bundled JSON pack,
 * modeled on Source Registry v1 / Nuvio manifest patterns:
 *   - HTTPS-only remote fetch (rejects http://, file://, localhost/private hosts)
 *   - Strict payload size cap ([MAX_REGISTRY_BYTES]) before parsing
 *   - Last-good cache retained when a remote registry is temporarily unreachable
 *   - Auto-parses Nova `RecipePackEngine.Pack` JSON, generic
 *     `{ providers | servers | sources | sites: [...] }` manifests, and raw arrays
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

    init {
        load()
    }

    fun listRegistries(): List<RegistryRecord> = synchronized(lock) { records.values.toList() }

    /** Registers a new HTTPS JSON registry URL. Returns null if URL is invalid. */
    fun addRegistry(rawUrl: String, label: String = ""): RegistryRecord? {
        val url = rawUrl.trim()
        if (!isAllowedRegistryUrl(url)) return null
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
        val parsed = parseEntries(packJson, registryId)
        val added = pool.upsertAll(parsed, persistNow = true)
        DiagTrace.log("REGISTRY", "bundled ingested parsed=${parsed.size} added=$added pool=${pool.size}")
        return SyncOutcome(registryId = registryId, ok = true, parsedCount = parsed.size, addedCount = added)
    }

    /** Fetches and merges one remote HTTPS registry, retaining last-good state on failure. */
    suspend fun syncOne(id: String): SyncOutcome = withContext(Dispatchers.IO) {
        val record = synchronized(lock) { records[id] }
            ?: return@withContext SyncOutcome(id, ok = false, parsedCount = 0, addedCount = 0, error = "unknown registry")
        if (!record.enabled) {
            return@withContext SyncOutcome(id, ok = false, parsedCount = 0, addedCount = 0, error = "disabled")
        }
        if (!isAllowedRegistryUrl(record.url)) {
            return@withContext updateFailure(id, "registry must use public HTTPS URL")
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

        val entries = try {
            parseEntries(body, record.id)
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
     * Parses any supported catalog JSON format into normalized [ServerPoolEngine.Entry] items:
     *   - `{ "directServers": [...] }` (Nova Recipe Pack)
     *   - `{ "providers" | "servers" | "sources" | "sites": [...] }`
     *   - `[ { ... }, ... ]`
     */
    fun parseEntries(rawJson: String, registryId: String): List<ServerPoolEngine.Entry> {
        val root = json.parseToJsonElement(rawJson)
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> {
                (root["directServers"] as? JsonArray)
                    ?: (root["providers"] as? JsonArray)
                    ?: (root["servers"] as? JsonArray)
                    ?: (root["sources"] as? JsonArray)
                    ?: (root["sites"] as? JsonArray)
                    ?: JsonArray(emptyList())
            }
            else -> JsonArray(emptyList())
        }
        val out = ArrayList<ServerPoolEngine.Entry>(arr.size)
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val movieUrl = obj.str("movieUrl").ifBlank { obj.str("movie_url") }
            val tvUrl = obj.str("tvUrl").ifBlank { obj.str("tv_url") }
            val homeUrl = obj.str("homeUrl")
                .ifBlank { obj.str("home_url") }
                .ifBlank { obj.str("url") }
                .ifBlank { movieUrl.ifBlank { tvUrl } }
            if (homeUrl.isBlank() && movieUrl.isBlank() && tvUrl.isBlank()) continue
            val name = obj.str("name").ifBlank { obj.str("title") }.ifBlank { ServerPoolEngine.hostOf(homeUrl) }
            val id = obj.str("id").ifBlank { ServerPoolEngine.hostOf(homeUrl).replace('.', '-') }
            if (id.isBlank()) continue
            val tier = obj["tier"]?.jsonPrimitive?.intOrNull ?: 2
            val enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
            out.add(
                ServerPoolEngine.Entry(
                    id = id,
                    name = name,
                    homeUrl = homeUrl,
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
            for (r in persisted.registries) records[r.id] = r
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
        const val DEFAULT_REFRESH_INTERVAL_MS = 6L * 60 * 60 * 1000L // 6h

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
