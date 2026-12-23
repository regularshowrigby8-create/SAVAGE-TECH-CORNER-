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
 *
 * §53 adds the hybrid doc's fuzzy fallback: after exact-alias merging,
 * rows that still carry no shared alias merge when their normalized
 * titles are Jaro-Winkler-close inside small year|series|first-letter
 * buckets — never when both rows already have TMDB ids (different ids
 * are different works, however similar the titles read).
 */
internal fun mergeIdentityAware(items: List<MetaPreview>): List<MetaPreview> {
    val exact = mutableListOf<MetaPreview>()
    for (item in items) {
        val itemIdentity = CatalogueIdentity.from(item, 1, 1)
        val index = exact.indexOfFirst { existing ->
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
            exact[index] = exact[index].mergedWith(item)
        } else {
            exact += item
        }
    }
    return fuzzyMerge(exact)
}

/** Doc-style fuzzy pass over the exact-merged rows (see [mergeIdentityAware]). */
private fun fuzzyMerge(items: List<MetaPreview>): List<MetaPreview> {
    if (items.size < 2) return items
    val parent = IntArray(items.size) { it }
    fun find(x: Int): Int {
        var root = x
        while (parent[root] != root) root = parent[root]
        var cur = x
        while (parent[cur] != cur) {
            val next = parent[cur]
            parent[cur] = root
            cur = next
        }
        return root
    }
    fun union(a: Int, b: Int) {
        val ra = find(a)
        val rb = find(b)
        if (ra != rb) parent[rb] = ra
    }
    val identities = items.map { CatalogueIdentity.from(it, 1, 1) }
    val normalized = identities.map { normalizeTitleForMatch(it.title) }
    val buckets = items.indices.groupBy { i ->
        val id = identities[i]
        listOf(
            id.year,
            if (id.isSeries) "series" else "movie",
            normalized[i].firstOrNull()?.toString().orEmpty()
        ).joinToString("|")
    }
    for (bucket in buckets.values) {
        if (bucket.size < 2 || bucket.size > 400) continue
        for (a in bucket.indices) {
            for (b in a + 1 until bucket.size) {
                val left = identities[bucket[a]]
                val right = identities[bucket[b]]
                if (left.tmdbId != null && right.tmdbId != null) continue
                if (left.imdbId != null && right.imdbId != null) continue
                if (left.year.isNotBlank() && right.year.isNotBlank() &&
                    left.year != right.year
                ) continue
                val score = jaroWinkler(normalized[bucket[a]], normalized[bucket[b]])
                if (score >= 0.94) union(bucket[a], bucket[b])
            }
        }
    }
    val groups = items.indices.groupBy { find(it) }
    if (groups.size == items.size) return items
    val out = mutableListOf<MetaPreview>()
    val seenRoots = HashSet<Int>()
    for (i in items.indices) {
        val root = find(i)
        if (!seenRoots.add(root)) continue
        var merged = items[i]
        for (j in groups.getValue(root)) {
            if (j != i) merged = merged.mergedWith(items[j])
        }
        out += merged
    }
    return out
}

/** Hybrid-doc title normalization: strip diacritics/articles/punctuation. */
internal fun normalizeTitleForMatch(raw: String): String {
    val withoutMarks = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
    return withoutMarks
        .lowercase()
        .replace("&", " and ")
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim()
        .removePrefix("the ")
        .removePrefix("a ")
        .removePrefix("an ")
        .replace(Regex("\\s+"), " ")
        .trim()
}

/** Jaro-Winkler similarity (prefix-boosted Jaro), the doc's fuzzy metric. */
internal fun jaroWinkler(a: String, b: String): Double {
    if (a == b) return 1.0
    if (a.isEmpty() || b.isEmpty()) return 0.0
    val matchDistance = maxOf(a.length, b.length) / 2 - 1
    if (matchDistance < 0) return 0.0
    val aMatches = BooleanArray(a.length)
    val bMatches = BooleanArray(b.length)
    var matches = 0
    for (i in a.indices) {
        val start = maxOf(0, i - matchDistance)
        val end = minOf(i + matchDistance + 1, b.length)
        for (j in start until end) {
            if (!bMatches[j] && a[i] == b[j]) {
                aMatches[i] = true
                bMatches[j] = true
                matches++
                break
            }
        }
    }
    if (matches == 0) return 0.0
    var transpositions = 0
    var k = 0
    for (i in a.indices) {
        if (!aMatches[i]) continue
        while (!bMatches[k]) k++
        if (a[i] != b[k]) transpositions++
        k++
    }
    val jaro = (matches.toDouble() / a.length +
        matches.toDouble() / b.length +
        (matches - transpositions / 2).toDouble() / matches) / 3.0
    if (jaro <= 0.7) return jaro
    var prefix = 0
    val maxPrefix = minOf(4, minOf(a.length, b.length))
    while (prefix < maxPrefix && a[prefix] == b[prefix]) prefix++
    return jaro + prefix * 0.1 * (1.0 - jaro)
}
