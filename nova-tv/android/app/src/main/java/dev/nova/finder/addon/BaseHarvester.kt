package dev.nova.finder.addon

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Restored multi-source harvester for the purple-app addon lane:
 *  - `stremio-addons.net/api/v0/addons` (pages + hosted `instances` arrays)
 *  - `api.strem.io/addonscollection.json` & Cinemeta `addon_catalog` lists
 *  - GitHub Search API (`topic:stremio-addon` + `stremio addon`), reading
 *    `homepage`, `description`, AND `README.md` manifest links
 *  - crt.sh CT logs + urlscan.io + cross-lane handoff + existing pool tops
 */
class BaseHarvester(private val ctx: Context, private val pool: AddonPool) {

    private val seen = ConcurrentHashMap.newKeySet<String>()

    fun collect(deadline: Long): List<String> {
        val out = LinkedHashSet<String>()
        val add: (String?) -> Unit = { raw ->
            val cleaned = raw?.trim()
                ?.replaceFirst(Regex("^stremio://", RegexOption.IGNORE_CASE), "https://")
                ?.substringBefore('?')
                ?.removeSuffix("/manifest.json")
                ?.removeSuffix("/")
                ?.plus("/")
            if (cleaned != null && cleaned.startsWith("https://") && seen.add(cleaned.lowercase())) {
                out += cleaned
            }
        }

        crossLane().forEach(add)
        stremioDirectories().forEach(add)
        if (System.currentTimeMillis() < deadline) github().forEach(add)
        if (System.currentTimeMillis() < deadline) ctManifests().forEach(add)
        if (System.currentTimeMillis() < deadline) urlscanManifests().forEach(add)
        pool.top(40).forEach { add(it.base) }
        return out.toList()
    }

    private fun crossLane(): List<String> = runCatching {
        File(ctx.filesDir, "handoff/streams.txt").readLines()
            .mapNotNull { it.substringBefore('\t').substringAfter("://").substringBefore('/') }
            .map { "https://$it/" }
    }.getOrDefault(emptyList())

