package dev.nova.addon

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Engine 1 — Rapid Continuous Mirror-First Addon Scraper.
 *
 * Strictly isolated inside `dev.nova.addon` (ZERO imports of `dev.nova.tv` or
 * `app.nova.plane`). Implements the mirror-first discovery strategy from
 * `nova-engine-core.md` §2 & §20 so GitHub's 10 req/min search wall is NEVER
 * on the critical path:
 *
 *   1. **grep.app** public JSON API (no auth, literal fan-out over 12 shapes)
 *   2. **Sourcegraph** public streaming search API (regex + literal `count:200`)
 *   3. **searchcode.com** public JSON API (second independent corpus)
 *   4. **npm registry** public search (`stremio-addon`, `stremio-stream`, etc.)
 *   5. **Software Heritage** origin enumeration (`stremio`)
 *   6. **Raw public directory feeds** (`danamag/stremio-addons-list`, `stremio-addons.net`)
 *
 * Runs continuously across advancing pages & query fan-out, batch-inserting
 * verified non-torrent HTTPS manifests directly into [AddonManagerStore] until
 * the user taps **Stop**.
 */
class AddonContinuousHarvester(
    private val store: AddonManagerStore,
    baseClient: OkHttpClient = OkHttpClient(),
    private val concurrency: Int = 32
) {
    data class HarvesterState(
        val running: Boolean = false,
        val foundRaw: Int = 0,
        val admitted: Int = 0,
        val skippedDupes: Int = 0,
        val blockedTorrent: Int = 0,
        val requestsSent: Int = 0,
        val cycle: Int = 0,
        val elapsedMs: Long = 0L,
        val ratePerSec: Float = 0f,
        val activeFeed: String = "Idle",
        val lastAddedName: String = "",
        val lastError: String = ""
    )

    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(7, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null

    private val _state = MutableStateFlow(HarvesterState())
    val state: StateFlow<HarvesterState> = _state.asStateFlow()

    private val seenUrls = ConcurrentHashMap.newKeySet<String>()
    private val seenBodyHashes = ConcurrentHashMap.newKeySet<String>()
    private val foundRaw = AtomicInteger(0)
    private val admitted = AtomicInteger(0)
    private val skippedDupes = AtomicInteger(0)
    private val blockedTorrent = AtomicInteger(0)
    private val requestsSent = AtomicInteger(0)
    private val startedAtMs = AtomicLong(0L)
    @Volatile private var lastAddedName: String = ""
    @Volatile private var lastError: String = ""

    /** Idle-time top-up only: no boot fan-out, 2 workers, quiet pause between waves. */
    fun startIdleTopUp() = start(idleTopUp = true)

    fun start(idleTopUp: Boolean = false) {
        if (job?.isActive == true) return
        // Preserve cumulative progress across stop/start & navigation so nothing resets!
        if (startedAtMs.get() == 0L) startedAtMs.set(System.currentTimeMillis())
        lastError = ""
        // Merge any newly known URLs without clearing previously seen items.
        store.allBundledAndCustom().forEach { seenUrls.add(canonicalKey(it.manifestUrl)) }

        _state.value = _state.value.copy(running = true, activeFeed = if (idleTopUp) "Idle addon top-up…" else "Starting mirror fan-out…")

        job = scope.launch {
            val sem = Semaphore(if (idleTopUp) 2 else concurrency)
            var cycle = 0
            try {
                if (idleTopUp) delay(45_000L)
                while (isActive) {
                    cycle++
                    val page = cycle.coerceAtMost(50)
                    val tasks = buildCycleTasks(page)
                    updateState(running = true, cycle = cycle, activeFeed = "Wave #$cycle (${tasks.size} scrapers)")
                    coroutineScope {
                        tasks.map { task ->
                            async {
                                sem.withPermit {
                                    if (!isActive) return@withPermit
                                    try {
                                        val discovered = task.fetcher()
                                        if (discovered.isNotEmpty()) {
                                            ingestDiscovered(discovered, task.name)
                                        }
                                        updateState(running = true, cycle = cycle, activeFeed = task.name)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (t: Throwable) {
                                        lastError = "${task.name}: ${t.javaClass.simpleName}"
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    // Yield briefly between deep pagination waves so UI stays
                    // buttery smooth; idle top-up stays quiet between waves.
                    delay(if (idleTopUp) 30_000L else 250L)
                }
            } finally {
                updateState(running = false, cycle = cycle, activeFeed = "Stopped")
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        _state.value = _state.value.copy(running = false, activeFeed = "Stopped")
    }

    fun isRunning(): Boolean = job?.isActive == true

    private data class FeedTask(val name: String, val fetcher: suspend () -> List<BundledAddon>)

    private fun buildCycleTasks(page: Int): List<FeedTask> {
        val list = mutableListOf<FeedTask>()

        // 1. Raw public directory lists on cycle 1 and every 5th cycle (zero API rate wall)
        if (page == 1 || page % 5 == 0) {
            for ((name, url) in RAW_DIRECTORY_URLS) {
                list += FeedTask(name) {
                    val body = fetchText(url)
                    if (body.isBlank() || !markBodyFresh(body)) emptyList()
                    else extractAddonsFromText(body, name)
                }
            }
        }

        // 2. grep.app public JSON API fan-out (NO GitHub auth wall!)
        val grepSlice = GREP_FRAGMENTS.drop(((page - 1) * 4) % GREP_FRAGMENTS.size).take(4)
        for (frag in grepSlice) {
            val gPage = ((page - 1) / 3) + 1
            list += FeedTask("grep.app:$frag#$gPage") {
                fetchGrepApp(frag, gPage)
            }
        }

        // 3. Sourcegraph public streaming search (regex + count:200!)
        val sgQuery = SOURCEGRAPH_QUERIES[(page - 1) % SOURCEGRAPH_QUERIES.size]
        list += FeedTask("Sourcegraph") { fetchSourcegraph(sgQuery) }

        // 4. searchcode.com secondary corpus (different index!)
        val scFrag = SEARCHCODE_FRAGMENTS[(page - 1) % SEARCHCODE_FRAGMENTS.size]
        list += FeedTask("searchcode:$scFrag#$page") { fetchSearchCode(scFrag, page - 1) }

        // 5. npm registry published Stremio addons
        val npmTerm = NPM_TERMS[(page - 1) % NPM_TERMS.size]
        val npmFrom = ((page - 1) / NPM_TERMS.size) * 100
        list += FeedTask("npm:$npmTerm") { fetchNpmRegistry(npmTerm, npmFrom) }

        // 6. Software Heritage origin URL enumeration
        if (page <= 4) {
            val swhTerm = SWH_TERMS[(page - 1) % SWH_TERMS.size]
            list += FeedTask("SWH:$swhTerm") { fetchSoftwareHeritage(swhTerm) }
        }

        return list
    }

    private fun fetchText(url: String): String {
        requestsSent.incrementAndGet()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (compatible; NovaAddonHarvester/3.0)")
            .header("Accept", "application/json,text/plain,*/*")
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) "" else resp.body?.string()?.take(600_000).orEmpty()
            }
        }.getOrDefault("")
    }

    private fun fetchGrepApp(fragment: String, page: Int): List<BundledAddon> {
        val enc = URLEncoder.encode(fragment, "UTF-8")
        val body = fetchText("https://grep.app/api/search?q=$enc&page=$page")
        if (body.isBlank() || !markBodyFresh(body)) return emptyList()
        return extractAddonsFromText(body, "grep.app")
    }

    private fun fetchSourcegraph(query: String): List<BundledAddon> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val body = fetchText("https://sourcegraph.com/.api/search/stream?q=$enc&v=V3")
        if (body.isBlank() || !markBodyFresh(body)) return emptyList()
        return extractAddonsFromText(body, "sourcegraph")
    }

    private fun fetchSearchCode(fragment: String, page: Int): List<BundledAddon> {
        val enc = URLEncoder.encode(fragment, "UTF-8")
        val body = fetchText("https://searchcode.com/api/codesearch_I/?q=$enc&p=$page")
        if (body.isBlank() || !markBodyFresh(body)) return emptyList()
        return extractAddonsFromText(body, "searchcode")
    }

    private fun fetchNpmRegistry(query: String, from: Int): List<BundledAddon> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val body = fetchText("https://registry.npmjs.org/-/v1/search?text=$enc&size=100&from=$from")
        if (body.isBlank()) return emptyList()
        return extractAddonsFromText(body, "npm")
    }

    private fun fetchSoftwareHeritage(term: String): List<BundledAddon> {
        val enc = URLEncoder.encode(term, "UTF-8")
        val body = fetchText("https://archive.softwareheritage.org/api/1/origin/search/$enc/?limit=100")
        if (body.isBlank()) return emptyList()
        return extractAddonsFromText(body, "swh")
    }

    internal fun extractAddonsFromText(text: String, sourceTag: String): List<BundledAddon> {
        val out = mutableListOf<BundledAddon>()
        val unescaped = text.replace("\\/", "/").replace("\\\"", "\"")
        for (m in MANIFEST_URL_RE.findAll(unescaped)) {
            val rawUrl = m.value.trimEnd(',', ';', '"', '\'', ')', ']', '}', '\\', '.')
            foundRaw.incrementAndGet()
            if (!AddonTorrentGuard.isSafeManifestUrl(rawUrl)) {
                blockedTorrent.incrementAndGet()
                continue
            }
            val host = runCatching { URI(rawUrl).host.orEmpty() }.getOrDefault("")
            if (host.isBlank() || BLOCKED_HOSTS.any { host.endsWith(it) || host.equals(it, ignoreCase = true) }) {
                continue
            }
            val key = canonicalKey(rawUrl)
            if (!seenUrls.add(key)) {
                skippedDupes.incrementAndGet()
                continue
            }
            val niceName = deriveName(host, rawUrl)
            if (!AddonTorrentGuard.isNonTorrentMetadata(niceName, sourceTag, rawUrl)) {
                blockedTorrent.incrementAndGet()
                continue
            }
            out += BundledAddon(
                id = "harv_${shortHash(key)}",
                name = niceName,
                description = "Auto-discovered via $sourceTag ($host)",
                category = inferCategory(rawUrl, niceName),
                manifestUrl = rawUrl,
                base = rawUrl.substringBefore('?').removeSuffix("/manifest.json"),
                providesStreams = inferStreams(rawUrl, niceName),
                torrentFree = true,
                removable = true,
                isCustom = true
            )
        }
        return out
    }

    private fun ingestDiscovered(items: List<BundledAddon>, feedName: String) {
        if (items.isEmpty()) return
        val added = store.installBatch(items)
        if (added > 0) {
            admitted.addAndGet(added)
            lastAddedName = items.first().name
            updateState(running = isRunning(), cycle = _state.value.cycle, activeFeed = "$feedName (+$added)")
        }
    }

    private fun updateState(running: Boolean, cycle: Int, activeFeed: String) {
        val elapsed = (System.currentTimeMillis() - startedAtMs.get()).coerceAtLeast(1L)
        val totalFound = foundRaw.get()
        val rate = (totalFound * 1000f) / elapsed.toFloat()
        _state.value = HarvesterState(
            running = running,
            foundRaw = totalFound,
            admitted = admitted.get(),
            skippedDupes = skippedDupes.get(),
            blockedTorrent = blockedTorrent.get(),
            requestsSent = requestsSent.get(),
            cycle = cycle,
            elapsedMs = elapsed,
            ratePerSec = rate,
            activeFeed = activeFeed,
            lastAddedName = lastAddedName,
            lastError = lastError
        )
    }

    private fun markBodyFresh(body: String): Boolean {
        val h = shortHash(body)
        return seenBodyHashes.add(h)
    }

    private fun shortHash(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        return buildString(12) {
            for (i in 0 until 6) append("%02x".format(d[i]))
        }
    }

    private fun canonicalKey(url: String): String =
        url.trim().substringBefore('?').lowercase().removePrefix("https://").removePrefix("http://").trimEnd('/')

    private fun deriveName(host: String, url: String): String {
        val sub = host.removePrefix("www.").substringBefore('.')
            .replace(Regex("^[a-f0-9]{8,}-"), "")
            .replace('-', ' ')
            .replace('_', ' ')
            .trim()
        val base = if (sub.length >= 3) sub else host.substringBefore('.')
        return base.split(' ').filter { it.isNotBlank() }
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
            .take(40)
            .ifBlank { "Community Addon" }
    }

    private fun inferCategory(url: String, name: String): String {
        val low = "$url $name".lowercase()
        return when {
            "sub" in low || "opensub" in low || "addic7ed" in low -> "subtitles"
            "catalog" in low || "imdb" in low || "tmdb" in low || "trakt" in low || "kitsu" in low -> "catalog"
            else -> "streams"
        }
    }

    private fun inferStreams(url: String, name: String): Boolean =
        inferCategory(url, name) == "streams"

    companion object {
        @Volatile private var sharedInstance: AddonContinuousHarvester? = null

        fun shared(store: AddonManagerStore): AddonContinuousHarvester =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: AddonContinuousHarvester(store).also { sharedInstance = it }
            }

        internal val MANIFEST_URL_RE = Regex(
            """https://[a-zA-Z0-9][a-zA-Z0-9.-]*\.[a-zA-Z]{2,}(?::\d+)?(?:/[^\s"'<>\\)`\]]*)?/manifest\.json""",
            RegexOption.IGNORE_CASE
        )

        private val BLOCKED_HOSTS = setOf(
            "example.com", "localhost", "127.0.0.1", "0.0.0.0",
            "github.com", "raw.githubusercontent.com", "gitlab.com", "gist.github.com",
            "youtube.com", "discord.com", "reddit.com", "twitter.com", "x.com"
        )

        private val RAW_DIRECTORY_URLS = listOf(
            "stremio-addons-list" to "https://raw.githubusercontent.com/danamag/stremio-addons-list/main/README.md",
            "stremio-addon-guide" to "https://raw.githubusercontent.com/Stremio/stremio-addon-guide/master/README.md",
            "stremio-addons.net" to "https://stremio-addons.net/",
            "stremio-community-addons" to "https://raw.githubusercontent.com/stremio-community/addons/main/README.md",
            "beamup-addons" to "https://stremio-addons.net/catalog"
        )

        private val GREP_FRAGMENTS = listOf(
            "/manifest.json",
            "baby-beamup.club",
            "elfhosted.com/manifest.json",
            "koyeb.app/manifest.json",
            "hf.space/manifest.json",
            "vercel.app/manifest.json",
            "workers.dev/manifest.json",
            "onrender.com/manifest.json",
            "fly.dev/manifest.json",
            "railway.app/manifest.json",
            "stremio-addon-sdk",
            "addonBuilder"
        )

        private val SOURCEGRAPH_QUERIES = listOf(
            """/https:\/\/[a-z0-9.-]+\/manifest\.json/ count:200""",
            """/https:\/\/[a-z0-9.-]+\.(baby-beamup\.club|elfhosted\.com|koyeb\.app)\/[^\s"']*manifest\.json/ count:200""",
            """"stremio" "manifest.json" "providesStreams" count:150""",
            """"stremio-addon" "https://" "manifest.json" count:150"""
        )

        private val SEARCHCODE_FRAGMENTS = listOf(
            "manifest.json stremio",
            "baby-beamup.club",
            "elfhosted.com manifest",
            "addonBuilder resources stream",
            "vercel.app manifest.json",
            "workers.dev manifest.json"
        )

        private val NPM_TERMS = listOf(
            "stremio-addon",
            "stremio-stream",
            "stremio-catalog",
            "stremio-subtitle",
            "stremio"
        )

        private val SWH_TERMS = listOf(
            "stremio-addon",
            "stremio",
            "beamup",
            "cinemeta"
        )
    }
}
