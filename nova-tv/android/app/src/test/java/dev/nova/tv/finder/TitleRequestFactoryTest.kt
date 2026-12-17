package dev.nova.tv.finder

import dev.nova.tv.data.model.MetaPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleRequestFactoryTest {
    @Test
    fun `resolved metadata cannot replace the clicked title identity`() {
        val clicked = MetaPreview(
            id = "tt0000123",
            type = "movie",
            name = "The Clicked Film",
            year = "2025"
        )
        val resolved = MetaPreview(
            id = "tt9999999",
            type = "series",
            name = "A Different Title",
            year = "1999",
            description = "Enriched metadata"
        )

        val request = TitleRequestFactory.fromClickedTitle(
            clicked = clicked,
            resolvedMeta = resolved,
            finders = setOf(FinderKind.TITLE)
        )

        assertEquals("tt0000123", request.meta.id)
        assertEquals("movie", request.meta.type)
        assertEquals("The Clicked Film", request.meta.name)
        assertEquals("2025", request.meta.year)
        assertEquals("Enriched metadata", request.meta.description)
        assertEquals("tt0000123", request.streamId)
        assertTrue(request.finders == setOf(FinderKind.TITLE))
    }

    @Test
    fun `series request locks clicked identity and the selected episode`() {
        val clicked = MetaPreview(
            id = "tt0000456",
            type = "series",
            name = "The Clicked Series"
        )
        val resolved = MetaPreview(
            id = "tt9999999",
            type = "movie",
            name = "A Different Title"
        )

        val request = TitleRequestFactory.fromClickedTitle(
            clicked = clicked,
            resolvedMeta = resolved,
            season = 2,
            episode = 4,
            finders = setOf(FinderKind.TITLE, FinderKind.STREMIO)
        )

        assertEquals("tt0000456", request.meta.id)
        assertEquals("series", request.meta.type)
        assertEquals("The Clicked Series", request.meta.name)
        assertEquals(2, request.season)
        assertEquals(4, request.episode)
        assertEquals("tt0000456:2:4", request.streamId)
    }

    @Test
    fun `movie requests ignore season and episode values`() {
        val request = TitleRequestFactory.fromClickedTitle(
            clicked = MetaPreview(id = "tt0000789", type = "movie", name = "Film"),
            season = 3,
            episode = 8
        )

        assertEquals(0, request.season)
        assertEquals(0, request.episode)
        assertEquals("tt0000789", request.streamId)
    }
}
