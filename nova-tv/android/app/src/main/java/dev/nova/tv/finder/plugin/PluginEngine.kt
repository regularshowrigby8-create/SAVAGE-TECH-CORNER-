package dev.nova.tv.finder.plugin

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.finder.website.BuiltInWebsites
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.NativeServers
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.ServerEntry
import dev.nova.tv.finder.website.SiteFindResult
import dev.nova.tv.finder.website.WebsiteFinder
import dev.nova.tv.finder.website.WebsiteRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * Nova Plugin Engine (docs §48): every source project Nova knows — the
 * 678 built-in FMHY sites, the viewer's own saved sites, exact title
 * pages surfaced by web search, and the 22 native TMDB-id servers — is
 * registered as a [NovaPlugin] and funneled through one parallel
 * runner into the Details-tab source list (via SourceEngine snapshots).
 *
 * Contracts reimplemented from the ecosystems that proved them
 * (patterns only, no copied code):
 *  - Nuvio: `getStreams(request)` → streams, `[]` on any failure,
 *    never throw; plugins install from a manifest repository and are
 *    toggled per plugin.
 *  - AIOStreams: fan every enabled plugin out at once, emit results
 *    in arrival order, and let a Dynamic exit condition stop the wait
 *    early when enough playable streams have landed.
 *  - Kodi: scraper packs and host extractors are separate layers, so
 *    a broken site or host can never take the engine down with it.
 *  - CloudStream: the whole fleet exports as one repo-style manifest
 *    ([PluginRegistry.manifestJson]) that CI/other hosts can consume.
 *
 * The per-plugin timeout starts when the plugin's turn on the gate
 * begins (not while it queues), so a plugin queued behind a busy gate
 * is never timed out before it starts.
 */

enum class PluginKind(val label: String) {
    SITE_SEARCH("Site search"),
    SITE_DIRECT("Direct link"),
    NATIVE_TMDB("Native server")
}

/** What a plugin is, without the code that runs it. */
data class PluginManifest(
    val id: String,
    val name: String,
    val kind: PluginKind,
    val homeUrl: String = "",
    val timeoutMs: Long = 30_000L,
    val version: String = PluginRegistry.ENGINE_VERSION,
    val detail: String = ""
)

/**
 * One title/episode, in the shape every plugin ecosystem converged on:
 * identity first (TMDB id when the catalogue entry has one), then the
 * human title/year the site-search plugins match on.
 */
data class PluginRequest(
    val tmdbId: Long?,
    val title: String,
    val year: String,
    val isSeries: Boolean,
    val season: Int,
    val episode: Int,
    val siteQuery: WebsiteRules.Query
) {
    val type: String get() = if (isSeries) "series" else "movie"
}

/**
 * One installable source project. Implementations must never throw:
 * return an empty list on any failure (the engine isolates failures
 * again regardless, so one bad project can never sink the run).
 */
/** What one plugin answer means (§51): an empty answer still has a reason. */
enum class PluginOutcome {
    STREAMS,
    NO_MATCH,
    MATCH_NO_MEDIA,
    EMPTY,
    TIMEOUT,
    FAILED,
    NOT_ELIGIBLE
}

/** A plugin's full answer: streams (when any) plus why not, when none. */
data class PluginResult(
    val streams: List<Stream> = emptyList(),
    val outcome: PluginOutcome = if (streams.isEmpty()) {
        PluginOutcome.EMPTY
    } else {
        PluginOutcome.STREAMS
    },
    val pageUrl: String? = null,
    val score: Int = 0,
    val detail: String = ""
)

interface NovaPlugin {
    val manifest: PluginManifest
    suspend fun getStreams(request: PluginRequest): List<Stream>

    /**
     * Full-result answer (§51). Default: wrap [getStreams] — empty means
     * [PluginOutcome.EMPTY]. Site/native plugins override to report
     * NO_MATCH / MATCH_NO_MEDIA / NOT_ELIGIBLE with page and score.
     */
    suspend fun resolve(request: PluginRequest): PluginResult {
        val streams = getStreams(request)
        return PluginResult(streams = streams)
    }
}

/** One plugin's playable answer, handed out the moment it lands. */
data class PluginHit(
    val plugin: PluginManifest,
    val streams: List<Stream>,
    val result: PluginResult = PluginResult(streams = streams)
)

/** What one engine run did, for Activity narration and tests. */
data class PluginRunSummary(
    val tried: Int,
    val hits: Int,
    val streams: Int,
    val elapsedMs: Long,
    val exitTriggered: Boolean
)

