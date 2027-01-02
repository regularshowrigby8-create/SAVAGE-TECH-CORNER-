package dev.nova.tv.finder.website

/** A website the user added. Only its address and search templates are stored. */
data class SavedWebsite(val url: String, val name: String, val templates: List<String> = emptyList())

/** One subtitle track captured during embed/API resolution. */
data class ResolvedSubtitle(
    val url: String,
    val label: String = "",
    val lang: String = ""
)

/** One resolved direct-media URL, its CDN Referer, optional real request headers/cookies, subtitles, and playback hints. */
data class ResolvedMedia(
    val url: String,
    val referer: String,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<ResolvedSubtitle> = emptyList(),
    val qualityHint: String = "",
    val mimeHint: String = "",
    val parentEmbedUrl: String = ""
)

/**
 * Output of the universal WebView page-hydrator (3.26.0): deferred server-tab
 * iframe URLs, intercepted AJAX JSON/HTML embed links, captured adaptive media,
 * and parsed JSON/VTT subtitle sidecars from a lazy watch page.
 */
data class HydratedPage(
    val embeds: List<String> = emptyList(),
    val media: List<ResolvedMedia> = emptyList(),
    val subtitles: List<ResolvedSubtitle> = emptyList()
)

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
