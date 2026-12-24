package dev.nova.tv.player.engine

import com.ead.lib.moongetter.MoonFactory
import com.ead.lib.moongetter.MoonGetter
import com.ead.lib.moongetter.client.MoonClient
import com.ead.lib.moongetter.client.cookie.managment.MoonCookie
import com.ead.lib.moongetter.client.ktor.KtorMoonClient
import com.ead.lib.moongetter.client.trust.manager.MoonTrust
import com.ead.lib.moongetter.models.builder.Engine
import com.ead.lib.moongetter.server.bundle.serverBundle
import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.website.EmbedServices
import dev.nova.tv.finder.website.EmbedWebExtractor
import dev.nova.tv.finder.website.HosterExtractors
import dev.nova.tv.finder.website.ProviderExtractors
import dev.nova.tv.finder.website.WebsiteFinder
import dev.nova.tv.finder.website.WebsiteRules
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Server playback engine (§50): the resolver behind the 22 native-server
 * source entries. Before this, the player only ever received finished
 * addon/website media URLs — nothing in the playback path could turn a
 * server embed page into a playable stream. Now picking an unchecked
 * server entry runs the title check here: does this server carry this
 * title/episode, and what is the media behind its embed?
 *
 * The heavy lifting is the imported [MoonGetter] engine (MIT, Kotlin
 * Multiplatform, 33 host modules: FileMoon/Byse PoW+AES, StreamWish,
 * VOE, Doodstream, ...), with Nova's own extractor ladders behind it —
 * tier-1 host extractors, tier-2 provider protocols, then the full
 * website resolution chain — so coverage is the union, not either/or.
 *
 * (The app pins OkHttp 4.12 app-wide: Ktor 3.6's OkHttp 5.5 demands
 * compileSdk 37, past AGP 8.13; this stage catches Throwable so any
 * API mismatch loses only stage 1, never the player.)
 *
 * Contract: [resolve] returns the entry reshaped onto the resolved
 * media URL (checked tag, referer + UA headers), or null when no stage
 * found media (the server does not carry the title, or every stage
 * failed). It never throws except on cancellation.
 */
