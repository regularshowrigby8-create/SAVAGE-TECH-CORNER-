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
    val tvMetaUrl: ((Long, Int, Int, String, String, String) -> String)? = null
)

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
                tvUrl = { id, s, e -> "https://core.vidzee.wtf/streams/tv/$id/$s/$e?s=$encoded&e=0" }
            )
        }

    val ALL: List<NativeProvider> = listOf(
        // --- Tier 1: Proven + repaired direct JSON / HLS APIs ---
        NativeProvider(
            id = "vixsrc", name = "VixSrc", homeUrl = "https://vixsrc.to",
            movieUrl = { id -> "https://vixsrc.to/api/movie/$id" },
            tvUrl = { id, s, e -> "https://vixsrc.to/api/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidlink", name = "VidLink", homeUrl = "https://vidlink.pro",
            movieUrl = { id -> "https://vidlink.pro/movie/$id" },
            tvUrl = { id, s, e -> "https://vidlink.pro/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidspark", name = "VidSpark", homeUrl = "https://vidspark.to",
            movieUrl = { id -> "https://vidspark.to/api/vidora/v1/movie/$id" },
            tvUrl = { id, s, e -> "https://vidspark.to/api/vidora/v1/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidrock", name = "VidRock", homeUrl = "https://vidrock.net",
            movieUrl = { id -> "https://vidrock.net/api/movie/$id" },
            tvUrl = { id, s, e -> "https://vidrock.net/api/tv/$id/$s/$e" }
        )
    ) + vidzeeProviders() + listOf(
        NativeProvider(
            id = "chq", name = "CHQ", homeUrl = "https://chq-api.ddns.me",
            movieUrl = { id -> "https://chq-api.ddns.me/api/streams/$id" },
            tvUrl = { id, s, e -> "https://chq-api.ddns.me/api/streams/$id/$s/$e" }
        ),
        NativeProvider(
            id = "2embed-online", name = "2Embed", homeUrl = "https://www.2embed.online",
            movieUrl = { id -> "https://www.2embed.online/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://www.2embed.online/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "net27", name = "Net27", homeUrl = "https://net27.cc",
            movieUrl = { id -> "https://net27.cc/api/embed-tmdb/$id" },
            tvUrl = { id, s, e -> "https://net27.cc/api/embed-tmdb/$id?type=tv&s=$s&e=$e" }
        ),
        NativeProvider(
            id = "multiembed", name = "MultiEmbed", homeUrl = "https://getsuperembed.link",
            movieUrl = { id -> "https://getsuperembed.link/?video_id=$id&tmdb=1" },
            tvUrl = { id, s, e -> "https://getsuperembed.link/?video_id=$id&tmdb=1&s=$s&e=$e" }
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
            tvUrl = { id, s, e -> "https://vidsrc.pm/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vsembed", name = "VsEmbed", homeUrl = "https://vsembed.ru",
            movieUrl = { id -> "https://vsembed.ru/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vsembed.ru/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidnest-fun", name = "VidNest", homeUrl = "https://vidnest.fun",
            movieUrl = { id -> "https://vidnest.fun/movie/$id" },
            tvUrl = { id, s, e -> "https://vidnest.fun/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "pstream", name = "PStream", homeUrl = "https://iframe.pstream.org",
            movieUrl = { id -> "https://iframe.pstream.org/embed/tmdb-movie-$id" },
            tvUrl = { id, s, e -> "https://iframe.pstream.org/embed/tmdb-tv-$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidking", name = "VidKing", homeUrl = "https://www.vidking.net",
            movieUrl = { id -> "https://www.vidking.net/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://www.vidking.net/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "cinemaos", name = "CinemaOS", homeUrl = "https://cinemaos.live",
            movieUrl = { id -> "https://cinemaos.live/watch/movie/$id" },
            tvUrl = { id, s, e -> "https://cinemaos.live/watch/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "rivestream", name = "RiveStream", homeUrl = "https://www.rivestream.app",
            movieUrl = { id -> "https://www.rivestream.app/embed?type=movie&id=$id" },
            tvUrl = { id, s, e -> "https://www.rivestream.app/embed?type=tv&id=$id&season=$s&episode=$e" }
        ),
        NativeProvider(
            id = "flixer", name = "Flixer", homeUrl = "https://flixer.gd",
            movieUrl = { id -> "https://flixer.gd/watch/movie/$id" },
            tvUrl = { id, s, e -> "https://flixer.gd/watch/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "catflix", name = "Catflix", homeUrl = "https://catflix.mov",
            movieUrl = { id -> "https://catflix.mov/movie/$id" },
            tvUrl = { id, s, e -> "https://catflix.mov/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "mapple", name = "Mapple", homeUrl = "https://mapple.fun",
            movieUrl = { id -> "https://mapple.fun/watch/movie/$id" },
            tvUrl = { id, s, e -> "https://mapple.fun/watch/tv/$id-$s-$e" }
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
