package dev.nova.tv.finder

import dev.nova.tv.finder.plugin.ServerCapability
import dev.nova.tv.finder.website.BuiltInWebsites
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.SavedWebsite
import dev.nova.tv.finder.website.ServerEntry
import kotlinx.serialization.Serializable

/**
 * Unified server directory (§53, hybrid wiring): every fleet class in
 * one versioned, mergeable catalogue — the doc's `ServerConfig` +
 * `CatalogueDocument` merge semantics (full-snapshot replace, delta
 * tombstones via `deletedItemIds`, version guard, expiry filter)
 * applied to Nova's scrape-based fleet. Nova's servers cannot serve
 * JSON catalogues or answer ETag refreshes, so the directory is
 * generated locally from the fleet sources (natives, sites, embed
 * hosts) and merged with the persisted copy exactly like a synced
 * document: instant publish from cache, tombstoned ids deleted,
 * incoming wins on conflict, version bumps only on real change.
 *
 * This is also where the 266 embed hosts are BACK as first-class
 * directory citizens (§53): kind [DirectoryKind.EMBED_HOST], listed
 * and manageable like every other server class — while remaining
 * extractor-only by capability (they resolve pages others yield;
 * they cannot list titles). Visibility without category confusion.
 */
enum class DirectoryKind { NATIVE, SITE, EMBED_HOST }

@Serializable
data class ServerDirectoryEntry(
    val id: String,
    val name: String,
    val kind: DirectoryKind,
    /** Home URL (native/site) or https://domain (embed host). */
    val locator: String,
    /** Extractor family for embed hosts; "" otherwise. */
    val family: String = "",
    val enabled: Boolean = true,
    val priority: Int = 0,
    val capabilities: List<String> = emptyList(),
    val expiresAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L
) {
    fun isExpired(nowMs: Long): Boolean = expiresAtEpochMs in 1..nowMs

    /** Content signature for change detection (id+enabled+locator). */
    val signature: String get() = "$id|$enabled|$locator|$family"
}

@Serializable
data class ServerDirectorySnapshot(
    val version: Long = 0L,
    val generatedAtEpochMs: Long = 0L,
    val entries: List<ServerDirectoryEntry> = emptyList()
) {
    fun countOf(kind: DirectoryKind): Int = entries.count { it.kind == kind && it.enabled }

    /** Stable fingerprint of the whole entry set (version-bump detector). */
    fun signatureHash(): Int = entries.sumOf { it.signature.hashCode() }
}

/**
 * Build + merge directory snapshots. Pure functions (unit-testable);
 * [dev.nova.tv.data.repo.LibraryStore] owns persistence and calls.
 */
object ServerDirectoryBuilder {

    fun fromFleet(
        natives: List<NativeProvider>,
        userSites: List<SavedWebsite>,
        builtinSites: List<SavedWebsite>,
        embedHosts: List<ServerEntry>,
        nowMs: Long = System.currentTimeMillis()
    ): List<ServerDirectoryEntry> {
        val out = ArrayList<ServerDirectoryEntry>(natives.size + userSites.size + builtinSites.size + embedHosts.size)
        natives.forEach { p ->
            out += ServerDirectoryEntry(
                id = "native:${p.id}",
                name = p.name,
                kind = DirectoryKind.NATIVE,
                locator = p.homeUrl,
                priority = 75,
                capabilities = listOf("embed", "resolve"),
                updatedAtEpochMs = nowMs
            )
        }
        (userSites.map { it to 100 } + builtinSites.map { it to 50 }).forEach { (site, priority) ->
            out += ServerDirectoryEntry(
                id = "site:" + BuiltInWebsites.hostKey(site.url),
                name = site.name.ifBlank { BuiltInWebsites.hostKey(site.url) },
                kind = DirectoryKind.SITE,
                locator = site.url,
                priority = priority,
                capabilities = listOf("search", "resolve"),
                updatedAtEpochMs = nowMs
            )
        }
        embedHosts.forEach { e ->
            out += ServerDirectoryEntry(
                id = "embed:${e.domain}",
                name = e.domain,
                kind = DirectoryKind.EMBED_HOST,
                locator = "https://$e.domain",
                family = e.family,
                priority = 0,
                capabilities = listOf("extract"),
                updatedAtEpochMs = nowMs
            )
        }
        return out
    }

    /**
     * Doc-style document merge: a full incoming fleet snapshot merged
     * over the cached directory — tombstoned ids are deleted, incoming
     * entries win, expired entries drop, and the version only advances
     * when the resulting content actually changed.
     */
    fun merge(
        cached: ServerDirectorySnapshot,
        incoming: List<ServerDirectoryEntry>,
        deletedIds: Set<String>,
        nowMs: Long = System.currentTimeMillis()
    ): ServerDirectorySnapshot {
        if (incoming.isEmpty()) return cached
        val byId = LinkedHashMap<String, ServerDirectoryEntry>()
        cached.entries
            .filter { it.id !in deletedIds && !it.isExpired(nowMs) }
            .forEach { byId[it.id] = it }
        incoming
            .filter { it.id !in deletedIds && !it.isExpired(nowMs) }
            .forEach { byId[it.id] = it }
        val merged = ServerDirectorySnapshot(
            version = cached.version,
            generatedAtEpochMs = nowMs,
            entries = byId.values.toList()
        )
        return if (merged.signatureHash() == cached.signatureHash() &&
            merged.entries.size == cached.entries.size
        ) {
            cached
        } else {
            merged.copy(version = cached.version + 1)
        }
    }

    /** Map a directory kind back to the §51 capability vocabulary. */
    fun capabilityOf(kind: DirectoryKind): ServerCapability = when (kind) {
        DirectoryKind.NATIVE -> ServerCapability.ID_ADDRESSED
        DirectoryKind.SITE -> ServerCapability.SITE_SEARCH
        DirectoryKind.EMBED_HOST -> ServerCapability.EMBED_HOST_ONLY
    }
}
