package dev.nova.finder.addon

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

class BaseHarvester(private val ctx: Context, private val pool: AddonPool) {

    private val seen = ConcurrentHashMap.newKeySet<String>()

    fun collect(deadline: Long): List<String> {
        val out = LinkedHashSet<String>()
        val add: (String?) -> Unit = { raw ->
            val b = raw?.trim()?.removeSuffix("/manifest.json")?.removeSuffix("/")?.plus("/")
            if (b != null && b.startsWith("http") && seen.add(b)) out += b
        }

        crossLane().forEach(add)
        ctManifests().forEach(add)
        urlscanManifests().forEach(add)
        github().forEach(add)
        pool.top(20).forEach { add(it.base) }
        return out.toList()
    }

    private fun crossLane(): List<String> = runCatching {
        File(ctx.filesDir, "handoff/streams.txt").readLines()
            .mapNotNull { it.substringBefore('\t').substringAfter("://").substringBefore('/') }
            .map { "https://$it/" }
    }.getOrDefault(emptyList())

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
        out.take(150)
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

    private fun github(): List<String> = runCatching {
        val body = Http.get(
            "https://api.github.com/search/repositories?q=stremio+addon+in:name,description&sort=updated&per_page=60",
            mapOf("Accept" to "application/vnd.github+json"), maxBody = 300_000,
        ).body
        val arr = JSONObject(body).optJSONArray("items") ?: return emptyList()
        (0 until minOf(arr.length(), 60)).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            o.optString("homepage").takeIf { it.startsWith("http") }
        }.take(40)
    }.getOrDefault(emptyList())
}
