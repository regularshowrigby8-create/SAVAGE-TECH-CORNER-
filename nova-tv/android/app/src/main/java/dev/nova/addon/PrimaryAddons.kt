package dev.nova.addon

import dev.nova.tv.finder.SourceDoctrine

/**
 * The addon sources that lead every run, hardcoded on purpose.
 *
 * The 21:15 trace ended every single first frame in an addon row: Eclipsia, the
 * Eclipsia-backed auto-scraper, Abyssus and the flix-dlp providers. Not one came
 * from a native "server family". So the addon lane stops being a discovery pool
 * that occasionally finds something and becomes the main source, with two
 * hardcoded primaries:
 *
 *  1. **Eclipsia** — a Nuvio plugin repository (52 providers: Vidrock, VidBolt,
 *     VidLink, VidFast, VidNest, VixSrc, KissKH, AnimeWorld …). It is registered
 *     as a *plugin registry*, because that is what it actually publishes: real
 *     `getStreams()` scrapers, one per provider, maintained upstream. Running it
 *     through the Stremio-addon shape would be the same mistake as before —
 *     pointing an addon loader at a file that is not an addon manifest.
 *  2. **The auto-scraper** — a Stremio-format addon that downloads Eclipsia's
 *     scraper bundle and runs it server-side, so it answers in addon shape and
 *     can be installed like any other row. This is the one that has to be able
 *     to answer in <1.5 s even when the phone cannot run JS plugins.
 *
 * Both are pinned: they sort ahead of every other addon and they cannot be
 * removed by a reset, because a reset that deletes the only sources that work is
 * the bug, not the fix.
 */
object PrimaryAddons {

    /** Eclipsia plugin repository (Nuvio `scrapers` manifest, verified live). */
    const val ECLIPSIA_REPO = "https://plugin.eclipsia.dpdns.org/manifest.json"

    /** Eclipsia's own Stremio-shaped endpoint, tried as an addon row. */
    const val ECLIPSIA_ADDON = "https://eclipsia.dpdns.org/manifest.json"

    /** Stremio addon that runs Eclipsia's scraper bundle server-side. */
    const val AUTO_SCRAPER = "https://nuvio-stremio-addon-nine.vercel.app/manifest.json"

    /** A second auto-scraper deployment, same bundle, different host. */
    const val AUTO_SCRAPER_ALT = "https://nuvio-bridge-omega.vercel.app/manifest.json"

    /**
     * Rows that are always installed, in this order. `manifestUrl` is the one
     * the addon lane calls; the plugin entry is deliberately *not* here.
     */
    val pinned: List<BundledAddon> = listOf(
        BundledAddon(
            id = "auto-scraper",
            name = "Auto-Scraper (Eclipsia bundle)",
            category = "http_streams",
            manifestUrl = AUTO_SCRAPER,
            base = AUTO_SCRAPER.removeSuffix("/manifest.json"),
            description = "Eclipsia's 52-provider scraper bundle, run server-side. " +
                "Answers in addon shape, so it works when the JS plugin lane cannot.",
            providesStreams = true,
            source = "primary",
            score = 100,
            removable = false
        ),
        BundledAddon(
            id = "auto-scraper-alt",
            name = "Auto-Scraper (mirror)",
            category = "http_streams",
            manifestUrl = AUTO_SCRAPER_ALT,
            base = AUTO_SCRAPER_ALT.removeSuffix("/manifest.json"),
            description = "Second deployment of the same scraper bundle; used when the first is cold.",
            providesStreams = true,
            source = "primary",
            score = 98,
            removable = false
        ),
        BundledAddon(
            id = "eclipsia",
            name = "Eclipsia",
            category = "http_streams",
            manifestUrl = ECLIPSIA_ADDON,
            base = ECLIPSIA_ADDON.removeSuffix("/manifest.json"),
            description = "Eclipsia's own Stremio endpoint: VidBolt, Vidrock, VidLink, VidFast, VixSrc.",
            providesStreams = true,
            source = "primary",
            score = 96,
            removable = false
        )
    )

    /** Ids that a reset / bulk-remove must never delete. */
    val pinnedIds: Set<String> = pinned.map { it.id }.toSet()

    fun isPinned(id: String, manifestUrl: String = ""): Boolean {
        if (id in pinnedIds) return true
        if (SourceDoctrine.isPinnedAddon(id, manifestUrl)) return true
        return pinned.any { it.manifestUrl.equals(manifestUrl.trim(), ignoreCase = true) }
    }

    /**
     * Repositories that are always registered in the plugin/pool lane so their
     * providers run through the real extractor path.
     */
    val registries: List<Pair<String, String>> = listOf(
        ECLIPSIA_REPO to "Eclipsia"
    )

    /** Extra live addon rows installed when the curated-seed option is on. */
    val curated: List<String> = listOf(
        "https://v3-cinemeta.strem.io/manifest.json",
        "https://webstreamr.hayd.uk/manifest.json",
        "https://flixnest.app/flix-streams/manifest.json",
        "https://sootiofortheweebs.midnightignite.me/manifest.json",
        "https://vidsrc-api-stremio.vercel.app/manifest.json"
    )
}
