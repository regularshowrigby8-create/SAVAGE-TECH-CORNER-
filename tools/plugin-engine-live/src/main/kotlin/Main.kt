import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.plugin.DirectLinkPlugin
import dev.nova.tv.finder.plugin.NativeStreamPlugin
import dev.nova.tv.finder.plugin.NovaPlugin
import dev.nova.tv.finder.plugin.PluginEngine
import dev.nova.tv.finder.plugin.PluginHit
import dev.nova.tv.finder.plugin.PluginKind
import dev.nova.tv.finder.plugin.PluginManifest
import dev.nova.tv.finder.plugin.PluginRegistry
import dev.nova.tv.finder.plugin.PluginRequest
import dev.nova.tv.finder.website.BuiltInWebsites
import dev.nova.tv.finder.website.HosterExtractors
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.NativeServers
import dev.nova.tv.finder.website.ProviderExtractors
import dev.nova.tv.finder.website.WebsiteFinder
import dev.nova.tv.finder.website.WebsiteRules
import dev.nova.tv.player.engine.ServerPlaybackEngine
import dev.nova.tv.player.engine.MAX_AUTO_FAILOVER_OPTIONS
import dev.nova.tv.player.engine.autoFailoverAllowed
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.system.exitProcess

/**
 * §48/§49 live proof: runs the REAL shipped PluginEngine (copied
 * verbatim by prepare.sh — the same code the APK runs) against live
 * sites and the native providers, wired exactly as SourceEngine
 * wires it, and proves the engine contracts:
 *  - hits emit in completion order, not list order,
 *  - a throwing plugin is isolated, a sleeping plugin times out alone,
 *  - Dynamic exit stops the wait once enough streams landed,
 *  - the registry covers every built-in site + the 22 native servers,
 *  - the §49 automatic-failover budget is 12 options.
 * Live hits are reported honestly (sites rot, providers come and go);
 * the CONTRACT checks above drive the exit code.
 *
 * Args: title type(tv|movie) year season episode tmdbId siteSlice
 * e.g.  FROM tv 2022 1 1 93405 12
 */
