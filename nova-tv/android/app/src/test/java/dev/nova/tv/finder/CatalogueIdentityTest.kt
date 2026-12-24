package dev.nova.tv.finder

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.data.model.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §51: one canonical identity for server resolution; preview+full merge. */
class CatalogueIdentityTest {

    @Test
    fun `tmdb imdb and year aliases resolve to one canonical key`() {
        val byTmdb = CatalogueIdentity.from(
            MetaPreview(id = "tmdb:438631", name = "Dune", moviedbId = 438631, year = "2021"),
            0, 0
        )
        assertEquals("tmdb:movie:438631", byTmdb.canonicalKey)
        assertEquals(438631L, byTmdb.tmdbId)
        assertEquals("2021", byTmdb.year)

        val byImdb = CatalogueIdentity.from(
            MetaPreview(id = "tt1160419", name = "Dune", year = "2021"), 0, 0
        )
        assertEquals("imdb:tt1160419", byImdb.canonicalKey)
        assertEquals("tt1160419", byImdb.imdbId)

        // A bare numeric id is NOT assumed TMDB (spec §2): guessing would
        // point ID-addressed servers at the wrong film.
        val bare = CatalogueIdentity.from(
            MetaPreview(id = "438631", name = "Dune"), 0, 0
        )
        assertNull(bare.tmdbId)

        // Year is recovered from releaseInfo when year is absent.
        val byRelease = CatalogueIdentity.from(
            MetaPreview(id = "tt1160419", name = "Dune", releaseInfo = "2021"), 0, 0
        )
        assertEquals("2021", byRelease.year)
    }

    @Test
    fun `series identity carries the episode suffix`() {
        val id = CatalogueIdentity.from(
            MetaPreview(id = "tmdb:93405", type = "series", name = "From", moviedbId = 93405),
            1, 1
        )
        assertEquals("tmdb:series:93405:s1e1", id.canonicalKey)
        assertTrue(id.legacyKeys.contains("93405:s1e1"))
        assertTrue(id.legacyKeys.contains("tmdb:93405:s1e1"))
    }

    @Test
    fun `later fuller metadata changes the fingerprint`() {
        val preview = MetaPreview(id = "tt1160419", name = "Dune")
        val full = MetaPreview(
            id = "tt1160419", name = "Dune", moviedbId = 438631, year = "2021"
        )
        val before = CatalogueIdentity.from(preview, 0, 0)
        val after = CatalogueIdentity.from(preview.mergedWith(full), 0, 0)
        assertTrue(before.fingerprint != after.fingerprint)
        assertEquals(438631L, after.tmdbId)
    }

    @Test
    fun `preview and full metadata merge without loss`() {
        val preview = MetaPreview(
            id = "tt1", name = "Dune", poster = "p.jpg", year = "2021"
        )
        val full = MetaPreview(
            id = "tt1", name = "Dune", description = "Sand.", moviedbId = 438631,
            videos = listOf(Video(id = "v1", season = 1, episode = 1))
        )
        val merged = preview.mergedWith(full)
        assertEquals("p.jpg", merged.poster)
        assertEquals("Sand.", merged.description)
        assertEquals(438631L, merged.moviedbId)
        assertEquals(1, merged.videos.size)
        assertEquals("2021", merged.year)
    }

    @Test
    fun `identity-aware merge collapses imdb and tmdb rows`() {
        // Row 1 carries BOTH aliases (imdb id + moviedb_id, as TMDB-
        // catalogue addons emit); row 2 is the same film by tmdb only.
        val rows = listOf(
            MetaPreview(
                id = "tt1160419", name = "Dune", poster = "p.jpg",
                moviedbId = 438631
            ),
            MetaPreview(
                id = "tmdb:438631", name = "Dune", moviedbId = 438631,
                description = "Full."
            ),
            MetaPreview(id = "tt9999999", name = "Other")
        )
        val merged = mergeIdentityAware(rows)
        // The imdb and tmdb rows are the same film: one row, fields kept.
        assertEquals(2, merged.size)
        assertEquals("p.jpg", merged.first().poster)
        assertEquals(438631L, merged.first().moviedbId)
        assertEquals("Full.", merged.first().description)
    }

    @Test
    fun `mergedWith fills missing identity fields only`() {
        val a = CatalogueIdentity.from(
            MetaPreview(id = "tt1160419", name = "Dune"), 0, 0
        )
        val b = CatalogueIdentity.from(
            MetaPreview(id = "tmdb:438631", name = "Dune", moviedbId = 438631, year = "2021"),
            0, 0
        )
        val merged = a.mergedWith(b)
        assertEquals(438631L, merged.tmdbId)
        assertEquals("tt1160419", merged.imdbId)
        assertEquals("2021", merged.year)
    }

    // §53 fuzzy canonical merge (hybrid doc): near-identical titles merge
    // only when neither row carries a conflicting TMDB/IMDB id.

    @Test
    fun `fuzzy merge joins near duplicate titles without ids`() {
        val rows = listOf(
            MetaPreview(id = "x1", name = "The Dark Knight", year = "2008"),
            MetaPreview(id = "x2", name = "Dark Knight, The", year = "2008")
        )
        val merged = mergeIdentityAware(rows)
        assertEquals(1, merged.size)
    }

    @Test
    fun `fuzzy merge never joins different tmdb titles`() {
        val rows = listOf(
            MetaPreview(id = "tmdb:155", name = "The Dark Knight", moviedbId = 155, year = "2008"),
            MetaPreview(id = "tmdb:999", name = "Dark Knight", moviedbId = 999, year = "2008")
        )
        val merged = mergeIdentityAware(rows)
        assertEquals(2, merged.size)
    }

    @Test
    fun `jaro winkler scores identical titles as one`() {
        assertEquals(1.0, jaroWinkler("dark knight", "dark knight"), 0.0001)
        assertTrue(jaroWinkler("dark knight", "dark knight rises") < 1.0)
        assertTrue(jaroWinkler("dark knight", "dark knight rises") > 0.7)
    }

    @Test
    fun `title normalization strips articles and punctuation`() {
        assertEquals("dark knight", normalizeTitleForMatch("The Dark Knight!"))
        // Only a LEADING article is stripped (doc rules).
        assertEquals("dark knight the", normalizeTitleForMatch("Dark Knight, The"))
    }
}
