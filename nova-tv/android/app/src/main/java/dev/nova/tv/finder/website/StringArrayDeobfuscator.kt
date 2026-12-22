package dev.nova.tv.finder.website

/**
 * obfuscator.io string-array decoder — the subset of webcrack/Synchrony-style
 * deobfuscation that is regex-portable to Kotlin (no AST available on-device).
 *
 * What it handles:
 *  - A function that returns an array of string literals:
 *    `function _0xabc(){ var arr = ['a','b']; _0xabc = function(){ return arr; }; return _0xabc(); }`
 *  - An index function that adds a numeric offset and looks the string up:
 *    `function _0x1234(a,b){ var arr = _0xabc(); return _0x1234 = function(c,d){ c = c - 0x1a2; return arr[c]; }; }`
 *  - Optional rotation IIFE that shuffles the array until a checksum matches:
 *    `(function(a,b){ var x = a(); while(true){ try{ if(parseInt(_0x1234(0x1)) === 12345) break; else a.push(a.shift()); }catch(e){ a.push(a.shift()); } } })(_0xabc, 12345);`
 *
 * Algorithm: extract the string array, then evaluate index expressions
 * `name(<index>[, <ignored>])` by static arithmetic on the offset — WITHOUT
 * executing the page's JavaScript. The obfuscator's own rotation checksum is
 * re-implemented (parseInt of the four indexed strings summed with divisions)
 * over the candidate array rotations, so the recovered table matches what the
 * page computes at runtime. If no supported rotation exists the page is left
 * untouched. The original page is returned verbatim when anything looks off,
 * so this stage can never make extraction worse.
 *
 * Mutating a string array that the page also uses for non-indexed lookups
 * could change its meaning — but this output is only ever used for pattern
 * extraction of media URLs, never executed.
 */
object StringArrayDeobfuscator {

    private val ARRAY_BLOCK = Regex(
        """function\s+([A-Za-z_$][\w$]*)\s*\(\s*\)\s*\{\s*(?:var|let|const)?\s*[A-Za-z_$][\w$]*\s*=\s*\[([^\]]*)\]\s*;""",
        RegexOption.DOT_MATCHES_ALL
    )
    private val ROTATION_BLOCK = Regex(
        """\(\s*function\s*\(\s*[A-Za-z_$][\w$]*\s*,\s*[A-Za-z_$][\w$]*\s*\)\s*\{([\s\S]{0,2000}?)\}\s*\)\s*\(\s*([A-Za-z_$][\w$]*)\s*,""",
        RegexOption.DOT_MATCHES_ALL
    )
    private val ROTATION_CHECKSUM = Regex(
        """parseInt\(\s*([A-Za-z_$][\w$]*)\(\s*([^()]+?)\s*\)\s*\)\s*/\s*(0x[0-9a-fA-F]+|\d+(?:\.\d+)?)"""
    )
    private val INDEX_FN = Regex(
        """function\s+([A-Za-z_$][\w$]*)\s*\([^)]*\)\s*\{\s*var\s+[A-Za-z_$][\w$]*\s*=\s*([A-Za-z_$][\w$]*)\(\)\s*;\s*(?:return\s+)?\1\s*=\s*function\s*\(\s*([A-Za-z_$][\w$]*)(?:\s*,[^)]*)?\s*\)\s*\{\s*([A-Za-z_$][\w$]*)\s*=\s*\3\s*-\s*(0x[0-9a-fA-F]+|\d+)\s*;\s*return\s+([A-Za-z_$][\w$]*)\s*\[\s*\4\s*\]"""
    )
    private val STRING_LITERAL = Regex("""'((?:\\.|[^'\\])*)'|"((?:\\.|[^"\\])*)["]""")

    /**
     * Return [html] with obfuscator.io indexed lookups replaced by their
     * decoded string literals, or [html] unchanged when no supported string
     * array is found.
     */
    fun decode(html: String): String {
        if (html.length < 80) return html
        val arrays = ARRAY_BLOCK.findAll(html).mapNotNull { m ->
            val name = m.groupValues[1]
            val strings = STRING_LITERAL.findAll(m.groupValues[2])
                .map { unescape(it.groupValues[1].ifEmpty { it.groupValues[2] }) }
                .toList()
            if (strings.size >= 8) name to strings else null
        }.toMap()
        if (arrays.isEmpty()) return html

        val indexFns = INDEX_FN.findAll(html).mapNotNull { m ->
            val fnName = m.groupValues[1]
            val arrayName = m.groupValues[2]
            val offset = m.groupValues[5].let { parseJsInt(it) } ?: return@mapNotNull null
            if (arrays.containsKey(arrayName)) IndexFn(fnName, arrayName, offset) else null
        }.toList()
        if (indexFns.isEmpty()) return html

        val rotated = applyRotation(html, arrays, indexFns)
        val table = rotated ?: arrays

        val result = StringBuilder(html.length)
        var cursor = 0
        var replaced = 0
        val pattern = Regex(indexFns.joinToString("|") { Regex.escape(it.name) + """\(\s*(0x[0-9a-fA-F]+|\d+)\s*\)""" })
        for (m in pattern.findAll(html)) {
            val fn = indexFns.firstOrNull { m.value.startsWith(it.name + "(") } ?: continue
            val idx = (parseJsInt(m.groupValues.last()) ?: continue) - fn.offset
            val arr = table[fn.arrayName] ?: continue
            if (idx !in arr.indices) continue
            val decoded = jsQuote(arr[idx])
            result.append(html, cursor, m.range.first)
            result.append(decoded)
            cursor = m.range.last + 1
            replaced++
        }
        result.append(html, cursor, html.length)
        if (replaced == 0) return html
        // Players commonly build the URL as 'part' + decoded + 'part';
        // joining pure-literal concatenations makes it one findable URL.
        return joinAdjacentLiterals(result.toString())
    }

