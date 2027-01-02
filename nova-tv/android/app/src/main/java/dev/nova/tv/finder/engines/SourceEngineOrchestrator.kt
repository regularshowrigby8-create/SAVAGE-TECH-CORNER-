package dev.nova.tv.finder.engines

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.WebsiteRules
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates all 6 source-handling engines as one verified-only pipeline:
 *
 *   1. [ProviderHealthEngine]   — persisted circuit breakers + EWMA latency + scores
 *   2. [ParallelRaceEngine]     — bounded Tier-1 fast wave + conditional Tier-2 wave
 *   3. [StreamValidatorEngine]  — deep pre-playback HTTP/HLS-segment/DASH/HTML verification
 *   4. [StreamDedupeRankEngine] — live canonical CDN dedupe + composite ranking
 *   5. [RecipePackEngine]       — declarative JSON recipes + scalable server catalog
 *   6. [TitleStreamCacheEngine] — expiry-aware instant response cache + 404 negative cache
 */
class SourceEngineOrchestrator(
    val health: ProviderHealthEngine = ProviderHealthEngine(),
    val validator: StreamValidatorEngine? = null,
    val racer: ParallelRaceEngine = ParallelRaceEngine(
        tier1Concurrency = 160,
        tier2Concurrency = 128,
        tier1ItemTimeoutMs = 6_000L,
        tier2ItemTimeoutMs = 12_000L,
        waveHardCapMs = 15_000L,
        wave2HardCapMs = 22_000L,
        globalConcurrency = ParallelRaceEngine.DEFAULT_GLOBAL_CONCURRENCY,
        perHostConcurrency = ParallelRaceEngine.DEFAULT_PER_HOST_CONCURRENCY,
        parallelAll = true
    ),
    val recipes: RecipePackEngine = RecipePackEngine(),
    val titleCache: TitleStreamCacheEngine = TitleStreamCacheEngine(),
    val pool: ServerPoolEngine = ServerPoolEngine(),
    val registries: SourceRegistryEngine = SourceRegistryEngine(pool = pool),
    val jsRuntime: NuvioJsPluginRuntime? = null,
    val poolSweeper: PoolSweepCoordinator? = null,
    val dynamicPool: DynamicServerPoolEngine = DynamicServerPoolEngine(minActive = 120),
    private val tier1DirectIds: Set<String> = DEFAULT_TIER1_DIRECT_IDS
) {
    /**
     * Playback -> server-catalog feedback. Wired at boot to
     * [FmhyServerOrchestrator] so a host that dies or 404s is quarantined and
     * replaced from the repo catalog, and a host that plays is un-quarantined.
     */
    interface ServerCatalogFeedback {
        fun onSuccess(providerId: String, latencyMs: Long)
        fun onDeath(providerId: String, status: Int, reason: String)
        fun onTitleMissing(providerId: String, reason: String)
    }

    @Volatile
    var serverCatalogFeedback: ServerCatalogFeedback? = null

    init {
        dynamicPool.seedFromRoster(
            activeProviders = dev.nova.tv.finder.website.NativeServers.ALL,
            standbyRecords = dev.nova.tv.finder.website.NativeServers.STANDBY_REPROBE
        )
    }

    /**
     * Dynamically orders providers by live [ProviderHealthEngine] score
     * (healthy & fast first), skipping any provider whose circuit is OPEN,
     * quarantined in [dynamicPool], or known to return 404 for [titleKey].
     * Also appends any dynamically promoted standby replacements from [dynamicPool]!
     */
    fun rankSeeded(
        providers: List<NativeProvider>,
        skipOpen: Boolean = true,
        titleKey: String = ""
    ): List<NativeProvider> {
        val baseIds = providers.mapTo(HashSet()) { it.id }
        val expanded = providers + dynamicPool.promotedExtras(baseIds)
        val eligible = expanded.filter { p ->
            (!skipOpen || (!health.isOpen(p.id) && !dynamicPool.isQuarantined(p.id))) &&
                (titleKey.isBlank() || !titleCache.isAbsent(titleKey, p.id))
        }
        val base = if (eligible.isEmpty() && skipOpen) emptyList() else eligible
        DiagTrace.log(
            "DYNAMIC_POOL",
            "rank in=${providers.size} expanded=${expanded.size} eligible=${base.size} ${dynamicPool.statusSummary()}"
        )
        val scored = base.sortedByDescending { p ->
            val h = health.score(p.id)
            val tierBonus = if (p.id in tier1DirectIds) 20 else 0
            val deliveryBonus = if (p.delivery != dev.nova.tv.finder.website.SourceDelivery.EMBED_ONLY) 10 else 0
            val relBonus = (health.reliability(p.id) * 15.0).toInt()
            val ewma = health.ewmaLatencyMs(p.id)
            val speedBonus = when {
                ewma > 0.0 && ewma < 1_200.0 -> 15
                ewma > 0.0 && ewma < 2_500.0 -> 8
                else -> 0
            }
            h + tierBonus + deliveryBonus + relBonus + speedBonus
        }
        // Anchor-first: the ten families with the widest catalogues are offered
        // before anything else, one mirror per family ahead of any second
        // mirror. Health ranking still decides inside the fleet and among the
        // rest, so a dead anchor costs one slot, never the ordering.
        val anchored = dev.nova.tv.finder.website.AnchorFleet.order(
            interleaveByFamily(scored, familyCap = DEFAULT_FAMILY_CAP)
        )
        return anchored
    }

    /**
     * Races [entries] in bounded parallel waves, deep-validates every resolved
     * candidate (including first HLS segment!), deduplicates shared CDNs LIVE
     * before calling [onValid], records health + per-title 404 cache entries,
     * and caches the final verified winners for instant (<5ms) revisit responses.
     */
    suspend fun raceAndValidate(
        entries: List<Stream>,
        titleKey: String = "",
        minWorking: Int = 4,
        continuousMode: Boolean = true,
        onProgress: suspend (checked: Int, total: Int, found: Int) -> Unit = { _, _, _ -> },
        resolveOne: suspend (Stream) -> Stream?,
        onValid: suspend (StreamDedupeRankEngine.RankedStream) -> Unit = {}
    ): List<StreamDedupeRankEngine.RankedStream> {
        // Live canonical CDN dedupe map: prevents emitting both VidRock and
        // Vidzee DCloud for the same `cdn2.ngcloud.app` stream before the wave finishes.
        val liveByCanonical = ConcurrentHashMap<String, StreamDedupeRankEngine.RankedStream>()
        // Separate concurrency lane for heavy WebView-sniff / challenge providers so slow
        // WebViews never starve fast direct HTTP/API extractors (CloudStream / Nuvio pattern).
        //
        // Two, not four, and waits are bounded: 98 of the trace's 120 race
        // tasks were SPA embeds, and each one's *item* timeout started before
        // it had a WebView slot — so `RACE timeout id=… after 6000ms` fired for
        // tasks that never ran a single request, while every slot-holder fought
        // the same sockets (VidRock 1611 ms under the flood, 451 ms in the
        // clean run).
        val webViewLane = kotlinx.coroutines.sync.Semaphore(WEBVIEW_LANE_PERMITS)
        // Per-family WebView lanes. The single 2-permit lane is why the trace
        // printed `skip … reason=no-webview-slot` for 100+ rows while the same
        // two slot-holders fought every socket: the anchors were queued behind
        // the rest of the catalogue. A family now gets its own lane, so a SPA
        // flood can never take a proven family's turn, and a family can never
        // hold more than its own permits. `EmbedWebProtocols` still caps the
        // number of live WebViews underneath (sniffGate), so this re-orders the
        // queue without raising the ceiling.
        val familyLanes = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Semaphore>()

        val protocolCounts = LinkedHashMap<AccessProtocol, Int>()
        val tasks = entries.mapNotNull { entry ->
            val pid = providerIdOf(entry) ?: return@mapNotNull null
            if (health.isOpen(pid)) {
                DiagTrace.logStage("ENGINE", pid, "SKIP_OPEN_CIRCUIT", "circuit breaker open from recent failures", "SKIP")
                return@mapNotNull null
            }
            if (dynamicPool.isQuarantined(pid)) {
                DiagTrace.logStage("ENGINE", pid, "SKIP_QUARANTINED", "quarantined in DynamicServerPoolEngine", "SKIP", dynamicPool.statusSummary())
                return@mapNotNull null
            }
            if (titleKey.isNotBlank() && titleCache.isAbsent(titleKey, pid)) {
                DiagTrace.logStage("ENGINE", pid, "SKIP_CACHED_404", "previously absent for $titleKey", "SKIP")
                return@mapNotNull null
            }
            // The five researched integrations, as switches. Each one can only
            // make this pass cheaper; none of them can replace a family.
            val familyKey = familyOf(pid)
            if (familyKey == "vidsrc" && !dev.nova.tv.finder.ResearchFlags.isOn(dev.nova.tv.finder.ResearchOption.VIDSRC_DECODERS)) {
                DiagTrace.logStage("ENGINE", pid, "SKIP_OPTION", "vidsrc decoders off (rcp chain skipped)", "SKIP")
                return@mapNotNull null
            }
            if (familyKey in CLOUDSTREAM_FAMILY && !dev.nova.tv.finder.ResearchFlags.isOn(dev.nova.tv.finder.ResearchOption.CLOUDSTREAM_EXTRACTORS)) {
                DiagTrace.logStage("ENGINE", pid, "SKIP_OPTION", "CloudStream extractor option off", "SKIP")
                return@mapNotNull null
            }
            val accessProfile = SourceAccessClassifierEngine.classify(
                providerId = pid,
                url = entry.url.orEmpty(),
                homeUrl = entry.requestHeaders["Referer"].orEmpty()
            )
            protocolCounts[accessProfile.protocol] = (protocolCounts[accessProfile.protocol] ?: 0) + 1
            val isFastTier = accessProfile.isTier1Fast || pid in tier1DirectIds ||
                (dev.nova.tv.finder.ResearchFlags.isOn(dev.nova.tv.finder.ResearchOption.RANK_PRESETS) &&
                    familyKey in dev.nova.tv.finder.SourceDoctrine.provenFamilies)
            val obfuscated = accessProfile.protocol == AccessProtocol.OBFUSCATED_CONTAINER
            // `.vfm` manifests are wrappers, not HLS: three reached the player in
            // the trace and every one failed on the #EXTM3U check. The tunnel
            // option is what decides whether they are still attempted.
            if (obfuscated && !dev.nova.tv.finder.ResearchFlags.isOn(dev.nova.tv.finder.ResearchOption.TUNNEL_SPOUT)) {
                DiagTrace.logStage("ENGINE", pid, "SKIP_OPTION", "obfuscated container, tunnel spout off", "SKIP")
                return@mapNotNull null
            }
            val needsWebViewLane = accessProfile.protocol == AccessProtocol.SPA_WEBVIEW_EMBED ||
                obfuscated ||
                accessProfile.protocol == AccessProtocol.JS_PLUGIN_MANIFEST
            val hostKey = runCatching { java.net.URI(entry.url.orEmpty()).host.orEmpty() }.getOrDefault("")
            ParallelRaceEngine.Task(
                id = pid,
                isTier1Direct = isFastTier,
                hostKey = hostKey,
                run = runLabel@{
                    // A WebView slot that is not free within the wait budget is
                    // a SKIP, not a timeout: without this the task sat on the
                    // semaphore while its own clock ran out.
                    val resolved = if (needsWebViewLane) {
                        // An anchor family takes its own lane; everything else
                        // shares the small one. The wait is bounded either way,
                        // so a family that never answers cannot hold the race.
                        val anchorFamily = familyKey.takeIf { it.isNotBlank() && it in ANCHOR_FAMILY_KEYS }
                        val lane = if (anchorFamily != null) {
                            familyLanes.getOrPut(anchorFamily) {
                                kotlinx.coroutines.sync.Semaphore(if (anchorFamily in PROVEN_FAMILY_KEYS) 2 else 1)
                            }
                        } else {
                            webViewLane
                        }
                        val permit = kotlinx.coroutines.withTimeoutOrNull(WEBVIEW_WAIT_MS) { lane.acquire(); true } ?: false
                        if (!permit) {
                            DiagTrace.log("ENGINE", "skip $pid reason=no-webview-slot family=${anchorFamily ?: "shared"}")
                            return@runLabel null
                        }
                        try {
                            resolveOne(entry)
                        } finally {
                            lane.release()
                        }
                    } else {
                        resolveOne(entry)
                    } ?: return@runLabel null
                    // A resolved URL is a fact; validation may only refine it.
                    // Before this the whole task (resolve + an unbounded deep
                    // validate) sat inside one item timeout, so a source that
                    // answered in 1.3 s was thrown away because its segment
                    // check had not finished by 6 s — the trace's Vidzee V4 /
                    // Vidzee DCloud / VidRock wins, logged as
                    // `RACE timeout id=vidzee after 6002ms` and ending in
                    // `race done valid=0 unique=0`.
                    publishProvisional(resolved, pid, isFastTier, liveByCanonical, onValid, titleKey)
                    val tx = validator?.let { v ->
                        kotlinx.coroutines.withTimeoutOrNull(VALIDATE_BUDGET_MS) {
                            AccessTransactionEngine.transactValidate(
                                stream = resolved,
                                validator = v,
                                providerId = pid,
                                refererFallback = entry.requestHeaders["Referer"].orEmpty()
                            )
                        }
                    }
                    val winningStream = tx?.stream ?: resolved
                    val check = tx?.result
                    when (check) {
                        is StreamValidatorEngine.Result.Invalid -> {
                            health.recordFailure(pid, check.failureType, check.reason)
                            pool.recordOutcome(pid, hit = false)
                            if (titleKey.isNotBlank() && check.failureType == ProviderHealthEngine.FailureType.HTTP_NOT_FOUND) {
                                titleCache.markAbsent(titleKey, pid)
                            }
                            DiagTrace.log("ENGINE", "reject $pid proto=${tx?.profile?.protocol?.name} reason=${check.reason} url=${DiagTrace.urlPreview(resolved.url)}")
                            null
                        }
                        is StreamValidatorEngine.Result.Valid -> {
                            health.recordSuccess(pid, check.latencyMs)
                            pool.recordOutcome(pid, hit = true)
                            // Tag confirmed HLS streams (including extensionless CDN URLs)
                            // so ExoPlayer always selects APPLICATION_M3U8.
                            val baseHints = winningStream.behaviorHints ?: StreamHints()
                            val needsHlsTag = check.kind == FinderRules.StreamKind.HLS &&
                                baseHints.bingeGroup != "website:direct:hls" &&
                                winningStream.url?.substringBefore('?')?.endsWith(".m3u8", ignoreCase = true) != true &&
                                winningStream.url?.startsWith("data:", ignoreCase = true) != true
                            val learnedQuality = check.resolutionHint
                                .takeIf { it >= 360 }
                                ?.let { "${it}p" }
                            val nextHints = baseHints.copy(
                                bingeGroup = if (needsHlsTag) "website:direct:hls" else baseHints.bingeGroup,
                                qualityHint = learnedQuality ?: baseHints.qualityHint
                            )
                            val taggedStream = if (nextHints != baseHints) {
                                winningStream.copy(behaviorHints = nextHints)
                            } else winningStream
                            val cand = StreamDedupeRankEngine.Candidate(
                                providerId = pid,
                                stream = taggedStream,
                                kind = check.kind,
                                latencyMs = check.latencyMs,
                                resolutionHint = check.resolutionHint,
                                healthScore = health.score(pid),
                                isDirectApi = isFastTier
                            )
                            val canon = StreamDedupeRankEngine.identityKey(
                                taggedStream.url.orEmpty(), pid, taggedStream, check.resolutionHint
                            )
                            val ranked = StreamDedupeRankEngine.RankedStream(
                                providerId = pid,
                                stream = taggedStream,
                                kind = check.kind,
                                score = StreamDedupeRankEngine.score(cand),
                                latencyMs = check.latencyMs,
                                resolutionHint = check.resolutionHint,
                                canonicalKey = canon
                            )
                            val prev = liveByCanonical.putIfAbsent(canon, ranked)
                            if (prev == null) {
                                onValid(ranked)
                            } else {
                                DiagTrace.log("ENGINE", "dedupe live drop=$pid kept=${prev.providerId} key=$canon")
                            }
                            cand
                        }
                        null -> {
                            val kind = (FinderRules.classifyStream(resolved) as? FinderRules.Verdict.Playable)?.kind
                                ?: return@runLabel null
                            health.recordSuccess(pid, 200L)
                            val cand = StreamDedupeRankEngine.Candidate(
                                providerId = pid,
                                stream = resolved,
                                kind = kind,
                                latencyMs = 200L,
                                resolutionHint = 0,
                                healthScore = health.score(pid),
                                isDirectApi = pid in tier1DirectIds
                            )
                            val canon = StreamDedupeRankEngine.identityKey(resolved.url.orEmpty(), pid, resolved)
                            val ranked = StreamDedupeRankEngine.RankedStream(
                                providerId = pid,
                                stream = resolved,
                                kind = kind,
                                score = StreamDedupeRankEngine.score(cand),
                                latencyMs = 200L,
                                resolutionHint = 0,
                                canonicalKey = canon
                            )
                            val prev = liveByCanonical.putIfAbsent(canon, ranked)
                            if (prev == null) {
                                onValid(ranked)
                            }
                            cand
                        }
                    }
                }
            )
        }

        val outcomes = racer.race(
            tasks = tasks,
            minWorking = minWorking,
            continuousMode = continuousMode,
            graceMs = if (continuousMode) 0L else 2_500L,
            onProgress = onProgress
        )
        val valid = outcomes.mapNotNull { it.value }
        val ranked = StreamDedupeRankEngine.dedupeAndRank(valid)
        if (titleKey.isNotBlank() && ranked.isNotEmpty()) {
            titleCache.putStreams(titleKey, ranked)
        }
        health.flush()
        pool.flush()
        val protoSummary = protocolCounts.entries.joinToString(",") { "${it.key.name.lowercase()}=${it.value}" }
        DiagTrace.log("ENGINE", "race done tasks=${tasks.size} valid=${valid.size} unique=${ranked.size} title=$titleKey continuous=$continuousMode pool=${pool.size} protocols=[$protoSummary]")
        return ranked
    }

    /**
     * Publish a resolved stream the moment its URL exists, before any
     * validation. Completeness work (segment check, quality tagging) refines
     * the row afterwards; it must never decide whether a real answer counts.
     *
     * Duplicate URLs are still deduped here, so this cannot queue the same
     * media twice.
     */
    private suspend fun publishProvisional(
        resolved: dev.nova.tv.data.model.Stream,
        pid: String,
        isFastTier: Boolean,
        liveByCanonical: ConcurrentHashMap<String, StreamDedupeRankEngine.RankedStream>,
        onValid: suspend (StreamDedupeRankEngine.RankedStream) -> Unit,
        titleKey: String
    ) {
        val kind = (FinderRules.classifyStream(resolved) as? FinderRules.Verdict.Playable)?.kind ?: return
        val canon = StreamDedupeRankEngine.identityKey(resolved.url.orEmpty(), pid, resolved)
        val prov = StreamDedupeRankEngine.RankedStream(
            providerId = pid,
            stream = resolved,
            kind = kind,
            score = if (isFastTier) 60 else 40,
            latencyMs = 0L,
            resolutionHint = 0,
            canonicalKey = canon
        )
        if (liveByCanonical.putIfAbsent(canon, prov) != null) return
        DiagTrace.log("ENGINE", "publish provisional $pid kind=$kind title=$titleKey url=" + DiagTrace.urlPreview(resolved.url))
        onValid(prov)
    }

    /**
     * Pulls the next ranked batch of candidate stream entries from the
     * 15,000-entry [pool] (skipping open circuits, per-title 404s, and
     * [excludeIds] already queued from built-in providers).
     */
    fun poolCandidates(
        tmdbId: Long,
        isSeries: Boolean,
        season: Int,
        episode: Int,
        titleKey: String = "",
        excludeIds: Set<String> = emptySet(),
        maxCount: Int = MAX_POOL_BATCH_PER_TITLE
    ): List<Stream> = pool.nextBatch(
        maxCount = maxCount,
        isSeries = isSeries,
        excludeIds = excludeIds,
        isOpen = { id -> health.isOpen(id) },
        isAbsent = { id -> titleKey.isNotBlank() && titleCache.isAbsent(titleKey, id) }
    ).filter { entry ->
        val path = entry.homeUrl.substringBefore('?').substringBefore('#').lowercase()
        !path.endsWith(".js") && !path.endsWith(".cs3") && !SourceRegistryEngine.isAddonOrTorrent(entry.homeUrl)
    }.mapNotNull { entry ->
        entry.toStreamEntry(tmdbId, isSeries, season, episode)
    }

    /** Returns enabled Nuvio-compatible `.js` provider entries to run via [jsRuntime]. */
    fun jsPluginEntries(
        isSeries: Boolean,
        titleKey: String = "",
        excludeIds: Set<String> = emptySet(),
        maxCount: Int = MAX_JS_PLUGINS_PER_TITLE
    ): List<ServerPoolEngine.Entry> = pool.nextJsBatch(
        maxCount = maxCount,
        excludeIds = excludeIds,
        isOpen = { id -> health.isOpen(id) || health.isOpen("js:$id") },
        isAbsent = { id -> titleKey.isNotBlank() && (titleCache.isAbsent(titleKey, id) || titleCache.isAbsent(titleKey, "js:$id")) }
    )

    /**
     * Runs enabled Nuvio JS provider scripts inside [jsRuntime] concurrently,
     * validates every emitted stream URL through [validator], deduplicates live,
     * records pool/health telemetry, and invokes [onValid] for each survivor.
     */
    suspend fun runJsPlugins(
        tmdbId: Long,
        isSeries: Boolean,
        season: Int,
        episode: Int,
        titleKey: String = "",
        excludeIds: Set<String> = emptySet(),
        onValid: suspend (StreamDedupeRankEngine.RankedStream) -> Unit = {}
    ): List<StreamDedupeRankEngine.RankedStream> {
        val rt = jsRuntime ?: return emptyList()
        val plugins = jsPluginEntries(isSeries = isSeries, titleKey = titleKey, excludeIds = excludeIds)
        if (plugins.isEmpty()) return emptyList()
        val seenCanon = ConcurrentHashMap<String, Boolean>()
        val pluginGate = Semaphore(32)
        val winners = kotlinx.coroutines.withTimeoutOrNull(12_000L) {
            coroutineScope {
                plugins.map { entry ->
                    async {
                        val startNs = System.nanoTime()
                        var failureMsg: String? = null
                        val emitted = try {
                            pluginGate.withPermit {
                                kotlinx.coroutines.withTimeoutOrNull(4_500L) {
                                    rt.runProvider(entry, tmdbId, isSeries, season, episode)
                                } ?: run {
                                    failureMsg = "timeout 4.5s"
                                    emptyList()
                                }
                            }
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            failureMsg = e.message?.take(80) ?: e.javaClass.simpleName
                            emptyList()
                        }
                    val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                    if (emitted.isEmpty()) {
                        DiagTrace.log("JSPLUGIN", "${entry.id} empty=${failureMsg ?: "0 streams"} ${elapsedMs}ms")
                        pool.recordOutcome(entry.id, hit = false)
                        return@async emptyList()
                    }
                    DiagTrace.log("JSPLUGIN", "${entry.id} emitted=${emitted.size} ${elapsedMs}ms")
                    val validOut = ArrayList<StreamDedupeRankEngine.RankedStream>()
                    for (stream in emitted) {
                        val url = stream.url.orEmpty()
                        val v = validator
                        val kind = if (v != null) {
                            when (val vr = v.validate(stream)) {
                                is StreamValidatorEngine.Result.Valid -> vr.kind
                                is StreamValidatorEngine.Result.Invalid -> {
                                    DiagTrace.log("JSPLUGIN", "reject ${entry.id} reason=${vr.reason}")
                                    continue
                                }
                            }
                        } else {
                            FinderRules.StreamKind.HLS
                        }
                        val ms = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                        val canon = StreamDedupeRankEngine.identityKey(url, entry.id, stream)
                        if (seenCanon.putIfAbsent(canon, true) != null) continue
                        val cand = StreamDedupeRankEngine.Candidate(
                            providerId = "js:${entry.id}",
                            stream = stream,
                            kind = kind,
                            latencyMs = ms,
                            resolutionHint = 0,
                            healthScore = health.score("js:${entry.id}"),
                            isDirectApi = false
                        )
                        val ranked = StreamDedupeRankEngine.RankedStream(
                            providerId = "js:${entry.id}",
                            stream = stream,
                            kind = kind,
                            score = StreamDedupeRankEngine.score(cand),
                            latencyMs = ms,
                            resolutionHint = 0,
                            canonicalKey = canon
                        )
                        health.recordSuccess("js:${entry.id}", ms)
                        pool.recordOutcome(entry.id, hit = true)
                        validOut.add(ranked)
                        onValid(ranked)
                    }
                    validOut
                }
            }.awaitAll().flatten()
            }
        }.orEmpty()
        if (titleKey.isNotBlank() && winners.isNotEmpty()) {
            titleCache.putStreams(titleKey, winners)
        }
        health.flush()
        pool.flush()
        return winners
    }

    /** Executes bundled JSON recipes concurrently for a title request. */
    suspend fun runBundledRecipes(
        tmdbId: Long,
        isSeries: Boolean,
        season: Int,
        episode: Int
    ): List<Stream> {
        val pack = runCatching { recipes.parse(RecipePackEngine.BUNDLED_PACK_JSON) }.getOrNull()
            ?: return emptyList()
        val inputs = mapOf(
            "type" to if (isSeries) "series" else "movie",
            "tmdb" to tmdbId.toString(),
            "season" to season.coerceAtLeast(1).toString(),
            "episode" to episode.coerceAtLeast(1).toString()
        )
        return coroutineScope {
            pack.recipes.filter { it.defaultEnabled && !health.isOpen("recipe:${it.id}") }
                .map { recipe ->
                    async {
                        val emitted = runCatching { recipes.runRecipe(recipe, inputs) }.getOrDefault(emptyList())
                        emitted.map { e ->
                            Stream(
                                url = e.url,
                                name = e.title,
                                title = e.title,
                                behaviorHints = StreamHints(
                                    proxyHeaders = ProxyHeaders(
                                        request = e.headers.ifEmpty {
                                            mapOf("User-Agent" to WebsiteRules.BROWSER_UA)
                                        }
                                    ),
                                    bingeGroup = "website:recipe:${e.recipeId}"
                                ),
                                sourceName = e.title
                            )
                        }
                    }
                }.awaitAll().flatten()
        }
    }

    companion object {
        const val MAX_POOL_BATCH_PER_TITLE = 10_000
        const val MAX_JS_PLUGINS_PER_TITLE = 10_000
        const val DEFAULT_FAMILY_CAP = 10
        /** Concurrent WebView embeds in the legacy race: two, never ninety-eight. */
        const val WEBVIEW_LANE_PERMITS = 2

        /** Extractor family gated by the CloudStream option. */
        val CLOUDSTREAM_FAMILY = setOf("dood", "streamwish", "filecdn", "dreamfilm", "showflix", "meinecloud", "streamium")

        /** Families that own a private WebView lane instead of the shared one. */
        val ANCHOR_FAMILY_KEYS: Set<String> =
            dev.nova.tv.finder.website.AnchorFleet.FAMILIES.toSet()

        /** Confirmed playable in the trace: two permits, so a second mirror can run. */
        val PROVEN_FAMILY_KEYS: Set<String> = dev.nova.tv.finder.SourceDoctrine.provenFamilies.toSet()
        /** How long a SPA task may wait for a WebView slot before it is skipped. */
        const val WEBVIEW_WAIT_MS = 1_500L
        /** Deep validation is refinement, so it gets a slice, not the item budget. */
        const val VALIDATE_BUDGET_MS = 2_500L
        const val TARGET_MIN_WORKING = 24

        /**
         * Spreads providers across outage families in the leading wave without
         * dropping a single source: at most [familyCap] entries per family move
         * ahead of the overflow tail so one family outage never eats the budget.
         */
        fun interleaveByFamily(
            ordered: List<NativeProvider>,
            familyCap: Int = DEFAULT_FAMILY_CAP
        ): List<NativeProvider> {
            if (familyCap <= 0 || ordered.size <= familyCap) return ordered
            val counts = HashMap<String, Int>()
            val lead = ArrayList<NativeProvider>(ordered.size)
            val tail = ArrayList<NativeProvider>()
            for (p in ordered) {
                val used = counts[p.family] ?: 0
                if (used < familyCap) {
                    counts[p.family] = used + 1
                    lead += p
                } else {
                    tail += p
                }
            }
            return lead + tail
        }

        val DEFAULT_TIER1_DIRECT_IDS: Set<String> = setOf(
            "vixsrc", "vidrock", "vidzee", "vidzee-dcloud", "vidzee-v6-en", "vidzee-v4-en", "vidzee-tik",
            "vidlink", "2embed-online", "multiembed",
            // Live Chromium 5/5 & 4/5 winners promoted straight into Wave 1:
            "vidnest-fun", "flixer", "vidsrc-su", "anyembed", "pressplayz", "mapple", "vidsrc-pm",
            "wolftv", "arrowtv", "reelix"
        )

        /** `vidrock`, `vidzee` … for a provider id, tolerant of mirror suffixes. */
        fun familyOf(pid: String): String =
            dev.nova.tv.finder.website.AnchorFleet.normalize(pid.lowercase().removePrefix("native:"))

        fun providerIdOf(entry: Stream): String? =
            entry.behaviorHints?.bingeGroup
                ?.removePrefix("website:native:")
                ?.takeIf { it.isNotBlank() && ':' !in it }

        fun create(
            http: HttpClient,
            healthStore: ProviderHealthEngine.HealthStore,
            cacheStore: TitleStreamCacheEngine.CacheStore = TitleStreamCacheEngine.InMemoryCacheStore(),
            poolStore: ServerPoolEngine.PoolEngineStore = ServerPoolEngine.InMemoryPoolEngineStore(),
            registryStore: SourceRegistryEngine.RegistryStore = SourceRegistryEngine.InMemoryRegistryStore(),
            dynamicStore: DynamicServerPoolEngine.DynamicStore = DynamicServerPoolEngine.InMemoryDynamicStore(),
            jsRuntime: NuvioJsPluginRuntime? = null
        ): SourceEngineOrchestrator {
            val health = ProviderHealthEngine(store = healthStore)
            val validator = StreamValidatorEngine(http, timeoutMs = StreamValidatorEngine.FAST_TIMEOUT_MS)
            val recipes = RecipePackEngine(http)
            val titleCache = TitleStreamCacheEngine(store = cacheStore)
            val pool = ServerPoolEngine(store = poolStore)
            val registries = SourceRegistryEngine(http = http, pool = pool, store = registryStore)
            val poolSweeper = PoolSweepCoordinator(pool = pool, health = health, http = http)
            val dynamicPool = DynamicServerPoolEngine(store = dynamicStore, minActive = 120)
            return SourceEngineOrchestrator(
                health = health,
                validator = validator,
                racer = ParallelRaceEngine(
                    tier1Concurrency = 160,
                    tier2Concurrency = 128,
                    tier1ItemTimeoutMs = 6_000L,
                    tier2ItemTimeoutMs = 12_000L,
                    waveHardCapMs = 15_000L,
                    wave2HardCapMs = 22_000L,
                    globalConcurrency = ParallelRaceEngine.DEFAULT_GLOBAL_CONCURRENCY,
                    perHostConcurrency = ParallelRaceEngine.DEFAULT_PER_HOST_CONCURRENCY,
                    parallelAll = true
                ),
                recipes = recipes,
                titleCache = titleCache,
                pool = pool,
                registries = registries,
                jsRuntime = jsRuntime,
                poolSweeper = poolSweeper,
                dynamicPool = dynamicPool
            )
        }
    }
}