/**
 * Runs a whole plugin fleet in parallel at bounded concurrency and
 * emits each hit in completion order, so the first playable server
 * reaches the Details sheet in seconds while slower plugins keep
 * working in the background. With [dynamicExit] null the run collects
 * everything until all plugins answer or the caller's own budget
 * cancels it; with a Dynamic condition the wait stops as soon as the
 * condition holds for the accumulated results (AIOStreams-style).
 */
class PluginEngine {

    suspend fun run(
        plugins: List<NovaPlugin>,
        request: PluginRequest,
        concurrency: Int,
        onHit: suspend (PluginHit) -> Unit,
        dynamicExit: ((streamsSoFar: Int, elapsedMs: Long) -> Boolean)? = null,
        /** Every plugin's result, including empties (§51); onHit stays streams-only. */
        onResult: (suspend (PluginHit) -> Unit)? = null
    ): PluginRunSummary {
        if (plugins.isEmpty()) return PluginRunSummary(0, 0, 0, 0, false)
        val startedAt = System.nanoTime()
        val gate = Semaphore(concurrency.coerceAtLeast(1))
        val landed = Channel<PluginHit>(Channel.UNLIMITED)
        val tried = AtomicInteger(0)
        val hits = AtomicInteger(0)
        val streamsFound = AtomicInteger(0)
        var exitTriggered = false
        coroutineScope {
            val jobs = plugins.map { plugin ->
                async {
                    gate.withPermit {
                        tried.incrementAndGet()
                        var timedOut = false
                        val rawResult = try {
                            withTimeoutOrNull(plugin.manifest.timeoutMs) {
                                plugin.resolve(request)
                            }.also { if (it == null) timedOut = true }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                        val result = rawResult?.let { r ->
                            val kept = r.streams.filter { it.url != null }
                            r.copy(
                                streams = kept,
                                outcome = if (kept.isEmpty() && r.outcome == PluginOutcome.STREAMS) {
                                    PluginOutcome.EMPTY
                                } else r.outcome
                            )
                        } ?: PluginResult(
                            outcome = if (timedOut) PluginOutcome.TIMEOUT else PluginOutcome.FAILED
                        )
                        landed.send(PluginHit(plugin.manifest, result.streams, result))
                    }
                }
            }
            var received = 0
            while (received < plugins.size) {
                val hit = landed.receive()
                received++
                // §51: every result is reported, including misses — the
                // engine learns from empties (bindings, diagnostics).
                // Do not `continue` before this: that one line is why the
                // engine previously learned nothing from misses.
                val resultCb = onResult
                if (resultCb != null) {
                    try {
                        resultCb(hit)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // A broken consumer must not strand the producers.
                    }
                }
                if (hit.streams.isEmpty()) continue
                hits.incrementAndGet()
                streamsFound.addAndGet(hit.streams.size)
                try {
                    onHit(hit)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A broken consumer must not strand the producers:
                    // the next hit (or the caller's budget) decides.
                }
                val exit = dynamicExit
                if (exit != null && exit(streamsFound.get(), elapsedMs(startedAt))) {
                    exitTriggered = true
                    jobs.forEach { it.cancel() }
                    break
                }
            }
            if (exitTriggered) jobs.forEach { it.cancel() }
            jobs.forEach { it.join() }
        }
        return PluginRunSummary(
            tried = tried.get(),
            hits = hits.get(),
            streams = streamsFound.get(),
            elapsedMs = elapsedMs(startedAt),
            exitTriggered = exitTriggered
        )
    }

    private fun elapsedMs(startedAtNanos: Long): Long =
        (System.nanoTime() - startedAtNanos) / 1_000_000L

    companion object {
        /** Built-in/user sites searched at a time (the tuned §43 gate). */
        const val SITE_CONCURRENCY = 16
        /** Native TMDB-id servers asked at a time (all 22 fit at once). */
        const val NATIVE_CONCURRENCY = 22
        /** Free-text catalogue search fan-out. */
        const val SEARCH_CONCURRENCY = 12

        /** A site plugin's own deadline (WebsiteFinder budgets 50s inside). */
        const val SITE_TIMEOUT_MS = 40_000L
        /** Exact title-page extraction deadline. */
        const val DIRECT_TIMEOUT_MS = 35_000L
        /** Native provider deadline, as before the engine (§46: 15s). */
        const val NATIVE_TIMEOUT_MS = 15_000L

        /** Dynamic exit condition: stop waiting after [target] streams. */
        fun raceToStreams(target: Int): (Int, Long) -> Boolean =
            { streamsSoFar, _ -> streamsSoFar >= target }
    }
}

/** A built-in or user website, searched by title on its own catalogue. */
class SitePlugin(
    private val finder: WebsiteFinder,
    private val site: SavedWebsite
) : NovaPlugin {

    override val manifest = PluginManifest(
        id = PluginRegistry.sitePluginId(site.url),
        name = site.name.ifBlank { BuiltInWebsites.hostKey(site.url) },
        kind = PluginKind.SITE_SEARCH,
        homeUrl = site.url,
        timeoutMs = PluginEngine.SITE_TIMEOUT_MS
    )

    override suspend fun getStreams(request: PluginRequest): List<Stream> =
        resolve(request).streams

    override suspend fun resolve(request: PluginRequest): PluginResult {
        val r = finder.findSiteResult(site, request.siteQuery)
        return PluginResult(streams = r.streams, outcome = r.outcome, pageUrl = r.pageUrl, score = r.score)
    }
}

/** One exact title page a web search surfaced on a known site. */
class DirectLinkPlugin(
    private val finder: WebsiteFinder,
    private val site: SavedWebsite,
    private val pageUrl: String
) : NovaPlugin {

    override val manifest = PluginManifest(
        id = "direct:" + BuiltInWebsites.hostKey(site.url) + ":" +
            Integer.toHexString(pageUrl.hashCode()),
        name = site.name.ifBlank { BuiltInWebsites.hostKey(site.url) },
        kind = PluginKind.SITE_DIRECT,
        homeUrl = site.url,
        timeoutMs = PluginEngine.DIRECT_TIMEOUT_MS,
        detail = pageUrl
    )

    override suspend fun getStreams(request: PluginRequest): List<Stream> =
        resolve(request).streams

    override suspend fun resolve(request: PluginRequest): PluginResult {
        val r = finder.findDirectResult(site, pageUrl, request.siteQuery)
        return PluginResult(streams = r.streams, outcome = r.outcome, pageUrl = r.pageUrl, score = r.score)
    }
}

/**
 * One native TMDB-id server (VidFast, VidLink, ...). The embed-URL
 * synthesis is the plugin's; cracking the embed behind it stays the
 * extractor layer's job ([extract]), wired by SourceEngine.
 */
/**
 * One resolved native-server hit (§58): the media URL plus the full
 * playback headers and subtitles the Streamflix extractor returned.
 * Replaces the old (url, referer) pair — several §58 protocols gate
 * on Origin/Cookie/specific UA, which a bare referer dropped.
 */
data class NativeHit(
    val url: String,
    val referer: String,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<SubtitleRef> = emptyList()
)

class NativeStreamPlugin(
    private val provider: NativeProvider,
    private val extract: suspend (String) -> List<NativeHit>,
    private val toStream: (NativeProvider, NativeHit) -> Stream
) : NovaPlugin {

    override val manifest = PluginManifest(
        id = PluginRegistry.nativePluginId(provider.id),
        name = provider.name,
        kind = PluginKind.NATIVE_TMDB,
        homeUrl = provider.homeUrl,
        timeoutMs = PluginEngine.NATIVE_TIMEOUT_MS
    )

    override suspend fun getStreams(request: PluginRequest): List<Stream> {
        val tmdb = request.tmdbId ?: return emptyList()
        val url = if (request.isSeries) {
            val s = request.season.coerceAtLeast(1)
            val e = request.episode.coerceAtLeast(1)
            // PluginRequest carries no imdb id; the API accepts empty.
            provider.tvMetaUrl?.invoke(tmdb, s, e, request.title, request.year, "")
                ?: provider.tvUrl(tmdb, s, e)
        } else {
            provider.movieMetaUrl?.invoke(tmdb, request.title, request.year, "")
                ?: provider.movieUrl(tmdb)
        }
        if (url.isBlank()) return emptyList()
        val hits = try {
            extract(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        return hits.mapNotNull { hit ->
            toStream(provider, hit).takeIf { it.url != null }
        }
    }

    override suspend fun resolve(request: PluginRequest): PluginResult {
        if (request.tmdbId == null) return PluginResult(outcome = PluginOutcome.NOT_ELIGIBLE)
        val streams = getStreams(request)
        return PluginResult(
            streams = streams,
            outcome = if (streams.isEmpty()) PluginOutcome.EMPTY else PluginOutcome.STREAMS
        )
    }
}

/**
 * The installed fleet: every built-in site, every viewer-saved site
 * and every native server, pre-registered as plugins — "installed at
 * once", searchable in parallel on every title. Enable/disable state
 * lives in LibraryStore (`site:<host>` / `native:<id>` ids); removal
 * tombstones for sites/servers keep working underneath, because the
 * caller passes only the sites/servers still active.
 */
object PluginRegistry {

    const val ENGINE_VERSION = "1.0.0"

    fun sitePluginId(url: String): String = "site:" + BuiltInWebsites.hostKey(url)

    fun nativePluginId(id: String): String = "native:" + id

    fun sitePlugins(finder: WebsiteFinder, sites: List<SavedWebsite>): List<NovaPlugin> =
        sites.map { SitePlugin(finder, it) }

    fun siteManifest(site: SavedWebsite) = PluginManifest(
        id = sitePluginId(site.url),
        name = site.name.ifBlank { BuiltInWebsites.hostKey(site.url) },
        kind = PluginKind.SITE_SEARCH,
        homeUrl = site.url,
        timeoutMs = PluginEngine.SITE_TIMEOUT_MS
    )

    fun nativeManifest(provider: NativeProvider) = PluginManifest(
        id = nativePluginId(provider.id),
        name = provider.name,
        kind = PluginKind.NATIVE_TMDB,
        homeUrl = provider.homeUrl,
        timeoutMs = PluginEngine.NATIVE_TIMEOUT_MS
    )

    fun manifests(sites: List<SavedWebsite>): List<PluginManifest> =
        sites.map { siteManifest(it) } + NativeServers.ALL.map { nativeManifest(it) }

    /** Fleet size as installed: [sites] site plugins + all native servers. */
    fun installedCount(sites: List<SavedWebsite>): Int = sites.size + NativeServers.ALL.size

    /**
     * The fleet as a CloudStream-style repository manifest, so the
     * installed projects can be listed/exported exactly like an
     * external extension repo (hand-built JSON: no org.json, so this
     * is safe on the JVM unit-test classpath too).
     */
    fun manifestJson(sites: List<SavedWebsite>): String {
        val all = manifests(sites)
        return buildString {
            append("{\"name\":\"Nova Plugin Engine\",\"version\":")
            appendJsonString(ENGINE_VERSION)
            append(",\"plugins\":[")
            all.forEachIndexed { index, m ->
                if (index > 0) append(',')
                append("{\"id\":")
                appendJsonString(m.id)
                append(",\"name\":")
                appendJsonString(m.name)
                append(",\"kind\":")
                appendJsonString(m.kind.name)
                append(",\"version\":")
                appendJsonString(m.version)
                append(",\"homeUrl\":")
                appendJsonString(m.homeUrl)
                append(",\"timeoutMs\":")
                append(m.timeoutMs)
                append('}')
            }
            append("]}")
        }
    }

    private fun StringBuilder.appendJsonString(value: String) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"', '\\' -> {
                    append('\\')
                    append(ch)
                }
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append(String.format("\\u%04x", ch.code)) else append(ch)
            }
        }
        append('"')
    }
}

