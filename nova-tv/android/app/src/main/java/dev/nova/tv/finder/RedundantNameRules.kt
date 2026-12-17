package dev.nova.tv.finder

/**
 * Whole-token matching for the providers Nova refuses to use.
 *
 * The old rule was `REDUNDANT_NAMES.any { it in haystack }` -- a raw substring
 * test over name + host. That is how a legitimate addon whose name merely
 * contains a banned word (for example `nontorrent`) was dropped without a
 * trace. The fix is to tokenise on non-alphanumeric boundaries and match whole
 * tokens, keeping a short phrase list only for genuinely multi-word names.
 *
 * Deliberately no Android and no model types: this is executed directly by
 * `ops/test_finder_logic.py` so the precision fix is proven, not assumed.
 * [FinderRules.isRedundantSource] delegates here.
 */
object RedundantNames {

    /** Whole tokens that name a torrent index, an archive mirror or a setup-only front-end. */
    val TOKENS: Set<String> = setOf(
        // Torrent indexes.
        "torrentio", "torrent", "thepiratebay", "1337x", "rarbg", "yts", "nyaa", "eztv",
        "kickass", "limetorrents", "magnetdl", "bitsearch",
        // Internet Archive: removed by request because it answered for every id
        // with a public-domain film that was not the one asked for.
        "internetarchive", "archiveorg",
        // Setup-required VOD / server front-ends.
        "penguplay", "pengu", "jackettio", "jackett", "iptv", "xtream", "xstream",
        "ssiptv", "stbemu", "vavoo", "tivimate"
    )

    /**
     * Multi-word names, matched against the text with separators collapsed to
     * single spaces. Kept short: every phrase here is one somebody wrote in
     * prose, not a fragment that happens to appear inside another word.
     */
    val PHRASES: List<String> = listOf(
        "pirate bay",
        "internet archive",
        "archive org",
        "ia archive",
        "pengu play",
        "stb emu",
        "ott navigator",
        "smart iptv",
        "m3u list",
        "playlist loader",
        "requires setup",
        "setup required",
        "configure first",
        "self hosted",
        "login required",
        "account required"
    )

    /** Lower-case alphanumeric tokens; `Torrentio.strem.fun` -> `torrentio`, `strem`, `fun`. */
    fun tokenize(text: String?): List<String> =
        text.orEmpty().lowercase()
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .trim()
            .split(' ')
            .filter { it.isNotEmpty() }

    /** Separators collapsed so a hyphenated or dotted name still matches a phrase. */
    fun normalise(text: String?): String =
        text.orEmpty().lowercase().replace(Regex("""[^a-z0-9]+"""), " ").trim()

    fun isRedundant(name: String?, baseUrl: String? = null): Boolean {
        val tokens = (tokenize(name) + tokenize(baseUrl)).toSet()
        if (tokens.isEmpty()) return false
        val phrases = normalise(name + " " + baseUrl)
        return TOKENS.any { it in tokens } || PHRASES.any { phrase -> phrase in phrases }
    }
}
