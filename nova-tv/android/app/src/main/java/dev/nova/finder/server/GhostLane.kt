package dev.nova.finder.server

import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Discovery with no third-party index. Sitemaps first, then a TLD ring. */
class GhostLane(private val gate: HostGate) {

    private val ring = listOf(
        "com", "net", "to", "io", "tv", "cc", "sx", "ws", "me",
        "xyz", "top", "vip", "life", "club", "st", "in", "ru", "se",
    )

    /** A sitemap is a page list. This is the whole point: no search engine needed. */
    fun fromSitemap(host: String, limit: Int = 400): List<String> {
        val maps = mutableListOf("https://$host/sitemap.xml")
        Http.get("https://$host/sitemap_index.xml", maxBody = 30_000).body.let { idx ->
            MAP_ENTRY.findAll(idx).take(6).forEach { maps += it.groupValues[1] }
        }
        val pages = mutableListOf<String>()
        for (m in maps) {
            val body = Http.get(m, maxBody = 30_000).body
            MAP_ENTRY.findAll(body).forEach { hit ->
                val url = hit.groupValues[1]
                if (isDetail(url)) pages += url
            }
            if (pages.size >= limit) break
        }
        return pages.distinct().take(limit)
    }

    private fun isDetail(url: String): Boolean {
        val p = url.substringAfter("://").substringAfter('/', "")
        if (p.isEmpty()) return false
        return WATCH.any { p.contains(it) } && !ASSET.any { p.endsWith(it) }
    }

    /** Label x live TLD. HEAD only, 4 threads, deadline enforced. */
    fun stems(labels: Collection<String>, deadline: Long): List<String> {
        if (labels.isEmpty()) return emptyList()
        val out = Collections.synchronizedList(mutableListOf<String>())
        val pool = Executors.newFixedThreadPool(4)
        val tasks = labels.flatMap { label ->
            ring.map { tld ->
                Callable {
                    if (System.currentTimeMillis() > deadline) return@Callable
                    val host = "$label.$tld"
                    if (!gate.admit(host).pass) return@Callable
                    val r = Http.head("https://$host/")
                    if (r !in 200..399) return@Callable
                    // A parked domain answers 200 with a broker page; title check kills it.
                    if (!gate.parked(host)) out += host
                }
            }
        }
        pool.invokeAll(tasks, 25, TimeUnit.SECONDS)
        pool.shutdownNow()
        return out.distinct()
    }

    private companion object {
        val MAP_ENTRY = Regex("<loc>\\s*(https?://[^<\\s]+)\\s*</loc>")
        val WATCH = listOf("/watch", "/embed", "/series/", "/movie/", "/film/", "/tv/", "/e/", "/v/")
        val ASSET = listOf(".jpg", ".png", ".css", ".js", ".xml", ".ico", ".woff2")
    }
}
