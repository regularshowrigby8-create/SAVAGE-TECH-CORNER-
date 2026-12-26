package dev.nova.tv.assistant

/**
 * Grounded App Atlas describing Nova's real screens, settings, diagnostics, and direct-server
 * architecture. Oracle uses this so it never hallucinates settings or unsupported features.
 * Strictly honors the NO addons / NO torrents rule.
 */
object MrNovaAtlas {

    data class AtlasEntry(
        val id: String,
        val screen: String,
        val keywords: List<String>,
        val summary: String
    )

    val ENTRIES: List<AtlasEntry> = listOf(
        AtlasEntry(
            id = "atlas:home",
            screen = "Home",
            keywords = listOf("home", "featured", "rows", "continue", "trending", "discover"),
            summary = "Home shows featured banners, Continue Watching, and curated movie/series shelves."
        ),
        AtlasEntry(
            id = "atlas:browse",
            screen = "Movies / Series / Dual Audio",
            keywords = listOf("movies", "series", "shows", "dual audio", "browse", "filter"),
            summary = "Browse screens list titles by category; opening a title loads metadata, episodes, and direct verified servers."
        ),
        AtlasEntry(
            id = "atlas:sources",
            screen = "Sources",
            keywords = listOf("source", "server", "repo", "manifest", "registry", "plugin", "js", "nuvio", "pool", "diagnostics", "trace", "log", "refresh", "website", "site", "import", "add"),
            summary = "Sources manages direct-server repo manifests (Nuvio JS getStreams providers), the 15,000-entry direct server pool, user-added websites (Sources -> Added by you -> Websites, or via Mr. Nova chat with any non-addon/non-torrent HTTPS URL or domain — no repo entry required), paste-a-link extraction, and Diagnostics (crash reports + live REGISTRY/PLAYBACK trace logs)."
        ),
        AtlasEntry(
            id = "atlas:player",
            screen = "Player",
            keywords = listOf("player", "buffer", "stall", "subtitle", "audio", "quality", "1080p", "4k", "720p", "codec", "server switch"),
            summary = "Player streams verified HTTP/HLS/DASH direct servers via Media3/ExoPlayer with subtitle styling, audio selection, quality ceiling, and server switching."
        ),
        AtlasEntry(
            id = "atlas:settings",
            screen = "Settings",
            keywords = listOf("setting", "dns", "quality", "autoplay", "preload", "motion", "subtitle", "english", "language"),
            summary = "Settings controls DNS profile, preferred quality (720p/1080p/4K), autoplay next, preload mode, reduce motion, English audio preference, subtitle style, and Diagnostics jump."
        ),
        AtlasEntry(
            id = "atlas:mr_nova",
            screen = "Mr. Nova (Corner Icon)",
            keywords = listOf("mr nova", "assistant", "agent", "agents", "orchestrator", "quota", "supabase", "key", "device"),
            summary = "Mr. Nova sits in the corner on Mobile (bottom-right) and TV (top-right). It coordinates 7 system-prompted agents (Oracle, Sentinel, Mechanic, Evidence Critic, Structural Guardian, Specialist, Coordinator) through a strict \$0 free-only Supabase gateway using auto-generated per-device tokens."
        ),
        AtlasEntry(
            id = "atlas:policy",
            screen = "Direct-Server-Only Policy",
            keywords = listOf("policy", "free", "safe", "rules", "direct"),
            summary = "Nova only uses direct HTTP/HLS/DASH servers, user-added websites (Sources -> Added by you -> Websites), and sandboxed Nuvio JS getStreams providers. Addons, torrents, magnets, and debrid are strictly excluded."
        )
    )

    fun compactContextFor(query: String): String {
        val q = query.lowercase()
        val matched = ENTRIES.filter { entry -> entry.keywords.any { kw -> q.contains(kw) } }
        val chosen = if (matched.isNotEmpty()) matched else ENTRIES.take(4)
        return chosen.joinToString("\n") { "- ${it.screen}: ${it.summary}" }
    }

    fun lookupHint(query: String): String? {
        val q = query.lowercase()
        return ENTRIES.firstOrNull { entry -> entry.keywords.any { kw -> q.contains(kw) } }?.summary
    }
}
