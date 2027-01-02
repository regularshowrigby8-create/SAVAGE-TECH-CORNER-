package dev.nova.finder.addon

import java.net.URI

class AddonProbe {

    sealed interface Verdict {
        data class Ok(val kind: RawCandidate.Kind) : Verdict
        object Html : Verdict
        object Dead : Verdict
    }

    fun run(c: RawCandidate): Verdict {
        // A range GET is more reliable than HEAD on CDNs. [fetch] retries
        // 405/416 without Range for servers that do not support byte ranges.
        val response = fetch(c.url, c.replay)
        if (response.code !in 200..299) return Verdict.Dead
        val body = response.body
        if (body.isBlank()) return Verdict.Dead
        val t = body.trimStart('\uFEFF', ' ', '\t', '\n', '\r').toString()
        val contentType = contentType(response).lowercase()
        return when {
            t.startsWith("#EXTM3U") ->
                // A playlist header alone is not proof of playback. Verify one
                // bounded variant/segment path, never the whole rendition tree.
                if (verifyHls(response, c.replay)) Verdict.Ok(RawCandidate.Kind.HLS) else Verdict.Dead
            t.contains("<MPD", ignoreCase = true) && t.contains("<Period", ignoreCase = true) ->
                Verdict.Ok(RawCandidate.Kind.DASH)
            t.startsWith("<") -> Verdict.Html
            body.length > 8 && body.substring(4, 8) == "ftyp" ||
                contentType.startsWith("video/mp4") -> Verdict.Ok(RawCandidate.Kind.MP4)
            // 0x47 is the MPEG-TS sync byte (ASCII 'G').
            body.isNotEmpty() && body[0] == 'G' -> Verdict.Ok(RawCandidate.Kind.HLS)
            else -> Verdict.Dead
        }
    }

    /** Verify at most one nested variant and one media segment. */
    private fun verifyHls(response: Http.Res, replay: Map<String, String>, depth: Int = 0): Boolean {
        if (response.code !in 200..299 || response.body.isBlank()) return false
        val text = response.body.trimStart('\uFEFF', ' ', '\t', '\n', '\r').toString()
        if (!text.startsWith("#EXTM3U") || text.startsWith("<")) return false
        val variants = variantUrls(text, response.finalUrl)
        if (variants.isNotEmpty()) {
            if (depth >= 2) return false
            // Some masters list a low-quality first variant. Trying two keeps
            // the probe useful while remaining bounded for high-fan-out runs.
            return variants.take(2).any { variant ->
                verifyHls(fetch(variant, replay), replay, depth + 1)
            }
        }
        val segment = firstSegment(text, response.finalUrl) ?: return false
        return verifySegment(fetch(segment, replay))
    }

    private fun verifySegment(response: Http.Res): Boolean {
        if (response.code !in 200..299 || response.body.isBlank()) return false
        val type = contentType(response).lowercase()
        val text = response.body.trimStart('\uFEFF', ' ', '\t', '\n', '\r').toString()
        if (type.contains("text/html") || text.startsWith("<") ||
            text.startsWith("#EXTM3U") || text.contains("<MPD", ignoreCase = true) ||
            (text.startsWith("{") && text.contains("\"error\"", ignoreCase = true))
        ) return false
        return true
    }

    private fun fetch(url: String, replay: Map<String, String>, range: Boolean = true): Http.Res {
        val headers = if (range) replay + mapOf("Range" to "bytes=0-1023") else replay
        var response = Http.get(url, headers, maxBody = 1_088)
        if (range && (response.code == 405 || response.code == 416)) {
            response = Http.get(url, replay, maxBody = 1_088)
        }
        return response
    }

    private fun contentType(response: Http.Res): String = response.headers.entries
        .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
        ?.value?.firstOrNull().orEmpty()

    private fun variantUrls(manifest: String, baseUrl: String): List<String> {
        val lines = manifest.lineSequence().map { it.trim() }.toList()
        val out = LinkedHashSet<String>()
        for (i in lines.indices) {
            if (!lines[i].startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) continue
            var j = i + 1
            while (j < lines.size && (lines[j].isEmpty() || lines[j].startsWith("#"))) j++
            if (j < lines.size) {
                resolve(baseUrl, lines[j])?.let { out += it }
            }
        }
        return out.toList()
    }

    private fun firstSegment(manifest: String, baseUrl: String): String? {
        val lines = manifest.lineSequence().map { it.trim() }.toList()
        for (line in lines) {
            if (line.isEmpty() || line.startsWith("#")) continue
            return resolve(baseUrl, line)
        }
        return null
    }

    private fun resolve(baseUrl: String, reference: String): String? {
        val clean = reference.trim()
        if (clean.isEmpty()) return null
        return runCatching {
            val base = URI(baseUrl)
            if (clean.startsWith("//")) "${base.scheme}:$clean" else base.resolve(clean).toString()
        }.getOrNull()
    }
}
