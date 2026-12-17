package dev.nova.finder.server

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Data-driven extractors, hot-updatable without an APK. Seeded from assets, replaced by a
 * higher-versioned download, validated before it is trusted, and reverted on a bad file.
 */
class ExtractorRules(context: Context) {

    data class Rule(val hosts: Set<String>, val kind: RawCandidate.Kind, val steps: List<Step>)
    data class Step(val op: String, val pattern: String?, val group: Int, val extra: String?)

    private val seed = File(context.filesDir, "finder-server/rules.json")
    private val incoming = File(context.filesDir, "finder-server/rules.next.json")

    @Volatile private var rules: List<Rule> = emptyList()
    @Volatile private var version: Int = 0

    init {
        val dir = seed.parentFile
        if (dir != null && !dir.exists()) dir.mkdirs()
        if (!seed.exists()) {
            runCatching {
                context.assets.open("extractor_rules.json").use { seed.writeBytes(it.readBytes()) }
            }
        }
        load(seed)
    }

    fun forHost(host: String): Rule? =
        rules.firstOrNull { r -> r.hosts.any { host.endsWith(it) } }

    /** Applies the pipeline to the page, cheapest step first, and returns what fell out. */
    fun apply(rule: Rule, page: String): List<RawCandidate> {
        var pool = listOf(page)
        for (step in rule.steps) {
            pool = pool.flatMap { text ->
                when (step.op) {
                    "unpack" -> listOfNotNull(unpack(text))
                    "atob" -> listOf(replaceAtob(text))
                    "unescape" -> listOf(unescape(text))
                    "regex" -> step.pattern?.let { p ->
                        Regex(p).findAll(text).mapNotNull { m ->
                            m.groupValues.getOrNull(step.group)?.takeIf { it.isNotBlank() }
                        }.toList()
                    }.orEmpty()
                    "concat" -> step.extra?.let { listOf(it + text) }.orEmpty()
                    else -> listOf(text)
                }.take(64)
            }
            if (pool.isEmpty()) return emptyList()
        }
        return pool.mapNotNull { url ->
            val clean = url.trim().trim('"', '\'')
            if (!clean.startsWith("http")) return@mapNotNull null
            val host = clean.substringAfter("://").substringBefore('/')
            RawCandidate(clean, rule.kind, mapOf("Referer" to page, "Origin" to "https://$host"), page, page)
        }.distinctBy { it.url }.take(12)
    }

    private fun replaceAtob(text: String): String =
        Regex("""atob\(\s*["']([A-Za-z0-9+/=]{12,})["']\s*\)""").replace(text) { m ->
            runCatching { String(android.util.Base64.decode(m.groupValues[1], android.util.Base64.DEFAULT)) }
                .getOrDefault("")
        }


    private fun unpack(src: String): String? = runCatching {
        val syms = Regex("""\}\s*\(\s*'([^']*)'\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*'([^']*)'""")
            .find(src) ?: return null
        val payload = syms.groupValues[1]
        val base = syms.groupValues[2].toInt()
        val count = syms.groupValues[3].toInt()
        val words = syms.groupValues[4].split('|')

        fun indexOf(c: Int): String {
            val n = if (c < base) c else c / base
            return if (c < base) c.toString(36) else
                indexOf(n) + (if (c % base > 35) "+" else (c % base).toString(36))
        }

        val map = HashMap<String, String>()
        for (i in 0 until count) map[indexOf(i)] = words.getOrElse(i) { indexOf(i) }

        Regex("""\b[0-9a-z+]{1,4}\b""").replace(payload) { m ->
            map[m.value] ?: m.value
        }.replace("\\'", "'")
    }.getOrNull()

    private fun unescape(text: String): String =
        text.replace("\\/", "/").replace("\\u002F", "/").replace("\\u0026", "&")

    fun load(file: File) {
        val parsed = runCatching { parse(file.readText()) }.getOrNull() ?: return
        if (parsed.first >= version && parsed.second.isNotEmpty()) {
            version = parsed.first
            rules = parsed.second
        }
    }

    /** Validates before adopting, and keeps the previous set if the new one is empty. */
    fun install(raw: String): Boolean {
        val parsed = runCatching { parse(raw) }.getOrNull() ?: return false
        if (parsed.first <= version || parsed.second.isEmpty()) return false
        incoming.writeText(raw)
        val previous = rules
        version = parsed.first
        rules = parsed.second
        if (rules.isEmpty()) { rules = previous; return false }
        runCatching { incoming.copyTo(seed, overwrite = true); incoming.delete() }
        return true
    }

    private fun parse(raw: String): Pair<Int, List<Rule>> {
        val root = JSONObject(raw)
        val ver = root.optInt("version", 0)
        val arr = root.optJSONArray("rules") ?: JSONArray()
        val out = ArrayList<Rule>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val hosts = o.optJSONArray("hosts") ?: continue
            val kind = runCatching { RawCandidate.Kind.valueOf(o.optString("kind", "HLS")) }.getOrDefault(RawCandidate.Kind.HLS)
            val stepsArr = o.optJSONArray("steps") ?: continue
            val steps = (0 until stepsArr.length()).mapNotNull { j ->
                val st = stepsArr.optJSONObject(j) ?: return@mapNotNull null
                val op = st.optString("op")
                if (op !in OPS) return@mapNotNull null
                val pattern = st.optString("pattern").takeIf { it.isNotBlank() }
                if (op == "regex") {
                    runCatching { Regex(pattern ?: return@mapNotNull null) }.getOrNull()
                        ?: return@mapNotNull null
                }
                Step(op, pattern, st.optInt("group", 1), st.optString("value").takeIf { it.isNotBlank() })
            }
            if (steps.isEmpty()) continue
            out += Rule((0 until hosts.length()).mapNotNull { hosts.optString(it).takeIf { h -> h.isNotBlank() } }.toSet(), kind, steps)
        }
        return ver to out
    }

    private companion object {
        val OPS = setOf("unpack", "atob", "unescape", "regex", "concat")
    }
}