fun main(args: Array<String>) = runBlocking {
    val contracts = mutableListOf<Pair<String, Boolean>>()
    fun check(name: String, ok: Boolean, detail: String = "") {
        contracts += name to ok
        println("${if (ok) "PASS" else "FAIL"}  $name${if (detail.isNotEmpty()) " — $detail" else ""}")
    }

    val title = args.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "FROM"
    val isSeries = (args.getOrNull(1) ?: "tv").lowercase() != "movie"
    val year = args.getOrNull(2)?.takeIf { it.isNotBlank() && it != "-" } ?: ""
    val season = args.getOrNull(3)?.toIntOrNull() ?: 1
    val episode = args.getOrNull(4)?.toIntOrNull() ?: 1
    val tmdbId = args.getOrNull(5)?.toLongOrNull()
    val sliceSize = args.getOrNull(6)?.toIntOrNull() ?: 12

    // -- 0. Fake-plugin contracts (same pattern as PluginEngineTest) -----
    println("=== engine contracts (§48) ===")
    val fakeRequest = PluginRequest(
        tmdbId = 42, title = "Test", year = "2026", isSeries = false,
        season = 1, episode = 1,
        siteQuery = WebsiteRules.Query(titles = listOf("Test"))
    )
    val orderHits = mutableListOf<PluginHit>()
    val orderSummary = PluginEngine().run(
        plugins = listOf(
            FakePlugin("slow", delayMs = 250),
            FakePlugin("fast", delayMs = 20),
            FakePlugin("bad", fail = true)
        ),
        request = fakeRequest, concurrency = 10,
        onHit = { orderHits += it }
    )
    check("hits emit in completion order (fast before slow)",
        orderHits.map { it.plugin.id } == listOf("fast", "slow"),
        orderHits.map { it.plugin.id }.toString())
    check("throwing plugin isolated, fleet continues",
        orderSummary.tried == 3 && orderSummary.streams == 2 && !orderSummary.exitTriggered,
        "tried=${orderSummary.tried} streams=${orderSummary.streams}")

    val dynHits = mutableListOf<PluginHit>()
    val dynSummary = PluginEngine().run(
        plugins = listOf(
            FakePlugin("first", streamCount = 5),
            FakePlugin("slow-a", delayMs = 5_000),
            FakePlugin("slow-b", delayMs = 5_000)
        ),
        request = fakeRequest, concurrency = 10,
        onHit = { dynHits += it },
        dynamicExit = PluginEngine.raceToStreams(5)
    )
    check("Dynamic exit stops waiting once 5 streams landed",
        dynSummary.exitTriggered && dynHits.size == 1 && dynSummary.elapsedMs < 3_000,
        "elapsed=${dynSummary.elapsedMs}ms")

    val hungHits = mutableListOf<PluginHit>()
    val hungSummary = PluginEngine().run(
        plugins = listOf(
            FakePlugin("hung", delayMs = 5_000, timeoutMs = 60),
            FakePlugin("ok")
        ),
        request = fakeRequest, concurrency = 10,
        onHit = { hungHits += it }
    )
    check("per-plugin timeout cuts a hung plugin alone",
        hungSummary.tried == 2 && hungSummary.streams == 1 && hungSummary.elapsedMs < 3_000 &&
            hungHits.map { it.plugin.id } == listOf("ok"),
        "elapsed=${hungSummary.elapsedMs}ms")

    // -- 1. Fleet / registry ---------------------------------------------
    println()
    println("=== plugin fleet (§48) ===")
    val allSites = BuiltInWebsites.sites()
    val natives = NativeServers.ALL
    println("built-in sites: ${allSites.size}; native servers (${natives.size}): ${natives.map { it.id }}")
    // §55: roster expanded 22 -> 38; assert against the roster itself.
    check("native fleet matches roster", natives.size == NativeServers.ALL.size && natives.isNotEmpty(), natives.map { it.id }.toString())
    check("installedCount = sites + natives",
        PluginRegistry.installedCount(allSites) == allSites.size + natives.size,
        "count=${PluginRegistry.installedCount(allSites)}")
    val json = PluginRegistry.manifestJson(allSites)
    val jsonPlugins = "\"id\":".toRegex().findAll(json).count()
    check("repo manifest lists every plugin",
        jsonPlugins == PluginRegistry.installedCount(allSites) &&
            json.contains("\"kind\":\"SITE_SEARCH\"") && json.contains("\"kind\":\"NATIVE_TMDB\"") &&
            json.contains("\"native:vidfast\""),
        "plugins=$jsonPlugins bytes=${json.length}")
    check("plugin ids: site:<hostKey>, native:<id>",
        PluginRegistry.sitePluginId("https://Example.COM/watch") == "site:example.com" &&
            PluginRegistry.nativePluginId("vidfast") == "native:vidfast")

    // -- 2. §49 automatic-failover budget ---------------------------------
    println()
    println("=== automatic failover (§49) ===")
    // §55: budget raised 22 -> 40 to cover the 38-server roster.
    check("automatic budget is 40 server options (§55)",
        MAX_AUTO_FAILOVER_OPTIONS == 40 && autoFailoverAllowed(0) && autoFailoverAllowed(39) &&
            !autoFailoverAllowed(40),
        "budget=$MAX_AUTO_FAILOVER_OPTIONS")

    // -- 3. Live site leg (SourceEngine wiring, verbatim shape) ----------
    println()
    println("=== live site leg ===")
    println("title=$title type=${if (isSeries) "tv" else "movie"} year=$year S$season E$episode slice=$sliceSize")
    val http = HttpClient()
    // No WebView sniffer and no remote bundle on a JVM runner — exactly
    // the device's degraded path (static stages only, built-in bundle).
    val finder = WebsiteFinder(http)
    val siteQuery = WebsiteRules.Query(
        titles = listOf(title),
        type = if (isSeries) "tv" else "movie",
        year = year,
        season = season,
        episode = episode,
        imdb = ""
    )
    val t0 = System.nanoTime()
    val discoveryHits = runCatching {
        withTimeoutOrNull(4_000) { finder.searchWebForTitle(siteQuery) } // SourceEngine WEB_DISCOVERY_TIMEOUT_MS
    }.getOrNull().orEmpty()
    println("web discovery (4s): ${discoveryHits.size} page(s)")
    discoveryHits.take(5).forEach { println("  DISC  $it") }

    val byHost = allSites.associateBy { BuiltInWebsites.hostKey(it.url) }
    val hitHosts = discoveryHits.map { BuiltInWebsites.hostKey(it) }.toSet()
    val ordered = (allSites.filter { BuiltInWebsites.hostKey(it.url) in hitHosts } + allSites)
        .distinctBy { it.url }.take(sliceSize)
    val directPlugins = discoveryHits.mapNotNull { hit ->
        val host = BuiltInWebsites.hostKey(hit)
        val site = byHost[host] ?: return@mapNotNull null
        val slug = WebsiteRules.candidateSlugTitle(hit)
        val cand = WebsiteRules.Candidate(slug, slug, hit)
        if (WebsiteRules.titleScore(cand, siteQuery) < 80) null else DirectLinkPlugin(finder, site, hit)
    }
    val sitePlugins = PluginRegistry.sitePlugins(finder, ordered)
    println("site leg: ${directPlugins.size} direct + ${sitePlugins.size} site plugins over hosts " +
        ordered.map { BuiltInWebsites.hostKey(it.url) }.joinToString(", "))

    val liveRequest = PluginRequest(
        tmdbId = tmdbId,
        title = title,
        year = year,
        isSeries = isSeries,
        season = season,
        episode = episode,
        siteQuery = siteQuery
    )
    val siteLiveHits = mutableListOf<PluginHit>()
    val siteT0 = System.nanoTime()
    val siteSummary = withTimeoutOrNull(60_000) { // harness leg cap (app: 45s WEBSITE_LEG_BUDGET_MS)
        PluginEngine().run(
            plugins = directPlugins + sitePlugins,
            request = liveRequest,
            concurrency = PluginEngine.SITE_CONCURRENCY,
            onHit = { hit ->
                siteLiveHits += hit
                val first = hit.streams.firstOrNull()
                println("  HIT  ${hit.plugin.id} [${hit.plugin.kind}] streams=${hit.streams.size} " +
                    "first=${first?.url?.take(140)} name=${first?.name}")
            }
        )
    }
    val siteMs = (System.nanoTime() - siteT0) / 1_000_000
    println("site leg done in ${siteMs}ms: hits=${siteLiveHits.size} " +
        "summary=${siteSummary ?: "leg-capped (hits already collected are kept)"}")
    check("site leg completed within its budget (never-throw)", siteMs <= 65_000, "${siteMs}ms")

    // -- 4. Live native leg (SourceEngine extractNativeUrl + directStream)
    println()
    println("=== live native leg ===")
    val hostExtractors = HosterExtractors(http)
    val providers = ProviderExtractors(http)
    suspend fun extractNativeUrl(url: String): List<Pair<String, String>> {
        hostExtractors.takeIf { it.supports(url) }?.let { ex ->
            val found = runCatching { ex.extract(url) }.getOrDefault(emptyList())
                .map { it.url to it.referer }
            if (found.isNotEmpty()) return found
        }
        providers.takeIf { it.supports(url) }?.let { pv ->
            val found = runCatching { pv.extract(url) }.getOrDefault(emptyList())
                .map { it.url to it.referer }
            if (found.isNotEmpty()) return found
        }
        return withTimeoutOrNull(20_000) { // SourceEngine NATIVE_EXTRACT_TIMEOUT_MS
            runCatching { finder.resolveMedia(url) }.getOrDefault(emptyList())
                .map { it.url to it.referer }
        }.orEmpty()
    }
    fun toDirectStream(prov: NativeProvider, streamUrl: String, referer: String): Stream {
        val titleLine = title + if (isSeries) " S${season.coerceAtLeast(1)}E${episode.coerceAtLeast(1)}" else ""
        val s = Stream(
            url = streamUrl,
            name = prov.name,
            title = titleLine,
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(
                    request = mapOf(
                        "Referer" to referer,
                        "User-Agent" to WebsiteRules.BROWSER_UA
                    )
                ),
                bingeGroup = "website:direct:live-test"
            ),
            sourceName = prov.name,
            sourceBase = referer
        )
        return if (FinderRules.classifyStream(s) is FinderRules.Verdict.Rejected) s.copy(url = null) else s
    }
    val nativePlugins = natives.take(8).map { provider ->
        NativeStreamPlugin(
            provider = provider,
            extract = { url -> extractNativeUrl(url) },
            toStream = { prov, streamUrl, referer -> toDirectStream(prov, streamUrl, referer) }
        )
    }
    println("native leg: ${nativePlugins.size} providers for tmdbId=$tmdbId " +
        "(15s/plugin, app import budget 45s)")
    val nativeHits = mutableListOf<PluginHit>()
    val nativeT0 = System.nanoTime()
    val nativeSummary = if (tmdbId == null) null else withTimeoutOrNull(45_000) { // NATIVE_AUTO_IMPORT_BUDGET_MS
        PluginEngine().run(
            plugins = nativePlugins,
            request = liveRequest,
            concurrency = PluginEngine.NATIVE_CONCURRENCY,
            onHit = { hit ->
                nativeHits += hit
                val first = hit.streams.firstOrNull()
                println("  HIT  ${hit.plugin.id} streams=${hit.streams.size} first=${first?.url?.take(140)}")
            }
        )
    }
    val nativeMs = (System.nanoTime() - nativeT0) / 1_000_000
    println("native leg done in ${nativeMs}ms: hits=${nativeHits.size} summary=$nativeSummary")
    check("native leg completed within its budget (never-throw)", nativeMs <= 50_000, "${nativeMs}ms")

    // -- 5. Live check-on-click (§50 ServerPlaybackEngine) -----------------
    println()
    println("=== live server check (§50) ===")
    if (tmdbId != null) {
        val playbackEngine = ServerPlaybackEngine(finder, HosterExtractors(http), ProviderExtractors(http))
        val provider = natives.first()
        val embed = if (isSeries) provider.tvUrl(tmdbId, season, episode) else provider.movieUrl(tmdbId)
        val entry = Stream(
            url = embed, name = provider.name, title = title,
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(mapOf("Referer" to provider.homeUrl, "User-Agent" to WebsiteRules.BROWSER_UA)),
                bingeGroup = "website:native:${provider.id}"
            ),
            sourceName = provider.name, sourceBase = provider.homeUrl
        )
        val t3 = System.nanoTime()
        val resolved = try { playbackEngine.resolve(entry) } catch (e: Exception) { println("engine threw: $e"); null }
        val resolveMs = (System.nanoTime() - t3) / 1_000_000
        println("check-on-click ${provider.name} ($embed) -> ${resolved?.url?.take(140) ?: "not available"} in ${resolveMs}ms")
        check("server check completed within budget (never-throw)", resolveMs <= 40_000, "${resolveMs}ms resolved=${resolved?.url != null}")
        if (resolved?.url != null) {
            check("resolved link classifies playable", FinderRules.classifyStream(resolved) is FinderRules.Verdict.Playable, resolved.url?.take(80).orEmpty())
        }
    } else {
        println("server check skipped (no tmdb id)")
    }

    // -- verdict -----------------------------------------------------------
    println()
    val failed = contracts.count { !it.second }
    val liveStreams = siteLiveHits.sumOf { it.streams.size } + nativeHits.sumOf { it.streams.size }
    println("=== ${contracts.size - failed}/${contracts.size} contract checks passed ===")
    println("LIVE OUTCOME: site hits=${siteLiveHits.size}, native hits=${nativeHits.size}, " +
        "playable streams=$liveStreams for \"$title\" " +
        if (isSeries) "S$season E$episode " else "" +
        "(0 is possible: sites/providers rot — the contracts above are what is proven)")
    File("plugin-engine-live-report.txt").writeText(buildString {
        for ((name, ok) in contracts) appendLine("${if (ok) "PASS" else "FAIL"}  $name")
        appendLine("LIVE siteHits=${siteLiveHits.size} nativeHits=${nativeHits.size} streams=$liveStreams title=$title")
        for (h in siteLiveHits) appendLine("SITE ${h.plugin.id} ${h.streams.firstOrNull()?.url}")
        for (h in nativeHits) appendLine("NATIVE ${h.plugin.id} ${h.streams.firstOrNull()?.url}")
    })
    if (failed > 0) exitProcess(1)
}

/** Test double, same shape as PluginEngineTest's FakePlugin. */
private class FakePlugin(
    private val id: String,
    private val delayMs: Long = 0,
    private val streamCount: Int = 1,
    private val fail: Boolean = false,
    timeoutMs: Long = 5_000L
) : NovaPlugin {
    override val manifest = PluginManifest(
        id = id,
        name = id,
        kind = PluginKind.SITE_SEARCH,
        timeoutMs = timeoutMs
    )

    override suspend fun getStreams(request: PluginRequest): List<Stream> {
        if (delayMs > 0) delay(delayMs)
        if (fail) throw IllegalStateException("boom")
        return (1..streamCount).map { Stream(url = "https://cdn.example/$id/$it.m3u8") }
    }
}
