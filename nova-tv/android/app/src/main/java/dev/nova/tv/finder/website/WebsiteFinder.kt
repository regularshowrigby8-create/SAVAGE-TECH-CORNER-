package dev.nova.tv.finder.website

import dev.nova.tv.data.model.Stream
import dev.nova.tv.finder.plugin.PluginOutcome
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.FinderRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** A website the user added. Only its address and search templates are stored. */
data class SavedWebsite(val url: String, val name: String, val templates: List<String> = emptyList())

/** One resolved direct-media URL and the page Referer its CDN expects. */
data class ResolvedMedia(val url: String, val referer: String)

/** Full-result site search (§51): streams plus the outcome a miss carries. */
data class SiteFindResult(
    val streams: List<Stream> = emptyList(),
    val outcome: PluginOutcome = PluginOutcome.EMPTY,
    val pageUrl: String? = null,
    val score: Int = 0
)

/**
 * The network half of the ZeroPlay website features (extract.js
 * profileSite / findTitleOnSite / resolve), on the device.
 *
 * The result is only ever *direct media*. A page or an embed is never shown:
 * the resolver follows the page and up to two player frames and keeps the
 * .m3u8 / .mp4 / .mpd links it finds, exactly like ZeroPlay's `resolve` mode.
 * Those become ordinary [Stream]s and go through the same size cap and probe
 * as addon streams.
 *
 * Resolution is a failsafe chain ([resolveMedia]): each stage runs only when
 * every earlier stage found nothing —
 *  1. static regex over the raw HTML (the original ZeroPlay behavior),
 *  2. p.a.c.k.e.r-unpacked text + per-host player-config regexes,
 *  3. per-host extractors by embed URL (incl. the Byse playback API inside
 *     the FileMoon extractor, itself API-first with a packed-page fallback,
 *     plus the Tier-1 handshake hosts: Doodstream, Streamtape, Abyss,
 *     RPMStream, Fireload, Hexload and the packed-player hosts),
 *  4. provider protocols (VidCloud/VidPlay/VidSrc.to/Miruro) whose source
 *     lists are encrypted or encoded rather than present in the page,
 *  4b. across up to [MAX_PAGES] pages (watch page + embed frames, depth <= 2),
 *  5. last resort: render the page in a hidden WebView and sniff its media
 *     requests — the only stage that works on JS-player sites. Injected via
 *     [webSniff]; null disables it.
 *
 * The search flow ([findStreams]) uses the fast path: first hit wins. The
 * paste-a-link flow passes `collectAll = true` to [resolveMedia]: the
 * sniffer runs FIRST to surface embeds on JS/API-driven sites, every stage
 * then runs on every reachable page, and embeds the static stages could not
 * crack get individual WebView visits — so a pasted watch link lists each
 * server on the page as its own result, whatever the site's layout.
 */
