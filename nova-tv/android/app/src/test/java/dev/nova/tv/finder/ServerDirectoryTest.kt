package dev.nova.tv.finder

import dev.nova.tv.finder.plugin.ServerCapability
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.ServerEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** §53 hybrid directory: fleet builder + doc-style merge semantics. */
class ServerDirectoryTest {

    private fun provider(id: String) = NativeProvider(
        id = id, name = id, homeUrl = "https://$id.example",
        movieUrl = { tmdb -> "https://$id.example/movie/$tmdb" },
        tvUrl = { tmdb, s, e -> "https://$id.example/tv/$tmdb/$s/$e" }
    )

    @Test
    fun `builder emits all three fleet classes with stable ids`() {
        val entries = ServerDirectoryBuilder.fromFleet(
            natives = listOf(provider("vidfast")),
            userSites = listOf(SavedWebsite("https://mine.example/watch", "Mine")),
            builtinSites = listOf(SavedWebsite("https://built.example/", "Built")),
            embedHosts = listOf(
                ServerEntry("streamwish.com", "streamwish"),
                ServerEntry("voe.sh", "voe")
            )
        )
        assertEquals(5, entries.size)
        assertEquals(
            setOf("native:vidfast", "site:mine.example", "site:built.example",
                "embed:streamwish.com", "embed:voe.sh"),
            entries.map { it.id }.toSet()
        )
        val snap = ServerDirectorySnapshot(version = 1, entries = entries)
        assertEquals(1, snap.countOf(DirectoryKind.NATIVE))
        assertEquals(2, snap.countOf(DirectoryKind.SITE))
        assertEquals(2, snap.countOf(DirectoryKind.EMBED_HOST))
        // User sites outrank built-ins (priority), embeds carry their family.
        val mine = entries.first { it.id == "site:mine.example" }
        val built = entries.first { it.id == "site:built.example" }
        assertTrue(mine.priority > built.priority)
        assertEquals("voe", entries.first { it.id == "embed:voe.sh" }.family)
        assertEquals(
            ServerCapability.EMBED_HOST_ONLY,
            ServerDirectoryBuilder.capabilityOf(DirectoryKind.EMBED_HOST)
        )
    }

    @Test
    fun `merge deletes tombstones and bumps version only on change`() {
        val cached = ServerDirectorySnapshot(
            version = 5,
            entries = listOf(
                ServerDirectoryEntry("native:a", "A", DirectoryKind.NATIVE, "https://a.example"),
                ServerDirectoryEntry("site:x.com", "X", DirectoryKind.SITE, "https://x.com"),
                ServerDirectoryEntry("embed:e.com", "e.com", DirectoryKind.EMBED_HOST, "https://e.com")
            )
        )
        val incoming = listOf(
            ServerDirectoryEntry("native:a", "A", DirectoryKind.NATIVE, "https://a.example"),
            ServerDirectoryEntry("site:y.com", "Y", DirectoryKind.SITE, "https://y.com")
        )
        val merged = ServerDirectoryBuilder.merge(cached, incoming, setOf("site:x.com"), nowMs = 1000)
        assertEquals(
            setOf("native:a", "site:y.com", "embed:e.com"),
            merged.entries.map { it.id }.toSet()
        )
        assertEquals(6L, merged.version)

        // Re-merging the same fleet content is a no-op (no version churn).
        val again = ServerDirectoryBuilder.merge(merged, incoming, setOf("site:x.com"), nowMs = 2000)
        assertEquals(6L, again.version)
        assertEquals(merged.entries.map { it.id }, again.entries.map { it.id })
    }

    @Test
    fun `merge drops expired entries`() {
        val cached = ServerDirectorySnapshot(version = 1, entries = emptyList())
        val incoming = listOf(
            ServerDirectoryEntry(
                "site:old.com", "Old", DirectoryKind.SITE, "https://old.com",
                expiresAtEpochMs = 500
            ),
            ServerDirectoryEntry("site:new.com", "New", DirectoryKind.SITE, "https://new.com")
        )
        val merged = ServerDirectoryBuilder.merge(cached, incoming, emptySet(), nowMs = 1000)
        assertEquals(listOf("site:new.com"), merged.entries.map { it.id })
    }
}
