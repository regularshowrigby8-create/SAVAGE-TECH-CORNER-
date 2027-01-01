package dev.nova.tv.assistant

/**
 * Grounded App Atlas describing Nova's real screens, architecture, server layers,
 * settings, diagnostics, and Mr. Nova host stack. Oracle & Coordinator use this so
 * they always know how the app works and never hallucinate features or zero counts.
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
            id = "atlas:map",
            screen = "App Architecture Map",
            keywords = listOf("how", "work", "map", "app", "nova", "native", "server", "servers", "pool", "count", "many", "list", "status", "check"),
            summary = "Nova has 5 direct-server layers (all strictly non-addon/non-torrent): " +
                "(1) Native built-in servers (NativeServers.ALL — direct APIs like VixSrc, VidLink, VidRock, Vidzee EN x4, CHQ, 2Embed, MultiEmbed, plus WebView-sniff fallbacks like VidNest, VidSrc.net/pm/sh, Mapple, Catflix, Flixer, RiveStream, CinemaOS, PStream, VidBox, VidKing, 111movies); " +
                "(2) Direct server pool (ServerPoolEngine — starts with 17 bundled entries and grows dynamically via GitHub discovery of Nuvio JS getStreams repos); " +
                "(3) Embed servers (WebsiteRules / FMHY extractors); " +
                "(4) User-added & built-in websites (Sources -> Added by you -> Websites, or imported via Mr. Nova chat with any public HTTPS URL/domain); " +
                "(5) Sandboxed Nuvio JS plugin runtime (NuvioJsPluginRuntime WebView bridge)."
        ),
        AtlasEntry(
            id = "atlas:home",
            screen = "Home",
            keywords = listOf("home", "featured", "rows", "continue", "trending", "discover"),
            summary = "Home shows featured banners, Continue Watching, and curated movie/series shelves loaded from public metadata catalogs."
        ),
        AtlasEntry(
            id = "atlas:browse",
            screen = "Movies / Series / Dual Audio",
            keywords = listOf("movies", "series", "shows", "dual audio", "browse", "filter", "search"),
            summary = "Browse and Search screens list titles by category; opening a title loads metadata, episodes, subtitles, and races all eligible direct servers in parallel."
        ),
        AtlasEntry(
            id = "atlas:sources",
            screen = "Sources",
            keywords = listOf("source", "server", "repo", "manifest", "registry", "plugin", "js", "nuvio", "pool", "diagnostics", "trace", "log", "refresh", "website", "site", "import", "add", "native"),
            summary = "Sources manages native built-in servers (enable/disable/pause dead), direct-server repo manifests (Nuvio JS getStreams providers), the full direct server pool + parallel probe sweeper, user-added websites (Sources -> Added by you -> Websites, or via Mr. Nova chat), paste-a-link extraction, and Diagnostics (crash reports + live DiagTrace logs)."
        ),
        AtlasEntry(
            id = "atlas:player",
            screen = "Player",
            keywords = listOf("player", "buffer", "stall", "subtitle", "audio", "quality", "1080p", "4k", "720p", "codec", "hevc", "failover", "server switch", "download"),
            summary = "Player streams verified HTTP/HLS/DASH direct servers via Media3/ExoPlayer with automatic failover on codec/network errors (e.g. HEVC decode failures), subtitle styling, audio track selection, quality ceiling, preload, offline HLS downloads (HlsDownloadEngine), and manual server switching."
        ),
        AtlasEntry(
            id = "atlas:settings",
            screen = "Settings",
            keywords = listOf("setting", "dns", "quality", "autoplay", "preload", "motion", "subtitle", "english", "language", "cloudflare"),
            summary = "Settings controls DNS profile (Auto/Cloudflare/etc.), preferred quality (720p/1080p/4K), quality ceiling, autoplay next, preload mode, reduce motion, English audio preference, subtitle style, and Diagnostics jump."
        ),
        AtlasEntry(
            id = "atlas:mr_nova",
            screen = "Mr. Nova (Corner Icon)",
            keywords = listOf("mr nova", "assistant", "agent", "agents", "orchestrator", "quota", "supabase", "key", "device", "model", "host", "llm", "blockrun", "kilo", "ovh", "apillmfree", "horde"),
            summary = "Mr. Nova coordinates a Layer-0 conversational Concierge + 7 technical agents (Oracle, Sentinel, Mechanic, Evidence Critic, Structural Guardian, Specialist, Coordinator). It tries the free-only Supabase gateway first, then automatically fails over across 5 keyless hosts (APILLMFree 35B, BlockRun free models, Kilo live :free, OVHcloud EU, AI Horde, Pollinations last-resort)."
        ),
        AtlasEntry(
            id = "atlas:policy",
            screen = "Direct-Server-Only Policy",
            keywords = listOf("policy", "free", "safe", "rules", "direct"),
            summary = "Nova only uses direct HTTP/HLS/DASH servers, user-added HTTPS websites, and sandboxed Nuvio JS getStreams providers. Addons, torrents, magnets, infohashes, P2P, and debrid are strictly excluded."
        )
    )

    fun compactContextFor(query: String): String {
        val q = query.lowercase()
        val coreMap = ENTRIES.first() // Always ground Mr. Nova in the real app architecture map.
        val matched = ENTRIES.drop(1).filter { entry -> entry.keywords.any { kw -> q.contains(kw) } }
        val chosen = (listOf(coreMap) + (if (matched.isNotEmpty()) matched else ENTRIES.drop(1).take(3))).distinctBy { it.id }
        return chosen.joinToString("\n") { "- ${it.screen}: ${it.summary}" }
    }

    fun lookupHint(query: String): String? {
        val q = query.lowercase()
        return ENTRIES.firstOrNull { entry -> entry.keywords.any { kw -> q.contains(kw) } }?.summary
    }
}
