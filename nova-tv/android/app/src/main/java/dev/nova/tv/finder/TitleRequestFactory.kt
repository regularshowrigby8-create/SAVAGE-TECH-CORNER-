package dev.nova.tv.finder

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.player.StreamRanker

/**
 * Builds a title request from the exact catalogue card the viewer opened.
 *
 * A meta endpoint may enrich a preview, but it must not redirect a search to a
 * different id, type, or display name. Those three identity fields always come
 * from [clicked]; non-identity metadata can be filled from [resolvedMeta].
 */
object TitleRequestFactory {
    fun fromClickedTitle(
        clicked: MetaPreview,
        resolvedMeta: MetaPreview? = null,
        season: Int = 0,
        episode: Int = 0,
        finders: Set<FinderKind> = FinderKind.entries.toSet(),
        preferDualAudio: Boolean = false,
        preferredQuality: String = StreamRanker.DEFAULT_QUALITY
    ): TitleRequest {
        val resolved = resolvedMeta ?: clicked
        val lockedMeta = resolved.copy(
            id = clicked.id,
            type = clicked.type,
            name = clicked.name,
            year = clicked.year ?: resolved.year
        )
        return TitleRequest(
            meta = lockedMeta,
            season = if (clicked.isSeries) season.coerceAtLeast(1) else 0,
            episode = if (clicked.isSeries) episode.coerceAtLeast(1) else 0,
            finders = finders,
            preferDualAudio = preferDualAudio,
            preferredQuality = preferredQuality
        )
    }
}