class ServerPlaybackEngine(
    private val websites: WebsiteFinder,
    private val hostExtractors: HosterExtractors? = null,
    private val providers: ProviderExtractors? = null,
    // §55: per-service embed protocols (Playerjs, 2Embed hops, VidRock
    // APIs, ...) run BEFORE MoonGetter for hosts they cover — MoonGetter
    // only speaks file-host protocols and was burning the whole resolve
    // budget against embed-service pages it cannot parse.
    private val embedServices: EmbedServices? = null,
    private val embedWeb: EmbedWebExtractor? = null
) {
    private val moonStarted = AtomicBoolean(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * One extraction per embed URL at a time (§52): the background
     * warm-up and a user pick of the same server join the same
     * in-flight work instead of racing two extraction chains.
     */
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, Deferred<Stream?>>()

    suspend fun resolve(entry: Stream): Stream? {
        val embed = entry.url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val mine = scope.async { resolveNow(entry) }
        val prior = inFlight.putIfAbsent(embed, mine)
        if (prior != null) {
            mine.cancel()
            return prior.await()
        }
        return try {
            mine.await()
        } finally {
            inFlight.remove(embed, mine)
        }
    }

    private suspend fun resolveNow(entry: Stream): Stream? {
        val embed = entry.url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val found = try {
            withTimeoutOrNull(OVERALL_TIMEOUT_MS) {
                embedServiceStage(embed, entry.name)
                    ?: webEmbedStage(embed)
                    ?: moonGetterStage(embed)
                    ?: hosterStage(embed)
                    ?: providerStage(embed)
                    ?: websiteStage(embed)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        val (url, referer) = found
        val shaped = entry.copy(
            url = url,
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(
                    request = mapOf(
                        "Referer" to referer.ifBlank { embed },
                        "User-Agent" to WebsiteRules.BROWSER_UA
                    )
                ),
                bingeGroup = CHECKED_GROUP
            )
        )
        // A "resolved" link that still classifies as a page is not media:
        // the server does not carry the title as far as anyone can tell.
        return shaped.takeUnless { FinderRules.classifyStream(it) is FinderRules.Verdict.Rejected }
    }

    /**
     * §55 stage 0: per-service embed protocols. Candidates that still
     * classify as pages get exactly one file-host/provider hop (the
     * 2Embed -> uqloads shape) before being accepted or dropped.
     */
    private suspend fun embedServiceStage(embed: String, serverName: String? = null): Pair<String, String>? {
        val svc = embedServices?.takeIf { it.supports(embed) } ?: return null
        val candidates = runCatching { svc.extract(embed, serverName) }.getOrDefault(emptyList())
        for (candidate in candidates) {
            if (FinderRules.classifyStream(Stream(url = candidate.url)) is FinderRules.Verdict.Playable) {
                return candidate.url to candidate.referer
            }
            hopOnce(candidate.url, candidate.referer)?.let { return it }
        }
        return null
    }

    /** §55 stage 0b: WebView-only services (VidLink, VidSrc.ru). */
    private suspend fun webEmbedStage(embed: String): Pair<String, String>? {
        val web = embedWeb?.takeIf { it.supports(embed) } ?: return null
        val candidates = runCatching { web.extract(embed) }.getOrDefault(emptyList())
        for (candidate in candidates) {
            if (FinderRules.classifyStream(Stream(url = candidate.url)) is FinderRules.Verdict.Playable) {
                return candidate.url to candidate.referer
            }
            hopOnce(candidate.url, candidate.referer)?.let { return it }
        }
        return null
    }

    /** One extra hop for an intermediate embed page a protocol handed back. */
    private suspend fun hopOnce(url: String, referer: String): Pair<String, String>? {
        hostExtractors?.takeIf { it.supports(url) }?.let { ex ->
            runCatching { ex.extract(url, referer) }.getOrDefault(emptyList())
                .firstOrNull()?.let { return it.url to it.referer }
        }
        providers?.takeIf { it.supports(url) }?.let { pv ->
            runCatching { pv.extract(url, referer) }.getOrDefault(emptyList())
                .firstOrNull()?.let { return it.url to it.referer }
        }
        return null
    }

    /** Stage 1: the imported MoonGetter engine (33 host modules). */
    private suspend fun moonGetterStage(embed: String): Pair<String, String>? {
        // Embed-service hosts are answered by stage 0; MoonGetter cannot
        // parse their pages and only eats the overall budget there.
        if (embedServices?.supports(embed) == true) return null
        startMoonGetter()
        return try {
            withTimeoutOrNull(MOON_TIMEOUT_MS) {
                MoonGetter.get(embed).videos.firstOrNull()?.let { it.request.url to embed }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Throwable, not just Exception: a linkage/API mismatch in the
            // imported engine must lose only this stage, never the player.
            null
        }
    }

    /** Stage 2: Nova tier-1 embed-host extractors. */
    private suspend fun hosterStage(embed: String): Pair<String, String>? {
        val extractors = hostExtractors?.takeIf { it.supports(embed) } ?: return null
        return try {
            runCatching { extractors.extract(embed) }.getOrDefault(emptyList())
                .firstOrNull()?.let { it.url to it.referer }
        } catch (e: CancellationException) {
            throw e
        }
    }

    /** Stage 3: Nova tier-2 provider protocols (VidCloud/VidPlay family). */
    private suspend fun providerStage(embed: String): Pair<String, String>? {
        val protocols = providers?.takeIf { it.supports(embed) } ?: return null
        return try {
            runCatching { protocols.extract(embed) }.getOrDefault(emptyList())
                .firstOrNull()?.let { it.url to it.referer }
        } catch (e: CancellationException) {
            throw e
        }
    }

    /** Stage 4: the full website resolution chain (static stages + sniffer). */
    private suspend fun websiteStage(embed: String): Pair<String, String>? =
        try {
            withTimeoutOrNull(WEBSITE_STAGE_TIMEOUT_MS) {
                runCatching { websites.resolveMedia(embed) }.getOrDefault(emptyList())
                    .firstOrNull()?.let { it.url to it.referer }
            }
        } catch (e: CancellationException) {
            throw e
        }

    /**
     * MoonGetter is a process-global engine: start it once with the
     * harness-proven wiring (Ktor over OkHttp, empty cookie/trust
     * factories, server bundle). A start failure only loses stage 1.
     */
    private fun startMoonGetter() {
        if (!moonStarted.compareAndSet(false, true)) return
        try {
            val client: MoonClient = KtorMoonClient(
                engineFactory = OkHttp,
                cookieManagement = MoonCookie.Management.newEmptyFactory(),
                trustManager = MoonTrust.Manager.newEmptyFactory()
            )
            MoonGetter.start(
                MoonFactory.Builder()
                    .setClient(client)
                    .setTimeout(MOON_TIMEOUT_MS)
                    .setEngine(Engine.Builder().onCore(serverBundle).build())
            )
        } catch (e: Throwable) {
            // Stage 1 is one of four; Nova's ladders still run.
        }
    }

    companion object {
        /** Whole check budget: a click should answer in seconds, not minutes. */
        const val OVERALL_TIMEOUT_MS = 30_000L
        // §55: MoonGetter was allowed 25s of the 30s overall budget, so
        // a slow/unsupported host starved every later stage. 8s is ample
        // for the file hosts it actually supports.
        const val MOON_TIMEOUT_MS = 8_000L
        const val WEBSITE_STAGE_TIMEOUT_MS = 20_000L
        /** Resolved server streams join the primary tier like imports do. */
        const val CHECKED_GROUP = "website:direct:checked"
    }
}
