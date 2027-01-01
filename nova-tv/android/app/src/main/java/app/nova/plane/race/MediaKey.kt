package app.nova.plane.race

import java.net.URI

/**
 * Canonical 64-bit media URL key (§10.2 of nova-source-plane.md).
 *
 * Collapses multiple fronts/slots/tokens pointing at the same upstream CDN
 * asset into a single play target using FNV-1a 64-bit over `host + normalizedPath`.
 */
object MediaKey {
    private const val FNV_OFFSET = -0x340d631b7bdddcdbL
    private const val FNV_PRIME = 0x100000001b3L

    fun canonical(url: String): String {
        val trimmed = url.trim()
        return runCatching {
            val uri = URI(trimmed)
            val host = uri.host?.lowercase()?.removePrefix("www.").orEmpty()
            val segs = uri.rawPath.orEmpty().lowercase().split('/').filter { it.isNotEmpty() }.map { seg ->
                val isFile = seg.endsWith(".m3u8") || seg.endsWith(".mpd") ||
                    seg.endsWith(".mp4") || seg.endsWith(".mkv") || seg.endsWith(".webm")
                if (seg.length >= 24 && !isFile) seg.take(20) else seg
            }
            "$host/${segs.joinToString("/")}"
        }.getOrElse { trimmed.substringBefore('?').lowercase() }
    }

    fun hash64(url: String): Long {
        val s = canonical(url)
        var h = FNV_OFFSET
        for (i in s.indices) {
            h = h xor s[i].code.toLong()
            h *= FNV_PRIME
        }
        return h
    }
}
