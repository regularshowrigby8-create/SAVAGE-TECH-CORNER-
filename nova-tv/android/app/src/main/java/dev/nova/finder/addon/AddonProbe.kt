package dev.nova.finder.addon

class AddonProbe {

    sealed interface Verdict {
        data class Ok(val kind: RawCandidate.Kind) : Verdict
        object Html : Verdict
        object Dead : Verdict
    }

    fun run(c: RawCandidate): Verdict {
        val body = Http.head(c.url, c.replay, 1_024)
        if (body.isBlank()) return Verdict.Dead
        val t = body.trimStart()
        return when {
            t.startsWith("#EXTM3U") -> Verdict.Ok(RawCandidate.Kind.HLS)
            t.startsWith("<") -> Verdict.Html
            body.length > 8 && body.substring(4, 8) == "ftyp" -> Verdict.Ok(RawCandidate.Kind.MP4)
            body[0] == 0x47.toByte() -> Verdict.Ok(RawCandidate.Kind.HLS)
            else -> Verdict.Dead
        }
    }
}
