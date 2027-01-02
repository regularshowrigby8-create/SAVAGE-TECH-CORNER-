// Imported from ARVIO (https://github.com/ProdigyV21/ARVIO, commit 31ce7d7),
// Apache License 2.0. Original path:
//   app/src/main/kotlin/com/arflix/tv/ui/screens/player/SourceFailoverPolicy.kt
// Changes for Nova are listed in nova-tv/android/THIRD_PARTY_NOTICES.md.
package dev.nova.tv.player.engine

import dev.nova.tv.data.model.Stream
import java.util.Locale

internal data class PlaybackRequestIdentity(val url: String, val headers: Map<String, String>) {
    // Identities are for in-memory comparison, never diagnostics: headers may contain credentials.
    override fun toString(): String = "PlaybackRequestIdentity(redacted)"
}

private fun isSafePlaybackHeader(name: String, value: String): Boolean =
    name.isNotBlank() && value.isNotBlank() &&
        name.all { ch -> ch.code in 33..126 &&
            ch !in setOf('(', ')', '<', '>', '@', ',', ';', ':', '\\', '"', '/', '[', ']', '?', '=', '{', '}') } &&
        value.all { ch -> ch == '\t' || ch.code in 32..126 }

internal fun Map<String, String>.safePlaybackHeaders(): Map<String, String> =
    filter { (name, value) ->
        val ok = isSafePlaybackHeader(name.trim(), value.trim())
        if (!ok) dev.nova.tv.data.repo.DiagTrace.log("HDR", "dropped header '${name.trim()}' (invalid chars or blank)")
        ok
    }
        .mapKeys { (name, _) -> name.trim() }
        .mapValues { (_, value) -> value.trim() }

internal fun playbackRequestIdentity(
    stream: Stream?,
    playbackUrl: String? = stream?.url
): PlaybackRequestIdentity? {
    val url = playbackUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val headers = stream?.requestHeaders.orEmpty().safePlaybackHeaders()
        .mapKeys { (name, _) -> name.lowercase(Locale.ROOT) }
    return PlaybackRequestIdentity(url, headers)
}

internal fun canTryFailoverSource(
    candidate: Stream,
    playingStream: Stream?,
    playingUrl: String?,
    placeholders: Set<PlaybackRequestIdentity>
): Boolean {
    val request = playbackRequestIdentity(candidate) ?: return false
    return request != playbackRequestIdentity(playingStream, playingUrl) && request !in placeholders
}

internal fun playingRequestIndex(streams: List<Stream>, playing: Stream?, url: String?): Int {
    val request = playbackRequestIdentity(playing, url) ?: return -1
    return streams.indexOfFirst { playbackRequestIdentity(it) == request }
}

/**
 * Nova addition: the next index worth trying after [failedIndex], or -1.
 *
 * Distinct-host-first: prefers untried sources on a different upstream host
 * from any failed attempt already in [tried], so the 40-slot automatic failover
 * budget spans 40 distinct CDNs/servers instead of wasting slots on one dead host.
 * Falls back to same-host alternate tokens/mirrors once distinct hosts are tried.
 */
internal fun nextFailoverIndex(
    streams: List<Stream>,
    failedIndex: Int,
    tried: Set<Int>
): Int {
    if (streams.isEmpty()) return -1
    val failed = streams.getOrNull(failedIndex)
    val failedIdentities = tried.mapNotNull { playbackRequestIdentity(streams.getOrNull(it)) }.toSet()
    val failedHosts = (tried + failedIndex).mapNotNull { idx ->
        streams.getOrNull(idx)?.url?.let(::hostKeyOf)
    }.toSet()
    var sameHostFallback = -1
    for (step in 1 until streams.size) {
        val index = (failedIndex + step).mod(streams.size)
        if (index in tried) continue
        val candidate = streams[index]
        if (!canTryFailoverSource(candidate, failed, failed?.url, failedIdentities)) continue
        val host = candidate.url?.let(::hostKeyOf)
        if (host == null || host !in failedHosts) return index
        if (sameHostFallback < 0) sameHostFallback = index
    }
    return sameHostFallback
}

private fun hostKeyOf(url: String): String? =
    runCatching { java.net.URI(url.trim()).host?.lowercase(Locale.ROOT)?.removePrefix("www.") }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }

/**
 * Nova addition (§49): the automatic failover budget. When a server
 * hard-fails — the title is not on it, its link is dead, it never
 * answers — the player moves to the next untried source on its own,
 * but only for this many automatic options. Past the budget the
 * failure surfaces and remaining sources stay one tap away in the
 * panel, instead of burning a startup timeout on every dead mirror
 * in a hundred-server list. Stalls never use this budget (the stall
 * keep/change prompt stays manual), and a locked source is never
 * abandoned automatically.
 * (§50: budget raised 12 -> 22 so the automatic walk covers the whole native fleet.)
 */
// §55: budget covers the expanded 38-server roster (was 22 for the old
// roster); the walk still stops at the first playable option.
internal const val MAX_AUTO_FAILOVER_OPTIONS = 40

internal fun autoFailoverAllowed(autoFailoversDone: Int): Boolean =
    autoFailoversDone < MAX_AUTO_FAILOVER_OPTIONS