class WebsiteFinder(
    private val http: HttpClient,
    extractors: HosterExtractors? = null,
    private val webSniff: (suspend (String, Boolean) -> SniffResult)? = null,
    bundle: RemoteExtractorBundle? = null,
    providers: ProviderExtractors? = null
) {
    private val extractors: HosterExtractors =
        extractors ?: HosterExtractors(http) { bundle?.current?.hostKinds ?: emptyMap() }

    /** Tier-2 provider protocols (VidCloud/VidPlay/VidSrc.to/Miruro). */
    private val providers: ProviderExtractors =
        providers ?: ProviderExtractors(http) { bundle?.current ?: ExtractorBundle.builtIn() }

    private val client = http.okHttp.newBuilder()
        .callTimeout(DOC_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    data class Document(val text: String, val finalUrl: String)

    /** extract.js fetchDocument: GET, guarded on every hop, body capped at 1.5 MB. */
    suspend fun fetchDocument(url: String, referer: String? = null): Document = withContext(Dispatchers.IO) {
        val safe = WebsiteRules.guardUrl(url) ?: throw IllegalArgumentException("Blocked URL")
        val request = Request.Builder().url(safe.toString())
            .header("User-Agent", WebsiteRules.BROWSER_UA)
            .header("Accept", "text/html,application/xhtml+xml,*/*")
            .apply { if (!referer.isNullOrBlank()) header("Referer", referer) }
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw HttpClient.HttpFailure("HTTP ${response.code}", response.code)
            val finalUrl = response.request.url.toString()
            if (WebsiteRules.guardUrl(finalUrl) == null) throw HttpClient.HttpFailure("Blocked redirect")
            val source = response.body?.source() ?: throw HttpClient.HttpFailure("Empty body")
            source.request(WebsiteRules.MAX_BYTES)
            val size = minOf(source.buffer.size, WebsiteRules.MAX_BYTES)
            Document(source.buffer.readUtf8(size), finalUrl)
        }
    }

    /** extract.js profileSite: where this site's search lives. */
    suspend fun profile(rawUrl: String): SavedWebsite {
        val safe = WebsiteRules.guardUrl(normaliseInput(rawUrl)) ?: throw IllegalArgumentException("That address is not allowed.")
        val first = fetchDocument(safe.toString())
        var templates = WebsiteRules.searchTemplatesFromHtml(first.text, first.finalUrl)
        if (templates.isEmpty() && safe.path.length > 1) {
            runCatching {
                val root = fetchDocument("${safe.protocol}://${safe.authority}/")
                templates = WebsiteRules.searchTemplatesFromHtml(root.text, root.finalUrl)
            }
        }
        if (templates.isEmpty()) templates = WebsiteRules.commonSearchTemplates(first.finalUrl).take(4)
        val name = WebsiteRules.pageTitle(first.text).replace(Regex("""\s+[-|–—].*$"""), "").take(40)
            .ifBlank { safe.host.removePrefix("www.") }
        return SavedWebsite(url = first.finalUrl, name = name, templates = templates.take(5))
    }

    /**
     * extract.js findTitleOnSite + resolve: find the title page, step to the
     * episode, then follow frames to direct media. Returns streams, possibly
     * empty; never throws for an unhelpful site.
     */
    suspend fun findStreams(site: SavedWebsite, query: WebsiteRules.Query): List<Stream> =
        findSiteResult(site, query).streams

    /**
     * Full-result site search (§51): NO_MATCH carries the best score seen,
     * MATCH_NO_MEDIA carries the matched page URL, budget expiry is
     * TIMEOUT, unexpected failure FAILED — so the engine can record
     * bindings and diagnostics instead of learning nothing from empties.
     * Cancellation is rethrown (never swallowed into FAILED).
     */
    suspend fun findSiteResult(site: SavedWebsite, query: WebsiteRules.Query): SiteFindResult =
        withTimeoutOrNull(SITE_BUDGET_MS) {
            runCatching { findOnSite(site, query) }.getOrElse { e ->
                if (e is CancellationException) throw e
                SiteFindResult(outcome = PluginOutcome.FAILED)
            }
        } ?: SiteFindResult(outcome = PluginOutcome.TIMEOUT)

    private suspend fun findOnSite(site: SavedWebsite, query: WebsiteRules.Query): SiteFindResult {
        var best: Pair<Int, String>? = null
        fun consider(candidates: List<WebsiteRules.Candidate>) {
            for (c in candidates) {
                if (!WebsiteRules.sameSite(c.url, site.url)) continue
                val score = WebsiteRules.titleScore(c, query)
                val tie = best != null && score == best!!.first && query.isSeries &&
                    WebsiteRules.isEpisodeUrl(c.url) && !WebsiteRules.isEpisodeUrl(best!!.second)
                if (best == null || score > best!!.first || tie) best = score to c.url
            }
        }
        val triedUrls = LinkedHashSet<String>()
        suspend fun searchTemplates(templates: List<String>, variant: String) {
            val urls = templates.map { WebsiteRules.buildSearchUrl(it, variant) }
                .filter { WebsiteRules.guardUrl(it) != null && WebsiteRules.sameSite(it, site.url) && triedUrls.add(it) }
            if (urls.isEmpty()) return
            val docs = coroutineScope {
                urls.map { async { runCatching { fetchDocument(it) }.getOrNull() } }.awaitAll().filterNotNull()
            }
            for (doc in docs) {
                consider(WebsiteRules.parseResultLinks(doc.text, doc.finalUrl))
                if (!WebsiteRules.isBlockedPath(doc.finalUrl)) {
                    val title = WebsiteRules.pageTitle(doc.text).replace(Regex("""\s+[-|].*$"""), "")
                    consider(listOf(WebsiteRules.Candidate(title, WebsiteRules.candidateSlugTitle(doc.finalUrl), doc.finalUrl)))
                }
            }
        }
        val variants = query.titles.filter { it.isNotBlank() }.distinct().take(3)
        suspend fun searchWpJson(variant: String) {
            // WordPress sites (a large share of the built-in list, incl.
            // Dooplay themes) expose a JSON search API that answers even
            // when the HTML search form is JS-driven or bot-walled.
            val origin = runCatching { java.net.URL(site.url) }.getOrNull()?.let { "${it.protocol}://${it.authority}" } ?: return
            val q = java.net.URLEncoder.encode(variant, "UTF-8")
            val doc = runCatching { fetchDocument("$origin/wp-json/wp/v2/search?search=$q&per_page=20") }.getOrNull() ?: return
            val arr = runCatching { org.json.JSONArray(doc.text) }.getOrNull() ?: return
            val cands = mutableListOf<WebsiteRules.Candidate>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("url")
                if (u.isEmpty() || !WebsiteRules.sameSite(u, site.url)) continue
                val t = o.optJSONObject("title")?.optString("rendered").orEmpty()
                cands += WebsiteRules.Candidate(t, WebsiteRules.candidateSlugTitle(u), u)
            }
            consider(cands)
        }
        // The homepage fetch runs in parallel with the first search wave:
        // it only contributes extra templates and trending candidates, so
        // it must not serialise the common-template searches behind it.
        coroutineScope {
            val homeDeferred = async { runCatching { fetchDocument(site.url) }.getOrNull() }
            for (variant in variants) {
                if ((best?.first ?: 0) >= 95) break
                searchWpJson(variant)
            }
            for (variant in variants) {
                if ((best?.first ?: 0) >= 95) break
                searchTemplates((site.templates + WebsiteRules.commonSearchTemplates(site.url)).take(8), variant)
            }
            val home = homeDeferred.await()
            if (home != null) {
                consider(WebsiteRules.parseResultLinks(home.text, home.finalUrl))
                val htmlTemplates = WebsiteRules.searchTemplatesFromHtml(home.text, home.finalUrl)
                for (variant in variants) {
                    if ((best?.first ?: 0) >= 95) break
                    searchTemplates(htmlTemplates.take(4), variant)
                }
            }
        }
        // Static search found nothing conclusive: many sites render their
        // catalog (or gate it behind a bot wall) only for a real browser.
        // One WebView visit to the most standard search URL surfaces the
        // result links the static fetch could not see.
        if ((best?.first ?: 0) < 80 && webSniff != null) {
            val variant = variants.firstOrNull()
            val commons = WebsiteRules.commonSearchTemplates(site.url)
            val template = commons.firstOrNull { it.contains("?s=") }
                ?: commons.firstOrNull { it.contains("/search?") }
                ?: commons.firstOrNull()
            val searchUrl = if (variant != null && template != null) WebsiteRules.buildSearchUrl(template, variant) else null
            if (searchUrl != null && WebsiteRules.guardUrl(searchUrl) != null && WebsiteRules.sameSite(searchUrl, site.url)) {
                runCatching { webSniff(searchUrl, true) }.getOrNull()?.links?.let { links ->
                    consider(links.map { WebsiteRules.Candidate(WebsiteRules.candidateSlugTitle(it), WebsiteRules.candidateSlugTitle(it), it) })
                }
            }
        }
        val match = best?.takeIf { it.first >= 80 }?.second
        if (match == null) {
            runCatching { android.util.Log.w("NovaFinder", "no title match on ${site.url} (best=${best?.first ?: 0})") }
            return SiteFindResult(outcome = PluginOutcome.NO_MATCH, score = best?.first ?: 0)
        }
        val (watchUrl, media) = extractForMatch(site, match, query)
        if (media.isEmpty()) {
            runCatching { android.util.Log.w("NovaFinder", "no direct media from ${site.url} - offering intact page") }
            return SiteFindResult(
                streams = listOf(toWebPageStream(site, watchUrl, query)),
                outcome = PluginOutcome.MATCH_NO_MEDIA,
                pageUrl = watchUrl,
                score = best?.first ?: 0
            )
        }
        return SiteFindResult(
            streams = media.map { m -> toStream(site, m.url, m.referer, query) },
            outcome = PluginOutcome.STREAMS,
            pageUrl = watchUrl,
            score = best?.first ?: 0
        )
    }

    /**
     * Browser-style discovery: ask a web search engine which pages index
     * this title, instead of blindly searching the whole site slice.
     * Returns raw result URLs with redirect wrappers unwrapped; callers
     * score and host-match them. Empty when every engine blocks us.
     */
    suspend fun searchWebForTitle(query: WebsiteRules.Query): List<String> {
        val title = query.titles.firstOrNull().orEmpty()
        if (title.isBlank()) return emptyList()
        val seen = LinkedHashSet<String>()
        fun harvest(text: String) {
            // DuckDuckGo lite: result links are /l/?uddg=<url-encoded target>.
            for (m in Regex("""uddg=([^&"' ]+)""").findAll(text)) {
                val decoded = runCatching { java.net.URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrNull().orEmpty()
                if (decoded.startsWith("http")) seen += decoded
            }
            // Bing: results are <h2><a href="https://...">.
            for (m in Regex("""<h2[^>]*>\s*<a[^>]+href="(https?://[^"]+)"""", RegexOption.IGNORE_CASE).findAll(text)) {
                seen += m.groupValues[1]
            }
        }
        val q = java.net.URLEncoder.encode("$title ${query.year} watch online".trim(), "UTF-8")
        for (attempt in listOf("https://lite.duckduckgo.com/lite/?q=$q", "https://www.bing.com/search?q=$q")) {
            runCatching { fetchDocument(attempt) }.getOrNull()?.let { harvest(it.text) }
            if (seen.size >= 3) break
        }
        return seen.take(30).toList()
    }

    /** Match page -> episode page -> direct media (shared by site search
     *  and the search-engine direct-link shortcut). The resolved watch
     *  URL rides along so callers can offer the intact page as a
     *  last-resort WebView source when extraction yields nothing. */
    private suspend fun extractForMatch(site: SavedWebsite, matchUrl: String, query: WebsiteRules.Query): Pair<String, List<ResolvedMedia>> {
        val watchUrl = resolveEpisode(matchUrl, query)
        var media = runCatching { resolveMedia(watchUrl) }.getOrDefault(emptyList())
        // The episode hunt missed (JS-rendered episode lists): run the
        // standard guessed episode URLs through extraction directly.
        if (media.isEmpty() && query.isSeries) {
            for (guess in WebsiteRules.episodeCandidateUrls(matchUrl, query.episode)) {
                media = runCatching { resolveMedia(guess) }.getOrDefault(emptyList())
                if (media.isNotEmpty()) break
            }
        }
        return watchUrl to media
    }

    /** Browser shortcut: a web search already surfaced this exact title
     *  page on a known site - extract from it without a site search. */
    suspend fun findOnDirectLink(site: SavedWebsite, url: String, query: WebsiteRules.Query): List<Stream> =
        findDirectResult(site, url, query).streams

    /** Full-result direct-link extraction (§51) — see [findSiteResult]. */
    suspend fun findDirectResult(site: SavedWebsite, url: String, query: WebsiteRules.Query): SiteFindResult {
        val (watchUrl, media) = extractForMatch(site, url, query)
        val streams = media.map { m -> toStream(site, m.url, m.referer, query) }.filter { it.url != null }
        val slug = WebsiteRules.candidateSlugTitle(url)
        val score = WebsiteRules.titleScore(WebsiteRules.Candidate(slug, slug, url), query)
        // Nothing extractable: still hand back the intact title page as a
        // WebView source so a matched site always yields something — but
        // the outcome says extraction produced no direct media (§51).
        return if (streams.isEmpty()) {
            SiteFindResult(
                streams = listOf(toWebPageStream(site, watchUrl, query)),
                outcome = PluginOutcome.MATCH_NO_MEDIA,
                pageUrl = watchUrl,
                score = score
            )
        } else {
            SiteFindResult(streams = streams, outcome = PluginOutcome.STREAMS, pageUrl = watchUrl, score = score)
        }
    }

    /** The site's own watch page, played intact in the in-app WebView when
     *  no direct media could be extracted. Tagged webpage:<host> so the
     *  player routes it to WebView instead of ExoPlayer. */
    private fun toWebPageStream(site: SavedWebsite, watchUrl: String, query: WebsiteRules.Query): Stream {
        val host = runCatching { java.net.URL(site.url).host.removePrefix("www.") }.getOrDefault(site.name)
        return Stream(
            url = watchUrl,
            name = site.name.ifBlank { host },
            title = query.titles.firstOrNull().orEmpty() + if (query.isSeries) " S${query.season}E${query.episode}" else "",
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(request = mapOf("Referer" to site.url, "User-Agent" to WebsiteRules.BROWSER_UA)),
                bingeGroup = "webpage:$host"
            ),
            sourceName = site.name.ifBlank { host },
            sourceBase = site.url
        )
    }

    /** extract.js resolveMatchedWatch, reduced to "which page is the episode". */
    private suspend fun resolveEpisode(matchUrl: String, query: WebsiteRules.Query): String {
        if (!query.isSeries) return matchUrl
        val adjusted = WebsiteRules.adjustEpisodeInUrl(matchUrl, query.season, query.episode)
        if (adjusted != matchUrl) return adjusted
        val doc = runCatching { fetchDocument(matchUrl) }.getOrNull() ?: return matchUrl
        WebsiteRules.findEpisodeUrl(doc.text, doc.finalUrl, query.season, query.episode).takeIf { it.isNotEmpty() }?.let { return it }
        // Guessed episode URLs are not probed here: each guess fetch cost
        // up to a full document timeout before extraction even started.
        // The caller runs guesses straight through extraction instead.
        return matchUrl
    }

    /** extract.js `resolve` mode: the page, then up to two frames, direct media only. */
    suspend fun resolveDirect(pageUrl: String): List<String> = resolveMedia(pageUrl).map { it.url }

    /**
     * The failsafe extraction chain. Pages are visited breadth-first (the watch
     * page, then its embed frames to depth [MAX_FRAME_DEPTH], at most
     * [MAX_PAGES] fetches); at each page the stages run in order and the first
     * stage that yields direct media ends the search. Only when every static
     * stage on every reachable page comes up empty does the injected WebView
     * sniffer get its turn.
     */
    suspend fun resolveMedia(pageUrl: String, collectAll: Boolean = false, crawlDepth: Int = 0): List<ResolvedMedia> {
        val out = LinkedHashMap<String, ResolvedMedia>()
        fun add(url: String, referer: String) {
            if (url !in out && WebsiteRules.guardUrl(url) != null) out[url] = ResolvedMedia(url, referer)
        }
        val maxPages = if (collectAll) MAX_PAGES_ALL else MAX_PAGES
        val embedsPerPage = if (collectAll) EMBEDS_PER_PAGE_ALL else 3
        val maxDirect = if (collectAll) MAX_DIRECT_ALL else MAX_DIRECT
        val queue = ArrayDeque<Triple<String, Int, String>>()
        val visited = HashSet<String>()
        val seenKeys = HashSet<String>()
        val allEmbeds = LinkedHashSet<String>()
        val productive = HashSet<String>()
        fun enqueue(u: String, depth: Int, referer: String = "") {
            if (seenKeys.add(WebsiteRules.embedKey(u))) {
                queue.addLast(Triple(u, depth, referer))
                if (depth > 0) allEmbeds += u
            }
        }
        enqueue(pageUrl, 0)
        val sniffLinks = mutableListOf<String>()
        val staticLinks = mutableListOf<String>()
        // Collect-all (paste-a-link): sniff the watch page FIRST. On modern
        // SPA sites the server list lives behind JS/API calls; the sniffer's
        // fetch/XHR hooks, DOM scan and generic server clicks surface embeds
        // no static HTML scan can see, and those join the BFS queue below.
        if (collectAll && webSniff != null) {
            val beforeSniff = out.size
            runCatching { webSniff(pageUrl, true) }
                .onFailure { runCatching { android.util.Log.w("NovaFinder", "watch-page sniff (collect-all) failed", it) } }
                .getOrNull()?.let { sniffed ->
                sniffed.media.forEach { add(it, pageUrl) }
                sniffed.embeds.forEach { enqueue(it, 1, pageUrl) }
                sniffLinks += sniffed.links
            }
            if (out.size > beforeSniff) productive += pageUrl
        }
        var pages = 0
        while (queue.isNotEmpty() && pages < maxPages && (collectAll || out.isEmpty())) {
            val (url, depth, referer) = queue.removeFirst()
            if (!visited.add(url)) continue
            pages++
            val before = out.size
            // Extractor-first for embeds: embed hosts routinely 403 a bare
            // page fetch, but their extractors fetch with the right
            // Referer/headers themselves. Asking the extractor directly
            // (the watch page as referer) cracks servers that a failed
            // fetch would otherwise discard unheard.
            if (depth > 0) {
                if (extractors.supports(url)) {
                    runCatching { extractors.extract(url, referer) }.fold(
                        onSuccess = { found -> found.forEach { add(it.url, it.referer) } },
                        onFailure = { android.util.Log.w("NovaFinder", "extractor failed for $url", it) }
                    )
                }
                if (out.isEmpty() && providers.supports(url)) {
                    runCatching { providers.extract(url, referer) }.fold(
                        onSuccess = { found -> found.forEach { add(it.url, it.referer) } },
                        onFailure = { android.util.Log.w("NovaFinder", "provider failed for $url", it) }
                    )
                }
                if (out.size > before) productive += url
                if (out.isNotEmpty() && !collectAll) break
            }
            val doc = runCatching { fetchDocument(url, referer.ifBlank { null }) }.getOrNull() ?: continue
            if (WebsiteRules.isM3uText(doc.text)) {
                add(doc.finalUrl, url)
                if (!collectAll) break
            } else {
                // Stage 1 — static regex over the raw HTML (original behavior).
                val watch = WebsiteRules.parseWatch(doc.text, doc.finalUrl)
                if (depth == 0 && collectAll && crawlDepth == 0) {
                    // A pasted home/catalogue page has no embeds of its own;
                    // remember its watch links for the crawl fallback below.
                    for (m in ANCHOR.findAll(doc.text)) {
                        val href = WebsiteRules.abs(WebsiteRules.decodeEntities(m.groupValues[1]), doc.finalUrl)
                        if (href.isNotEmpty() && WATCHISH.containsMatchIn(href) && WebsiteRules.sameSite(href, pageUrl)) {
                            staticLinks += href
                        }
                    }
                }
                watch.direct.forEach { add(it, doc.finalUrl) }
                // Sweep: embed URLs hiding in dropdown <option> values, JS
                // config objects and data-* attributes. Dooplay-style
                // server selectors only materialise the player iframe
                // after a change event, so no static iframe exists to
                // parse — but the URLs themselves are right there.
                if (collectAll || out.isEmpty()) {
                    if (depth < MAX_FRAME_DEPTH) {
                        sweepEmbedUrls(doc.text, doc.finalUrl) { extractors.supports(it) }
                            .forEach { enqueue(it, depth + 1, doc.finalUrl) }
                    }
                }
                // Stage 2 — unpack p.a.c.k.e.r scripts, then host-config regexes.
                if (collectAll || out.isEmpty()) {
                    runCatching { extractors.extractFromHtml(doc.text, doc.finalUrl) }.fold(
                        onSuccess = { found -> found.forEach { add(it.url, it.referer) } },
                        onFailure = { }
                    )
                }
                // Stages 3-4 — per-host extractor by URL (FileMoon's includes the Byse API).
                if (collectAll || out.isEmpty()) {
                    if (extractors.supports(doc.finalUrl)) {
                        runCatching { extractors.extract(doc.finalUrl, referer = url) }.fold(
                            onSuccess = { found -> found.forEach { add(it.url, it.referer) } },
                            onFailure = { }
                        )
                    }
                    if (doc.finalUrl != url && extractors.supports(url)) {
                        runCatching { extractors.extract(url, referer = url) }.fold(
                            onSuccess = { found -> found.forEach { add(it.url, it.referer) } },
                            onFailure = { }
                        )
                    }
                }
                // Stage 4b — provider protocols: encrypted/encoded source lists
                // (VidCloud AES, VidPlay RC4+fuToken, VidSrc.to, Miruro pipe)
                // that no page-shape regex can see.
                if (collectAll || out.isEmpty()) {
                    if (providers.supports(doc.finalUrl)) {
                        runCatching { providers.extract(doc.finalUrl, referer = url) }.fold(
                            onSuccess = { found -> found.forEach { add(it.url, it.referer) } },
                            onFailure = { }
                        )
                    }
                    if (providers.supports(url)) {
                        runCatching { providers.extract(url, referer = url) }.fold(
                            onSuccess = { found -> found.forEach { add(it.url, it.referer) } },
                            onFailure = { }
                        )
                    }
                }
                // Parallel embed extraction (search flow): the queue below
                // cracks embeds one at a time; racing them puts the first
                // embed server seconds earlier - the difference between a
                // live sheet and an endless "Searching".
                if (!collectAll && depth == 0 && out.isEmpty()) {
                    val cands = (watch.embeds.take(embedsPerPage) +
                        sweepEmbedUrls(doc.text, doc.finalUrl) { extractors.supports(it) }.take(3)).distinct()
                    if (cands.isNotEmpty()) {
                        var got = false
                        coroutineScope {
                            val ch = Channel<List<ResolvedMedia>>(Channel.UNLIMITED)
                            val jobs = cands.map { u ->
                                async {
                                    // Extractor results and provider results are
                                    // different types (both carry url+referer);
                                    // normalise into ResolvedMedia explicitly.
                                    // A throwing extractor must still send
                                    // (empty) or the receive loop hangs.
                                    val r = mutableListOf<ResolvedMedia>()
                                    runCatching {
                                        if (extractors.supports(u)) {
                                            extractors.extract(u, doc.finalUrl).forEach { r += ResolvedMedia(it.url, it.referer) }
                                        }
                                        if (r.isEmpty() && providers.supports(u)) {
                                            providers.extract(u, doc.finalUrl).forEach { r += ResolvedMedia(it.url, it.referer) }
                                        }
                                    }.onFailure { android.util.Log.w("NovaFinder", "embed race failed for $u", it) }
                                    ch.send(r)
                                }
                            }
                            for (j in cands.indices) {
                                val r = ch.receive()
                                if (r.isNotEmpty()) {
                                    r.forEach { add(it.url, it.referer) }
                                    got = true
                                    break
                                }
                            }
                            jobs.forEach { it.cancel() }
                        }
                        if (got) break
                    }
                }
                // Sniff promotion: static stages found nothing on the watch
                // page - render it in a real WebView NOW (server clicks
                // included) and crack whatever embeds it surfaces, instead
                // of burning the site budget paging the BFS queue first.
                if (!collectAll && depth == 0 && out.isEmpty() && webSniff != null) {
                    val sniffed = runCatching { webSniff(pageUrl, true) }.getOrNull()
                    sniffed?.media?.forEach { add(it, pageUrl) }
                    if (out.isEmpty() && sniffed != null) {
                        for (emb in sniffed.embeds.take(3)) {
                            runCatching { extractors.extract(emb, pageUrl) }.fold(
                                onSuccess = { found -> found.forEach { add(it.url, it.referer) } },
                                onFailure = { }
                            )
                            if (out.isNotEmpty()) break
                            runCatching { providers.extract(emb, pageUrl) }.fold(
                                onSuccess = { found -> found.forEach { add(it.url, it.referer) } },
                                onFailure = { }
                            )
                            if (out.isNotEmpty()) break
                        }
                    }
                    if (out.isNotEmpty()) break
                }
                if (depth < MAX_FRAME_DEPTH) {
                    watch.embeds.take(embedsPerPage).forEach { enqueue(it, depth + 1, doc.finalUrl) }
                }
            }
            if (out.size > before) productive += url
            if (out.isNotEmpty() && !collectAll) break
        }
        // Stage 5 — last resort: render the page and sniff its media requests.
        if (!collectAll && out.isEmpty() && webSniff != null) {
            runCatching { webSniff(pageUrl, false) }
                .onFailure { runCatching { android.util.Log.w("NovaFinder", "watch-page sniff failed", it) } }
                .getOrNull()?.media?.forEach { add(it, pageUrl) }
        }
        // Collect-all: WebView-visit every discovered embed the static stages
        // could not crack (generic per-embed play + sniff; capped so the
        // paste budget holds). Embeds load top-level here, so sites that
        // block framing still play.
        if (collectAll && webSniff != null) {
            var visits = 0
            for (embed in allEmbeds) {
                if (visits >= MAX_SNIFF_VISITS || out.size >= maxDirect) break
                if (embed in productive) continue
                visits++
                runCatching { webSniff(embed, false) }
                    .onFailure { runCatching { android.util.Log.w("NovaFinder", "embed sniff failed for $embed", it) } }
                    .getOrNull()?.media?.forEach { add(it, embed) }
            }
        }
        // Collect-all crawl fallback: the pasted page itself had no servers
        // (a home/catalogue page). Follow up to two of its own watch links
        // and extract there — pasting any part of a site should land on
        // servers, not a dead end. Depth is capped so links can't chain.
        if (collectAll && crawlDepth == 0 && out.isEmpty()) {
            val candidates = (sniffLinks + staticLinks)
                .filter {
                    WebsiteRules.guardUrl(it) != null &&
                        WebsiteRules.sameSite(it, pageUrl) &&
                        WATCHISH.containsMatchIn(it)
                }
                .distinct().take(2)
            for (link in candidates) {
                runCatching { resolveMedia(link, collectAll = true, crawlDepth = 1) }
                    .onFailure {
                        runCatching { android.util.Log.w("NovaFinder", "watch-link crawl failed for $link", it) }
                    }
                    .getOrNull()?.forEach { add(it.url, it.referer) }
                if (out.isNotEmpty()) break
            }
        }
        return out.values.take(maxDirect).toList()
    }

    private fun toStream(site: SavedWebsite, media: String, referer: String, query: WebsiteRules.Query): Stream {
        val host = runCatching { java.net.URL(site.url).host.removePrefix("www.") }.getOrDefault(site.name)
        // Label by site AND media host: every server from one site otherwise
        // shares an identical label in the source pickers (the paste-flow
        // fix in playPasted applies here too).
        val mediaHost = runCatching { java.net.URL(media).host.removePrefix("www.") }.getOrDefault("")
        return Stream(
            url = media,
            name = site.name.ifBlank { host },
            title = query.titles.firstOrNull().orEmpty() + if (query.isSeries) " S${query.season}E${query.episode}" else "",
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(request = mapOf("Referer" to referer, "User-Agent" to WebsiteRules.BROWSER_UA)),
                bingeGroup = "website:$host"
            ),
            sourceName = site.name.ifBlank { host }.let { label ->
                if (mediaHost.isNotBlank() && mediaHost != host) "$label · $mediaHost" else label
            },
            sourceBase = site.url
        ).let { s -> if (FinderRules.classifyStream(s) is FinderRules.Verdict.Rejected) s.copy(url = null) else s }
    }

    companion object {
        // Per-document fetch cap; failures bail fast so slow stages move on.
        private const val DOC_TIMEOUT_MS = 6_000L
        // Per-site total budget (search waves + episode hunt + extraction +
        // sniff). 25s starved the later stages on slow-but-working sites.
        private const val SITE_BUDGET_MS = 35_000L
        private const val MAX_FRAME_DEPTH = 2
        private const val MAX_PAGES = 8
        private const val MAX_DIRECT = 6
        // Collect-all (paste-a-link) budgets: wider page/embed sweep, more
        // results kept, and a cap on per-embed WebView visits.
        private const val MAX_PAGES_ALL = 10
        private const val EMBEDS_PER_PAGE_ALL = 5
        private const val MAX_DIRECT_ALL = 24
        private const val MAX_SNIFF_VISITS = 3
        private val ANCHOR = Regex("""<a\s[^>]*href\s*=\s*"([^"]+)""", RegexOption.IGNORE_CASE)

        private val ABS_URL = Regex("https?://[^\\s\"'<>]+")

        /**
         * Every absolute URL in [html] (capped) that [supported] accepts,
         * absolutised against [baseUrl] and entity-decoded. Pure — the
         * unit-testable core of the dropdown/config embed sweep.
         */
        fun sweepEmbedUrls(html: String, baseUrl: String, supported: (String) -> Boolean): List<String> {
            val found = LinkedHashSet<String>()
            for (m in ABS_URL.findAll(html).take(MAX_SWEEP_URLS)) {
                val cleaned = WebsiteRules.decodeEntities(m.value).trimEnd('.', ',', ';', ')', ']', '}')
                val abs = WebsiteRules.abs(cleaned, baseUrl)
                if (abs.isNotEmpty() && supported(abs)) found += abs
            }
            return found.toList()
        }

        private const val MAX_SWEEP_URLS = 300

        /** Path shapes that mark a watch/episode page (vs nav/legal links). */
        private val WATCHISH = Regex("""/(watch|movies?|series|serie|anime|episodes?|play|stream|ep[-_]\d+)""", RegexOption.IGNORE_CASE)

        /** "example.com" -> "https://example.com/". */
        fun normaliseInput(raw: String): String {
            val t = raw.trim()
            return if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(t)) t else "https://$t"
        }
    }
}
