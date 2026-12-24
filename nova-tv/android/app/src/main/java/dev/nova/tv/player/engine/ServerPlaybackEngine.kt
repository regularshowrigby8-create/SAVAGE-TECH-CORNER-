package dev.nova.tv.player.engine

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.data.repo.DiagTrace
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

/**
 * Server playback engine (§58): the resolver behind the native-server
 * source entries. Picking an unchecked server entry runs the title
 * check here: does this server carry this title/episode, and what is
 * the media behind its embed?
 *
 * §58 rewiring: the pre-§58 ladder (embed services -> WebView -> the
 * imported MoonGetter engine -> tier-1 host extractors -> tier-2
 * provider protocols -> full website chain) is scrapped. Resolution
 * is now the single Streamflix registry dispatch: the embed URL goes
 * to the extractor that owns its host (4-pass match), and its
 * [Video] — source + subtitles + full playback headers — shapes the
 * returned [Stream]. MoonGetter's 33 file-host protocols survive as
 * registry extractors (StreamWish/VOE/Filemoon/DoodStream/...); its
 * engine, stages and budget splits are gone.
 *
 * Contract unchanged: [resolve] returns the entry reshaped onto the
 * resolved media URL (checked tag, extractor headers), or null when
 * the server does not carry the title (the "does this server have
 * it" title check). It never throws except on cancellation.
 */
class ServerPlaybackEngine(
    private val registry: ExtractorRegistry
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * One extraction per embed URL at a time (§52): the background
     * warm-up and a user pick of the same server join the same
     * in-flight work instead of racing two extractions.
     */
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, Deferred<Stream?>>()

    suspend fun resolve(entry: Stream): Stream? {
        val embed = entry.url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val mine = scope.async { resolveNow(entry) }
        val prior = inFlight.putIfAbsent(embed, mine)
        if (prior != null) {
            DiagTrace.log("CHECK", "resolve joined in-flight entry=" + (entry.name ?: "-"))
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
        DiagTrace.log("CHECK", "resolve start entry=" + (entry.name ?: "-") + " group=" + entry.behaviorHints?.bingeGroup + " embed=" + DiagTrace.urlPreview(embed))
        var extractError: Throwable? = null
        val video = try {
            withTimeoutOrNull(OVERALL_TIMEOUT_MS) {
                // The entry's display name rides along for registry
                // pass 4 (server-name match) when the URL's host has
                // rotated away from every registered prefix.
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
            val why = extractError?.let { "extract threw " + it.javaClass.simpleName + ": " + it.message }
                ?: "timed out after " + OVERALL_TIMEOUT_MS + "ms"
            DiagTrace.log("CHECK", "resolve -> null entry=" + (entry.name ?: "-") + " reason=" + why)
            return null
        }
        if (video.source.isBlank()) {
            DiagTrace.log("CHECK", "resolve -> null entry=" + (entry.name ?: "-") + " reason=blank source")
            return null
        }
        val headers = buildMap {
            putAll(video.headers.orEmpty())
            if (keys.none { it.equals("Referer", ignoreCase = true) }) {
                put("Referer", originOf(embed))
            }
            if (keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                put("User-Agent", WebsiteRules.BROWSER_UA)
            }
        }
        val shaped = entry.copy(
            url = video.source,
            behaviorHints = StreamHints(
                proxyHeaders = ProxyHeaders(request = headers),
                bingeGroup = CHECKED_GROUP
            ),
            videoSubtitles = video.subtitles.map { sub ->
                SubtitleRef(id = sub.label, url = sub.file, lang = sub.label)
            }
        )
        // A "resolved" link that still classifies as a page is not media:
        // the server does not carry the title as far as anyone can tell.
        val verdict = FinderRules.classifyStream(shaped)
        if (verdict is FinderRules.Verdict.Rejected) {
            DiagTrace.log("CHECK", "resolve -> null entry=" + (entry.name ?: "-") + " reason=classify-rejected " + verdict + " url=" + DiagTrace.urlPreview(video.source))
            return null
        }
        DiagTrace.log("CHECK", "resolve OK entry=" + (entry.name ?: "-") + " -> " + DiagTrace.urlPreview(video.source) + " verdict=" + verdict)
        return shaped
    }

    private fun originOf(url: String): String {
        val u = url.toHttpUrlOrNull() ?: return url
        return "${u.scheme}://${u.host}/"
    }

    companion object {
        /** Whole check budget: a click should answer in seconds, not minutes. */
        const val OVERALL_TIMEOUT_MS = 30_000L
        /** Resolved server streams join the primary tier like imports do. */
        const val CHECKED_GROUP = "website:direct:checked"
    }
}
