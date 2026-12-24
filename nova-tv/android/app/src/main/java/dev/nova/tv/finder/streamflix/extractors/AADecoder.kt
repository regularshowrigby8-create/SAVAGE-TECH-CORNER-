package dev.nova.tv.finder.streamflix.extractors

import org.mozilla.javascript.Context
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.util.regex.Pattern

/**
 * Port of Streamflix's `utils/AADecoder.java` (§58): the classic
 * aaencode (Japanese emoticon) decoder, plus a Rhino-eval fallback
 * that executes the blob and reads back `window.svg`. Java -> Kotlin
 * 1:1; the per-character Rhino eval in [decode] is upstream's design.
 */
object AADecoder {

    fun decode(textIn: String, alt: Boolean): String {
        // Remove whitespace and comments
        var text = textIn.replace(Regex("\\s+|/\\*.*?\\*/"), "")

        val data: String
        val chars: Array<String>
        val char1: String
        val char2: String

        if (alt) {
            data = text.split("\\+(ﾟɆﾟ)\\[ﾟoﾟ]".toRegex())[1]
            chars = data.split("\\+(ﾟɆﾟ)\\[ﾟεﾟ]\\+".toRegex()).toTypedArray()
            char1 = "ღ"
            char2 = "(ﾟɆﾟ)[ﾟΘﾟ]"
        } else {
            data = text.split("\\+(ﾟДﾟ)\\[ﾟoﾟ]".toRegex())[1]
            chars = data.split("\\+(ﾟДﾟ)\\[ﾟεﾟ]\\+".toRegex()).toTypedArray()
            char1 = "c"
            char2 = "(ﾟДﾟ)['0']"
        }

        val txt = StringBuilder()
        for (i in 1 until chars.size) {
            var charSeq = chars[i].replace("(oﾟｰﾟo)", "u").replace(char1, "0").replace(char2, "c").replace("ﾟΘﾟ", "1").replace("!+[]", "1").replace("-~", "1+").replace("o", "3").replace("_", "3").replace("ﾟｰﾟ", "4").replace("(+", "(")

            charSeq = charSeq.replace(Regex("\\((\\d)\\)"), "$1")

            val subchar = StringBuilder()
            val c = StringBuilder()
            for (v in charSeq.toCharArray()) {
                c.append(v)
                try {
                    val x = eval(c.toString())
                    subchar.append(x)
                    c.setLength(0)
                } catch (e: Exception) {
                    // Ignore and continue
                }
            }
            if (subchar.isNotEmpty()) {
                txt.append(subchar).append("|")
            }
        }

        if (txt.isNotEmpty()) {
            txt.setLength(txt.length - 1) // Remove the last '|'
        }

        val txtArray = txt.toString().replace("+", "").split("\\|".toRegex()).toTypedArray()
        val txtResult = StringBuilder()
        for (n in txtArray) {
            txtResult.append(n.toInt(8).toChar())
        }

        return toStringCases(txtResult.toString())
    }

    fun decodeWithRhino(aaEncoded: String): String {
        val cx = Context.enter()
        try {
            cx.optimizationLevel = -1
            val scope = cx.initStandardObjects()
            val window = cx.newObject(scope)
            ScriptableObject.putProperty(scope, "window", window)
            cx.evaluateString(scope, aaEncoded, "AAEncoded", 1, null)
            val result = cx.evaluateString(scope, "JSON.stringify(window.svg)", "extract", 1, null)
            if (result == null || result == Undefined.instance) {
                return "[AADecoder] Error: window.svg not found"
            }
            return "window.svg=" + result + ";"

        } catch (e: Exception) {
            return "[AADecoder] decode error: " + e.message
        } finally {
            Context.exit()
        }
    }

    fun eval(expression: String): Int {
        val rhino = Context.enter()
        try {
            rhino.optimizationLevel = -1
            val scope = rhino.initStandardObjects()
            val result = rhino.evaluateString(scope, expression, "JavaScript", 1, null)
            return (result as Double).toInt()
        } finally {
            Context.exit()
        }
    }


    private fun toStringCases(txtResultIn: String): String {
        var txtResult = txtResultIn
        var sumBase = ""
        var m3 = false
        var pattern: Pattern
        var matcher: java.util.regex.Matcher

        if (txtResult.contains(".toString(")) {
            if (txtResult.contains("+(")) {
                m3 = true
                pattern = Pattern.compile(".toString...([0-9]+).", Pattern.DOTALL)
                matcher = pattern.matcher(txtResult)
                if (matcher.find()) {
                    sumBase = "+" + matcher.group(1)
                }
            }
            pattern = Pattern.compile("..([0-9]),([0-9]+).", Pattern.DOTALL)
            matcher = pattern.matcher(txtResult)
            while (matcher.find()) {
                val numero = matcher.group(2)!!.toInt()
                val base = (matcher.group(1) + sumBase).toInt()
                val code = toString(numero, base)
                if (m3) {
                    txtResult = txtResult.replace("(" + base + "," + numero + ")", code).replace("\"", "").replace("+", "");
                } else {
                    txtResult = txtResult.replace(numero.toString() + ".toString(" + base + ")", code).replace("'", "").replace("+", "");
                }
            }
        }
        return txtResult
    }

    private fun toString(number: Int, base: Int): String {
        val chars = "0123456789abcdefghijklmnopqrstuvwxyz"
        if (number < base) {
            return chars[number].toString()
        } else {
            return toString(number / base, base) + chars[number % base]
        }
    }
}