/**
 * What a "server" can actually do for a catalogue title (§51). The three
 * classes were historically conflated: embed-host registry domains were
 * listed and counted as if they were title sources, but they cannot be
 * queried by title at all — they only route/classify embed URLs other
 * pages yield. Only [ID_ADDRESSED] and [SITE_SEARCH] are source providers;
 * [EMBED_HOST_ONLY] never becomes a plugin and never inflates a count.
 */
enum class ServerCapability {
    ID_ADDRESSED,
    SITE_SEARCH,
    EMBED_HOST_ONLY
}

data class ServerDescriptor(
    val id: String,
    val name: String,
    val capability: ServerCapability,
    val homeUrl: String = ""
)

fun NativeProvider.descriptor() = ServerDescriptor(
    id = PluginRegistry.nativePluginId(id),
    name = name,
    capability = ServerCapability.ID_ADDRESSED,
    homeUrl = homeUrl
)

fun SavedWebsite.descriptor() = ServerDescriptor(
    id = PluginRegistry.sitePluginId(url),
    name = name,
    capability = ServerCapability.SITE_SEARCH,
    homeUrl = url
)

fun ServerEntry.descriptor() = ServerDescriptor(
    id = "embed:$domain",
    name = domain,
    capability = ServerCapability.EMBED_HOST_ONLY,
    homeUrl = "https://$domain"
)
