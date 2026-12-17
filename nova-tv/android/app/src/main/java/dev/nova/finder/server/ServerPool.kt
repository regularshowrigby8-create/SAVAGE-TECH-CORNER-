package dev.nova.finder.server

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

class ServerPool(private val ctx: Context) {

    data class Entry(
        val key: String, val url: String, val kind: String, val page: String, val host: String,
        val replay: Map<String, String>, val variants: Int, val segments: Int, val ttfbMs: Long,
        val score: Int, val addedAt: Long, val expiresAt: Long, val rung: Int,
        val ipBound: Boolean, val needsWebView: Boolean, val fingerprint: String,
        val live: Boolean, val keyed: Boolean, val bandwidth: Int,
    )

    private val entries = ConcurrentHashMap<String, Entry>()
    private val dir = File(ctx.filesDir, "finder-server").apply { mkdirs() }
    private val file = File(dir, "server-pool.json")

    var capacity = 2_000

    init { load() }

    fun size() = entries.size
    fun contains(url: String) = entries.containsKey(key(url))
    fun hostRecord(host: String): Entry? = entries.values.firstOrNull { it.host == host }

    fun key(url: String): String =
        MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(16)

    /** Same stream behind a different token collapses to one entry. */
    private fun fingerprint(c: RawCandidate, v: StreamProbe.Verdict): String =
        (v as? StreamProbe.Verdict.Hls)?.best?.let { key(it) } ?: key(c.url)

    fun add(c: RawCandidate, v: StreamProbe.Verdict, rung: Int): Boolean {
        val k = key(c.url)
        if (entries.containsKey(k)) return false
        val fp = fingerprint(c, v)
        if (entries.values.any { it.fingerprint == fp }) return false
        if (entries.size >= capacity) evict()

        val variants = (v as? StreamProbe.Verdict.Hls)?.variants ?: (v as? StreamProbe.Verdict.Dash)?.profiles ?: 0
        val segments = (v as? StreamProbe.Verdict.Hls)?.segments ?: 0
        val bandwidth = (v as? StreamProbe.Verdict.Hls)?.bandwidth ?: 0
        val live = (v as? StreamProbe.Verdict.Hls)?.live ?: false
        val keyed = (v as? StreamProbe.Verdict.Hls)?.keyed ?: false

        val now = System.currentTimeMillis() / 1000
        val signed = TTL.find(c.url)?.groupValues?.get(1)?.toLongOrNull()
        val base = when {
            live -> LIVE_TTL
            c.kind == RawCandidate.Kind.HLS -> DEFAULT_TTL
            else -> VOD_TTL
        }
        val ttl = if (signed != null && signed > now) minOf(maxOf(60L, (signed - now) / 2), base) else base

        val score = (
            minOf(bandwidth / 400_000, 24) +
                variants * 6 +
                minOf(segments, 30) +
                if (c.kind == RawCandidate.Kind.HLS) 20 else 8 +
                    if (live) 0 else 6 +
                    if (keyed) 2 else 0
            ).coerceAtMost(100)

        entries[k] = Entry(
            k, c.url, c.kind.name, c.page, c.url.substringAfter("://").substringBefore('/'),
            c.replay, variants, segments, 0, score, now, now + ttl, rung,
            ipBound = false, needsWebView = c.url.contains("_web") || c.url.contains("wasm"),
            fingerprint = fp, live = live, keyed = keyed, bandwidth = bandwidth,
        )
        return true
    }

    fun top(n: Int): List<Entry> =
        entries.values.filter { it.expiresAt > System.currentTimeMillis() / 1000 }
            .sortedWith(compareByDescending<Entry> { it.score }.thenByDescending { it.addedAt })
            .take(n)

    fun topHosts(n: Int): List<String> = top(n * 3).map { it.host }.distinct().take(n)

    private fun evict() {
        val now = System.currentTimeMillis() / 1000
        entries.values.filter { it.expiresAt <= now }.forEach { entries.remove(it.key) }
        if (entries.size < capacity) return
        entries.values.sortedBy { it.score + (now - it.addedAt) / 60 }.take(entries.size / 10 + 1)
            .forEach { entries.remove(it.key) }
    }

