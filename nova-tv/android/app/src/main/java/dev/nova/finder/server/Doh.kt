package dev.nova.finder.server

import org.json.JSONObject
import java.net.InetAddress
import java.net.URL
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection

/**
 * RFC 8484 resolution over pinned addresses. Not for privacy: an ISP that NXDOMAINs a
 * piracy domain kills discovery before a socket opens, and every downstream gate then
 * reports the site as dead.
 */
object Doh {

    private data class Provider(val ip: String, val name: String, val path: String)

    // Addressed by IP. The name is only ever used for the Host header and the cert check.
    private val providers = listOf(
        Provider("1.1.1.1", "cloudflare-dns.com", "/dns-query"),
        Provider("8.8.8.8", "dns.google", "/dns-query"),
        Provider("9.9.9.9", "dns.quad9.net", "/dns-query"),
        Provider("94.140.14.140", "dns-unfiltered.adguard.com", "/dns-query"),
        Provider("194.242.2.2", "dns.mullvad.net", "/dns-query"),
    )

    private data class Hit(val ips: List<String>, val expires: Long)

    private val cache = ConcurrentHashMap<String, Hit>()
    private val misses = ConcurrentHashMap<String, Long>()
    private val cursor = java.util.concurrent.atomic.AtomicInteger(0)

    private const val OK_TTL = 10 * 60_000L
    private const val MISS_TTL = 60_000L

    /** Cached address for [host], or null when DoH is unavailable and the system resolver should run. */
    fun pick(host: String): String? {
        if (host.isBlank() || isIpLiteral(host)) return null
        cache[host]?.let { if (it.expires > System.currentTimeMillis()) return it.ips.firstOrNull() }
        misses[host]?.let { if (it > System.currentTimeMillis()) return null }

        repeat(2) {
            val p = providers[(cursor.getAndIncrement() and Int.MAX_VALUE) % providers.size]
            val ips = query(p, host)
            if (ips.isNotEmpty()) {
                cache[host] = Hit(ips, System.currentTimeMillis() + OK_TTL)
                misses.remove(host)
                return ips.first()
            }
        }
        misses[host] = System.currentTimeMillis() + MISS_TTL
        return null
    }

    private fun query(p: Provider, host: String): List<String> = runCatching {
        val conn = URL("https://${p.ip}${p.path}?name=$host&type=A").openConnection() as HttpsURLConnection
        conn.hostnameVerifier = verifier(p.name)
        conn.connectTimeout = 4_000
        conn.readTimeout = 4_000
        conn.setRequestProperty("Host", p.name)
        conn.setRequestProperty("Accept", "application/dns-json")
        conn.setRequestProperty("User-Agent", Http.MOBILE_UA)
        val body = conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        conn.disconnect()
        val answers = JSONObject(body).optJSONArray("Answer") ?: return emptyList()
        (0 until answers.length()).mapNotNull { i ->
            val o = answers.optJSONObject(i) ?: return@mapNotNull null
            if (o.optInt("type") != 1) return@mapNotNull null
            o.optString("data").takeIf { it.count { c -> c == '.' } == 3 }
        }
    }.getOrDefault(emptyList())

    /** URL with the host swapped for its address, preserving scheme, port and path. */
    fun rewrite(url: String, ip: String): String = runCatching {
        val u = URL(url)
        val port = if (u.port == -1 || u.port == u.defaultPort) "" else ":${u.port}"
        val path = u.file.ifBlank { "/" }
        "${u.protocol}://$ip$port$path"
    }.getOrDefault(url)

    /** Cert check against the name we asked for, since the socket is on an IP. */
    fun verifier(expected: String): HostnameVerifier = HostnameVerifier { _, session ->
        val cert = runCatching { session.peerCertificates.first() as X509Certificate }.getOrNull()
        cert != null && cert.subjectAlternativeNames.orEmpty().any { e ->
            e.size >= 2 && (e[0] == 2 || e[0] == 7) && matchHost(e[1].toString(), expected)
        }
    }

    private fun matchHost(san: String, host: String): Boolean {
        val a = san.lowercase()
        val b = host.lowercase()
        if (a == b) return true
        if (!a.startsWith("*.")) return false
        val tail = a.substring(1)
        return b.endsWith(tail) && b.count { it == '.' } == a.count { it == '.' }
    }

    private fun isIpLiteral(host: String): Boolean =
        host.count { it == '.' } == 3 && host.all { it.isDigit() || it == '.' }

    /** System resolver, used only when every provider failed. */
    fun system(host: String): List<String> = runCatching {
        InetAddress.getAllByName(host).mapNotNull { it.hostAddress?.substringBefore('%') }
    }.getOrDefault(emptyList())
}
