package dev.nova.tv.finder.website

/**
 * Expands Dean Edwards' p.a.c.k.e.r scripts:
 * `eval(function(p,a,c,k,e,d){...}('payload',radix,count,'dict'.split('|'),0,{}))`.
 *
 * FileMoon / StreamWish / VidHide player pages ship their jwplayer setup packed
 * this way, so the media URL only exists as dictionary tokens until the packer
 * is reversed. The unpacking algorithm is the well-known public one (the same
 * approach as OpenStream's PackerUnpacker and MoonGetter's JsUnpacker, both MIT).
 *
 * Pure string work — no network — so it is unit-testable on the JVM.
 */
object PackerUnpacker {

    /** One packed block. The payload group is non-greedy so several blocks unpack independently. */
    private val PACKED = Regex(
        """\}\('(.*?)',\s*(\d+),\s*(\d+),\s*'(.*?)'\.split\('\|'\)""",
        RegexOption.DOT_MATCHES_ALL
    )

    private val PACKED_HEAD = Regex("""eval\(function\(p,a,c,k,e,[dr]\)""")

    private val WORD = Regex("""\b\w+\b""")

    /** True when [js] carries at least one p.a.c.k.e.r block. */
    fun hasPacked(js: String): Boolean = PACKED_HEAD.containsMatchIn(js) && PACKED.containsMatchIn(js)

    /**
     * All unpacked script text in [js], concatenated. Returns [js] unchanged
     * when nothing packed is found, so callers can compare to detect "no-op".
     */
    fun unpack(js: String): String {
        if (!hasPacked(js)) return js
        val out = StringBuilder(js.length)
        var rest = js
        var guard = 0
        while (guard++ < 8) {
            val match = PACKED.find(rest) ?: break
            val (payload, radixRaw, countRaw, wordsRaw) = match.destructured
            out.append(unpackBlock(payload, radixRaw.toIntOrNull() ?: 62, countRaw.toIntOrNull() ?: 0, wordsRaw))
            out.append('\n')
            rest = rest.substring(match.range.last + 1)
        }
        return if (out.isEmpty()) js else out.toString()
    }

    private fun unpackBlock(payload: String, radix: Int, count: Int, wordsRaw: String): String {
        if (radix !in 2..62 || count <= 0) return payload
        val words = wordsRaw.split('|')
        val dictionary = HashMap<String, String>(count)
        for (i in 0 until count) {
            val key = encode(i, radix)
            dictionary[key] = words.getOrNull(i)?.takeIf { it.isNotEmpty() } ?: key
        }
        return WORD.replace(payload.replace("\\'", "'")) { dictionary[it.value] ?: it.value }
    }

    /** Token for dictionary index [n] in base [radix]: 0-9, then a-z, then A-Z. */
    private fun encode(n: Int, radix: Int): String {
        val prefix = if (n < radix) "" else encode(n / radix, radix)
        val digit = n % radix
        val char = if (digit > 35) (digit + 29).toChar().toString() else digit.toString(36)
        return prefix + char
    }
}
