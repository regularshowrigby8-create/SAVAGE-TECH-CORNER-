package dev.nova.finder.addon

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.runBlocking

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

    fun collect(deadline: Long, maxCandidates: Int = 10_000): List<String> {
        val out = LinkedHashSet<String>()
        if (maxCandidates <= 0) return emptyList()
        val add: (String?) -> Unit = { raw ->
            if (out.size < maxCandidates) {
                val cleaned = raw?.trim()
                    ?.replaceFirst(Regex("^stremio://", RegexOption.IGNORE_CASE), "https://")
                    ?.substringBefore('?')
                    ?.removeSuffix("/manifest.json")
                    ?.removeSuffix("/")
                    ?.plus("/")
                if (cleaned != null && cleaned.startsWith("https://")) {
                    // Host names are case-insensitive, but URL paths can be
                    // case-sensitive deployments. Do not merge those sources.
                    val schemeEnd = cleaned.indexOf("://")
                    val pathStart = cleaned.indexOf('/', schemeEnd + 3)
                    val identity = if (pathStart < 0) cleaned.lowercase() else
                        cleaned.substring(0, pathStart).lowercase() + cleaned.substring(pathStart)
                    if (seen.add(identity)) out += cleaned
                }
            }
        }

        // These corpora have independent rate limits and latency. Running them
        // sequentially let 45 directory pages consume the whole budget before
        // GitHub/CT/urlscan were even asked, leaving only a handful of candidates.
        val sources = listOf<() -> List<String>>(
            { crossLane() },
            { stremioDirectories(maxCandidates, deadline) },
            { github(maxCandidates, deadline) },
            { ctManifests(deadline) },
            { urlscanManifests(deadline) }
        )
        val executor = Executors.newFixedThreadPool(sources.size)
        val completion = ExecutorCompletionService<List<String>>(executor)
        sources.forEach { source -> completion.submit(Callable { source() }) }
        val harvested = LinkedHashSet<String>()
        var completed = 0
        while (completed < sources.size) {
            val waitMs = deadline - System.currentTimeMillis()
            if (waitMs <= 0L) break
            val future = completion.poll(waitMs, TimeUnit.MILLISECONDS) ?: break
            completed++
            harvested += runCatching { future.get() }.getOrDefault(emptyList())
        }
        executor.shutdownNow()
        harvested.forEach(add)
        pool.top(200).forEach { add(it.base) }
        return out.toList()
    }

    /**
     * Streaming variant: each harvest source pushes its candidates into [sink]
     * the moment it returns, so validation workers start immediately instead of
     * waiting for the slowest directory/GitHub/CT leg. [skip] removes stale pool
     * duplicates before they consume a candidate slot.
     */
    fun collectInto(
        sink: SendChannel<String>,
        deadline: Long,
        maxCandidates: Int,
        skip: (String) -> Boolean = { false }
    ) = runBlocking {
        if (maxCandidates <= 0) return@runBlocking
        val sources = listOf<() -> List<String>>(
            { crossLane() },
            { stremioDirectories(maxCandidates, deadline) },
            { github(maxCandidates, deadline) },
            { ctManifests(deadline) },
            { urlscanManifests(deadline) }
        )
        val executor = Executors.newFixedThreadPool(sources.size)
        val completion = ExecutorCompletionService<List<String>>(executor)
        sources.forEach { source -> completion.submit(Callable { source() }) }
        var completed = 0
        var sent = 0
        while (completed < sources.size && sent < maxCandidates) {
            val waitMs = deadline - System.currentTimeMillis()
            if (waitMs <= 0L) break
            val future = completion.poll(waitMs, TimeUnit.MILLISECONDS) ?: break
            completed++
            val rows = runCatching { future.get() }.getOrDefault(emptyList())
            for (raw in rows) {
                if (sent >= maxCandidates || System.currentTimeMillis() >= deadline) break
                val cleaned = raw.trim()
                    .replaceFirst(Regex("^stremio://", RegexOption.IGNORE_CASE), "https://")
                    .substringBefore('?')
                    .removeSuffix("/manifest.json")
                    .removeSuffix("/")
                    .plus("/")
                if (!cleaned.startsWith("https://") || !seen.add(cleaned) || skip(cleaned)) continue
                val sentOk = runCatching { sink.send(cleaned) }.isSuccess
                if (!sentOk) break
                sent++
            }
        }
        executor.shutdownNow()
    }

    private fun crossLane(): List<String> = runCatching {
        File(ctx.filesDir, "handoff/streams.txt").readLines()
            .mapNotNull { it.substringBefore('\t').substringAfter("://").substringBefore('/') }
            .map { "https://$it/" }
    }.getOrDefault(emptyList())

    /** Old-architecture keyless directories (multi-sort pagination + BFS addon_catalog graph). */
    private fun stremioDirectories(cap: Int = 10_000, deadline: Long = Long.MAX_VALUE): List<String> = runCatching {
        val urls = LinkedHashSet<String>()
        // 1. stremio-addons.net v0 API (pages 1..15 across stars + updated + created + hosted instances)
        for (sortBy in listOf("stars", "updated", "created")) {
            if (System.currentTimeMillis() >= deadline) break
            for (page in 1..15) {
                if (urls.size >= cap || System.currentTimeMillis() >= deadline) break
                val body = Http.get(
                    "https://stremio-addons.net/api/v0/addons?limit=100&nsfw=exclude&sort_by=$sortBy&order=desc&page=$page",
                    mapOf("Accept" to "application/json"),
                    maxBody = 900_000
                ).body
                if (!body.trimStart().startsWith("{")) continue
                val addons = JSONObject(body).optJSONArray("addons") ?: break
                if (addons.length() == 0) break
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
        }
        // 2. Official Stremio collection + Cinemeta addon_catalog BFS (depth 2)
        val visited = HashSet<String>()
        var frontier = listOf(
            "https://api.strem.io/addonscollection.json",
            "https://v3-cinemeta.strem.io/addon_catalog/all/community.json",
            "https://v3-cinemeta.strem.io/addon_catalog/all/official.json"
        )
        var depth = 0
        while (frontier.isNotEmpty() && depth <= 2 && urls.size < cap &&
            System.currentTimeMillis() < deadline
        ) {
            visited += frontier
            val nextFrontier = LinkedHashSet<String>()
            for (endpoint in frontier) {
                if (urls.size >= cap) break
                val body = Http.get(endpoint, mapOf("Accept" to "application/json"), maxBody = 900_000).body.trimStart()
                val arr = when {
                    body.startsWith("[") -> runCatching { JSONArray(body) }.getOrNull()
                    body.startsWith("{") -> runCatching { JSONObject(body).optJSONArray("addons") }.getOrNull()
                    else -> null
                } ?: continue
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    collectEntryUrl(o)?.let { urls += it }
                    if (depth < 2) {
                        val m = o.optJSONObject("manifest")
                        val cats = m?.optJSONArray("addonCatalogs")
                        val tUrl = o.optString("transportUrl").removeSuffix("/manifest.json").trimEnd('/')
                        if (cats != null && tUrl.startsWith("https://")) {
                            for (c in 0 until cats.length()) {
                                val cat = cats.optJSONObject(c) ?: continue
                                val type = cat.optString("type").ifBlank { "all" }
                                val id = cat.optString("id")
                                if (id.isNotBlank()) {
                                    val next = "$tUrl/addon_catalog/$type/$id.json"
                                    if (next !in visited && nextFrontier.size < 40) nextFrontier += next
                                }
                            }
                        }
                    }
                }
            }
            frontier = nextFrontier.toList()
            depth++
        }
        urls.take(cap)
    }.getOrDefault(emptyList())

    private fun collectEntryUrl(o: JSONObject): String? {
        val manifest = o.optJSONObject("manifest")
        if (manifest != null) {
            // Keep stream, catalog, and meta addons (skip unrelated resources); block torrent/debrid below.
            val res = manifest.optJSONArray("resources")
            var usable = res == null || res.length() == 0
            if (res != null) {
                for (i in 0 until res.length()) {
                    val name = (res.optJSONObject(i)?.optString("name") ?: res.optString(i)).lowercase()
                    if (name == "stream" || name == "catalog" || name == "meta" || name == "subtitles") {
                        usable = true
                        break
                    }
                }
            }
            if (!usable) return null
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
    private fun ctManifests(deadline: Long = Long.MAX_VALUE): List<String> = runCatching {
        val out = mutableListOf<String>()
        for (tld in listOf("top", "to", "st", "ws", "xyz", "app")) {
            if (System.currentTimeMillis() >= deadline) break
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
            if (out.size > 400) break
        }
        out.take(400)
    }.getOrDefault(emptyList())

    /** urlscan indexes fetched filenames, so manifest.json itself is searchable. */
    private fun urlscanManifests(deadline: Long = Long.MAX_VALUE): List<String> = runCatching {
        if (System.currentTimeMillis() >= deadline) return@runCatching emptyList<String>()
        val q = URLEncoder.encode("filename:manifest.json", "UTF-8")
        val body = Http.get("https://urlscan.io/api/v1/search/?q=$q&size=250", maxBody = 450_000).body
        val arr = JSONObject(body).optJSONArray("results") ?: return emptyList()
        (0 until minOf(arr.length(), 250)).mapNotNull { i ->
            arr.optJSONObject(i)?.optJSONObject("page")?.optString("url")
        }.filter { it.contains("manifest.json") }.take(250)
    }.getOrDefault(emptyList())

    /** GitHub harvester matching ServerHarvester.kt: reads homepage, description, AND README.md. */
    private fun github(cap: Int = 500, deadline: Long = Long.MAX_VALUE): List<String> = runCatching {
        val urls = LinkedHashSet<String>()
        val queries = listOf(
            "topic:stremio-addon",
            "stremio addon",
            "stremio catalog addon",
            "stremio stream addon",
            "\"manifest.json\" stremio"
        )
        var readmeBudget = 80
        for (q in queries) {
            if (urls.size >= cap || System.currentTimeMillis() >= deadline) break
            val encoded = URLEncoder.encode(q, "UTF-8")
            val body = Http.get(
                "https://api.github.com/search/repositories?q=$encoded&sort=updated&order=desc&per_page=100",
                mapOf("Accept" to "application/vnd.github+json"),
                maxBody = 600_000
            ).body
            val arr = JSONObject(body).optJSONArray("items") ?: continue
            for (i in 0 until minOf(arr.length(), 100)) {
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
                if (readmeBudget > 0 && System.currentTimeMillis() < deadline &&
                    Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(full)
                ) {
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
        urls.take(cap)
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
