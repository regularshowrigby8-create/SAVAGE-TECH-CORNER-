package dev.nova.tv.finder.streamflix.models

/**
 * Streamflix's playback contracts, ported 1:1 (§58). Nova previously
 * resolved embed pages to a bare (url, referer) pair and dropped
 * subtitles + request headers on the floor; Streamflix's model carries
 * them with the source, and its `Server` caches the extracted [Video]
 * so a picked server is extracted once per title open.
 *
 * Parcelize dropped (Nova never parcels these); fields otherwise match
 * upstream `models/Video.kt`.
 */
data class Video(
    val source: String,
    val subtitles: List<Subtitle> = listOf(),
    val headers: Map<String, String>? = null,
    val type: String? = null,
    val extraBuffering: Boolean = false,
    val useServerSubtitleSetting: Boolean = false,
    val maintainToken: Boolean = false,
    /** True when the upstream CDN rejects Referer/Origin/browser UA headers (e.g. VidLink hakunaymatata). */
    val bareHeaders: Boolean = false
) {
    sealed class Type {
        data class Movie(
            val id: String,
            val title: String,
            val releaseDate: String,
            val imdbId: String?,
        ) : Type()

        data class Episode(
            val id: String,
            val number: Int,
            val tvShow: TvShow,
            val season: Season,
        ) : Type() {
            data class TvShow(
                val id: String,
                val title: String,
                val releaseDate: String?,
                val imdbId: String?,
            )

            data class Season(
                val number: Int,
                val title: String? = null,
            )
        }
    }

    data class Subtitle(
        val label: String,
        val file: String,
        var default: Boolean = false,
        val initialDefault: Boolean = false
    )

    data class Server(
        val id: String,
        val name: String,
        val src: String = "",
    ) {
        /** Cached extraction: set by the provider after the first resolve. */
        var video: Video? = null
    }
}
