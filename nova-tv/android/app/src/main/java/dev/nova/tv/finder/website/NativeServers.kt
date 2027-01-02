package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.finder.streamflix.extractors.VidzeeExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** How a source delivers playback (mirrors multi-source contract). */
enum class SourceDelivery { DIRECT_LINK, JSON_LINKS, EMBED_ONLY }

/** Probe-driven ranking tier; lower tiers still ship behind higher ones. */
enum class SourceTier(val weight: Double) { S(90.0), A(70.0), B(50.0), C(30.0) }

/**
 * One hardcoded native server: a TMDB-id-addressable embed provider.
 * Given a locked TMDB id, each provider synthesizes an embed/API URL;
 * the Streamflix registry (§58) extracts the media behind it.
 */
data class NativeProvider(
    val id: String,
    val name: String,
    val homeUrl: String,
    val movieUrl: (Long) -> String,
    val tvUrl: (Long, Int, Int) -> String,
    /** Metadata-addressed API form (legacy optional slot). */
    val movieMetaUrl: ((Long, String, String, String) -> String)? = null,
    val tvMetaUrl: ((Long, Int, Int, String, String, String) -> String)? = null,
    /** Delivery mode: direct stream, JSON links API, or WebView embed. */
    val delivery: SourceDelivery = SourceDelivery.EMBED_ONLY,
    /** Quality/reliability tier used to weight ordering without dropping hosts. */
    val tier: SourceTier = SourceTier.B,
    /** Shared outage family (e.g. `vidsrc`, `vidzee`, `vidrock`) capped per wave. */
    val family: String = id.substringBefore('-').substringBefore('.'),
    /** True when the host also documents IMDb `tt...` addressing. */
    val acceptsImdb: Boolean = false,
    /** Internal sub-servers aggregated inside this host (meta-server label). */
    val subServers: List<String> = emptyList()
) {
    /** True when this hardcoded server aggregates multiple internal sub-servers. */
    val isMultiServer: Boolean get() = subServers.size >= 2
}

/**
 * Verified 2026-12 English-only native roster (25 sources — pruned from 73).
 *
 * Ordering puts fast direct JSON / HLS APIs FIRST so playback and failover
 * resolve in seconds instead of stalling on dead/slow WebView fallbacks:
 *   1. Direct APIs (12): VixSrc, VidLink (bare headers fix for hakunaymatata 403),
 *      VidSpark (vidora/v1 + x-player-key), VidRock (plaintext path + AES-256-GCM),
 *      Vidzee (4 EN plaintext e=0 backends: dcloud, tik, v6:English, v4:English),
 *      CHQ (direct JSON streams), 2Embed (.online srcUrl JSON), Net27 (TMDB REST API),
 *      MultiEmbed (getsuperembed.link plain URL).
 *   2. Top distinct WebView-sniff fallbacks (13): VidSrc.net/sh/pm, VsEmbed,
 *      VidNest.fun, PStream, VidKing, CinemaOS, RiveStream, Flixer, Catflix,
 *      Mapple, VidBox, 111movies.
 *
 * Removed dead / unfixable / redundant hosts confirmed by device traces + 2026 audits:
 *   Vidflix (dead IP 103.224.182.248), Vidora (DNS dead), Videasy ×5 (CF 523 / 404),
 *   PrimeSrc (/api/v1/l HTTP 403 captcha wall), 2Embed.cc/skin (HTTP 403),
 *   VidSrc.ru (30s timeout), VidFast (404/dead), VidNest.io (404), SmashyStream,
 *   MovieSrc, VidSrc.to (IP-bound WASM), Hexa (403 challenge), VidCore, AutoEmbed,
 *   Embed.su, Cineby, EmbedMaster, VidPro, and duplicate VidSrc clone mirrors.
 */
object NativeServers {

