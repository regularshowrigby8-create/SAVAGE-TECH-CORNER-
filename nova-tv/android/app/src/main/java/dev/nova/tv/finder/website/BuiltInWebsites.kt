package dev.nova.tv.finder.website

/**
 * Built-in streaming-site sources: the top of FMHY's video directory
 * (https://fmhy.net - a curated index of streaming sites), in FMHY's
 * quality order, one entry per site (mirrors deduped). These are real
 * index sites: Nova searches them by title like any saved website, then
 * extracts the playable media from the matched watch page.
 *
 * Removal tombstones live in LibraryStore (by [hostKey]); a site the
 * viewer adds themselves shadows the built-in of the same host. Search
 * templates are derived at search time (homepage scan + common patterns
 * in WebsiteFinder), so entries carry only address + name. Only link
 * targets/names are reproduced here.
 */
object BuiltInWebsites {

    private val ENTRIES: List<Pair<String, String>> = listOf(
        "https://bingebox.st" to "BingeBox",
        "https://vumeto.live" to "Vumeto",
        "https://7movies.mn" to "7Movies",
        "https://catflix.mov" to "Catflix",
        "https://popcornmovies.st" to "PopcornMovies",
        "https://atlantic.st" to "Atlantic",
        "https://fprime.at" to "fprime",
        "https://shuttletv.pk" to "ShuttleTV",
        "https://sweetfox.st" to "SweetFox",
        "https://111flix.net" to "111flix",
        "https://flystream.net" to "FlyStream",
        "https://cinelite.st" to "CineLite",
        "https://vivarium.st" to "Vivarium",
        "https://sinya.st" to "Sinya",
        "https://arrowtv.net" to "ArrowTV",
        "https://cinezo.st" to "Cinezo",
        "https://flikhub.net" to "Flikhub",
        "https://cinejoy.pk" to "Cinejoy",
        "https://movy.sc" to "Movy",
        "https://cuebox.tv" to "Cuebox",
        "https://rivestream.app" to "Rivestream",
        "https://watch.corsflix.net" to "CorsFlix",
        "https://flixer.gd" to "Flixer",
        "https://rivo.st" to "RIVO",
        "https://hdtoday.com.tr" to "HDToday"
    )

    fun sites(): List<SavedWebsite> = ENTRIES.map { (url, name) -> SavedWebsite(url, name) }

    /** Tombstone/shadow key: scheme-less host, lower-case. */
    fun hostKey(url: String): String = url.trim().lowercase()
        .substringAfter("://").substringBefore('/').substringBefore('?').trimEnd('/')
}
