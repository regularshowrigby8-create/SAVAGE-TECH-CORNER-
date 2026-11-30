package dev.nova.tv.data.remote

import java.net.InetAddress
import java.net.URI
import java.util.Locale

/**
 * URL and resolved-address safety shared by discovery and addon HTTP clients.
 * Parsing is offline. DNS results must additionally pass [isPublicAddress]
 * before a socket is opened; checking only the text of a hostname is not enough.
 */
object UrlSafety {
    private val numericLabel = Regex("(?:[0-9]+|0x[0-9a-f]+)")
    private val dnsLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

    fun isAllowedUrl(url: String): Boolean = parse(url) != null

    fun parse(url: String): URI? {
        if (url.isBlank() || url.length > 16_384 || url.any { it.isISOControl() } || '\\' in url) return null
        val parsed = try {
            URI(url)
        } catch (_: IllegalArgumentException) {
            return null
        } catch (_: java.net.URISyntaxException) {
            return null
        }
        if (parsed.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) return null
        if (parsed.rawUserInfo != null || parsed.port !in -1..65535 || parsed.port == 0) return null
        if (parsed.rawAuthority.orEmpty().endsWith(':')) return null
        val host = parsed.host?.lowercase(Locale.ROOT)?.removeSurrounding("[", "]")?.trimEnd('.') ?: return null
        if (host.isBlank() || '%' in host) return null
        if (host.contains(':')) {
            // A colon can only occur in an IPv6 literal here: this never asks
            // DNS to resolve an attacker-controlled name during offline admission.
            val address = try {
                InetAddress.getByName(host)
            } catch (_: java.net.UnknownHostException) {
                return null
            }
            return parsed.takeIf { isPublicAddress(address) }
        }
        val labels = host.split('.')
        if (labels.all { numericLabel.matches(it) }) {
            // Refuse decimal, short, hex and octal spellings that different
            // URL parsers/resolvers may reinterpret as loopback or private IPs.
            if (labels.size != 4 || labels.any { it.length > 1 && it.startsWith('0') }) return null
            val octets = labels.map { it.toIntOrNull() ?: return null }
            if (octets.any { it !in 0..255 }) return null
            val address = InetAddress.getByAddress(octets.map { it.toByte() }.toByteArray())
            return parsed.takeIf { isPublicAddress(address) }
        }
        if (host.length > 253 || labels.size < 2 || labels.any { !dnsLabel.matches(it) }) return null
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") ||
            host.endsWith(".internal") || host.endsWith(".home.arpa")
        ) return null
        return parsed
    }

    fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) return false
        val bytes = address.address.map { it.toInt() and 0xff }
        if (bytes.size == 4) {
            val first = bytes[0]
            val second = bytes[1]
            if (first == 0 || first == 10 || first == 127 || first >= 224) return false
            if (first == 100 && second in 64..127) return false
            if (first == 169 && second == 254) return false
            if (first == 172 && second in 16..31) return false
            if (first == 192 && (second == 0 || second == 168)) return false
            if (first == 198 && (second in 18..19 || second == 51 && bytes[2] == 100)) return false
            if (first == 203 && second == 0 && bytes[2] == 113) return false
            return true
        }
        if (bytes.size != 16) return false
        // Only global unicast IPv6, excluding documentation space. This also
        // refuses mapped/translated local-address forms and scoped literals.
        if (bytes[0] and 0xe0 != 0x20) return false
        if (bytes.take(4) == listOf(0x20, 0x01, 0x0d, 0xb8)) return false
        return true
    }
}
