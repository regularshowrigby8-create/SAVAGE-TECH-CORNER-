package dev.nova.tv.finder.engines

import dev.nova.tv.data.model.Stream
import dev.nova.tv.finder.FinderRules
import java.net.URI

/**
 * Engine 3 — Stream Deduplication & Scoring Engine
 *
 * Inspired by `Viren070/AIOStreams` smart deduplication + stacked scoring
 * and `ysosrs123/NuvioTV-Fork#155` CDN latency pre-ranking.
 *
 * Eliminates duplicate upstream CDNs (for example `VidRock` and `Vidzee DCloud`
 * both returning `cdn2.ngcloud.app/tv/...` in the 2.0.5 device trace) and ranks
 * verified working unique streams fastest-and-best first.
 */
object StreamDedupeRankEngine {

    data class RankedStream(
        val providerId: String,
        val stream: Stream,
        val kind: FinderRules.StreamKind,
        val score: Int,
        val latencyMs: Long,
        val resolutionHint: Int,
        val canonicalKey: String,
        val alternateProviders: List<String> = emptyList()
    )

    data class Candidate(
        val providerId: String,
        val stream: Stream,
        val kind: FinderRules.StreamKind,
        val latencyMs: Long,
        val resolutionHint: Int,
        val healthScore: Int,
        val isDirectApi: Boolean
    )

    /**
     * Canonicalizes a stream URL so two providers pointing to the same CDN
     * host + media path with different signed tokens collapse to one entry.
     *
     * Example:
     *   https://cdn2.ngcloud.app/tv/1AlHx...X3lyS6gA/bigtits.m3u8
     *   https://cdn2.ngcloud.app/tv/1AlHx...3iBM0UE/bigtits.m3u8
     * Both share host `cdn2.ngcloud.app` + prefix `1AlHxjqi5zvaZ6BTJMGx` + file `bigtits.m3u8`.
     */
    fun canonicalKey(url: String, providerId: String = ""): String {
        val trimmed = url.trim()
        if (trimmed.startsWith("data:application/vnd.apple.mpegurl", ignoreCase = true)) {
            return "inline:${providerId.ifBlank { trimmed.hashCode().toString() }}"
        }
        return runCatching {
            val u = URI(trimmed)
            val rawHost = u.host?.lowercase()?.removePrefix("www.").orEmpty()
            val sessionCdn = rawHost in setOf(
                "cdn.ngcloud.app", "cdn2.ngcloud.app", "img.hscow.com", "img1.hscow.com"
            )
            // CDN aliases used by the Vidzee/VidRock extractors are the same
            // upstream when the media path matches.
            val host = when (rawHost) {
                "cdn.ngcloud.app", "cdn2.ngcloud.app" -> "cdn.ngcloud.app"
                "img1.hscow.com" -> "img.hscow.com"
                else -> rawHost
            }
            // Preserve path case: it can identify different media on the
            // same host. Only the authority was normalized above.
            val path = u.rawPath.orEmpty().trimEnd('/')
            // Collapse rotating per-session token segments (including signed
            // `<token>.<sig>` segments on shared CDNs like ngcloud.app), while
            // preserving actual media filenames (`.m3u8`, `.mpd`, `.mp4`, etc.).
            val normalizedSegments = path.split('/').filter { it.isNotEmpty() }.map { seg ->
                val isMediaFile = seg.endsWith(".m3u8", ignoreCase = true) || seg.endsWith(".mpd", ignoreCase = true) ||
                    seg.endsWith(".mp4", ignoreCase = true) || seg.endsWith(".mkv", ignoreCase = true) ||
                    seg.endsWith(".webm", ignoreCase = true)
                val normalized = if (sessionCdn && seg.length >= 24 && !isMediaFile) seg.take(20) else seg
                // index_287.m3u8 and index.m3u8 are session variants of the
                // same playlist on the known HLS CDN when the rest of the path
                // is identical. Do not apply this heuristic to arbitrary hosts.
                if (sessionCdn && normalized.matches(Regex("index_\\d+\\.m3u8", RegexOption.IGNORE_CASE))) {
                    "index.m3u8"
                } else normalized
            }
            "$host/${normalizedSegments.joinToString("/")}"
        }.getOrElse { trimmed.substringBefore('?') }
    }

