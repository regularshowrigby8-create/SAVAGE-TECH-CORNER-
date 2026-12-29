package dev.nova.finder.addon

class AddonProbe {

    sealed interface Verdict {
        data class Ok(val kind: RawCandidate.Kind) : Verdict
        object Html : Verdict
        object Dead : Verdict
    }

    fun run(c: RawCandidate): Verdict {
        // A range GET is more reliable than HEAD on CDNs, but some servers
        // answer 405/416 to Range. Retry those two statuses without it.
        var response = Http.get(
            c.url,
            c.replay + mapOf("Range" to "bytes=0-1023"),
            maxBody = 1_088
        )
        if (response.code == 405 || response.code == 416) {
            response = Http.get(c.url, c.replay, maxBody = 1_088)
        }
        if (response.code !in 200..299) return Verdict.Dead
        val body = response.body
        if (body.isBlank()) return Verdict.Dead
        val t = body.trimStart()
        val contentType = response.headers.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value?.firstOrNull().orEmpty().lowercase()
        return when {
            t.startsWith("#EXTM3U") || contentType.contains("mpegurl") ->
                Verdict.Ok(RawCandidate.Kind.HLS)
            t.contains("<MPD", ignoreCase = true) || contentType.contains("mpd") ->
                Verdict.Ok(RawCandidate.Kind.DASH)
            t.startsWith("<") -> Verdict.Html
            body.length > 8 && body.substring(4, 8) == "ftyp" ||
                contentType.startsWith("video/mp4") -> Verdict.Ok(RawCandidate.Kind.MP4)
            // 0x47 is the MPEG-TS sync byte (ASCII 'G').
            body[0] == 'G' -> Verdict.Ok(RawCandidate.Kind.HLS)
            else -> Verdict.Dead
        }
    }
}
