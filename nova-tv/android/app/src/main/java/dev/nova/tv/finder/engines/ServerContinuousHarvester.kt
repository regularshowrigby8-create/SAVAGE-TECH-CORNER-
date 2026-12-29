package dev.nova.tv.finder.engines

import app.nova.plane.v3.ObstacleGuesser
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
 * Engine 2 — Rapid Continuous Mirror-First Server Scraper.
 *
 * Strictly separate from the addon lane (`0` imports of `dev.nova.addon`).
 * Implements `nova-engine-core.md` §2 & §20: points at existing public
 * open-source code indexes & Certificate Transparency logs instead of building
 * scrapers from scratch or stalling on GitHub's 10 req/min search wall:
 *
 *   1. **grep.app** public JSON API (fan-out over `embed/movie`, `embed/tv`, `?tmdb=`, `prorcp`, `BASEDOM`, etc.)
 *   2. **Sourcegraph** public streaming search API (regex `count:200`)
 *   3. **searchcode.com** public JSON API (second independent corpus)
 *   4. **crt.sh** Certificate Transparency subdomain mirrors on live families
 *   5. **Software Heritage** origin URL enumeration
 *   6. **Raw public directory feeds** (`raw.githubusercontent.com` FMHY / streaming markdowns)
 *
 * Every candidate snippet runs through [ObstacleGuesser.guess] (6 regexes from §20)
 * to tag required solver rungs (`CF_MANAGED`, `TURNSTILE`, `JS_CRYPTO`, `JS_OBFUSCATED`,
 * `TLS_FP`), blocks torrent/magnet/debrid/parked hosts, SHA-256 dedupes bodies,
 * and continuously installs discovered active server templates directly into
 * [DynamicServerPoolEngine] until the user taps **Stop**.
 */
