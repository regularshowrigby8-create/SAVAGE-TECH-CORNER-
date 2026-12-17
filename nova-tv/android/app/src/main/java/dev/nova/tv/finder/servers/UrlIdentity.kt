package dev.nova.tv.finder.servers

import dev.nova.tv.data.remote.UrlSafety
import java.net.URI
import java.util.Locale

/** Preserve the actual transport host, including www and platform tenant labels. */
fun hostOf(url: String): String? = try {
    URI(if ("://" in url) url else "https://$url").host?.lowercase(Locale.ROOT)
} catch (_: java.net.URISyntaxException) {
    null
}

/**
 * Exact-host discovery identity. Do not guess the public suffix from the last
 * two labels: that merges unrelated co.uk sites and hosted application tenants.
 * Only the conventional www alias is folded for discovery deduplication.
 */
fun hostKey(host: String?): String? = host?.lowercase(Locale.ROOT)?.trimEnd('.')
    ?.removePrefix("www.")?.takeIf { it.isNotBlank() }

/** Preserve configured addon paths, ports and queries; fragments are not sent over HTTP. */
fun candidateUrl(raw: String): String? {
    val absolute = if ("://" in raw) raw else "https://$raw"
    val parsed = UrlSafety.parse(absolute) ?: return null
    return parsed.normalize().toASCIIString().substringBefore('#')
}