    /** Old-architecture keyless directories (700+ addons + hosted instances). */
    private fun stremioDirectories(): List<String> = runCatching {
        val urls = LinkedHashSet<String>()
        // 1. stremio-addons.net v0 API (with hosted instances)
        for (page in 1..4) {
            val body = Http.get(
                "https://stremio-addons.net/api/v0/addons?limit=100&nsfw=exclude&sort_by=stars&order=desc&page=$page",
                mapOf("Accept" to "application/json"),
                maxBody = 600_000
            ).body
            if (!body.trimStart().startsWith("{")) continue
            val addons = JSONObject(body).optJSONArray("addons") ?: continue
            for (i in 0 until addons.length()) {
                val a = addons.optJSONObject(i) ?: continue
                collectEntryUrl(a)?.let { urls += it }
                val inst = a.optJSONArray("instances")
                if (inst != null) {
                    for (j in 0 until inst.length()) {
                        inst.optJSONObject(j)?.let { collectEntryUrl(it) }?.let { urls += it }
                    }
                }
            }
        }
        // 2. Official Stremio collection + Cinemeta addon catalogs
        for (endpoint in listOf(
            "https://api.strem.io/addonscollection.json",
            "https://v3-cinemeta.strem.io/addon_catalog/all/community.json",
            "https://v3-cinemeta.strem.io/addon_catalog/all/official.json"
        )) {
            val body = Http.get(endpoint, mapOf("Accept" to "application/json"), maxBody = 600_000).body.trimStart()
            val arr = when {
                body.startsWith("[") -> runCatching { JSONArray(body) }.getOrNull()
                body.startsWith("{") -> runCatching { JSONObject(body).optJSONArray("addons") }.getOrNull()
                else -> null
            } ?: continue
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { collectEntryUrl(it) }?.let { urls += it }
            }
        }
        urls.take(250)
    }.getOrDefault(emptyList())

    private fun collectEntryUrl(o: JSONObject): String? {
        val manifest = o.optJSONObject("manifest")
        if (manifest != null) {
            // Skip non-stream clutter at harvest time so worker budget goes to watchable sources.
            val res = manifest.optJSONArray("resources")
            var hasStream = false
            if (res != null) {
                for (i in 0 until res.length()) {
                    val name = res.optJSONObject(i)?.optString("name") ?: res.optString(i)
                    if (name.equals("stream", ignoreCase = true)) { hasStream = true; break }
                }
            }
            if (!hasStream) return null
        }
        val transport = o.optJSONObject("transport")?.optString("url").orEmpty()
        val raw = listOf(
            o.optString("manifestUrl"),
            o.optString("transportUrl"),
            transport,
            o.optString("url")
        ).firstOrNull { it.isNotBlank() } ?: return null
        val low = raw.lowercase()
        if ("torrent" in low || "debrid" in low || "magnet:" in low || "torbox" in low) return null
        return raw
    }

    /** Hosts of every video type from CT, then a cheap /manifest.json probe. */
    private fun ctManifests(): List<String> = runCatching {
        val out = mutableListOf<String>()
        for (tld in listOf("top", "to", "st", "ws", "xyz", "app")) {
            val body = Http.get("https://crt.sh/?q=%25.$tld&output=json", maxBody = 300_000).body
            if (!body.trimStart().startsWith("[")) continue
            val arr = JSONArray(body)
            (0 until minOf(arr.length(), 300)).forEach { i ->
                val nv = arr.optJSONObject(i)?.optString("name_value").orEmpty()
                nv.split('\n').take(2).forEach { n ->
                    val h = n.trim().removePrefix("*.")
                    if (h.contains("addon") || h.contains("stremio") || h.contains("stream")) out += "https://$h/"
                }
            }
            if (out.size > 120) break
        }
        out.take(120)
    }.getOrDefault(emptyList())

    /** urlscan indexes fetched filenames, so manifest.json itself is searchable. */
    private fun urlscanManifests(): List<String> = runCatching {
        val q = URLEncoder.encode("filename:manifest.json", "UTF-8")
        val body = Http.get("https://urlscan.io/api/v1/search/?q=$q&size=100", maxBody = 300_000).body
        val arr = JSONObject(body).optJSONArray("results") ?: return emptyList()
        (0 until minOf(arr.length(), 100)).mapNotNull { i ->
            arr.optJSONObject(i)?.optJSONObject("page")?.optString("url")
        }.filter { it.contains("manifest.json") }.take(80)
    }.getOrDefault(emptyList())

    /** GitHub harvester matching ServerHarvester.kt: reads homepage, description, AND README.md. */
    private fun github(): List<String> = runCatching {
        val urls = LinkedHashSet<String>()
        val queries = listOf("topic:stremio-addon", "stremio addon")
        var readmeBudget = 24
        for (q in queries) {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val body = Http.get(
                "https://api.github.com/search/repositories?q=$encoded&sort=updated&order=desc&per_page=60",
                mapOf("Accept" to "application/vnd.github+json"),
                maxBody = 400_000
            ).body
            val arr = JSONObject(body).optJSONArray("items") ?: continue
            for (i in 0 until minOf(arr.length(), 60)) {
                val o = arr.optJSONObject(i) ?: continue
                val text = "${o.optString("description")} ${o.optString("homepage")}"
                val inline = extractManifests(text)
                if (inline.isNotEmpty()) {
                    urls.addAll(inline)
                    continue
                }
                val hp = o.optString("homepage")
                if (hp.startsWith("https://") && "github.com" !in hp.lowercase()) {
                    urls += hp
                }
                val full = o.optString("full_name")
                if (readmeBudget > 0 && Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(full)) {
                    readmeBudget--
                    val branch = o.optString("default_branch").ifBlank { "main" }
                        .replace(Regex("[^A-Za-z0-9_.-]"), "")
                    val readme = Http.get(
                        "https://raw.githubusercontent.com/$full/$branch/README.md",
                        maxBody = 200_000
                    ).body
                    urls.addAll(extractManifests(readme))
                }
            }
        }
        urls.take(120)
    }.getOrDefault(emptyList())

    private fun extractManifests(text: String?): List<String> {
        val found = LinkedHashSet<String>()
        val re = Regex("""(?:https?|stremio)://[^\s"'<>()\[\]{}]+""", RegexOption.IGNORE_CASE)
        for (m in re.findAll(text.orEmpty())) {
            val raw = m.value.trimEnd('.', ',', ';', '!', '?')
                .replace("&amp;", "&")
                .replaceFirst(Regex("^stremio://", RegexOption.IGNORE_CASE), "https://")
            if (!Regex("""manifest\.json(?:[?#].*)?$""", RegexOption.IGNORE_CASE).containsMatchIn(raw)) continue
            val low = raw.lowercase()
            if ("localhost" in low || "127.0.0.1" in low || "torrent" in low || "debrid" in low || "torbox" in low) continue
            if (raw.startsWith("https://", ignoreCase = true)) found += raw
            if (found.size >= 8) break
        }
        return found.toList()
    }
}