class ServerContinuousHarvester(
    private val pool: DynamicServerPoolEngine,
    baseClient: OkHttpClient = OkHttpClient(),
    private val concurrency: Int = 32,
    private val onInstall: (DynamicServerPoolEngine.DynamicServerRecord) -> Unit = {},
    private val knownHosts: () -> List<String> = { emptyList() }
) {
    data class HarvesterState(
        val running: Boolean = false,
        val foundRaw: Int = 0,
        val admitted: Int = 0,
        val skippedDupes: Int = 0,
        val blockedUnsafe: Int = 0,
        val requestsSent: Int = 0,
        val cycle: Int = 0,
        val elapsedMs: Long = 0L,
        val ratePerSec: Float = 0f,
        val activeFeed: String = "Idle",
        val lastAddedName: String = "",
        val obstacleTagged: Int = 0,
        val lastError: String = ""
    )

    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(7, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null

    private val _state = MutableStateFlow(HarvesterState())
    val state: StateFlow<HarvesterState> = _state.asStateFlow()

    private val seenHosts = ConcurrentHashMap.newKeySet<String>()
    private val seenBodyHashes = ConcurrentHashMap.newKeySet<String>()
    private val foundRaw = AtomicInteger(0)
    private val admitted = AtomicInteger(0)
    private val skippedDupes = AtomicInteger(0)
    private val blockedUnsafe = AtomicInteger(0)
    private val requestsSent = AtomicInteger(0)
    private val obstacleTagged = AtomicInteger(0)
    private val startedAtMs = AtomicLong(0L)
    @Volatile private var lastAddedName: String = ""
    @Volatile private var lastError: String = ""

    fun start() {
        if (job?.isActive == true) return
        // Preserve cumulative progress across stop/start & navigation so nothing resets!
        if (startedAtMs.get() == 0L) startedAtMs.set(System.currentTimeMillis())
        lastError = ""
        // Merge any newly known hosts without clearing previously seen items.
        pool.allRecords().forEach { rec ->
            extractHost(rec.homeUrl)?.let { seenHosts.add(it) }
        }
        knownHosts().forEach { url ->
            extractHost(url)?.let { seenHosts.add(it) }
        }

        _state.value = _state.value.copy(running = true, activeFeed = "Starting mirror fan-out…")

        job = scope.launch {
            val sem = Semaphore(concurrency)
            var cycle = 0
            try {
                while (isActive) {
                    cycle++
                    val tasks = buildCycleTasks(cycle)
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
                    delay(250L)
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

    private data class FeedTask(val name: String, val fetcher: suspend () -> List<DynamicServerPoolEngine.DynamicServerRecord>)

    private fun buildCycleTasks(cycle: Int): List<FeedTask> {
        val list = mutableListOf<FeedTask>()

        // 1. Raw curated streaming directories on cycle 1 and every 5th cycle
        if (cycle == 1 || cycle % 5 == 0) {
            for ((name, url) in RAW_SERVER_LISTS) {
                list += FeedTask(name) {
                    val body = fetchText(url)
                    if (body.isBlank() || !markBodyFresh(body)) emptyList()
                    else extractServersFromText(body, name)
                }
            }
        }

        // 2. grep.app public JSON API fan-out (NO GitHub auth wall!)
        val grepSlice = GREP_FRAGMENTS.drop(((cycle - 1) * 4) % GREP_FRAGMENTS.size).take(4)
        for (frag in grepSlice) {
            val gPage = ((cycle - 1) / 4) + 1
            list += FeedTask("grep.app:$frag#$gPage") { fetchGrepApp(frag, gPage) }
        }

        // 3. Sourcegraph public streaming search (regex + count:200!)
        val sgQuery = SOURCEGRAPH_QUERIES[(cycle - 1) % SOURCEGRAPH_QUERIES.size]
        list += FeedTask("Sourcegraph") { fetchSourcegraph(sgQuery) }

        // 4. searchcode.com secondary corpus
        val scFrag = SEARCHCODE_FRAGMENTS[(cycle - 1) % SEARCHCODE_FRAGMENTS.size]
        list += FeedTask("searchcode:$scFrag#$cycle") { fetchSearchCode(scFrag, cycle - 1) }

        // 5. crt.sh Certificate Transparency subdomain mirror discovery
        val ctRoot = CT_ROOTS[(cycle - 1) % CT_ROOTS.size]
        list += FeedTask("crt.sh:$ctRoot") { fetchCrtSh(ctRoot) }

        // 6. Software Heritage origin enumeration
        if (cycle <= 4) {
            val swhTerm = SWH_TERMS[(cycle - 1) % SWH_TERMS.size]
            list += FeedTask("SWH:$swhTerm") { fetchSoftwareHeritage(swhTerm) }
        }

        return list
    }

    private fun fetchText(url: String): String {
        requestsSent.incrementAndGet()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (compatible; NovaServerHarvester/3.0)")
            .header("Accept", "application/json,text/plain,*/*")
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) "" else resp.body?.string()?.take(650_000).orEmpty()
            }
        }.getOrDefault("")
    }

    private fun fetchGrepApp(fragment: String, page: Int): List<DynamicServerPoolEngine.DynamicServerRecord> {
        val enc = URLEncoder.encode(fragment, "UTF-8")
        val body = fetchText("https://grep.app/api/search?q=$enc&page=$page")
        if (body.isBlank() || !markBodyFresh(body)) return emptyList()
        return extractServersFromText(body, "grep.app")
    }

    private fun fetchSourcegraph(query: String): List<DynamicServerPoolEngine.DynamicServerRecord> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val body = fetchText("https://sourcegraph.com/.api/search/stream?q=$enc&v=V3")
        if (body.isBlank() || !markBodyFresh(body)) return emptyList()
        return extractServersFromText(body, "sourcegraph")
    }

    private fun fetchSearchCode(fragment: String, page: Int): List<DynamicServerPoolEngine.DynamicServerRecord> {
        val enc = URLEncoder.encode(fragment, "UTF-8")
        val body = fetchText("https://searchcode.com/api/codesearch_I/?q=$enc&p=$page")
        if (body.isBlank() || !markBodyFresh(body)) return emptyList()
        return extractServersFromText(body, "searchcode")
    }

    private fun fetchCrtSh(domain: String): List<DynamicServerPoolEngine.DynamicServerRecord> {
        val enc = URLEncoder.encode("%.$domain", "UTF-8")
        val body = fetchText("https://crt.sh/?q=$enc&output=json")
        if (body.isBlank() || !markBodyFresh(body)) return emptyList()
        val out = mutableListOf<DynamicServerPoolEngine.DynamicServerRecord>()
        for (m in CT_HOST_RE.findAll(body)) {
            val host = m.groupValues[1].lowercase().removePrefix("*.")
            if (host.contains('*') || !host.endsWith(domain)) continue
            buildRecord(
                host = host,
                movieTpl = "https://$host/embed/movie/{tmdb}",
                tvTpl = "https://$host/embed/tv/{tmdb}/{s}/{e}",
                sourceTag = "crt.sh",
                contextSnippet = body.take(400)
            )?.let { out += it }
        }
        return out
    }

    private fun fetchSoftwareHeritage(term: String): List<DynamicServerPoolEngine.DynamicServerRecord> {
        val enc = URLEncoder.encode(term, "UTF-8")
        val body = fetchText("https://archive.softwareheritage.org/api/1/origin/search/$enc/?limit=100")
        if (body.isBlank()) return emptyList()
        return extractServersFromText(body, "swh")
    }

    internal fun extractServersFromText(text: String, sourceTag: String): List<DynamicServerPoolEngine.DynamicServerRecord> {
        val out = mutableListOf<DynamicServerPoolEngine.DynamicServerRecord>()
        val unescaped = text.replace("\\/", "/").replace("\\\"", "\"")
        val obstGlobal = ObstacleGuesser.guess(unescaped)
        for (m in EMBED_URL_RE.findAll(unescaped)) {
            val rawUrl = m.value.trimEnd(',', ';', '"', '\'', ')', ']', '}', '\\', '.')
            val host = extractHost(rawUrl) ?: continue
            val low = rawUrl.lowercase()
            val (movieTpl, tvTpl) = when {
                "/embed/movie/" in low -> "https://$host/embed/movie/{tmdb}" to "https://$host/embed/tv/{tmdb}/{s}/{e}"
                "/v2/embed/movie" in low -> "https://$host/v2/embed/movie/{tmdb}" to "https://$host/v2/embed/tv/{tmdb}/{s}/{e}"
                "/v3/embed/movie" in low -> "https://$host/v3/embed/movie/{tmdb}" to "https://$host/v3/embed/tv/{tmdb}/{s}/{e}"
                "/player/movie/" in low -> "https://$host/player/movie/{tmdb}" to "https://$host/player/tv/{tmdb}/{s}/{e}"
                "tmdb=" in low -> "https://$host/embed/movie?tmdb={tmdb}" to "https://$host/embed/tv?tmdb={tmdb}&season={s}&episode={e}"
                "/movie/" in low -> "https://$host/embed/movie/{tmdb}" to "https://$host/embed/tv/{tmdb}/{s}/{e}"
                else -> "https://$host/embed/movie/{tmdb}" to "https://$host/embed/tv/{tmdb}/{s}/{e}"
            }
            val start = (m.range.first - 160).coerceAtLeast(0)
            val end = (m.range.last + 160).coerceAtMost(unescaped.length)
            val localCtx = unescaped.substring(start, end)
            val obst = if (!ObstacleGuesser.guess(localCtx).isEmpty) ObstacleGuesser.guess(localCtx) else obstGlobal
            if (!obst.isEmpty) obstacleTagged.incrementAndGet()
            buildRecord(host, movieTpl, tvTpl, sourceTag, localCtx, obst.minRung, obst.labels().joinToString(","))?.let {
                out += it
            }
        }
        return out
    }

    private fun buildRecord(
        host: String,
        movieTpl: String,
        tvTpl: String,
        sourceTag: String,
        contextSnippet: String,
        minRung: Int = 0,
        obstLabel: String = ""
    ): DynamicServerPoolEngine.DynamicServerRecord? {
        foundRaw.incrementAndGet()
        val cleanHost = host.lowercase().removePrefix("www.").trim()
        if (cleanHost.isBlank() || '.' !in cleanHost) return null
        if (BLOCKED_HOSTS.any { cleanHost == it || cleanHost.endsWith(".$it") }) return null
        if (TORRENT_WORDS.any { it in cleanHost || it in movieTpl.lowercase() }) {
            blockedUnsafe.incrementAndGet()
            return null
        }
        if (!seenHosts.add(cleanHost)) {
            skippedDupes.incrementAndGet()
            return null
        }
        val family = cleanHost.split('.').dropLast(1).lastOrNull()?.take(20).orEmpty().ifBlank { cleanHost }
        val niceName = family.replace('-', ' ').split(' ').filter { it.isNotBlank() }
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
            .take(36)
        val reason = buildString {
            append(sourceTag)
            if (obstLabel.isNotBlank()) append(" [r$minRung:$obstLabel]")
        }
        return DynamicServerPoolEngine.DynamicServerRecord(
            id = "harv_${shortHash(cleanHost)}",
            name = "$niceName ($cleanHost)".take(56),
            homeUrl = "https://$cleanHost",
            movieTemplate = movieTpl,
            tvTemplate = tvTpl,
            family = family,
            tier = "C", // §20: newly crawled rows enter at Tier C until proven in play!
            state = DynamicServerPoolEngine.State.ACTIVE.name,
            lastReason = reason,
            lastCheckedMs = System.currentTimeMillis()
        )
    }

    private fun ingestDiscovered(items: List<DynamicServerPoolEngine.DynamicServerRecord>, feedName: String) {
        if (items.isEmpty()) return
        val installed = pool.installActiveBatch(items)
        items.forEach { rec ->
            runCatching { onInstall(rec) }
        }
        admitted.addAndGet(installed)
        lastAddedName = items.first().name
        updateState(running = isRunning(), cycle = _state.value.cycle, activeFeed = "$feedName (+$installed)")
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
            blockedUnsafe = blockedUnsafe.get(),
            requestsSent = requestsSent.get(),
            cycle = cycle,
            elapsedMs = elapsed,
            ratePerSec = rate,
            activeFeed = activeFeed,
            lastAddedName = lastAddedName,
            obstacleTagged = obstacleTagged.get(),
            lastError = lastError
        )
    }

    private fun extractHost(url: String): String? =
        runCatching { URI(url).host?.lowercase()?.removePrefix("www.")?.takeIf { it.isNotBlank() } }.getOrNull()

    private fun markBodyFresh(body: String): Boolean = seenBodyHashes.add(shortHash(body))

    private fun shortHash(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        return buildString(12) {
            for (i in 0 until 6) append("%02x".format(d[i]))
        }
    }

    companion object {
        internal val EMBED_URL_RE = Regex(
            """https://[a-zA-Z0-9][a-zA-Z0-9.-]*\.[a-zA-Z]{2,}(?:/(?:v[0-9]+/)?(?:embed|player|e|watch|movie|tv)/[^\s"'<>\\)`\]]*|\?[^\s"'<>\\)`\]]*(?:tmdb|imdb)=[^\s"'<>\\)`\]]*)""",
            RegexOption.IGNORE_CASE
        )
        private val CT_HOST_RE = Regex(""""common_name"\s*:\s*"([^"]+)"""")

        private val BLOCKED_HOSTS = setOf(
            "example.com", "localhost", "127.0.0.1", "0.0.0.0",
            "github.com", "raw.githubusercontent.com", "gitlab.com", "youtube.com",
            "youtu.be", "vimeo.com", "dailymotion.com", "facebook.com", "instagram.com",
            "twitter.com", "x.com", "tiktok.com", "twitch.tv", "spotify.com",
            "reddit.com", "discord.com", "google.com", "gstatic.com", "cloudflare.com",
            "themoviedb.org", "imdb.com", "omdbapi.com", "fanart.tv", "trakt.tv"
        )

        private val TORRENT_WORDS = listOf(
            "torrent", "magnet", "real-debrid", "alldebrid", "premiumize", "torbox",
            "debrid", "piratebay", "1337x", "nyaa", "yts.", "rarbg", "rutracker", "p2p"
        )

        private val RAW_SERVER_LISTS = listOf(
            "fmhy-video" to "https://raw.githubusercontent.com/fmhy/FMHY/main/docs/videopiracyguide.md",
            "awesome-streaming" to "https://raw.githubusercontent.com/Igglybuff/awesome-piracy/master/readme.md"
        )

        private val GREP_FRAGMENTS = listOf(
            "embed/movie",
            "embed/tv",
            "?tmdb=",
            "embed?imdb=",
            "v2/embed/movie",
            "player/movie",
            "prorcp",
            "serversList",
            "data-hash",
            "BASEDOM",
            "generate.php",
            "vidsrc",
            "vidlink",
            "vidfast",
            "autoembed",
            "multiembed"
        )

        private val SOURCEGRAPH_QUERIES = listOf(
            """/https:\/\/[a-z0-9.-]+\/embed\/movie\/(\$\{|[0-9{])/ count:200""",
            """/https:\/\/[a-z0-9.-]+\/v[23]\/embed\/movie/ count:200""",
            """/https:\/\/[a-z0-9.-]+\/player\/movie\// count:150""",
            """/https:\/\/[a-z0-9.-]+\/embed\/tv\// count:200"""
        )

        private val SEARCHCODE_FRAGMENTS = listOf(
            "embed/movie tmdb",
            "embed/tv season episode",
            "vidsrc embed",
            "multiembed tmdb",
            "autoembed movie",
            "player/movie tmdb"
        )

        private val CT_ROOTS = listOf(
            "vidsrc.me", "vidsrc.to", "vidsrc.xyz", "vidlink.pro", "vidfast.pro",
            "multiembed.mov", "autoembed.cc", "moviesapi.club", "embedmaster.link", "vidora.stream"
        )

        private val SWH_TERMS = listOf(
            "vidsrc", "tmdb-embed", "movie-embed", "streaming-api"
        )
    }
}
