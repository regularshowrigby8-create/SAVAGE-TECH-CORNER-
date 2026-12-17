package dev.nova.finder.server

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object LastGood {

    private const val CAP = 2_000

    private fun file(ctx: Context) = File(File(ctx.filesDir, "finder-server"), "last-good.json")

    fun save(ctx: Context, pool: ServerPool) {
        val top = pool.top(CAP).ifEmpty { return }
        val body = JSONObject().apply {
            put("schema", 3)
            put("savedAt", System.currentTimeMillis())
            put("entries", JSONArray().apply {
                top.forEach { e ->
                    put(JSONObject().apply {
                        put("url", e.url); put("page", e.page); put("host", e.host)
                        put("kind", e.kind); put("score", e.score)
                        put("replay", JSONObject().apply { e.replay.forEach { (k, v) -> put(k, v) } })
                    })
                }
            })
        }
        atomicWrite(file(ctx), body.toString())
    }

    /** Restored entries skip TTL decay once and go straight to the re-probe queue. */
    fun restore(ctx: Context, pool: ServerPool): Int {
        val f = file(ctx)
        if (!f.exists()) return 0
        val root = runCatching { JSONObject(f.readText()) }.getOrNull() ?: return 0
        val arr = root.optJSONArray("entries") ?: return 0
        var n = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url")
            if (url.isBlank()) continue
            val replay = LinkedHashMap<String, String>()
            o.optJSONObject("replay")?.let { r -> r.keys().forEach { k -> replay[k] = r.getString(k) } }
            val c = RawCandidate(url, RawCandidate.Kind.valueOf(o.optString("kind", "HLS")),
                replay, o.optString("page"), o.optString("page"))
            if (pool.restore(c, o.optInt("score", 0))) n++
        }
        return n
    }
}