    private fun qEncode(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")

    private fun vidzeeProviders(): List<NativeProvider> =
        VidzeeExtractor.ENGLISH_SERVERS.map { cfg ->
            val encoded = qEncode(cfg.server)
            NativeProvider(
                id = cfg.id,
                name = cfg.name,
                homeUrl = "https://player.vidzee.wtf",
                movieUrl = { id -> "https://core.vidzee.wtf/streams/movie/$id?s=$encoded&e=0" },
                tvUrl = { id, s, e -> "https://core.vidzee.wtf/streams/tv/$id/$s/$e?s=$encoded&e=0" },
                delivery = SourceDelivery.JSON_LINKS,
                tier = SourceTier.S,
                family = "vidzee",
                subServers = listOf("dcloud", "tik", "ipcloud", "v6:English", "v4:English")
            )
        }

    val ALL: List<NativeProvider> = listOf(
        // --- Tier 1: Hardcoded multi-server meta-hosts + fast direct APIs ---
        NativeProvider(
            id = "vixsrc", name = "VixSrc", homeUrl = "https://vixsrc.to",
            movieUrl = { id -> "https://vixsrc.to/api/movie/$id" },
            tvUrl = { id, s, e -> "https://vixsrc.to/api/tv/$id/$s/$e" },
            delivery = SourceDelivery.JSON_LINKS, tier = SourceTier.S, family = "vixsrc",
            subServers = listOf("VixCloud-1080p", "VixCloud-720p", "Multi-Lang")
        ),
        NativeProvider(
            id = "vidlink", name = "VidLink", homeUrl = "https://vidlink.pro",
            movieUrl = { id -> "https://vidlink.pro/movie/$id" },
            tvUrl = { id, s, e -> "https://vidlink.pro/tv/$id/$s/$e" },
            delivery = SourceDelivery.JSON_LINKS, tier = SourceTier.S, family = "vidlink",
            subServers = listOf("Orion", "Luna", "HLS-Auto")
        ),
        NativeProvider(
            id = "vidrock", name = "VidRock", homeUrl = "https://vidrock.net",
            movieUrl = { id -> "https://vidrock.net/api/movie/$id" },
            tvUrl = { id, s, e -> "https://vidrock.net/api/tv/$id/$s/$e" },
            delivery = SourceDelivery.JSON_LINKS, tier = SourceTier.S, family = "vidrock",
            subServers = listOf("Orion", "Luna")
        ),
        // --- 3.25.0–3.26.0: Compact 3-server shells & verified Dec 2026 mirrors ---
        // All prior entries kept as backups (never thrown out). 0123movie-space is the
        // direct TMDB UpCloud backend discovered inside 123serieshd.org's live HTML.
        NativeProvider(
            id = "0123movie-space", name = "0123Movie (UpCloud)", homeUrl = "https://0123movie.space",
            movieUrl = { id -> "https://0123movie.space/mv/$id/$id/" },
            tvUrl = { id, s, e -> "https://0123movie.space/pl/$id/$s/$e/" },
            movieMetaUrl = { tmdb, _, _, imdb ->
                val imdbPart = imdb.trim().takeIf { it.startsWith("tt") } ?: tmdb.toString()
                "https://0123movie.space/mv/$imdbPart/$tmdb/"
            },
            tvMetaUrl = { tmdb, s, e, _, _, _ -> "https://0123movie.space/pl/$tmdb/$s/$e/" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.S, family = "upcloud",
            acceptsImdb = true,
            subServers = listOf("UpCloud", "Byse-JW8")
        ),
        NativeProvider(
            id = "1movies-stream", name = "1Movies (AJAX Shell)", homeUrl = "https://1movies.stream",
            movieUrl = { id -> "https://1movies.stream/search?keyword=$id" },
            tvUrl = { id, s, e -> "https://1movies.stream/search?keyword=$id&s=$s&e=$e" },
            movieMetaUrl = { tmdb, title, _, _ ->
                val q = title.trim().ifBlank { tmdb.toString() }
                "https://1movies.stream/search?keyword=${qEncode(q)}"
            },
            tvMetaUrl = { tmdb, s, e, title, _, _ ->
                val q = title.trim().ifBlank { tmdb.toString() }
                "https://1movies.stream/search?keyword=${qEncode(q)}&s=$s&e=$e"
            },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.B, family = "1movies",
            subServers = listOf("1Movies", "Vidmoly", "Vidcore")
        ),
        NativeProvider(
            id = "123serieshd", name = "123SeriesHD (AJAX Backup)", homeUrl = "https://123serieshd.org",
            movieUrl = { id -> "https://123serieshd.org/search?keyword=$id" },
            tvUrl = { id, s, e -> "https://123serieshd.org/search?keyword=$id&s=$s&e=$e" },
            movieMetaUrl = { tmdb, title, _, _ ->
                val q = title.trim().ifBlank { tmdb.toString() }
                "https://123serieshd.org/search?keyword=${qEncode(q)}"
            },
            tvMetaUrl = { tmdb, s, e, title, _, _ ->
                val q = title.trim().ifBlank { tmdb.toString() }
                "https://123serieshd.org/search?keyword=${qEncode(q)}&s=$s&e=$e"
            },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.B, family = "upcloud",
            subServers = listOf("UpCloud", "Vidsrc", "Vidfast")
        ),
        NativeProvider(
            id = "vidfast-vc", name = "VidFast.vc (Backup)", homeUrl = "https://vidfast.vc",
            movieUrl = { id -> "https://vidfast.vc/movie/$id" },
            tvUrl = { id, s, e -> "https://vidfast.vc/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.B, family = "vidfast",
            subServers = listOf("VidFast-HLS", "Multi-Server", "Soft-Subs")
        ),
        NativeProvider(
            id = "vidcore-net", name = "VidCore (Backup)", homeUrl = "https://vidcore.net",
            movieUrl = { id -> "https://vidcore.net/movie/$id" },
            tvUrl = { id, s, e -> "https://vidcore.net/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.B, family = "vidcore",
            subServers = listOf("VidCore-HLS", "Multi-Sub", "Auto-HD")
        ),
        NativeProvider(
            id = "vidcore-org", name = "VidCore.org (VidNest)", homeUrl = "https://vidcore.org",
            movieUrl = { id -> "https://vidcore.org/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidcore.org/embed/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.B, family = "vidcore"
        ),
        NativeProvider(
            id = "vidmoly-to", name = "Vidmoly", homeUrl = "https://vidmoly.to",
            movieUrl = { id -> "https://vidmoly.to/embed-$id.html" },
            tvUrl = { id, s, e -> "https://vidmoly.to/embed-$id-${s}x${e}.html" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.A, family = "vidmoly"
        ),
        NativeProvider(
            id = "vidsrcme-ru", name = "VidSrc.ru (Backup)", homeUrl = "https://vidsrcme.ru",
            movieUrl = { id -> "https://vidsrcme.ru/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrcme.ru/embed/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.B, family = "vidsrc", acceptsImdb = true
        ),
        NativeProvider(
            id = "vidsrc-in", name = "VidSrc.in (Backup)", homeUrl = "https://vidsrc.in",
            movieUrl = { id -> "https://vidsrc.in/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.in/embed/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.B, family = "vidsrc", acceptsImdb = true
        ),
        NativeProvider(
            id = "vidnest-fun", name = "VidNest", homeUrl = "https://new.vidnest.fun",
            movieUrl = { id -> "https://new.vidnest.fun/movie/$id" },
            tvUrl = { id, s, e -> "https://new.vidnest.fun/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.S, family = "vidnest",
            subServers = listOf("FlixHQ", "YFlix", "VidZee", "RogFlix")
        ),
        NativeProvider(
            id = "multiembed", name = "MultiEmbed", homeUrl = "https://getsuperembed.link",
            movieUrl = { id -> "https://getsuperembed.link/?video_id=$id&tmdb=1" },
            tvUrl = { id, s, e -> "https://getsuperembed.link/?video_id=$id&tmdb=1&s=$s&e=$e" },
            delivery = SourceDelivery.JSON_LINKS, tier = SourceTier.S, family = "superembed", acceptsImdb = true,
            subServers = listOf("SuperEmbed", "VIP-Mirror", "Multi-Mirror")
        ),
        NativeProvider(
            id = "2embed-online", name = "2Embed", homeUrl = "https://www.2embed.online",
            movieUrl = { id -> "https://www.2embed.online/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://www.2embed.online/embed/tv/$id/$s/$e" },
            delivery = SourceDelivery.JSON_LINKS, tier = SourceTier.A, family = "2embed", acceptsImdb = true,
            subServers = listOf("2Embed-1", "2Embed-2", "2Embed-3")
        )
    ) + vidzeeProviders() + listOf(
        // --- 3.13.0-browser-verified: Real-Chromium playable winners + Phase B SSR-embed replacements ---
        NativeProvider(
            id = "111flix", name = "111Flix", homeUrl = "https://111flix.net",
            movieUrl = { id -> "https://111flix.net/watch/movie/$id" },
            tvUrl = { id, s, e -> "https://111flix.net/watch/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.B, family = "111flix"
        ),
        NativeProvider(
            id = "wolftv", name = "WolfTV", homeUrl = "https://wolftv.st",
            movieUrl = { id -> "https://wolftv.st/watch/movie/$id" },
            tvUrl = { id, s, e -> "https://wolftv.st/watch/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.A, family = "wolftv"
        ),
        NativeProvider(
            id = "reelix", name = "Reelix", homeUrl = "https://reelix.ac",
            movieUrl = { id -> "https://reelix.ac/watch/movie/$id" },
            tvUrl = { id, s, e -> "https://reelix.ac/watch/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.A, family = "reelix"
        ),
        NativeProvider(
            id = "snugtv", name = "SnugTV", homeUrl = "https://snugtv.one",
            movieUrl = { id -> "https://snugtv.one/watch/movie/$id" },
            tvUrl = { id, s, e -> "https://snugtv.one/watch/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.A, family = "snugtv"
        ),
        NativeProvider(
            id = "arrowtv", name = "ArrowTV", homeUrl = "https://arrowtv.net",
            movieUrl = { id -> "https://arrowtv.net/watch/movie/$id" },
            tvUrl = { id, s, e -> "https://arrowtv.net/watch/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.B, family = "arrowtv"
        ),
        NativeProvider(
            id = "vidsrc-me", name = "VidSrc.me", homeUrl = "https://vidsrc.me",
            movieUrl = { id -> "https://vidsrc.me/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.me/embed/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.B, family = "vidsrc", acceptsImdb = true
        ),
        NativeProvider(
            id = "vidsrc-su", name = "VidSrc.su", homeUrl = "https://vidsrc.su",
            movieUrl = { id -> "https://vidsrc.su/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.su/embed/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.A, family = "vidsrc", acceptsImdb = true
        ),
        // --- Demoted to Tier C after live 403/CF/404 audit (still kept for failover/re-probe) ---
        NativeProvider(
            id = "vidsrc-cc", name = "VidSrc.cc", homeUrl = "https://vidsrc.cc",
            movieUrl = { id -> "https://vidsrc.cc/v2/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.cc/v2/embed/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.C, family = "vidsrc", acceptsImdb = true
        ),
        NativeProvider(
            id = "vidrock-ru", name = "VidRock RU", homeUrl = "https://vidrock.ru",
            movieUrl = { id -> "https://vidrock.ru/movie/$id" },
            tvUrl = { id, s, e -> "https://vidrock.ru/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.B, family = "vidrock"
        ),
        NativeProvider(
            id = "vidjoy", name = "VidJoy", homeUrl = "https://vidjoy.pro",
            movieUrl = { id -> "https://vidjoy.pro/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidjoy.pro/embed/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.C, family = "vidjoy"
        ),
        NativeProvider(
            id = "123embed", name = "123Embed", homeUrl = "https://play.123embed.net",
            movieUrl = { id -> "https://play.123embed.net/movie/$id" },
            tvUrl = { id, s, e -> "https://play.123embed.net/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.C, family = "123embed"
        ),
        NativeProvider(
            id = "anyembed", name = "AnyEmbed", homeUrl = "https://anyembed.xyz",
            movieUrl = { id -> "https://anyembed.xyz/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://anyembed.xyz/embed/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.S, family = "anyembed"
        ),
        NativeProvider(
            id = "nontongo", name = "Nontongo", homeUrl = "https://nontongo.win",
            movieUrl = { id -> "https://nontongo.win/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://nontongo.win/embed/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.C, family = "nontongo"
        ),
        NativeProvider(
            id = "godriveplayer", name = "GoDrive", homeUrl = "https://godriveplayer.com",
            movieUrl = { id -> "https://godriveplayer.com/player.php?tmdb=$id" },
            tvUrl = { id, s, e -> "https://godriveplayer.com/player.php?tmdb=$id&s=$s&e=$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.C, family = "godrive"
        ),
        NativeProvider(
            id = "vidsrc-rip", name = "VidSrc.rip", homeUrl = "https://vidsrc.rip",
            movieUrl = { id -> "https://vidsrc.rip/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.rip/embed/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.C, family = "vidsrc"
        ),
        // --- Tier 2: Distinct active WebView-sniff fallbacks ---
        NativeProvider(
            id = "vidsrc-net-path", name = "VidSrc.net", homeUrl = "https://vidsrc.net",
            movieUrl = { id -> "https://vidsrc.net/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.net/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-sh", name = "VidSrc.sh", homeUrl = "https://vidsrc.sh",
            movieUrl = { id -> "https://vidsrc.sh/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.sh/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-pm", name = "VidSrc.pm", homeUrl = "https://vidsrc.pm",
            movieUrl = { id -> "https://vidsrc.pm/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.pm/embed/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.A, family = "vidsrc"
        ),
        NativeProvider(
            id = "vsembed", name = "VsEmbed", homeUrl = "https://vsembed.ru",
            movieUrl = { id -> "https://vsembed.ru/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vsembed.ru/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "pstream", name = "PStream", homeUrl = "https://iframe.pstream.org",
            movieUrl = { id -> "https://iframe.pstream.org/embed/tmdb-movie-$id" },
            tvUrl = { id, s, e -> "https://iframe.pstream.org/embed/tmdb-tv-$id/$s/$e" }
        ),
        NativeProvider(
            id = "cinemaos", name = "CinemaOS", homeUrl = "https://cinemaos.live",
            movieUrl = { id -> "https://cinemaos.live/watch/movie/$id" },
            tvUrl = { id, s, e -> "https://cinemaos.live/watch/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.C, family = "cinemaos"
        ),
        NativeProvider(
            id = "rivestream", name = "RiveStream", homeUrl = "https://www.rivestream.app",
            movieUrl = { id -> "https://www.rivestream.app/embed?type=movie&id=$id" },
            tvUrl = { id, s, e -> "https://www.rivestream.app/embed?type=tv&id=$id&season=$s&episode=$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.C, family = "rivestream"
        ),
        NativeProvider(
            id = "flixer", name = "Flixer", homeUrl = "https://flixer.gd",
            movieUrl = { id -> "https://flixer.gd/watch/movie/$id" },
            tvUrl = { id, s, e -> "https://flixer.gd/watch/tv/$id/$s/$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.A, family = "flixer"
        ),
        NativeProvider(
            id = "catflix", name = "Catflix", homeUrl = "https://catflix.mov",
            movieUrl = { id -> "https://catflix.mov/movie/$id" },
            tvUrl = { id, s, e -> "https://catflix.mov/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "mapple", name = "Mapple", homeUrl = "https://mapple.fun",
            movieUrl = { id -> "https://mapple.fun/watch/movie/$id" },
            tvUrl = { id, s, e -> "https://mapple.fun/watch/tv/$id-$s-$e" },
            delivery = SourceDelivery.EMBED_ONLY, tier = SourceTier.A, family = "mapple"
        ),
        NativeProvider(
            id = "vidbox", name = "VidBox", homeUrl = "https://vidbox.wtf",
            movieUrl = { id -> "https://vidbox.wtf/movie/$id" },
            tvUrl = { id, s, e -> "https://vidbox.wtf/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "111movies", name = "111movies", homeUrl = "https://111movies.com",
            movieUrl = { id -> "https://111movies.com/movie/$id" },
            tvUrl = { id, s, e -> "https://111movies.com/tv/$id/$s/$e" }
        )
    )

    /**
     * Dynamic standby pool seeded into [dev.nova.tv.finder.engines.DynamicServerPoolEngine]:
     * includes retired DNS-dead/timeout hosts (auto-promoted back if they ever revive)
     * plus extra verified FMHY mirrors waiting to auto-replace any future dead server.
     */
    val STANDBY_REPROBE: List<dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord> = listOf(
        dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord(
            id = "vidsrc-to", name = "VidSrc.to (Standby)", homeUrl = "https://vidsrc.to",
            movieTemplate = "https://vidsrc.to/embed/movie/{tmdb}",
            tvTemplate = "https://vidsrc.to/embed/tv/{tmdb}/{s}/{e}",
            family = "vidsrc", tier = "A"
        ),
        dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord(
            id = "vidqueen", name = "VidQueen (CF Turnstile)", homeUrl = "https://player.vidqueen.st",
            movieTemplate = "https://player.vidqueen.st/embed/movie/{tmdb}",
            tvTemplate = "https://player.vidqueen.st/embed/tv/{tmdb}/{s}/{e}",
            family = "vidqueen", tier = "C"
        ),
        dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord(
            id = "afterdusk", name = "Afterdusk (CF Turnstile)", homeUrl = "https://afterdusk.app",
            movieTemplate = "https://afterdusk.app/embed/movie/{tmdb}",
            tvTemplate = "https://afterdusk.app/embed/tv/{tmdb}/{s}/{e}",
            family = "afterdusk", tier = "C"
        ),
        dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord(
            id = "vidfast", name = "VidFast (HTTP 403)", homeUrl = "https://vidfast.pro",
            movieTemplate = "https://vidfast.pro/movie/{tmdb}",
            tvTemplate = "https://vidfast.pro/tv/{tmdb}/{s}/{e}",
            family = "vidfast", tier = "C"
        ),
        dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord(
            id = "xprime", name = "XPrime (Parked Ad Redirect)", homeUrl = "https://xprime.tv",
            movieTemplate = "https://xprime.tv/watch/{tmdb}",
            tvTemplate = "https://xprime.tv/watch/{tmdb}?s={s}&e={e}",
            family = "xprime", tier = "C"
        ),
        dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord(
            id = "embed-su", name = "Embed.su (Parked Ad Redirect)", homeUrl = "https://embed.su",
            movieTemplate = "https://embed.su/embed/movie/{tmdb}",
            tvTemplate = "https://embed.su/embed/tv/{tmdb}/{s}/{e}",
            family = "embedsu", tier = "C"
        ),
        dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord(
            id = "vidspark", name = "VidSpark (Retired DNS)", homeUrl = "https://vidspark.to",
            movieTemplate = "https://vidspark.to/api/vidora/v1/movie/{tmdb}",
            tvTemplate = "https://vidspark.to/api/vidora/v1/tv/{tmdb}/{s}/{e}",
            family = "vidspark", tier = "C"
        ),
        dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord(
            id = "net27", name = "Net27 (Retired DNS)", homeUrl = "https://net27.cc",
            movieTemplate = "https://net27.cc/api/embed-tmdb/{tmdb}",
            tvTemplate = "https://net27.cc/api/embed-tmdb/{tmdb}?type=tv&s={s}&e={e}",
            family = "net27", tier = "C"
        ),
        dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord(
            id = "bingebox", name = "BingeBox (Retired DNS)", homeUrl = "https://bingebox.bz",
            movieTemplate = "https://bingebox.bz/embed/movie/{tmdb}",
            tvTemplate = "https://bingebox.bz/embed/tv/{tmdb}/{s}/{e}",
            family = "bingebox", tier = "C"
        ),
        dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord(
            id = "vidify", name = "Vidify (Retired DNS)", homeUrl = "https://vidify.top",
            movieTemplate = "https://vidify.top/embed/movie/{tmdb}",
            tvTemplate = "https://vidify.top/embed/tv/{tmdb}/{s}/{e}",
            family = "vidify", tier = "C"
        ),
        dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord(
            id = "vidking", name = "VidKing (Retired DNS)", homeUrl = "https://www.vidking.net",
            movieTemplate = "https://www.vidking.net/embed/movie/{tmdb}",
            tvTemplate = "https://www.vidking.net/embed/tv/{tmdb}/{s}/{e}",
            family = "vidking", tier = "C"
        ),
        dev.nova.tv.finder.engines.DynamicServerPoolEngine.DynamicServerRecord(
            id = "chq", name = "CHQ (Retired Timeout)", homeUrl = "https://chq-api.ddns.me",
            movieTemplate = "https://chq-api.ddns.me/api/streams/{tmdb}",
            tvTemplate = "https://chq-api.ddns.me/api/streams/{tmdb}/{s}/{e}",
            family = "chq", tier = "C"
        )
    )
}

/**
 * Periodic health sweep for the native servers. At most once every
 * [INTERVAL_MS] each listed provider's home gets one guarded GET; any
 * HTTP response counts as alive (a bot-wall 403 still proves the server
 * exists), connection/DNS/timeout failures count dead.
 * LibraryStore.recordNativeSweep turns two consecutive dead sweeps into
 * an automatic removal, so one bad network day never drops a server.
 */
object NativeServerHealth {

    private const val INTERVAL_MS = 3L * 24 * 60 * 60 * 1000
    private const val HOST_TIMEOUT_MS = 6_000L

    suspend fun sweepIfDue(
        http: HttpClient,
        library: LibraryStore,
        context: android.content.Context? = null
    ) {
        if (context != null) {
            val online = runCatching {
                val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
                val active = cm?.activeNetwork ?: return@runCatching false
                cm.getNetworkCapabilities(active)
                    ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            }.getOrDefault(true)
            if (!online) return
        }
        val now = System.currentTimeMillis()
        val last = library.lastNativeSweepMs()
        if (last > 0 && now - last < INTERVAL_MS) return
        val targets = library.nativeSweepTargets()
        if (targets.isEmpty()) {
            library.recordNativeSweep(emptyMap(), now)
            return
        }
        val client = http.okHttp.newBuilder()
            .callTimeout(HOST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
        val results = coroutineScope {
            targets.map { provider ->
                async { provider.id to alive(client, provider.homeUrl) }
            }.awaitAll()
        }.toMap()
        library.recordNativeSweep(results, now)
    }

    private suspend fun alive(client: OkHttpClient, url: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                WebsiteRules.guardUrl(url) ?: return@runCatching false
                val request = Request.Builder().url(url)
                    .header("User-Agent", WebsiteRules.BROWSER_UA)
                    .header("Accept", "text/html,*/*;q=0.8")
                    .build()
                client.newCall(request).execute().use { it.code in 100..599 }
            }.getOrDefault(false)
        }
}
