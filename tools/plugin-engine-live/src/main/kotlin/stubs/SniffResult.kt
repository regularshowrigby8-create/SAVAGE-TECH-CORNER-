package dev.nova.tv.finder.website

/**
 * Harness-only mirror of the SniffResult data class from
 * WebEmbedSniffer.kt (the real file needs an Android WebView, which a
 * JVM runner does not have — the live test passes webSniff = null,
 * exactly like a device with the sniffer unavailable). Field-for-field
 * identical to the app class; prepare.sh copies the other real files
 * alongside it.
 */
data class SniffResult(
    val media: List<String> = emptyList(),
    val embeds: List<String> = emptyList(),
    val links: List<String> = emptyList()
)
