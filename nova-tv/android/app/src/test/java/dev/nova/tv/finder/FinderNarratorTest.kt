package dev.nova.tv.finder

import org.junit.Assert.assertTrue
import org.junit.Test

class FinderNarratorTest {

    @Test
    fun discoverSummaryStatesCounts() {
        val line = FinderNarrator.discoverSummary(newSites = 7, verified = 42)
        assertTrue(line.contains("7"))
        assertTrue(line.contains("42"))
    }

    @Test
    fun discoverSummaryZeroIsHonest() {
        val line = FinderNarrator.discoverSummary(newSites = 0, verified = 3)
        assertTrue(line.contains("nothing new") || line.contains("already current"))
    }

    @Test
    fun nativeSummaryReportsImportedAndProviders() {
        val line = FinderNarrator.nativeSummary(imported = 5, providersOk = 2, tried = 10)
        assertTrue(line.contains("5"))
        assertTrue(line.contains("2"))
        val empty = FinderNarrator.nativeSummary(imported = 0, providersOk = 0, tried = 10)
        assertTrue(empty.contains("empty"))
    }

    @Test
    fun titleFinderSummaryDistinguishesEmptyFromCovered() {
        val empty = FinderNarrator.titleFinderSummary("Dune", imported = 0, sourcesNow = 0)
        assertTrue(empty.contains("empty") || empty.contains("Nothing playable"))
        val covered = FinderNarrator.titleFinderSummary("Dune", imported = 3, sourcesNow = 9)
        assertTrue(covered.contains("9"))
        assertTrue(covered.contains("3"))
    }

    @Test
    fun variantsRotate() {
        val a = FinderNarrator.discoverStart()
        val b = FinderNarrator.discoverStart()
        // Rotation may legitimately repeat after exhausting variants, but
        // consecutive calls take consecutive slots.
        assertTrue(a != b)
    }
}
