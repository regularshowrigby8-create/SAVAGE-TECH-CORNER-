package dev.nova.tv.finder

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** §52: instant server refs — classification, stable ids, state captions. */
class ServerRefTest {

    private fun stream(url: String?, group: String?, name: String? = null) = Stream(
        url = url,
        name = name,
        behaviorHints = group?.let { StreamHints(bingeGroup = it) }
    )

    @Test
    fun `every stream classifies into its server kind`() {
        assertEquals(
            SourceEntryKind.NATIVE,
            stream("https://vidfast.pro/movie/1", "website:native:vidfast").sourceKind()
        )
        assertEquals(
            SourceEntryKind.DIRECT,
            stream("https://cdn.example/a.m3u8", "website:direct:tmdb:movie:1").sourceKind()
        )
        assertEquals(
            SourceEntryKind.PAGE,
            stream("https://site.example/watch/1", "webpage:site.example").sourceKind()
        )
        assertEquals(
            SourceEntryKind.SITE,
            stream("https://cdn.example/a.m3u8", "website:site.example").sourceKind()
        )
        assertEquals(
            SourceEntryKind.ADDON,
            stream("https://cdn.example/a.mkv", "addon-name").sourceKind()
        )
    }

    @Test
    fun `native ref id is the stable provider tag`() {
        val s = stream("https://vidfast.pro/movie/1", "website:native:vidfast")
        assertEquals("website:native:vidfast", s.sourceRefId())
        // Same server, different episode URL: same row identity.
        val other = stream("https://vidfast.pro/tv/93405/1/2", "website:native:vidfast")
        assertEquals(s.sourceRefId(), other.sourceRefId())
    }

    @Test
    fun `ready requires media and a listed ref is pickable but not ready`() {
        val listed = stream("https://vidfast.pro/movie/1", "website:native:vidfast")
            .toSourceEntry(SourceEntryState.LISTED)
        assertFalse(listed.isReady)
        assertTrue(listed.isPickable)

        val ready = stream("https://cdn.example/a.m3u8", "website:direct:x")
            .toSourceEntry(SourceEntryState.READY)
        assertTrue(ready.isReady)

        val noMedia = stream(null, "website:native:vidfast")
            .toSourceEntry(SourceEntryState.READY)
        assertFalse(noMedia.isReady)
    }

    @Test
    fun `state captions explain non-ready rows and stay quiet when ready`() {
        val base = stream("https://cdn.example/a.m3u8", "website:site.example")
        assertNull(base.toSourceEntry(SourceEntryState.READY).stateCaption())
        assertEquals(
            "Listed — tap to check",
            base.toSourceEntry(SourceEntryState.LISTED).stateCaption()
        )
        assertEquals(
            "Checking…",
            base.toSourceEntry(SourceEntryState.RESOLVING).stateCaption()
        )
        assertEquals(
            "Unavailable · no_match",
            base.toSourceEntry(SourceEntryState.UNAVAILABLE, "no_match").stateCaption()
        )
        assertEquals(
            "Failed · timeout",
            base.toSourceEntry(SourceEntryState.FAILED, "timeout").stateCaption()
        )
    }
}