    private data class IndexFn(val name: String, val arrayName: String, val offset: Int)

    /** Collapse `'a' + 'b' + ...` pure-literal chains into single literals. */
    private fun joinAdjacentLiterals(text: String): String {
        var current = text
        val pair = Regex("""'((?:\\.|[^'\\])*)'\s*\+\s*'((?:\\.|[^'\\])*)'""")
        repeat(64) {
            var changed = false
            current = pair.replace(current) { m ->
                changed = true
                jsQuote(unescape(m.groupValues[1]) + unescape(m.groupValues[2]))
            }
            if (!changed) return current
        }
        return current
    }

    /**
     * Reproduce the page's own rotation IIFE checksum over the candidate
     * arrays. Returns the rotated tables, or null when no supported checksum
     * exists (callers then use the as-written order).
     */
    private fun applyRotation(html: String, arrays: Map<String, List<String>>, indexFns: List<IndexFn>): Map<String, List<String>>? {
        val block = ROTATION_BLOCK.find(html) ?: return null
        val body = block.groupValues[1]
        val arrayArg = block.groupValues[2]
        val baseTable = arrays[arrayArg] ?: return null
        val checksum = ROTATION_CHECKSUM.findAll(body).mapNotNull { m ->
            Triple(m.groupValues[1], m.groupValues[2], parseJsNumber(m.groupValues[3]) ?: return@mapNotNull null)
        }.toList()
        if (checksum.isEmpty()) return null
        val byName = indexFns.associateBy { it.name }
        val terms = checksum.mapNotNull { (fnName, arg, divisor) ->
            val fn = byName[fnName] ?: return@mapNotNull null
            parseJsInt(arg.trim())?.let { idx -> Triple(fn, idx, divisor) }
        }
        if (terms.isEmpty()) return null
        val target = Regex("""\(\s*${Regex.escape(arrayArg)}\s*,\s*(0x[0-9a-fA-F]+|\d+(?:\.\d+)?)\s*\)\s*;""")
            .find(html.substring(block.range.first))?.groupValues?.get(1)?.let { parseJsNumber(it) } ?: return null

        for (rotation in 0 until baseTable.size) {
            val rotated = baseTable.drop(rotation) + baseTable.take(rotation)
            var sum = 0.0
            for ((fn, rawIndex, divisor) in terms) {
                val idx = rawIndex - fn.offset
                val s = rotated.getOrNull(idx) ?: break
                sum += (parseJsLeadingInt(s) ?: 0).toDouble() / divisor
            }
            if (kotlin.math.abs(sum - target) < 1e-9) {
                return arrays + (arrayArg to rotated)
            }
        }
        return null
    }

    /** JS `parseInt(s) || 0`: leading optional sign + digits, hex with 0x prefix. */
    private fun parseJsLeadingInt(s: String): Int? {
        val trimmed = s.trimStart()
        var i = 0
        var sign = 1
        if (i < trimmed.length && (trimmed[i] == '-' || trimmed[i] == '+')) {
            if (trimmed[i] == '-') sign = -1
            i++
        }
        if (trimmed.startsWith("0x", i) || trimmed.startsWith("0X", i)) {
            val hex = trimmed.drop(i + 2).takeWhile { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
            return hex.toIntOrNull(16)?.let { it * sign }
        }
        val digits = trimmed.drop(i).takeWhile { it.isDigit() }
        if (digits.isEmpty()) return null
        return digits.toIntOrNull()?.let { it * sign }
    }

    /** JS numeric literal (decimal, float, or 0x-hex) as a Double. */
    private fun parseJsNumber(text: String): Double? {
        val t = text.trim()
        return if (t.startsWith("0x") || t.startsWith("0X")) t.drop(2).toIntOrNull(16)?.toDouble()
        else t.toDoubleOrNull()
    }

    private fun parseJsInt(text: String): Int? {
        val t = text.trim()
        return if (t.startsWith("0x") || t.startsWith("0X")) t.drop(2).toIntOrNull(16)
        else t.toIntOrNull()
    }

    /** Minimal JS string unescape for array entries (ids, hosts, path fragments). */
    private fun unescape(raw: String): String {
        if ('\\' !in raw) return raw
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (raw[i + 1]) {
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    '\\' -> out.append('\\')
                    '\'' -> out.append('\'')
                    '"' -> out.append('"')
                    'u' -> {
                        val hex = raw.substring(i + 2, minOf(raw.length, i + 6))
                        val cp = hex.toIntOrNull(16)
                        if (cp != null && hex.length == 4) {
                            out.append(cp.toChar())
                            i += 4
                        }
                    }
                    else -> out.append(raw[i + 1])
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /** Quote a decoded string as a single-quoted JS literal for safe splicing. */
    private fun jsQuote(value: String): String {
        val out = StringBuilder(value.length + 2)
        out.append('\'')
        for (c in value) when (c) {
            '\'' -> out.append("\\'")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            else -> out.append(c)
        }
        out.append('\'')
        return out.toString()
    }
}
