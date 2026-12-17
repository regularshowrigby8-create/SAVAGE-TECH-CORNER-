package dev.nova.tv.finder

/**
 * Candidate weights applied BEFORE a candidate spends verify budget.
 *
 * The verify queue used to be ordered by star count alone, so Torrentio
 * clones and configuration-required addons consumed the first wave and the one
 * keyless direct-HTTP source was reached late or not at all. The weights below
 * put what can actually play first; the engine then verifies in this order and
 * stops once enough playable streams exist.
 *
 * Pure, so the ordering is executed by `ops/test_finder_logic.py`.
 */
object CandidateScorer {

    /** Needs the viewer's own key/account (`configurationRequired`) to answer. */
    const val CONFIG_REQUIRED = -100
    /** Manifest declares only the `stream` resource and no torrent token in its name. */
    const val STREAM_ONLY = 20
    /** This source base has produced a stream that actually played before. */
    const val PREVIOUSLY_PLAYABLE = 50
    /** Present in [CuratedHttpSources.MANIFEST_BASES]. */
    const val CURATED = 100
    /** Stars are log-scaled and capped so a famous torrent index cannot outrank a curated source. */
    const val STAR_CAP = 30

    /** log10(1 + stars) * 10, capped at [STAR_CAP]; 0 for no stars. */
    fun starsScore(stars: Int): Int {
        if (stars <= 0) return 0
        val scaled = (kotlin.math.log10(1.0 + stars) * 10.0).toInt()
        return scaled.coerceIn(0, STAR_CAP)
    }

    /**
     * Score one candidate. `baseUrl` is checked against [CuratedHttpSources] and
     * [RedundantNames] here as well, so a torrent-only manifest that slipped
     * past an earlier filter still sorts to the very bottom instead of first.
     */
    fun score(
        name: String?,
        baseUrl: String?,
        stars: Int = 0,
        configRequired: Boolean = false,
        streamOnly: Boolean = false,
        curated: Boolean = CuratedHttpSources.isCurated(baseUrl),
        previouslyPlayable: Boolean = false
    ): Int {
        var score = 0
        if (configRequired) score += CONFIG_REQUIRED
        if (curated) score += CURATED
        if (previouslyPlayable) score += PREVIOUSLY_PLAYABLE
        val torrentish = (name.orEmpty() + " " + baseUrl.orEmpty()).lowercase().let { text ->
            "torrent" in text || "magnet" in text || "jackett" in text
        }
        if (streamOnly && !torrentish) score += STREAM_ONLY
        score += starsScore(stars)
        if (RedundantNames.isRedundant(name, baseUrl)) score += CONFIG_REQUIRED
        return score
    }

    /** Stable descending order: score first, then curated, then stars, then name. */
    fun <T> order(items: List<T>, key: (T) -> Int): List<T> =
        items.map { it to key(it) }
            .sortedWith(compareByDescending<Pair<T, Int>> { it.second }.thenBy { it.first.hashCode() })
            .map { it.first }

    /** Verify this many playable streams, then stop spending the budget. */
    const val TARGET_PLAYABLE = 8
}
