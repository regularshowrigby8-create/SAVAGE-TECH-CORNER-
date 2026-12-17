package dev.nova.tv.finder

/**
 * The torrent ban and the media rules, with no Android and no model types.
 *
 * [FinderRules.classifyStream] used to hold this logic inline, which meant the
 * only way to execute it was through the app's `Stream` model and a
 * serialization compiler plugin. The rules are the product promise -- direct
 * HTTP(S) only, never a magnet, an infoHash, a `.torrent` or a player page --
 * so they live here where the focused JVM suite (`ops/test_finder_logic.py`)
 * can compile and run them directly, and the effectiveness checker uses the
 * same shape when it verifies curated providers.
 *
 * [FinderRules.classifyStream] delegates here, so there is one rule set rather
 * than two that can drift.
 */
object StreamRules {

    const val MAX_FILE_BYTES = 5L * 1024 * 1024 * 1024

    enum class Kind { HLS, DASH, DIRECT }

    /**
     * [kind] is set only for an accepted stream; [rejection] is set only for a
     * refused one. Exactly one of the two is non-null.
     */
    data class Outcome(val kind: Kind? = null, val rejection: String? = null) {
        val playable: Boolean get() = kind != null
    }

    private val MAGNET = Regex("^(magnet:|ed2k:|thunder:)", RegexOption.IGNORE_CASE)
    private val TORRENT_FILE = Regex("""\.torrent(\?|$)""", RegexOption.IGNORE_CASE)
    private val PLAYLIST = Regex("""\.m3u8?$""")
    private val DASH = Regex("""\.mpd$""")
    private val DIRECT_MEDIA = Regex("""\.(mp4|m4v|mov|webm|mkv|avi|ts)$""")
    private val PAGE_PATH = Regex("""/(watch|embed|player|page)/""")

    /**
     * The single classification rule. Order matters: the torrent ban is applied
     * before anything else, so a stream cannot sneak in with an http URL and an
     * infoHash side by side.
     */
    fun classify(
        url: String?,
        infoHash: String? = null,
        nzbUrl: String? = null,
        ytId: String? = null,
        externalUrl: String? = null,
        notWebReady: Boolean = false,
        sizeBytes: Long = 0L
    ): Outcome {
        if (!infoHash.isNullOrBlank()) return Outcome(rejection = "torrent-only")
        if (!nzbUrl.isNullOrBlank()) return Outcome(rejection = "usenet-only")
        if (!ytId.isNullOrBlank()) return Outcome(rejection = "youtube-only")
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty() && !externalUrl.isNullOrBlank()) return Outcome(rejection = "external-page")
        if (trimmed.isEmpty()) return Outcome(rejection = "no-url")
        if (MAGNET.containsMatchIn(trimmed)) return Outcome(rejection = "magnet")
        if (TORRENT_FILE.containsMatchIn(trimmed)) return Outcome(rejection = "torrent-file")
        if (notWebReady) return Outcome(rejection = "not-web-ready")
        if (sizeBytes > MAX_FILE_BYTES) return Outcome(rejection = "oversize")
        // ExoPlayer only speaks http(s); anything else is not a stream here.
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return Outcome(rejection = "unsupported-scheme")
        }
        val path = trimmed.substringBefore('?').substringBefore('#').lowercase()
        return when {
            PLAYLIST.containsMatchIn(path) -> Outcome(kind = Kind.HLS)
            DASH.containsMatchIn(path) -> Outcome(kind = Kind.DASH)
            DIRECT_MEDIA.containsMatchIn(path) -> Outcome(kind = Kind.DIRECT)
            // Extensionless is fine for a CDN; a page is not a stream.
            PAGE_PATH.containsMatchIn(path) -> Outcome(rejection = "page-not-stream")
            else -> Outcome(kind = Kind.DIRECT)
        }
    }

    /** True when the URL path does not end in a media or playlist extension. */
    fun isExtensionless(url: String?): Boolean {
        val path = url.orEmpty().trim().substringBefore('?').substringBefore('#').lowercase()
        if (path.isEmpty()) return false
        return !(PLAYLIST.containsMatchIn(path) || DASH.containsMatchIn(path) || DIRECT_MEDIA.containsMatchIn(path))
    }
}
