package dev.nova.tv.finder

import dev.nova.tv.data.model.MetaPreview

/**
 * The one canonical identity a catalogue title carries into server
 * resolution (§51). Before this, identity was re-derived ad hoc at every
 * call site (`meta.moviedbId ?: meta.id.removePrefix("tmdb:")`,
 * `meta.year`, `meta.id.substringBefore(':')` as a fake IMDb id), so the
 * same title arriving as `tt…` from one addon and `tmdb:…` from another
 * produced different direct-source keys, lost years, and skipped the
 * ID-addressed servers for the whole visit.
 *
 * Server code reads identity ONLY from here.
 */
data class CatalogueIdentity(
    val rawId: String,
    val type: String,
    val title: String,
    val year: String,
    val imdbId: String?,
    val tmdbId: Long?,
    val season: Int,
    val episode: Int
) {
    val isSeries: Boolean get() = type == "series"

    private val episodeSuffix: String
        get() = if (isSeries) {
            ":s${season.coerceAtLeast(1)}e${episode.coerceAtLeast(1)}"
        } else {
            ""
        }

    /** New stable key. Type is included because TMDB movie/TV IDs are separate namespaces. */
    val canonicalKey: String
        get() = when {
            tmdbId != null -> "tmdb:$type:$tmdbId"
            imdbId != null -> "imdb:$imdbId"
            else -> "raw:$type:$rawId"
        } + episodeSuffix

    /** Canonical key plus every key older builds may have saved under. */
    val legacyKeys: Set<String>
        get() = buildSet {
            add(canonicalKey)
            listOfNotNull(
                tmdbId?.toString(),
                imdbId,
                rawId,
                rawId.removePrefix("tmdb:")
            ).forEach { add(it + episodeSuffix) }
        }

    /** Changes when a later metadata load gives servers something new to work with. */
    val fingerprint: String
        get() = listOf(
            canonicalKey,
            title.trim().lowercase(),
            year,
            tmdbId?.toString().orEmpty(),
            imdbId.orEmpty()
        ).joinToString("|")

    val titleVariants: List<String>
        get() = listOf(
            title,
            title.replace(Regex("""\s*\(\d{4}\)\s*$"""), ""),
            title.replace("&", "and")
        ).map { it.trim() }.filter { it.isNotBlank() }.distinct()

    fun mergedWith(other: CatalogueIdentity): CatalogueIdentity = copy(
        rawId = rawId.ifBlank { other.rawId },
        title = title.ifBlank { other.title },
        year = year.ifBlank { other.year },
        imdbId = imdbId ?: other.imdbId,
        tmdbId = tmdbId ?: other.tmdbId
    )

    companion object {
        private val IMDB = Regex("""\btt\d{6,}\b""", RegexOption.IGNORE_CASE)
        private val YEAR = Regex("""\b(19\d{2}|20\d{2})\b""")

        fun from(meta: MetaPreview, season: Int, episode: Int): CatalogueIdentity {
            val type = if (meta.isSeries) "series" else "movie"
            val imdb = IMDB.find(meta.id)?.value?.lowercase()
            // A pure numeric catalogue ID is not assumed to be TMDB. Only
            // moviedb_id or an explicit tmdb: ID counts; guessing one from
            // the title would point ID-addressed servers at the wrong film.
            val tmdb = meta.moviedbId
                ?: meta.id.removePrefix("tmdb:").toLongOrNull()
                    .takeIf { meta.id.startsWith("tmdb:") }
            val rawId = when {
                imdb != null -> imdb
                tmdb != null -> "tmdb:$tmdb"
                else -> meta.id
            }
            val year = listOf(meta.year, meta.releaseInfo)
                .firstNotNullOfOrNull { value ->
                    value?.let { YEAR.find(it)?.value }
                }.orEmpty()

            return CatalogueIdentity(
                rawId = rawId,
                type = type,
                title = meta.name.trim(),
                year = year,
                imdbId = imdb,
                tmdbId = tmdb,
                season = if (type == "series") season.coerceAtLeast(1) else 0,
                episode = if (type == "series") episode.coerceAtLeast(1) else 0
            )
        }
    }
}

/** Merge catalogue preview + full metadata field by field. Never replace one with the other. */
fun MetaPreview.mergedWith(full: MetaPreview): MetaPreview = copy(
    id = id.ifBlank { full.id },
    type = type.ifBlank { full.type },
    name = name.ifBlank { full.name },
    poster = poster ?: full.poster,
    background = background ?: full.background,
    logo = logo ?: full.logo,
    year = year ?: full.year,
    description = description.ifBlank { full.description },
    genres = genres.ifEmpty { full.genres },
    imdbRating = imdbRating ?: full.imdbRating,
    moviedbId = moviedbId ?: full.moviedbId,
    trailerStreams = trailerStreams.ifEmpty { full.trailerStreams },
    runtime = runtime ?: full.runtime,
    releaseInfo = releaseInfo ?: full.releaseInfo,
    country = country ?: full.country,
    language = language ?: full.language,
    videos = full.videos.ifEmpty { videos }
)

/**
 * De-duplicate catalogue rows/search results by identity aliases: the same
 * title arriving as `tt…` and `tmdb:…` merges into one item instead of two
 * catalogue identities with two different server caches. (§51 — placed
 * here rather than in CatalogRepository so it is unit-testable pure logic;
 * behaviour identical to the spec's version, comparing series-ness rather
 * than the raw type string so "tv"/"series" spellings also merge.)
 */
internal fun mergeIdentityAware(items: List<MetaPreview>): List<MetaPreview> {
    val out = mutableListOf<MetaPreview>()
    for (item in items) {
        val itemIdentity = CatalogueIdentity.from(item, 1, 1)
        val index = out.indexOfFirst { existing ->
            val existingIdentity = CatalogueIdentity.from(existing, 1, 1)
            existing.isSeries == item.isSeries && (
                existing.id == item.id ||
                    (existingIdentity.tmdbId != null &&
                        existingIdentity.tmdbId == itemIdentity.tmdbId) ||
                    (existingIdentity.imdbId != null &&
                        existingIdentity.imdbId == itemIdentity.imdbId)
                )
        }
        if (index >= 0) {
            out[index] = out[index].mergedWith(item)
        } else {
            out += item
        }
    }
    return out
}
