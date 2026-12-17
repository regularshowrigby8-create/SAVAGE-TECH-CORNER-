package dev.nova.tv.finder

/**
 * Why the candidate pool was thinned, counted instead of hidden.
 *
 * "No sources" on screen was the same message for 47 candidates that were all
 * torrents as for a dead network. Every rejected candidate now lands in
 * exactly one bucket here, and [summary] renders the one line the UI shows:
 *
 *     Checked 52 sources · 3 playable · 41 torrent · 6 need setup · 2 blocked
 *
 * Pure (no Android, no model types) so `ops/test_finder_logic.py` can execute
 * the bucket mapping and the summary format directly.
 */
data class FilterTally(
    val candidates: Int = 0,
    val torrent: Int = 0,
    val authOrConfig: Int = 0,
    val notWebReady: Int = 0,
    val oversize: Int = 0,
    val empty: Int = 0,
    val playable: Int = 0,
    val blockedHost: Int = 0,
    /** Stream named a different title than the one asked for. */
    val titleMismatch: Int = 0,
    /** Same URL + headers already counted. */
    val duplicate: Int = 0,
    /** YouTube-only, external-page, page-not-stream, unsupported scheme, usenet. */
    val other: Int = 0
) {

    /** Count one rejection under the bucket its reason names. */
    fun countRejection(reason: String?): FilterTally = when (reason?.trim()?.lowercase().orEmpty()) {
        "torrent-only", "magnet", "torrent-file", "torrent" -> copy(torrent = torrent + 1)
        "usenet-only", "youtube-only", "external-page", "page-not-stream", "unsupported-scheme", "other",
        "html-page", "unconfirmed-media" -> copy(other = other + 1)
        "not-web-ready" -> copy(notWebReady = notWebReady + 1)
        "oversize" -> copy(oversize = oversize + 1)
        "no-url", "empty", "empty-response", "probe-failed" -> copy(empty = empty + 1)
        "blocked", "rate-limited", "captcha-required", "browser-challenge", "access-denied", "blocked-host" ->
            copy(blockedHost = blockedHost + 1)
        "needs-setup", "config-required", "auth" -> copy(authOrConfig = authOrConfig + 1)
        "timeout", "id-prefix", "wrong-type" -> copy(empty = empty + 1)
        "wrong-title", "title-mismatch" -> copy(titleMismatch = titleMismatch + 1)
        "duplicate" -> copy(duplicate = duplicate + 1)
        else -> copy(other = other + 1)
    }

    /** Count a manifest that needs the viewer's own key/account before it answers. */
    fun countNeedsSetup(): FilterTally = copy(authOrConfig = authOrConfig + 1)

    /** One candidate examined and refused: increments the total and its bucket. */
    fun reject(reason: String?): FilterTally =
        copy(candidates = candidates + 1).countRejection(reason)

    /** One candidate examined and playable. */
    fun playableHit(): FilterTally = copy(candidates = candidates + 1, playable = playable + 1)

    /** One candidate examined that needs configuration before it can answer. */
    fun needsSetup(): FilterTally = copy(candidates = candidates + 1, authOrConfig = authOrConfig + 1)

    fun plus(other: FilterTally): FilterTally = FilterTally(
        candidates = candidates + other.candidates,
        torrent = torrent + other.torrent,
        authOrConfig = authOrConfig + other.authOrConfig,
        notWebReady = notWebReady + other.notWebReady,
        oversize = oversize + other.oversize,
        empty = empty + other.empty,
        playable = playable + other.playable,
        blockedHost = blockedHost + other.blockedHost,
        titleMismatch = titleMismatch + other.titleMismatch,
        duplicate = duplicate + other.duplicate,
        other = other.other
    )

    val rejected: Int
        get() = torrent + authOrConfig + notWebReady + oversize + empty + blockedHost + titleMismatch + other

    /** One line for the UI. Zero buckets are left out; playable is always shown. */
    fun summary(): String {
        val parts = mutableListOf("Checked $candidates sources", "$playable playable")
        if (torrent > 0) parts += "$torrent torrent"
        if (authOrConfig > 0) parts += "$authOrConfig need setup"
        if (blockedHost > 0) parts += "$blockedHost blocked"
        if (notWebReady > 0) parts += "$notWebReady not web ready"
        if (oversize > 0) parts += "$oversize oversize"
        if (empty > 0) parts += "$empty empty"
        if (titleMismatch > 0) parts += "$titleMismatch wrong title"
        if (other > 0) parts += "$other other"
        return parts.joinToString(" · ")
    }

    /** Non-empty rejection buckets, largest first: "torrent=41,setup=6,blocked=2". */
    fun topReasons(limit: Int = 5): String = listOf(
        "torrent" to torrent,
        "setup" to authOrConfig,
        "notWebReady" to notWebReady,
        "oversize" to oversize,
        "empty" to empty,
        "blocked" to blockedHost,
        "titleMismatch" to titleMismatch,
        "other" to other
    ).filter { it.second > 0 }
        .sortedByDescending { it.second }
        .take(limit.coerceAtLeast(1))
        .joinToString(",") { "${it.first}=${it.second}" }

    companion object {
        fun of(reasons: List<String?>): FilterTally =
            reasons.fold(FilterTally(candidates = reasons.size)) { tally, reason -> tally.countRejection(reason) }
    }
}

/** The four independent routes of the backup-routes design. */
enum class RouteId(val label: String) {
    A("Stremio directories"),
    B("GitHub + lists"),
    C("Curated HTTP"),
    D("Websites + servers")
}

/** What one route did for this title. [key] is the word shown in the status line. */
enum class RouteState(val key: String) {
    IDLE("idle"),
    RUNNING("running"),
    OK("ok"),
    EMPTY("empty"),
    ERROR("error"),
    SKIPPED("skipped")
}

/**
 * Per-route outcome: `A: ok/empty/error`, `B:…`, `C:…`, `D:…` as the design
 * requires, so an empty screen can say which lane failed rather than blaming
 * all of them.
 */
data class RouteStatus(
    val route: RouteId,
    val state: RouteState = RouteState.IDLE,
    val playable: Int = 0,
    val candidates: Int = 0,
    val error: String = ""
) {
    /** "A: ok" or "C: error (HTTP 403)". */
    fun label(): String {
        val suffix = error.trim().takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()
        return "${route.name}: ${state.key}$suffix"
    }

    companion object {
        /** "A: ok · B: empty · C: error · D: skipped" in route order. */
        fun line(statuses: List<RouteStatus>): String =
            RouteId.entries.map { id ->
                statuses.firstOrNull { it.route == id }?.let { "${it.route.name}: ${it.state.key}" }
                    ?: "${id.name}: ${RouteState.SKIPPED.key}"
            }.joinToString(" · ")
    }
}
