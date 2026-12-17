package dev.nova.tv.finder

/**
 * Content-Type first, path extension second.
 *
 * Two gaps from the simulation:
 *
 *  - an extensionless CDN URL was promoted to playable on the path heuristic
 *    alone, so a JSON or HTML error page could appear in the UI until a probe
 *    failed; and
 *  - a `.mp4` that answered `text/html` was only rejected inside the probe's
 *    non-adaptive branch, not at the merge boundary.
 *
 * The rule here is used twice: by `StreamProbe` when it reads the response,
 * and by `SourceEngine` when it merges (defence in depth, as the backup-routes
 * design requires). Pure, so the table is executed by the focused JVM suite.
 */
object StreamSignals {

    enum class MediaKind { PLAYLIST, VIDEO, AUDIO, BINARY, HTML, TEXT, UNKNOWN }

    private val PLAYLIST_TYPES = listOf(
        "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl",
        "audio/x-mpegurl", "application/dash+xml"
    )

    /** What a Content-Type header says the body is. Empty/absent is UNKNOWN, never media. */
    fun mediaKind(contentType: String?): MediaKind {
        val type = contentType.orEmpty().trim().lowercase().substringBefore(';').trim()
        if (type.isEmpty()) return MediaKind.UNKNOWN
        if (type == "text/html" || type == "application/xhtml+xml") return MediaKind.HTML
        if (PLAYLIST_TYPES.any { type == it }) return MediaKind.PLAYLIST
        if (type.startsWith("video/")) return MediaKind.VIDEO
        if (type.startsWith("audio/")) return MediaKind.AUDIO
        if (type == "application/octet-stream" || type == "binary/octet-stream") return MediaKind.BINARY
        if (type.startsWith("text/") || type == "application/json" || type == "application/xml") return MediaKind.TEXT
        return MediaKind.UNKNOWN
    }

    /** HTML sniffing for a body prefix, for servers that omit or lie about Content-Type. */
    fun looksLikeHtml(bodyPrefix: String?): Boolean {
        val head = bodyPrefix.orEmpty().trimStart().take(256).lowercase()
        if (head.isEmpty()) return false
        return head.startsWith("<!doctype html") || head.startsWith("<html") || head.startsWith("<head") ||
            head.startsWith("<body") || head.startsWith("<?xml") && "<html" in head
    }

    /**
     * Whether Content-Type proves the response is media. Used for extensionless
     * URLs: the path cannot prove it, so the response must.
     */
    fun confirmsMedia(contentType: String?): Boolean = when (mediaKind(contentType)) {
        MediaKind.PLAYLIST, MediaKind.VIDEO, MediaKind.AUDIO, MediaKind.BINARY -> true
        MediaKind.HTML, MediaKind.TEXT, MediaKind.UNKNOWN -> false
    }

    /**
     * Merge-boundary check. [probed] is true when a probe exists for the URL;
     * [probeOk] and [contentType] are the probe's findings (or the addon's own
     * response when known). Returns a rejection reason, or null when the stream
     * may be shown.
     *
     *  - HTML is always refused, whatever the path claimed;
     *  - an extensionless URL is only shown once a probe has confirmed media bytes;
     *  - a media-extension URL with a non-HTML probe result stays playable as before.
     */
    fun mergeRejection(
        url: String?,
        probed: Boolean,
        probeOk: Boolean,
        contentType: String?,
        bodyLooksHtml: Boolean = false
    ): String? {
        if (bodyLooksHtml) return "html-page"
        val kind = mediaKind(contentType)
        if (kind == MediaKind.HTML) return "html-page"
        if (StreamRules.isExtensionless(url)) {
            if (!probed) return "awaiting-probe"
            if (!probeOk) return "probe-failed"
            if (!confirmsMedia(contentType)) return "unconfirmed-media"
        }
        if (probed && !probeOk) return "probe-failed"
        return null
    }

    /**
     * The reason bucket a merge rejection belongs to in [FilterTally]: a page
     * or unconfirmed body is "other" (not a stream), not a torrent.
     */
    fun tallyReason(rejection: String?): String = when (rejection) {
        "html-page" -> "page-not-stream"
        "probe-failed" -> "empty"
        "unconfirmed-media" -> "page-not-stream"
        else -> rejection.orEmpty()
    }
}
