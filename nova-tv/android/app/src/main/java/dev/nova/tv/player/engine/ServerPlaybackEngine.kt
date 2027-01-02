package dev.nova.tv.player.engine

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.finder.engines.ProviderHealthEngine
import dev.nova.tv.finder.engines.SourceEngineOrchestrator
import dev.nova.tv.finder.engines.StreamValidatorEngine
import dev.nova.tv.finder.streamflix.extractors.ExtractorRegistry
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.WebsiteRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Server playback engine (§58): the resolver behind the native-server
 * source entries. Picking an unchecked server entry runs the title
 * check here: does this server carry this title/episode, and what is
 * the media behind its embed?
 *
 * Failure classification prevents a client/network/bot-wall problem from
 * tombstoning healthy providers: only [FailureKind.TITLE_ABSENT] (404/410
 * or empty response after a 200) earns a strike. When every host rejects
 * the client with 403/503/429 in one session, no provider is struck and a
 * single "extractor client rejected" diagnostic line is emitted.
 */
class ServerPlaybackEngine(
    private val registry: ExtractorRegistry,
    val orchestrator: SourceEngineOrchestrator? = null
) {
    enum class FailureKind {
        NO_EXTRACTOR,
        TIMEOUT,
        BOT_WALL,
        TITLE_ABSENT,
        TRANSPORT,
        REJECTED_PAGE
    }

    data class FailureInfo(
        val kind: FailureKind,
        val message: String,
        val httpStatus: Int? = null
    ) {
        val strikeable: Boolean get() = kind == FailureKind.TITLE_ABSENT
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Optional listener for live activity messages (wired by NovaViewModel). */
    @Volatile var activityListener: ((String) -> Unit)? = null

    /**
     * One extraction per embed URL at a time (§52): the background
     * warm-up and a user pick of the same server join the same
     * in-flight work instead of racing two extractions.
     */
    private val inFlight = ConcurrentHashMap<String, Deferred<Stream?>>()
    /** Which provider/embed host minted a resolved media URL (family key). */
    private val providerByUrl = ConcurrentHashMap<String, String>()
    /** Bumped by [cancelInflight]; stale resolutions cancel themselves. */
    private val playTapGeneration = AtomicLong(0L)
    private val failures = ConcurrentHashMap<String, FailureInfo>()
    private val botWallHosts = ConcurrentHashMap.newKeySet<String>()
    private val successCount = AtomicInteger(0)
    private val clientRejectedLogged = AtomicBoolean(false)

    private fun narrate(line: String) {
        runCatching { activityListener?.invoke(line) }
    }

    /** Human-readable error message from the last failed resolve of [embed]. */
    fun lastError(embed: String?): String? = embed?.trim()?.let { failures[it]?.message }

    /** Full failure classification from the last failed resolve of [embed]. */
    fun lastFailure(embed: String?): FailureInfo? = embed?.trim()?.let { failures[it] }

    /**
     * True only when the failure indicates the provider genuinely does not
     * carry this title (404/410 or empty 200), AND the session has not
     * detected a client-wide bot-wall rejection.
     */
    fun shouldStrike(entry: Stream): Boolean {
        val embed = entry.url?.trim() ?: return false
        val info = failures[embed] ?: return false
        if (successCount.get() == 0 && botWallHosts.size >= CLIENT_REJECTED_THRESHOLD) {
            return false
        }
        return info.strikeable
    }

    /** Clear per-session rejection tracking (used in tests or after client reset). */
    fun resetDiagnostics() {
        failures.clear()
        botWallHosts.clear()
        successCount.set(0)
        clientRejectedLogged.set(false)
    }

    suspend fun resolve(entry: Stream): Stream? {
        val shaped = resolveRaw(entry) ?: return null
        val validator = orchestrator?.validator ?: return shaped
        val pid = SourceEngineOrchestrator.providerIdOf(entry)
        val embed = entry.url?.trim().orEmpty()
        return when (val check = validator.validate(shaped)) {
            is StreamValidatorEngine.Result.Valid -> {
                if (pid != null) orchestrator.health.recordSuccess(pid, check.latencyMs)
                shaped
            }
            is StreamValidatorEngine.Result.Invalid -> {
                if (pid != null) orchestrator.health.recordFailure(pid, check.failureType, check.reason)
                recordFailure(embed, entry, FailureInfo(FailureKind.REJECTED_PAGE, "validator rejected: ${check.reason}", check.statusCode))
                null
            }
        }
    }

    /**
     * Resolves an embed/API entry to a shaped [Stream] without running the live
     * pre-playback [StreamValidatorEngine] probe (used internally by
     * [SourceEngineOrchestrator.raceAndValidate] so validation runs once).
     */
    suspend fun resolveRaw(entry: Stream): Stream? {
        val embed = entry.url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val generation = playTapGeneration.get()
        val mine = scope.async { resolveNow(entry) }
        val prior = inFlight.putIfAbsent(embed, mine)
        if (prior != null) {
            DiagTrace.log("CHECK", "resolve joined in-flight entry=" + (entry.name ?: "-"))
            mine.cancel()
            return prior.await()
        }
        return try {
            mine.await()
        } catch (e: CancellationException) {
            // The caller went away (play tapped, screen closed, lane cancelled):
            // its extraction must go with it. Before this only the awaiter was
            // cancelled and the WebView kept connecting for its full 12-30 s
            // budget during playback (trace: 18.9 s and 29.9 s sniff connects
            // landed AFTER the first frame was due).
            mine.cancel()
            throw e
        } finally {
            inFlight.remove(embed, mine)
            if (playTapGeneration.get() != generation && mine.isActive) mine.cancel()
        }
    }

    /**
     * Playback started, or the viewer picked a source: every non-essential
     * resolution dies now. The tapped resolution is handed to the player as a
     * plain URL, so nothing is lost — only the speculation is dropped.
     *
     * @return how many in-flight resolutions were cancelled (diagnostics).
     */
    fun cancelInflight(reason: String = "play tap"): Int {
        playTapGeneration.incrementAndGet()
        var cancelled = 0
        inFlight.values.toList().forEach { job ->
            if (job.isActive) {
                job.cancel()
                cancelled++
            }
        }
        inFlight.clear()
        if (cancelled > 0) DiagTrace.log("CHECK", "cancel inflight=$cancelled reason=$reason")
        return cancelled
    }

    /**
     * The provider (or embed host) whose extraction produced [url], so a
     * playback failure can exclude a whole family instead of one URL. Vidzee's
     * DCloud/Tik/V4/V6 mirrors mint different URLs from the same provider, and
     * the failure fill re-served exactly those after they had already failed.
     */
    fun providerFamilyOf(url: String?): String? {
        val u = url?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        providerByUrl[u]?.let { return it }
        return runCatching { java.net.URI(u).host?.lowercase() }.getOrNull()
    }

    private suspend fun resolveNow(entry: Stream): Stream? {
        val embed = entry.url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        DiagTrace.log("CHECK", "resolve start entry=" + (entry.name ?: "-") + " group=" + entry.behaviorHints?.bingeGroup + " embed=" + DiagTrace.urlPreview(embed))
        var extractError: Throwable? = null
        val video = try {
            withTimeoutOrNull(OVERALL_TIMEOUT_MS) {
                val server = Video.Server(
                    id = entry.behaviorHints?.bingeGroup?.removePrefix("website:native:") ?: embed,
                    name = entry.name.orEmpty(),
                    src = ""
                )
                runCatching { registry.extract(embed, server) }
                    .onFailure { extractError = it }
                    .getOrNull()
            }
        } catch (e: CancellationException) {
            DiagTrace.log("CHECK", "resolve CANCELLED entry=" + (entry.name ?: "-"))
            throw e
        } catch (e: Exception) {
            extractError = e
            null
        }
        if (video == null) {
            val info = classifyFailure(embed, extractError)
            recordFailure(embed, entry, info)
            return null
        }
        if (video.source.isBlank()) {
            recordFailure(embed, entry, FailureInfo(FailureKind.TITLE_ABSENT, "empty source returned"))
            return null
        }
        val headers = if (video.bareHeaders) {
            // Respect bare-header CDNs (e.g. hakunaymatata.com) that HTTP 403
            // when a Referer, Origin, or spoofed browser User-Agent is added.
            video.headers.orEmpty()
        } else {
            buildMap {
                putAll(video.headers.orEmpty())
                if (keys.none { it.equals("Referer", ignoreCase = true) }) {
                    put("Referer", embed)
                }
                val refValue = entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value.orEmpty()
                if (refValue.isNotBlank() && keys.none { it.equals("Origin", ignoreCase = true) }) {
                    val refOrigin = dev.nova.tv.finder.website.HeaderPolicy.originOf(refValue)
                    if (refOrigin.isNotEmpty()) put("Origin", refOrigin)
                }
                if (keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                    put("User-Agent", WebsiteRules.BROWSER_UA)
                }
            }
        }
        val shaped = entry.copy(
            url = video.source,
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(request = headers),
                bingeGroup = CHECKED_GROUP
            ),
            videoSubtitles = video.subtitles.map { sub ->
                SubtitleRef(
                    id = sub.label,
                    url = sub.file,
                    lang = sub.label,
                    label = sub.label
                )
            }
        )
        // A "resolved" link that still classifies as a page is not media:
        // the server does not carry the title as far as anyone can tell.
        val verdict = FinderRules.classifyStream(shaped)
        if (verdict is FinderRules.Verdict.Rejected) {
            recordFailure(embed, entry, FailureInfo(FailureKind.REJECTED_PAGE, "page not stream: $verdict"))
            return null
        }
        failures.remove(embed)
        successCount.incrementAndGet()
        SourceEngineOrchestrator.providerIdOf(entry)?.let { pid ->
            if (orchestrator?.validator == null) {
                orchestrator?.health?.recordSuccess(pid, 200L)
            }
            // A host that played is never left quarantined.
            runCatching { orchestrator?.serverCatalogFeedback?.onSuccess(pid, 200L) }
        }
        // Remember who minted this URL: the failure fill excludes by family,
        // and one provider's DCloud/Tik/V4/V6 mirrors are one family.
        providerByUrl[video.source] = SourceEngineOrchestrator.providerIdOf(entry) ?: hostOf(embed)
        DiagTrace.log("CHECK", "resolve OK entry=" + (entry.name ?: "-") + " -> " + DiagTrace.urlPreview(video.source) + " verdict=" + verdict)
        return shaped
    }

    private fun recordFailure(embed: String, entry: Stream, info: FailureInfo) {
        failures[embed] = info
        SourceEngineOrchestrator.providerIdOf(entry)?.let { pid ->
            // Do not poison global provider health on per-title 404s or
            // transient cancellation/timeout noise when switching titles.
            val mapped = when (info.kind) {
                FailureKind.TITLE_ABSENT -> ProviderHealthEngine.FailureType.HTTP_NOT_FOUND
                FailureKind.TIMEOUT -> ProviderHealthEngine.FailureType.TIMEOUT
                FailureKind.BOT_WALL -> ProviderHealthEngine.FailureType.HTTP_FORBIDDEN
                FailureKind.REJECTED_PAGE -> ProviderHealthEngine.FailureType.INVALID_MEDIA
                else -> orchestrator?.health?.classifyError(Exception(info.message), info.httpStatus)
                    ?: ProviderHealthEngine.FailureType.OTHER
            }
            val isCancelled = "cancel" in info.message.lowercase()
            if (!isCancelled) {
                orchestrator?.health?.recordFailure(pid, mapped, info.message)
                // Server-catalog feedback: hard transport death (DNS/5xx) is a
                // dead host -> quarantine + refresh. A per-title 404 is not a
                // dead host; it only nudges a cooldown-gated catalog refresh.
                runCatching {
                    val fb = orchestrator?.serverCatalogFeedback
                    when (info.kind) {
                        FailureKind.TRANSPORT ->
                            if (info.httpStatus == null || info.httpStatus !in 400..499) {
                                fb?.onDeath(pid, info.httpStatus ?: 0, info.message)
                            }
                        FailureKind.TITLE_ABSENT -> fb?.onTitleMissing(pid, info.message)
                        else -> Unit
                    }
                }
            }
        }
        val label = entry.name?.takeIf { it.isNotBlank() } ?: hostOf(embed)
        DiagTrace.log("CHECK", "resolve -> null entry=$label kind=${info.kind} strikeable=${info.strikeable} reason=${info.message}")
        narrate("$label: ${info.message}")
        if (info.kind == FailureKind.BOT_WALL) {
            botWallHosts.add(hostOf(embed))
            if (successCount.get() == 0 && botWallHosts.size >= CLIENT_REJECTED_THRESHOLD &&
                clientRejectedLogged.compareAndSet(false, true)
            ) {
                val msg = "extractor client rejected (${botWallHosts.size} hosts returned 403/429/503 — skipping provider strikes)"
                DiagTrace.log("CHECK", msg)
                narrate(msg)
            }
        }
    }

    internal fun classifyFailure(embed: String, error: Throwable?): FailureInfo {
        if (error == null) {
            return FailureInfo(FailureKind.TIMEOUT, "timed out after ${OVERALL_TIMEOUT_MS}ms")
        }
        val msg = error.message.orEmpty()
        val httpFailure = error as? HttpClient.HttpFailure
        val status = httpFailure?.status
        if (msg.contains("No extractors found", ignoreCase = true)) {
            return FailureInfo(FailureKind.NO_EXTRACTOR, msg.ifBlank { "No extractors found for host '${hostOf(embed)}'" })
        }
        if (status != null) {
            return when (status) {
                404, 410 -> FailureInfo(FailureKind.TITLE_ABSENT, "HTTP $status (title not found)", status)
                403, 429, 503 -> FailureInfo(FailureKind.BOT_WALL, "HTTP $status (blocked/bot wall)", status)
                else -> FailureInfo(FailureKind.TRANSPORT, "HTTP $status", status)
            }
        }
        if (error is IOException) {
            return FailureInfo(FailureKind.TRANSPORT, "${error.javaClass.simpleName}: $msg")
        }
        if (msg.contains("no video source", ignoreCase = true) ||
            msg.contains("not found", ignoreCase = true) ||
            msg.contains("deleted", ignoreCase = true)
        ) {
            return FailureInfo(FailureKind.TITLE_ABSENT, msg)
        }
        return FailureInfo(FailureKind.TRANSPORT, "${error.javaClass.simpleName}: $msg")
    }

    private fun hostOf(url: String): String =
        url.toHttpUrlOrNull()?.host?.lowercase()
            ?: runCatching { java.net.URI(url).host?.lowercase() }.getOrNull()
            ?: url

    private fun originOf(url: String): String {
        val u = url.toHttpUrlOrNull() ?: return url
        return "${u.scheme}://${u.host}/"
    }

    companion object {
        /** Whole check budget: a click should answer in seconds, not minutes. */
        const val OVERALL_TIMEOUT_MS = 30_000L
        /** Distinct bot-walled hosts with zero successes before flagging client rejection. */
        const val CLIENT_REJECTED_THRESHOLD = 3
        /** Resolved server streams join the primary tier like imports do. */
        const val CHECKED_GROUP = "website:direct:checked"
    }
}
