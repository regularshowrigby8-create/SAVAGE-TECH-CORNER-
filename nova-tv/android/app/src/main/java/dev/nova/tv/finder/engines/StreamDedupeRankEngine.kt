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
            // CDN aliases used by the Vidzee/VidRock extractors are the same
            // upstream when the media path matches.
            val host = when (rawHost) {
                "cdn.ngcloud.app", "cdn2.ngcloud.app" -> "cdn.ngcloud.app"
                "img1.hscow.com" -> "img.hscow.com"
                else -> rawHost
            }
            val path = u.rawPath.orEmpty().lowercase().trimEnd('/')
            // Collapse rotating per-session token segments (including signed
            // `<token>.<sig>` segments on shared CDNs like ngcloud.app), while
            // preserving actual media filenames (`.m3u8`, `.mpd`, `.mp4`, etc.).
            val normalizedSegments = path.split('/').filter { it.isNotEmpty() }.map { seg ->
                val isMediaFile = seg.endsWith(".m3u8") || seg.endsWith(".mpd") ||
                    seg.endsWith(".mp4") || seg.endsWith(".mkv") || seg.endsWith(".webm")
                val normalized = if (seg.length >= 24 && !isMediaFile) seg.take(20) else seg
                // index_287.m3u8 and index.m3u8 are session variants of the
                // same playlist when the rest of the path is identical.
                if (normalized.matches(Regex("index_\\d+\\.m3u8"))) "index.m3u8" else normalized
            }
            "$host/${normalizedSegments.joinToString("/")}"
        }.getOrElse { trimmed.substringBefore('?').lowercase() }
    }

    /**
     * Dedupe the rows emitted to the detail sheet and player. The resolver's
     * live map only sees one race; cached, Plane-B, and addon results can still
     * arrive later with a different signed URL. Keep distinct known resolutions,
     * but treat an unknown-quality mirror as compatible with the same family.
     */
    fun dedupeForDisplay(streams: List<Stream>): List<Stream> {
        val out = ArrayList<Stream>()
        for (candidate in streams) {
            val candidateUrl = candidate.url?.trim().orEmpty()
            if (candidateUrl.isBlank()) {
                out += candidate
                continue
            }
            val candidateKey = canonicalKey(candidateUrl)
            val urlDuplicate = out.indexOfFirst { existing ->
                val existingQuality = existing.quality
                canonicalKey(existing.url.orEmpty()) == candidateKey &&
                    (candidate.quality.isBlank() || existingQuality.isBlank() || candidate.quality == existingQuality)
            }
            if (urlDuplicate >= 0) {
                if (candidate.quality.isNotBlank() && out[urlDuplicate].quality.isBlank()) {
                    out[urlDuplicate] = candidate
                }
                continue
            }

            val family = displayFamily(candidate)
            if (family != null) {
                val familyDuplicate = out.indexOfFirst { existing ->
                    displayFamily(existing) == family &&
                        (candidate.quality.isBlank() || existing.quality.isBlank() || candidate.quality == existing.quality)
                }
                if (familyDuplicate >= 0) {
                    if (candidate.quality.isNotBlank() && out[familyDuplicate].quality.isBlank()) {
                        out[familyDuplicate] = candidate
                    }
                    continue
                }
            }
            out += candidate
        }
        return out
    }

    private fun displayFamily(stream: Stream): String? {
        if (!stream.isWebsiteServer) return null
        val label = stream.sourceName.ifBlank { stream.name.orEmpty() }.lowercase()
        return if ("vidzee" in label) "vidzee" else null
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
            val key = canonicalKey(url, c.providerId)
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
