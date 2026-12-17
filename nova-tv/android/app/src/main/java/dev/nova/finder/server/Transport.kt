package dev.nova.finder.server

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class Transport(private val ctx: Context) {

    private val rungMemory = ConcurrentHashMap<String, Int>()
    private val hardFails = ConcurrentHashMap<String, AtomicInteger>()

    @Volatile var solverUrl: String? = null

    fun startingRung(entry: ServerPool.Entry?): Int {
        if (entry != null) return entry.rung.coerceIn(0, 3)
        val breaks = hardFails.entries.firstOrNull { it.value.get() >= 3 }
        return if (breaks == null) 0 else 2
    }

    fun succeeded(host: String, rung: Int) {
        rungMemory[host] = rung
        hardFails[host]?.set(0)
    }

    fun failed(host: String, rung: Int): Int {
        return hardFails.getOrPut(host) { AtomicInteger() }.incrementAndGet().let { n ->
            if (n >= 3) 4 else (rung + 1).coerceAtMost(5)
        }
    }

    fun text(url: String): String? = runCatching {
        val r = Http.get(url, mapOf("Accept" to "text/html,application/xhtml+xml"))
        if (r.code in 200..299) r.body.takeIf { it.isNotBlank() } else null
    }.getOrNull()

    fun code(url: String): Int? = runCatching { Http.head(url).takeIf { it > 0 } }.getOrNull()

    fun viaWayback(url: String): String? = runCatching {
        val snap = Http.get("https://archive.org/wayback/available?url=" + java.net.URLEncoder.encode(url, "UTF-8"), maxBody = 4_096).body
        val snapUrl = JSONObject(snap).optJSONObject("archived_snapshots")
            ?.optJSONObject("closest")?.optString("url")?.replace("http://", "https://")
        if (snapUrl.isNullOrBlank()) null else text(snapUrl)
    }.getOrNull()

    /** FlareSolverr-compatible /v1. Returns HTML on a cleared challenge, null otherwise. */
    fun viaSolver(url: String): String? = runCatching {
        val base = solverUrl ?: return null
        val conn = (java.net.URL(base.trimEnd('/') + "/v1").openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 70_000
            setRequestProperty("Content-Type", "application/json")
        }
        val payload = JSONObject().apply {
            put("cmd", "request.get")
            put("url", url)
            put("maxTimeout", 60_000)
        }.toString()
        conn.outputStream.use { it.write(payload.toByteArray()) }
        val body = conn.inputStream.bufferedReader().readText()
        conn.disconnect()
        val json = JSONObject(body)
        if (json.optString("status") != "ok") return null
        json.optJSONObject("solution")?.optString("response")?.takeIf { it.length > 32 }
    }.getOrNull()
}
