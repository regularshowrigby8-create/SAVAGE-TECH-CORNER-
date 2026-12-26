package dev.nova.tv.finder.website

/** A website the user added. Only its address and search templates are stored. */
data class SavedWebsite(val url: String, val name: String, val templates: List<String> = emptyList())

/** One resolved direct-media URL and the page Referer its CDN expects. */
data class ResolvedMedia(val url: String, val referer: String)

/** Full-result site search (§51): streams plus the outcome a miss carries. */
data class SiteFindResult(
    val streams: List<dev.nova.tv.data.model.Stream> = emptyList(),
    val outcome: dev.nova.tv.finder.plugin.PluginOutcome = dev.nova.tv.finder.plugin.PluginOutcome.EMPTY,
    val pageUrl: String? = null,
    val score: Int = 0
)

/**
 * Normalises a URL or bare domain the viewer pasted (moved from
 * WebsiteFinder during the §58 cleanup — the website fleet is gone,
 * but the paste/no-link handling still uses this).
 */
object WebsiteInput {
    /** "example.com" -> "https://example.com/". */
    fun normaliseInput(raw: String): String {
        val t = raw.trim()
        return if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(t)) t else "https://$t"
    }
}

/** Host-key identity helpers (moved from BuiltInWebsites during §58 cleanup). */
object SiteHost {
    /** Tombstone/shadow key: scheme-less host, lower-case. */
    fun hostKey(url: String): String = url.trim().lowercase()
        .substringAfter("://").substringBefore('/').substringBefore('?').trimEnd('/')
}

/** One known embed-server host (§58: type kept, fleet dropped with ServerRegistry). */
data class ServerEntry(val domain: String, val family: String)
