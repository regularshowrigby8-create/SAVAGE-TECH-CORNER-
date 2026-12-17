package dev.nova.tv.finder

/**
 * The one structured line per title the Sources screen cannot show in full.
 *
 * "No sources" was the whole story a viewer (and a bug report) got; the
 * effectiveness plan asks for a single machine-readable line per title with
 * the tally, the dominant rejection reasons, the per-route status and the
 * latency to the first playable stream. Pure string building, so the format is
 * pinned by `ops/test_finder_logic.py`; the Android call site is one
 * `android.util.Log.i(TAG, line)` in [SourceEngine].
 */
object FinderLog {
    const val TAG = "NovaFinder"

    /** `a=1 b=2` with blanks dropped, for the short key=value fields. */
    private fun kv(vararg pairs: Pair<String, Any?>): String =
        pairs.filter { it.second != null && it.second.toString().isNotEmpty() }
            .joinToString(" ") { "${it.first}=${it.second}" }

    /**
     * Example:
     * `title=tt0111161 type=movie finders=STREMIO,TITLE tally="Checked 52 sources
     * · 3 playable · 41 torrent" playable=3 checked=52 reasons=torrent=41,setup=6
     * routes=A: ok · B: empty · C: skipped · D: ok firstPlayableMs=1240 elapsedMs=8110 installed=1`
     */
    fun titleLine(
        titleId: String,
        type: String,
        finders: Collection<String>,
        tally: FilterTally,
        routes: List<RouteStatus>,
        firstPlayableMs: Long = -1,
        elapsedMs: Long = 0,
        installed: Int = 0,
        streams: Int = 0
    ): String {
        val finderList = finders.map { it.uppercase() }.sorted().joinToString(",")
        val reasons = tally.topReasons(5)
        val first = if (firstPlayableMs >= 0) "${firstPlayableMs}ms" else "none"
        return kv(
            "title" to titleId.ifBlank { "unknown" },
            "type" to type.ifBlank { "unknown" },
            "finders" to finderList,
            "tally" to "\"${tally.summary()}\"",
            "playable" to tally.playable,
            "checked" to tally.candidates,
            "streams" to streams,
            "reasons" to if (reasons.isEmpty()) "none" else reasons,
            "routes" to RouteStatus.line(routes),
            "firstPlayableMs" to first,
            "elapsedMs" to elapsedMs,
            "installed" to installed
        )
    }
}
