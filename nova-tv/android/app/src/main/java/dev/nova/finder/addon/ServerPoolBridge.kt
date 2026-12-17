package dev.nova.finder.addon

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class ServerPoolBridge(private val ctx: Context) {

    private val file = File(File(ctx.filesDir, "finder-server").apply { mkdirs() }, "server-pool.json")

    /** Entry point used by AddonFinder: a contract live in a manifest the lane accepted. */
    fun put(c: RawCandidate, kind: RawCandidate.Kind, name: String) {
        offer(c.url, kind, 60 + minOf(name.length, 20))
    }

    fun offer(url: String, kind: RawCandidate.Kind, score: Int) {
        val root = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject().put("schema", 3) }
        val entries = root.optJSONArray("entries") ?: JSONArray().also { root.put("entries", it) }
        for (i in 0 until entries.length()) {
            if (entries.optJSONObject(i)?.optString("url") == url) return
        }
        val now = System.currentTimeMillis() / 1000
        entries.put(JSONObject().apply {
            put("url", url); put("host", runCatching { java.net.URI(url).host.orEmpty() }.getOrDefault(""))
            put("kind", kind.name.lowercase()); put("score", score); put("rung", 0)
            put("addedAt", now); put("expiresAt", now + 300); put("health", 1.0)
        })
        runCatching { file.writeText(root.toString()) }
    }
}
