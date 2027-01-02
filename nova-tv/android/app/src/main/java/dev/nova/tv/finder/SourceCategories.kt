package dev.nova.tv.finder

import dev.nova.tv.data.model.Stream

/**
 * Cleanly separates source-selection categories without changing the ranked
 * order or failover indices used by [NovaPlayer].
 *
 *  - [ADDED_WEBSITES] (`website:site:*`): websites explicitly added by the user.
 *  - [IMPORTED_LINKS] (`website:direct:*`): direct links pasted/imported for a title.
 *  - [SERVERS] (everything else): bundled/dynamic/registry native servers and addons.
 */
enum class SourceCategory(val label: String, val badge: String) {
    ADDED_WEBSITES("Added websites", "Website"),
    IMPORTED_LINKS("Imported links", "Link"),
    SERVERS("Servers", "Server")
}

object SourceCategories {

    fun categoryOf(stream: Stream): SourceCategory {
        val group = stream.behaviorHints?.bingeGroup.orEmpty()
        return when {
            group.startsWith("website:site:") -> SourceCategory.ADDED_WEBSITES
            group.startsWith("website:direct:") -> SourceCategory.IMPORTED_LINKS
            else -> SourceCategory.SERVERS
        }
    }

    /**
     * Groups indexed streams into display sections:
     *  - Added websites (separate section from Servers)
     *  - Imported links (separate section from Servers)
     *  - Servers (sub-divided by DualAudio lane when dual-audio streams exist)
     *
     * Every entry preserves its original index into [streams] so tapping any
     * row calls `viewModel.play(originalIndex)` accurately.
     */
    fun sections(streams: List<Stream>): List<Pair<String, List<Pair<Int, Stream>>>> {
        val result = ArrayList<Pair<String, List<Pair<Int, Stream>>>>()
        val addedSites = ArrayList<Pair<Int, Stream>>()
        val directLinks = ArrayList<Pair<Int, Stream>>()
        val serverIndexed = ArrayList<Pair<Int, Stream>>()

        streams.forEachIndexed { idx, s ->
            when (categoryOf(s)) {
                SourceCategory.ADDED_WEBSITES -> addedSites += idx to s
                SourceCategory.IMPORTED_LINKS -> directLinks += idx to s
                SourceCategory.SERVERS -> serverIndexed += idx to s
            }
        }

        if (addedSites.isNotEmpty()) {
            result += SourceCategory.ADDED_WEBSITES.label to addedSites
        }
        if (directLinks.isNotEmpty()) {
            result += SourceCategory.IMPORTED_LINKS.label to directLinks
        }
        if (serverIndexed.isNotEmpty()) {
            val dual = serverIndexed.filter { DualAudio.hasEnglishPlusOther(it.second) }
            val standard = serverIndexed.filterNot { DualAudio.hasEnglishPlusOther(it.second) }
            if (dual.isNotEmpty()) {
                result += "Servers · Dual Audio" to dual
            }
            if (standard.isNotEmpty()) {
                result += SourceCategory.SERVERS.label to standard
            }
        }
        return result
    }
}
