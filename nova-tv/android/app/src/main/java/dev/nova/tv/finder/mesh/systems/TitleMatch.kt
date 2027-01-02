package dev.nova.tv.finder.mesh.systems

/**
 * Cheap title verification for catalogue systems that answer with free text.
 *
 * A system that emits without this check produces noise the player then spends a
 * failover on: the 21:15 trace played a Vietnamese Emmy-awards recording and an
 * archive.org trailer under the title "A Knight of the Seven Kingdoms", because a
 * text search always returns *something*.
 */
object TitleMatch {
    private val STOP = setOf(
        "the", "a", "an", "of", "and", "or", "to", "in", "on", "for", "part",
        "season", "series", "tv", "movie", "full", "hd", "1080p", "720p", "4k"
    )

    fun tokens(text: String): Set<String> = text.lowercase()
        .split(Regex("[^a-z0-9]+"))
        .filter { it.length >= 3 && it !in STOP }
        .toSet()

    /** Two shared content words, or one when the title is a single word. */
    fun shares(title: String, candidate: String): Boolean {
        val wanted = tokens(title)
        if (wanted.isEmpty()) return true
        val have = tokens(candidate)
        val hits = wanted.count { it in have }
        return hits >= if (wanted.size == 1) 1 else 2
    }
}
