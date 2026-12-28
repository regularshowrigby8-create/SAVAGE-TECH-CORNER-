package dev.nova.tv.player.exoplayer

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.upstream.ParsingLoadable
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URI
import java.nio.charset.StandardCharsets

/**
 * In-memory HLS ad-slice stripper (adapted from 353154/ResBox
 * `AdBlockHlsPlaylistParserFactory`): removes short `#EXT-X-DISCONTINUITY`
 * splice blocks matching blacklisted ad tokens/domains or diverging hosts
 * before Media3's `HlsPlaylistParser` sees the playlist.
 */
@UnstableApi
class AdBlockHlsPlaylistParserFactory(
    private val enabledProvider: () -> Boolean = { true },
    private val blacklistRulesProvider: () -> List<String> = { DEFAULT_AD_TOKENS },
    private val onAdSegmentsFiltered: (filteredCount: Int) -> Unit = {}
) : HlsPlaylistParserFactory {

    override fun createPlaylistParser(): ParsingLoadable.Parser<HlsPlaylist> =
        SanitizingHlsPlaylistParser(HlsPlaylistParser(), enabledProvider, blacklistRulesProvider, onAdSegmentsFiltered)

    override fun createPlaylistParser(
        multivariantPlaylist: HlsMultivariantPlaylist,
        previousMediaPlaylist: HlsMediaPlaylist?
    ): ParsingLoadable.Parser<HlsPlaylist> =
        SanitizingHlsPlaylistParser(
            HlsPlaylistParser(multivariantPlaylist, previousMediaPlaylist),
            enabledProvider,
            blacklistRulesProvider,
            onAdSegmentsFiltered
        )

    companion object {
        val DEFAULT_AD_TOKENS = listOf(
            "/ads/", "/preroll", "/midroll", "/vast", "/vpaid", "/popunder",
            "doubleclick.net", "googlesyndication.com", "exoclick.com", "adsterra.com",
            "vcmdiawe.com", "tsyndicate.com", "magsrv.com", "pemsrv.com"
        )

        /**
         * Pure JVM-testable sanitizer. Returns `(cleanedPlaylist, removedSegmentCount)`.
         * Never removes blocks from master playlists or streams lacking `#EXTINF:`.
         */
        fun filterHlsAdBlocks(
            rawM3u8: String,
            blacklist: List<String> = DEFAULT_AD_TOKENS
        ): Pair<String, Int> {
            if (!rawM3u8.contains("#EXTINF:", ignoreCase = true)) {
                return rawM3u8 to 0
            }
            val lines = rawM3u8.lines()
            val header = ArrayList<String>()
            val blocks = ArrayList<List<String>>()
            var current = ArrayList<String>()
            var inBody = false
            var sawEndlist = false

            for (line in lines) {
                val trim = line.trim()
                if (trim.equals("#EXT-X-ENDLIST", ignoreCase = true)) {
                    sawEndlist = true
                    continue
                }
                if (!inBody && (trim.startsWith("#EXTINF:", ignoreCase = true) || trim.equals("#EXT-X-DISCONTINUITY", ignoreCase = true))) {
                    inBody = true
                }
                if (!inBody) {
                    header.add(line)
                    continue
                }
                if (trim.equals("#EXT-X-DISCONTINUITY", ignoreCase = true)) {
                    if (current.isNotEmpty()) {
                        blocks.add(current)
                        current = ArrayList()
                    }
                    continue
                }
                current.add(line)
            }
            if (current.isNotEmpty()) blocks.add(current)
            if (blocks.isEmpty()) return rawM3u8 to 0

            val lowBlacklist = blacklist.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            // Determine dominant segment host across the playlist.
            val hostCounts = HashMap<String, Int>()
            for (b in blocks) {
                for (l in b) {
                    val t = l.trim()
                    if (t.startsWith("http://") || t.startsWith("https://")) {
                        val h = runCatching { URI(t).host?.lowercase().orEmpty() }.getOrDefault("")
                        if (h.isNotEmpty()) hostCounts[h] = (hostCounts[h] ?: 0) + 1
                    }
                }
            }
            val dominantHost = hostCounts.maxByOrNull { it.value }?.key.orEmpty()

            val kept = ArrayList<List<String>>(blocks.size)
            var removedSegments = 0
            for (b in blocks) {
                val segCount = b.count { it.trim().startsWith("#EXTINF:", ignoreCase = true) }
                val durSum = b.sumOf { l ->
                    val t = l.trim()
                    if (t.startsWith("#EXTINF:", ignoreCase = true)) {
                        t.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                    } else 0.0
                }
                val hasBlacklisted = b.any { l ->
                    val low = l.trim().lowercase()
                    !low.startsWith("#") && lowBlacklist.any { it in low }
                }
                val divergesHost = blocks.size >= 3 && dominantHost.isNotEmpty() &&
                    durSum in 1.0..30.0 && segCount in 1..10 &&
                    b.any { l ->
                        val t = l.trim()
                        if (t.startsWith("http://") || t.startsWith("https://")) {
                            val h = runCatching { URI(t).host?.lowercase().orEmpty() }.getOrDefault("")
                            h.isNotEmpty() && h != dominantHost
                        } else false
                    }
                if (hasBlacklisted || divergesHost) {
                    removedSegments += segCount.coerceAtLeast(1)
                } else {
                    kept.add(b)
                }
            }

            if (removedSegments == 0 || kept.isEmpty()) return rawM3u8 to 0
            val out = StringBuilder(rawM3u8.length)
            header.forEach { out.appendLine(it) }
            kept.forEachIndexed { idx, b ->
                if (idx > 0) out.appendLine("#EXT-X-DISCONTINUITY")
                b.forEach { out.appendLine(it) }
            }
            if (sawEndlist) out.appendLine("#EXT-X-ENDLIST")
            return out.toString().trimEnd() to removedSegments
        }
    }
}

@UnstableApi
private class SanitizingHlsPlaylistParser(
    private val delegate: ParsingLoadable.Parser<HlsPlaylist>,
    private val enabledProvider: () -> Boolean,
    private val blacklistRulesProvider: () -> List<String>,
    private val onAdSegmentsFiltered: (Int) -> Unit
) : ParsingLoadable.Parser<HlsPlaylist> {

    override fun parse(uri: Uri, inputStream: InputStream): HlsPlaylist {
        val raw = inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
        if (!enabledProvider()) {
            return delegate.parse(uri, ByteArrayInputStream(raw.toByteArray(StandardCharsets.UTF_8)))
        }
        val (cleaned, removed) = AdBlockHlsPlaylistParserFactory.filterHlsAdBlocks(raw, blacklistRulesProvider())
        if (removed > 0) onAdSegmentsFiltered(removed)
        return delegate.parse(uri, ByteArrayInputStream(cleaned.toByteArray(StandardCharsets.UTF_8)))
    }
}
