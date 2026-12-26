package dev.nova.tv.finder

/**
 * The local activity announcer for extraction work.
 *
 * Deliberately NOT a model: no API key, no network, no weights to ship.
 * It's a small rotating template bank — each event picks the next variant
 * in rotation, so a three-minute directory sweep doesn't repeat one dull
 * line fifty times, and every summary states plainly what happened and
 * how many servers/sites/streams were involved. Pure functions of their
 * counts, so the wording is unit-testable (FinderNarratorTest).
 *
 * Lines reach the UI through `SourceEngine.activityListener` (extraction
 * legs) and direct `narrate()` calls in the ViewModel (Title finder
 * phases); they land in the Sources screen's Activity section.
 */
object FinderNarrator {

    private var tick = 0

    @Synchronized
    private fun variant(vararg lines: String): String {
        val line = lines[tick % lines.size]
        tick++
        return line
    }

    private fun plural(n: Int, one: String, many: String): String = if (n == 1) one else many

    // -- site discovery sweep --------------------------------------------------

    fun discoverStart(): String = variant(
        "Crawling the streaming-site directories for live servers…",
        "Sweeping the site indexes — fresh servers incoming…",
        "Sending the crawlers out to map what's actually live…"
    )

    fun discoverSummary(newSites: Int, verified: Int): String =
        if (newSites == 0) variant(
            "Directory sweep done: $verified site(s) checked, nothing new to save.",
            "Sweep complete — $verified verified, your site list was already current."
        ) else variant(
            "Directory sweep saved $newSites new site(s) from $verified verified candidate(s). " +
                "They're under Added by you now.",
            "Crawl finished: $newSites fresh server site(s) added (of $verified verified)."
        )

    // -- native TMDB-id provider import ----------------------------------------

    fun nativeStart(title: String): String = variant(
        "Asking the built-in servers about '$title'…",
        "Knocking on the native providers for '$title'…",
        "Checking VidFast, VidLink and friends for '$title'…"
    )

    fun nativeHit(provider: String, streams: Int): String = variant(
        "$provider handed over ${plural(streams, "a playable stream", "$streams playable streams")}.",
        "$provider delivered ${plural(streams, "1 working stream", "$streams working streams")}.",
        "$provider came through with ${plural(streams, "a stream", "$streams streams")}."
    )

    fun nativeDrop(provider: String): String = variant(
        "$provider's link didn't serve media, so it was skipped.",
        "$provider handed over something unplayable — skipped."
    )

    fun nativeSummary(imported: Int, providersOk: Int, tried: Int): String = when {
        imported > 0 -> variant(
            "Native servers: $imported direct source(s) imported from $providersOk of $tried providers.",
            "Built-ins delivered: $imported new source(s) from $providersOk provider(s)."
        )
        providersOk > 0 ->
            "Native servers answered ($providersOk provider(s)) but served nothing playable this time."
        else ->
            "Native servers came up empty — $tried checked, none handed over a playable stream."
    }

    // -- catalogue search over saved websites ------------------------------------

    fun searchStart(query: String, sites: Int): String = variant(
        "Searching your ${plural(sites, "website", "$sites websites")} for '$query'…",
        "Asking your saved sites about '$query'…"
    )

    fun searchSummary(sites: Int, hits: Int): String = when {
        hits > 0 -> variant(
            "Found $hits playable match${plural(hits, "", "es")} across your websites.",
            "Your websites coughed up $hits playable hit(s)."
        )
        else -> "No playable matches on your websites for that one."
    }

    // -- paste-a-link extraction --------------------------------------------------

    fun pasteStart(): String = variant(
        "Unpacking that link to find its servers…",
        "Peeling the page apart for playable streams…"
    )

    fun pasteSummary(streams: Int): String = when {
        streams > 0 -> variant(
            "Extracted ${plural(streams, "1 server stream", "$streams server streams")} from that link.",
            "That link gave up $streams playable stream(s)."
        )
        else -> "That link didn't hand over any playable streams."
    }

    // -- Details Title finder (whole run) -----------------------------------------

    fun titleFinderStart(title: String): String = variant(
        "Title finder sweeping addons, sites and servers for '$title'…",
        "Full hunt on for '$title' — every source type, one pass…"
    )

    fun titleFinderSitesLine(newSites: Int): String =
        if (newSites > 0) "Directory sweep added $newSites new site(s) to your sources."
        else "Directory sweep finished — no new sites found."

    fun titleFinderSummary(title: String, imported: Int, sourcesNow: Int): String = when {
        sourcesNow == 0 -> variant(
            "Title finder came up empty for '$title' — no playable sources anywhere yet.",
            "Nothing playable surfaced for '$title'. Try again later or paste a link."
        )
        imported > 0 -> variant(
            "Title finder finished for '$title': $sourcesNow playable source(s) ready, " +
                "$imported newly imported from the native servers.",
            "'$title' is covered: $sourcesNow source(s) lined up, $imported fresh from built-in servers."
        )
        else -> variant(
            "Title finder finished for '$title': $sourcesNow playable source(s) ready.",
            "'$title' sorted — $sourcesNow playable source(s) on the board."
        )
    }
}