    private fun Entry.of(o: JSONObject): Entry = copy(
        url = o.optString("url", url), score = o.optInt("score", score),
        replay = o.optJSONObject("replay")?.let { r ->
            r.keys().asSequence().associateWith { r.getString(it) }
        }.orEmpty(),
    )

    private fun load() {
        runCatching {
            val arr = JSONObject(file.readText()).optJSONArray("entries") ?: return
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("url")
                if (url.isBlank()) continue
                val k = key(url)
                entries[k] = Entry(
                    k, url, o.optString("kind", "HLS"), o.optString("page"),
                    o.optString("host"), o.optJSONObject("replay")?.let { r ->
                        r.keys().asSequence().associateWith { r.getString(it) }
                    }.orEmpty(), o.optInt("variants"), o.optInt("segments"), o.optLong("ttfbMs"),
                    o.optInt("score"), o.optLong("addedAt"), o.optLong("expiresAt"), o.optInt("rung"),
                    o.optBoolean("ipBound"), o.optBoolean("needsWebView"),
                    o.optString("fingerprint").ifBlank { k },
                    o.optBoolean("live"), o.optBoolean("keyed"), o.optInt("bandwidth"),
                )
            }
        }
    }

    fun restore(c: RawCandidate, score: Int): Boolean =
        add(c, StreamProbe.Verdict.Hls(1, 0, false, false, c.url, 0), 0)

    fun flush() {
        val arr = JSONArray()
        entries.values.forEach { e ->
            arr.put(JSONObject().apply {
                put("key", e.key); put("url", e.url); put("kind", e.kind); put("page", e.page)
                put("host", e.host); put("replay", JSONObject(e.replay as Map<*, *>))
                put("variants", e.variants); put("segments", e.segments); put("ttfbMs", e.ttfbMs)
                put("score", e.score); put("addedAt", e.addedAt); put("expiresAt", e.expiresAt)
                put("rung", e.rung); put("ipBound", e.ipBound); put("needsWebView", e.needsWebView)
                put("fingerprint", e.fingerprint); put("live", e.live); put("keyed", e.keyed)
                put("bandwidth", e.bandwidth)
            })
        }
        val body = JSONObject().apply {
            put("schema", 4); put("epoch", System.currentTimeMillis() / 1000); put("entries", arr)
        }.toString()
        atomicWrite(file, body)
    }

    fun mergeSeed(seedFile: File) {
        runCatching {
            val arr = JSONObject(seedFile.readText()).optJSONArray("entries") ?: return
            val now = System.currentTimeMillis() / 1000
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("url")
                if (url.isBlank()) continue
                val k = key(url)
                if (entries.containsKey(k)) continue
                entries[k] = Entry(
                    k, url, o.optString("kind", "HLS"), o.optString("page"),
                    o.optString("host"), o.optJSONObject("replay")?.let { r ->
                        r.keys().asSequence().associateWith { r.getString(it) }
                    }.orEmpty(), o.optInt("variants"), o.optInt("segments"), 0,
                    o.optInt("score", 40), now, now + SEED_TTL, 0, false, false,
                    o.optString("fingerprint").ifBlank { k }, false, false, 0,
                )
            }
        }
    }

    private companion object {
        const val DEFAULT_TTL = 300L
        const val LIVE_TTL = 90L
        const val VOD_TTL = 21_600L
        const val SEED_TTL = 86_400L
        val TTL = Regex("""[?&](?:exp|expires|e)=(\d{10})""")
    }
}

internal fun atomicWrite(file: File, body: String) {
    val tmp = File(file.parentFile, file.name + ".tmp")
    FileChannel.open(tmp.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE,
        StandardOpenOption.TRUNCATE_EXISTING).use { ch ->
        ch.write(java.nio.ByteBuffer.wrap(body.toByteArray()))
        ch.force(true)
    }
    if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
}
