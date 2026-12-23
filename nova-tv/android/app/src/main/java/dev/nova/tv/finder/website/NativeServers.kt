package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.LibraryStore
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
 * These are the SERVERS behind the streaming sites (the FMHY directory
 * at fmhy.net/video lists hundreds of front-end sites funneling into
 * servers like these) — hardcoding the servers avoids duplicating the
 * same backends hundreds of times over. Given a locked TMDB id, each
 * provider synthesizes an embed/page URL; SourceEngine then extracts
 * the m3u8 behind it (host extractors, provider protocols, or the full
 * website resolution chain) and imports it as a direct source.
 */
data class NativeProvider(
    val id: String,
    val name: String,
    val homeUrl: String,
    val movieUrl: (Long) -> String,
    val tvUrl: (Long, Int, Int) -> String
)

/**
 * The canonical native server list. URL formats verified against each
 * provider's own embed docs/code (Dec 2026): VidFast (MediaFlow Proxy
 * extractor), VidLink, VidSrc (+ VidSrc.cc v2), 2Embed, MultiEmbed /
 * SuperEmbed, SmashyStream, PStream, MovieSrc, Embed.su - plus the
 * second wave verified against the tmdb-embed-providers registry and
 * vidfun's provider table: VidSrc.pm/.to/Me mirrors, 2Embed.skin,
 * Videasy, VidCore, VidFast.vc, Nontongo, AutoEmbed.co/.cc, MoviesAPI,
 * Frembed. The import leg tries them in PARALLEL, so list order is
 * presentation order only. Health/removal state lives in LibraryStore
 * (see NativeServerHealth).
 */
object NativeServers {

    val ALL: List<NativeProvider> = listOf(
        NativeProvider(
            id = "vidfast", name = "VidFast", homeUrl = "https://vidfast.pro",
            movieUrl = { id -> "https://vidfast.pro/movie/$id" },
            tvUrl = { id, s, e -> "https://vidfast.pro/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidlink", name = "VidLink", homeUrl = "https://vidlink.pro",
            movieUrl = { id -> "https://vidlink.pro/movie/$id" },
            tvUrl = { id, s, e -> "https://vidlink.pro/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc", name = "VidSrc", homeUrl = "https://vidsrc.xyz",
            movieUrl = { id -> "https://vidsrc.xyz/embed/movie?tmdb=$id" },
            tvUrl = { id, s, e -> "https://vidsrc.xyz/embed/tv?tmdb=$id&season=$s&episode=$e" }
        ),
        NativeProvider(
            id = "multiembed", name = "MultiEmbed", homeUrl = "https://multiembed.mov",
            movieUrl = { id -> "https://multiembed.mov/?video_id=$id&tmdb=1" },
            tvUrl = { id, s, e -> "https://multiembed.mov/?video_id=$id&tmdb=1&s=$s&e=$e" }
        ),
        NativeProvider(
            id = "smashy", name = "SmashyStream", homeUrl = "https://embed.smashystream.com",
            movieUrl = { id -> "https://embed.smashystream.com/playere.php?tmdb=$id" },
            tvUrl = { id, s, e -> "https://embed.smashystream.com/playere.php?tmdb=$id&season=$s&episode=$e" }
        ),
        NativeProvider(
            id = "2embed", name = "2Embed", homeUrl = "https://www.2embed.cc",
            movieUrl = { id -> "https://www.2embed.cc/embed/$id" },
            tvUrl = { id, s, e -> "https://www.2embed.cc/embedtv/$id&s=$s&e=$e" }
        ),
        NativeProvider(
            id = "pstream", name = "PStream", homeUrl = "https://iframe.pstream.org",
            movieUrl = { id -> "https://iframe.pstream.org/embed/tmdb-movie-$id" },
            tvUrl = { id, s, e -> "https://iframe.pstream.org/embed/tmdb-tv-$id/$s/$e" }
        ),
        NativeProvider(
            id = "moviesrc", name = "MovieSrc", homeUrl = "https://movie-src.xyz",
            movieUrl = { id -> "https://movie-src.xyz/v1/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://movie-src.xyz/v1/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "embedsu", name = "Embed.su", homeUrl = "https://embed.su",
            movieUrl = { id -> "https://embed.su/embed/movie/$id/1/1" },
            tvUrl = { id, s, e -> "https://embed.su/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-cc", name = "VidSrc.cc", homeUrl = "https://vidsrc.cc",
            movieUrl = { id -> "https://vidsrc.cc/v2/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.cc/v2/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-pm", name = "VidSrc.pm", homeUrl = "https://vidsrc.pm",
            movieUrl = { id -> "https://vidsrc.pm/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.pm/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-to", name = "VidSrc.to", homeUrl = "https://vidsrc.to",
            movieUrl = { id -> "https://vidsrc.to/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.to/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "2embed-skin", name = "2Embed.skin", homeUrl = "https://www.2embed.skin",
            movieUrl = { id -> "https://www.2embed.skin/embed/$id" },
            tvUrl = { id, s, e -> "https://www.2embed.skin/embedtv/$id&s=$s&e=$e" }
        ),
        NativeProvider(
            id = "videasy", name = "Videasy", homeUrl = "https://player.videasy.net",
            movieUrl = { id -> "https://player.videasy.net/movie/$id" },
            tvUrl = { id, s, e -> "https://player.videasy.net/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidcore", name = "VidCore", homeUrl = "https://vidcore.org",
            movieUrl = { id -> "https://vidcore.org/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidcore.org/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrcme", name = "VidSrcMe", homeUrl = "https://vidsrcme.ru",
            movieUrl = { id -> "https://vidsrcme.ru/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrcme.ru/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidfast-vc", name = "VidFast.vc", homeUrl = "https://vidfast.vc",
            movieUrl = { id -> "https://player.vidfast.vc/movie/$id" },
            tvUrl = { id, s, e -> "https://player.vidfast.vc/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "nontongo", name = "Nontongo", homeUrl = "https://www.nontongo.win",
            movieUrl = { id -> "https://www.nontongo.win/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://www.nontongo.win/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "autoembed-co", name = "AutoEmbed.co", homeUrl = "https://autoembed.co",
            movieUrl = { id -> "https://autoembed.co/movie/tmdb/$id" },
            tvUrl = { id, s, e -> "https://autoembed.co/tv/tmdb/$id-$s-$e" }
        ),
        NativeProvider(
            id = "moviesapi", name = "MoviesAPI", homeUrl = "https://moviesapi.to",
            movieUrl = { id -> "https://moviesapi.to/movie/$id" },
            tvUrl = { id, s, e -> "https://moviesapi.to/tv/$id-$s-$e" }
        ),
        NativeProvider(
            id = "frembed", name = "Frembed", homeUrl = "https://frembed.icu",
            movieUrl = { id -> "https://frembed.icu/api/film.php?id=$id" },
            tvUrl = { id, s, e -> "https://frembed.icu/api/serie.php?id=$id&sa=$s&epi=$e" }
        ),
        NativeProvider(
            id = "autoembed-cc", name = "AutoEmbed.cc", homeUrl = "https://player.autoembed.cc",
            movieUrl = { id -> "https://player.autoembed.cc/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://player.autoembed.cc/embed/tv/$id/$s/$e" }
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

    suspend fun sweepIfDue(http: HttpClient, library: LibraryStore) {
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
