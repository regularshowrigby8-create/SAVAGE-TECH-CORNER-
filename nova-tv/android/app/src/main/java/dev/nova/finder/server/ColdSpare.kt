package dev.nova.finder.server

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

object ColdSpare {

    private const val ASSET = "nova/seed-servers.json"

    fun install(ctx: Context, pool: ServerPool) {
        val dir = File(ctx.filesDir, "finder-server").apply { mkdirs() }
        val live = File(dir, "server-pool.json")
        val spare = File(dir, "cold-spare.json")

        runCatching {
            if (!spare.exists()) {
                ctx.assets.open(ASSET).use { input -> spare.writeBytes(input.readBytes()) }
            }
            pool.mergeSeed(spare)
        }

        // Echo-back: keep the spare current so the next cold start is never stale.
        runCatching {
            val top = pool.top(200)
            if (top.isEmpty()) return@runCatching
            val body = JSONObject().apply {
                put("schema", 3)
                put("signed", digest(top.joinToString { it.url }))
                put("entries", org.json.JSONArray().apply {
                    top.forEach { e ->
                        put(JSONObject().apply {
                            put("url", e.url); put("page", e.page); put("host", e.host)
                            put("kind", e.kind); put("score", e.score)
                        })
                    }
                })
            }.toString()
            atomicWrite(spare, body)
            if (live.exists() && live.length() > 2_000) atomicWrite(spare, body)
        }
    }

    fun digest(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
}
