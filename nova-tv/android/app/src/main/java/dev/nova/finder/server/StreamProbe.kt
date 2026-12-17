package dev.nova.finder.server

import java.net.URL

class StreamProbe {

    sealed interface Verdict {
        data class Hls(
            val variants: Int,
            val segments: Int,
            val live: Boolean,
            val keyed: Boolean,
            val best: String?,
            val bandwidth: Int,
        ) : Verdict

        data class Dash(val profiles: Int) : Verdict
        object Html : Verdict
        object Dead : Verdict
    }

    /** Segment magic bytes. Returns false for an HTML error page dressed as a segment. */
    private fun plausibleSegment(bytes: String): Boolean {
        if (bytes.startsWith("#EXTM3U")) return true
        if (bytes.length >= 8 && bytes.substring(4, 8) == "ftyp") return true
        return bytes.isNotEmpty() && (bytes[0] == 0x47.toByte() || bytes.contains("\u0047\u0040"))
    }

    private fun resolve(base: String, ref: String): String? = runCatching {
        val b = URL(base)
        when {
            ref.startsWith("//") -> "${b.protocol}:$ref"
            ref.startsWith("http://") || ref.startsWith("https://") -> ref
            ref.startsWith("/") -> "${b.protocol}://${b.authority}$ref"
            else -> URL(b, ref).toString()
        }
    }.getOrNull()

    private fun firstSegment(playlist: String, base: String): String? {
        val lines = playlist.lines()
        val at = lines.indexOfFirst { it.trimStart().startsWith("#EXTINF") }
        if (at >= 0) {
            for (i in at + 1 until lines.size) {
                val l = lines[i].trim()
                if (l.isNotEmpty() && !l.startsWith("#")) return resolve(base, l)
            }
        }
        return null
    }

    private fun bestVariant(playlist: String, base: String): Pair<String?, Int> {
        var best: String? = null
        var bandwidth = 0
        val lines = playlist.lines()
        for (i in lines.indices) {
            val l = lines[i].trim()
            if (!l.startsWith("#EXT-X-STREAM-INF")) continue
            val bw = Regex("""BANDWIDTH=(\d+)""").find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            for (j in i + 1 until lines.size) {
                val u = lines[j].trim()
                if (u.isEmpty() || u.startsWith("#")) continue
                if (bw > bandwidth) { bandwidth = bw; best = resolve(base, u) }
                break
            }
        }
        return best to bandwidth
    }

    fun run(c: RawCandidate): Verdict {
        val head = Http.head(c.url, c.replay, 4_096)
        if (head.isBlank()) return Verdict.Dead
        val t = head.trimStart()

        if (t.startsWith("#EXTM3U")) {
            val live = !head.contains("#EXT-X-ENDLIST")
            val keyed = head.contains("#EXT-X-KEY")

            if (head.contains("#EXT-X-STREAM-INF")) {
                val (best, bandwidth) = bestVariant(head, c.url)
                if (best == null) return Verdict.Dead
                val slave = Http.head(best, c.replay, 4_096)
                if (!slave.trimStart().startsWith("#EXTM3U")) return Verdict.Dead
                val segments = slave.split("#EXTINF").size - 1
                val seg = firstSegment(slave, best) ?: return Verdict.Dead
                if (!plausibleSegment(Http.head(seg, c.replay, 1_024))) return Verdict.Dead
                return Verdict.Hls(head.split("#EXT-X-STREAM-INF").size - 1, segments, live, keyed, best, bandwidth)
            }

            val segments = head.split("#EXTINF").size - 1
            val seg = firstSegment(head, c.url) ?: return Verdict.Dead
            if (!plausibleSegment(Http.head(seg, c.replay, 1_024))) return Verdict.Dead
            return Verdict.Hls(1, segments, live, keyed, c.url, 0)
        }

        if (t.contains("<MPD", true)) return Verdict.Dash(head.split("<Representation").size - 1)
        if (t.startsWith("<")) return Verdict.Html
        return Verdict.Dead
    }

    fun ttfb(c: RawCandidate): Long {
        val t0 = System.currentTimeMillis()
        Http.head(c.url, c.replay, 256)
        return System.currentTimeMillis() - t0
    }
}