    /** Quality-aware identity used wherever duplicate rows are suppressed. */
    fun identityKey(
        url: String,
        providerId: String = "",
        stream: Stream? = null,
        resolutionHint: Int = 0
    ): String {
        val base = canonicalKey(url, providerId)
        val fromProbe = when {
            resolutionHint >= 2160 -> "2160p"
            resolutionHint >= 1080 -> "1080p"
            resolutionHint >= 720 -> "720p"
            resolutionHint >= 480 -> "480p"
            resolutionHint >= 360 -> "360p"
            else -> ""
        }
        val quality = fromProbe.ifBlank { stream?.quality.orEmpty().trim().lowercase() }
        // Keep the legacy key for unknown quality, but never let a known
        // rendition and an unknown/different rendition share a dedupe bucket.
        return if (quality.isBlank()) base else "$base|quality=$quality"
    }

    /**
     * Dedupe the rows emitted to the detail sheet and player. The resolver's
     * live map only sees one race; cached, Plane-B, and addon results can still
     * arrive later with a different signed URL. Provider names are not media
     * identity: distinct playlists and renditions must remain visible.
     */
    fun dedupeForDisplay(streams: List<Stream>): List<Stream> {
        val out = ArrayList<Stream>()
        for (candidate in streams) {
            val candidateUrl = candidate.url?.trim().orEmpty()
            if (candidateUrl.isBlank()) {
                out += candidate
                continue
            }
            val candidateKey = identityKey(candidateUrl, stream = candidate)
            val urlDuplicate = out.indexOfFirst { existing ->
                identityKey(existing.url.orEmpty(), stream = existing) == candidateKey
            }
            if (urlDuplicate >= 0) {
                if (candidate.quality.isNotBlank() && out[urlDuplicate].quality.isBlank()) {
                    out[urlDuplicate] = candidate
                }
                continue
            }

            out += candidate
        }
        return out
    }

    fun score(c: Candidate): Int {
        val formatPts = when (c.kind) {
            FinderRules.StreamKind.HLS -> 30
            FinderRules.StreamKind.DASH -> 25
            FinderRules.StreamKind.DIRECT -> 20
        }
        val resPts = when {
            c.resolutionHint >= 2160 -> 25
            c.resolutionHint >= 1080 -> 20
            c.resolutionHint >= 720 -> 12
            c.resolutionHint >= 480 -> 5
            else -> 8
        }
        val latencyPts = when {
            c.latencyMs <= 0L -> 8
            c.latencyMs < 500L -> 22
            c.latencyMs < 1_200L -> 16
            c.latencyMs < 2_500L -> 10
            c.latencyMs < 6_000L -> 5
            else -> 1
        }
        val healthPts = ((c.healthScore.coerceIn(0, 100)) * 0.4).toInt()
        val directPts = if (c.isDirectApi) 15 else 0
        return 100 + formatPts + resPts + latencyPts + healthPts + directPts
    }

    fun dedupeAndRank(candidates: List<Candidate>): List<RankedStream> {
        if (candidates.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<Candidate>>()
        for (c in candidates) {
            val url = c.stream.url ?: continue
            val key = identityKey(url, c.providerId, c.stream, c.resolutionHint)
            grouped.getOrPut(key) { ArrayList() }.add(c)
        }
        return grouped.map { (key, list) ->
            val scored = list.map { it to score(it) }.sortedByDescending { it.second }
            val (winner, winnerScore) = scored.first()
            val alts = scored.drop(1).map { it.first.providerId }.distinct()
            RankedStream(
                providerId = winner.providerId,
                stream = winner.stream,
                kind = winner.kind,
                score = winnerScore,
                latencyMs = winner.latencyMs,
                resolutionHint = winner.resolutionHint,
                canonicalKey = key,
                alternateProviders = alts
            )
        }.sortedByDescending { it.score }
    }
}
