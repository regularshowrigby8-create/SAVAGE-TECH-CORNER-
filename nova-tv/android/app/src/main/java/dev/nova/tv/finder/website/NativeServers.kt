package dev.nova.tv.finder.website

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.finder.streamflix.extractors.VidrockExtractor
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
    /** §56 metadata-addressed API form (Videasy): when set, seeding and
     *  the sweep build this URL from title/year/imdb instead of the
     *  page templates above. Params: (tmdbId, title, year, imdbId). */
    val movieMetaUrl: ((Long, String, String, String) -> String)? = null,
    /** Params: (tmdbId, season, episode, title, year, imdbId). */
    val tvMetaUrl: ((Long, Int, Int, String, String, String) -> String)? = null
)

/**
 * The §58 roster: Streamflix's TmdbProvider EN server list, exposed
 * through the NativeProvider shim so LibraryStore health (keyed by
 * these ids), the plugin engine and the Sources UI keep working
 * unchanged. Order mirrors upstream getServers (VixSrc, Videasy@1,
 * Moviesapi@2 movie-only, 2Embed, VidsrcNet, VidLink, VidsrcRu,
 * Vidflix, Vidrock fan-out collapsed to its fragment-less API URL,
 * Vidzee fan-out as one entry per backend, PrimeSrc via its /s list
 * URL), then Nova's §57 registry additions (VidFast, MultiEmbed,
 * SmashyStream, PStream, MovieSrc) and the remaining template-able
 * registry services Nova carried before (VidSrc.to, VidNest, Vidora).
 *
 * Ids reuse the pre-§58 health keys wherever a service survives, so
 * tombstones/removals keep their meaning; dropped mirrors' records
 * go dormant (re-added later with the site/addon tiers). Frembed has
 * no URL template (its servers come from a network API) and sits this
 * run out. Health/removal state lives in LibraryStore.
 */
object NativeServers {

    private fun qEncode(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")

    // Videasy metadata-API templates (§56/§58): endpoint per backend.
    private fun videasyMovieMeta(endpoint: String): (Long, String, String, String) -> String =
        { id, title, year, imdb ->
            "https://api.videasy.net/$endpoint/sources-with-title" +
                "?title=${qEncode(title)}&mediaType=movie&year=${qEncode(year)}" +
                "&tmdbId=$id&imdbId=${qEncode(imdb)}"
        }

    private fun videasyTvMeta(endpoint: String): (Long, Int, Int, String, String, String) -> String =
        { id, s, e, title, year, imdb ->
            "https://api.videasy.net/$endpoint/sources-with-title" +
                "?title=${qEncode(title)}&mediaType=tv&year=${qEncode(year)}" +
                "&tmdbId=$id&imdbId=${qEncode(imdb)}&episodeId=$e&seasonId=$s"
        }

    private fun videasyProvider(id: String, name: String, endpoint: String, movieOnly: Boolean = false) =
        NativeProvider(
            id = id, name = name, homeUrl = "https://player.videasy.net",
            movieUrl = { id -> "https://player.videasy.net/movie/$id" },
            tvUrl = { id, s, e -> if (movieOnly) "" else "https://player.videasy.net/tv/$id/$s/$e" },
            movieMetaUrl = videasyMovieMeta(endpoint),
            tvMetaUrl = if (movieOnly) null else videasyTvMeta(endpoint)
        )

    // Vidzee English/international fan-out (§58): regional non-English
    // backends (Viet, Hindi, Bengali, Tamil, Telugu, Malayalam) removed.
    private val vidzeeBackends = listOf(
        "vidzee" to ("Nflix" to 0),
        "vidzee-duke" to ("Duke" to 1),
        "vidzee-glory" to ("Glory" to 2),
        "vidzee-nazy" to ("Nazy" to 3),
        "vidzee-atlas" to ("Atlas" to 4),
        "vidzee-drag" to ("Drag" to 5),
        "vidzee-achilles" to ("Achilles" to 6),
        "vidzee-velocita" to ("Velocità" to 8)
    )

    private fun vidzeeProviders(): List<NativeProvider> = vidzeeBackends.map { (id, backend) ->
        val (backendName, sr) = backend
        NativeProvider(
            id = id,
            name = if (sr == 0) "Vidzee" else "Vidzee $backendName",
            homeUrl = "https://player.vidzee.wtf",
            movieUrl = { id -> "https://player.vidzee.wtf/api/server?id=$id&sr=$sr" },
            tvUrl = { id, s, e -> "https://player.vidzee.wtf/api/server?id=$id&ss=$s&ep=$e&sr=$sr" }
        )
    }

    val ALL: List<NativeProvider> = listOf(
        NativeProvider(
            id = "vixsrc", name = "VixSrc", homeUrl = "https://vixsrc.to",
            movieUrl = { id -> "https://vixsrc.to/api/movie/$id" },
            tvUrl = { id, s, e -> "https://vixsrc.to/api/tv/$id/$s/$e" }
        ),
        videasyProvider("videasy", "Videasy", "mb-flix"),
        NativeProvider(
            id = "moviesapi-club", name = "MoviesAPI.club", homeUrl = "https://moviesapi.club",
            movieUrl = { id -> "https://moviesapi.club/movie/$id" },
            // Movie-only upstream; blank TV embed = no row (guarded in seed).
            tvUrl = { _, _, _ -> "" }
        ),
        NativeProvider(
            id = "2embed", name = "2Embed", homeUrl = "https://www.2embed.cc",
            movieUrl = { id -> "https://www.2embed.cc/embed/$id" },
            tvUrl = { id, s, e -> "https://www.2embed.cc/embedtv/$id&s=$s&e=$e" }
        ),
        NativeProvider(
            id = "vidsrc-net", name = "VidSrc.net", homeUrl = "https://vidsrc-embed.ru",
            movieUrl = { id -> "https://vidsrc-embed.ru/embed/movie?tmdb=$id" },
            tvUrl = { id, s, e -> "https://vidsrc-embed.ru/embed/tv?tmdb=$id&season=$s&episode=$e" }
        ),
        NativeProvider(
            id = "vidlink", name = "VidLink", homeUrl = "https://vidlink.pro",
            movieUrl = { id -> "https://vidlink.pro/movie/$id" },
            tvUrl = { id, s, e -> "https://vidlink.pro/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-ru", name = "VidSrc.ru", homeUrl = "https://vidsrc.ru",
            movieUrl = { id -> "https://vidsrc.ru/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.ru/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidflix", name = "Vidflix", homeUrl = "https://vidflix.club",
            movieUrl = { id -> "https://vidflix.club/api/movie/$id" },
            tvUrl = { id, s, e -> "https://vidflix.club/api/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidrock", name = "VidRock", homeUrl = "https://vidrock.net",
            movieUrl = { id -> "https://vidrock.net/api/movie/${VidrockExtractor.encodeId(id.toString())}" },
            tvUrl = { id, s, e -> "https://vidrock.net/api/tv/${VidrockExtractor.encodeId("${id}_${s}_$e")}" }
        )
    ) + vidzeeProviders() + listOf(
        NativeProvider(
            id = "primesrc", name = "PrimeSrc", homeUrl = "https://primesrc.me",
            movieUrl = { id -> "https://primesrc.me/api/v1/s?tmdb=$id&type=movie" },
            tvUrl = { id, s, e -> "https://primesrc.me/api/v1/s?tmdb=$id&season=$s&episode=$e&type=tv" }
        ),
        videasyProvider("videasy-yoru", "Videasy Yoru", "cdn", movieOnly = true),
        videasyProvider("videasy-cypher", "Videasy Cypher", "downloader2"),
        videasyProvider("videasy-sage", "Videasy Sage", "1movies"),
        videasyProvider("videasy-breach", "Videasy Breach", "m4uhd"),
        videasyProvider("videasy-vyse", "Videasy Vyse", "hdmovie"),
        // Nova §57 registry additions (protocols Streamflix never carried).
        NativeProvider(
            id = "vidfast", name = "VidFast", homeUrl = "https://vidfast.pro",
            movieUrl = { id -> "https://vidfast.pro/movie/$id?autoPlay=true" },
            tvUrl = { id, s, e -> "https://vidfast.pro/tv/$id/$s/$e?autoPlay=true" }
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
            id = "smashystream", name = "SmashyStream (player)", homeUrl = "https://player.smashystream.com",
            movieUrl = { id -> "https://player.smashystream.com/playere.php?tmdb=$id" },
            tvUrl = { id, s, e -> "https://player.smashystream.com/playere.php?tmdb=$id&season=$s&episode=$e" }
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
        // Remaining template-able registry services Nova carried before.
        NativeProvider(
            id = "vidsrc-to", name = "VidSrc.to", homeUrl = "https://vidsrc.to",
            movieUrl = { id -> "https://vidsrc.to/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.to/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidnest", name = "VidNest", homeUrl = "https://vidnest.io",
            movieUrl = { id -> "https://vidnest.io/movie/$id" },
            tvUrl = { id, s, e -> "https://vidnest.io/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidora", name = "Vidora", homeUrl = "https://vidora.stream",
            movieUrl = { id -> "https://vidora.stream/movie/$id" },
            tvUrl = { id, s, e -> "https://vidora.stream/tv/$id/$s/$e" }
        ),
        // FMHY / verified VidSrc mirror family (RCP/prorcp + WebView fallback).
        NativeProvider(
            id = "vidsrc-net-path", name = "VidSrc.net (path)", homeUrl = "https://vidsrc.net",
            movieUrl = { id -> "https://vidsrc.net/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.net/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-me", name = "VidSrc.me", homeUrl = "https://vidsrc.me",
            movieUrl = { id -> "https://vidsrc.me/embed/movie?tmdb=$id" },
            tvUrl = { id, s, e -> "https://vidsrc.me/embed/tv?tmdb=$id&season=$s&episode=$e" }
        ),
        NativeProvider(
            id = "vidsrcme-ru", name = "VidSrcMe.ru", homeUrl = "https://vidsrcme.ru",
            movieUrl = { id -> "https://vidsrcme.ru/embed/movie?tmdb=$id" },
            tvUrl = { id, s, e -> "https://vidsrcme.ru/embed/tv?tmdb=$id&season=$s&episode=$e" }
        ),
        NativeProvider(
            id = "vidsrc-in", name = "VidSrc.in", homeUrl = "https://vidsrc.in",
            movieUrl = { id -> "https://vidsrc.in/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.in/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-io", name = "VidSrc.io", homeUrl = "https://vidsrc.io",
            movieUrl = { id -> "https://vidsrc.io/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.io/embed/tv/$id/$s/$e" }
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
            id = "vidsrc-win", name = "VidSrc.win", homeUrl = "https://vidsrc.win",
            movieUrl = { id -> "https://vidsrc.win/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.win/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-rip", name = "VidSrc.rip", homeUrl = "https://vidsrc.rip",
            movieUrl = { id -> "https://vidsrc.rip/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.rip/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-nl", name = "VidSrc.nl", homeUrl = "https://vidsrc.nl",
            movieUrl = { id -> "https://vidsrc.nl/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.nl/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-bz", name = "VidSrc.bz", homeUrl = "https://vidsrc.bz",
            movieUrl = { id -> "https://vidsrc.bz/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.bz/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-work", name = "VidSrc.work", homeUrl = "https://vidsrc.work",
            movieUrl = { id -> "https://vidsrc.work/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.work/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-su", name = "VidSrc.su", homeUrl = "https://vidsrc.su",
            movieUrl = { id -> "https://vidsrc.su/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.su/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-mov", name = "VidSrc.mov", homeUrl = "https://vidsrc.mov",
            movieUrl = { id -> "https://vidsrc.mov/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.mov/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-sh", name = "VidSrc.sh", homeUrl = "https://vidsrc.sh",
            movieUrl = { id -> "https://vidsrc.sh/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.sh/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-cc", name = "VidSrc.cc", homeUrl = "https://vidsrc.cc",
            movieUrl = { id -> "https://vidsrc.cc/v2/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.cc/v2/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vid-src-top", name = "Vid-Src.top", homeUrl = "https://vid-src.top",
            movieUrl = { id -> "https://vid-src.top/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vid-src.top/embed/tv/$id/$s/$e" }
        ),
        // Active mirrors for existing extractors.
        NativeProvider(
            id = "vidfast-vc", name = "VidFast (.vc)", homeUrl = "https://vidfast.vc",
            movieUrl = { id -> "https://vidfast.vc/movie/$id" },
            tvUrl = { id, s, e -> "https://vidfast.vc/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidnest-fun", name = "VidNest (.fun)", homeUrl = "https://vidnest.fun",
            movieUrl = { id -> "https://vidnest.fun/movie/$id" },
            tvUrl = { id, s, e -> "https://vidnest.fun/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "2embed-skin", name = "2Embed (.skin)", homeUrl = "https://www.2embed.skin",
            movieUrl = { id -> "https://www.2embed.skin/embed/$id" },
            tvUrl = { id, s, e -> "https://www.2embed.skin/embedtv/$id&s=$s&e=$e" }
        ),
        NativeProvider(
            id = "superembed", name = "SuperEmbed", homeUrl = "https://www.superembed.stream",
            movieUrl = { id -> "https://www.superembed.stream/?video_id=$id&tmdb=1" },
            tvUrl = { id, s, e -> "https://www.superembed.stream/?video_id=$id&tmdb=1&s=$s&e=$e" }
        ),
        NativeProvider(
            id = "smashystream-xyz", name = "SmashyStream (.xyz)", homeUrl = "https://smashystream.xyz",
            movieUrl = { id -> "https://smashystream.xyz/movie/$id" },
            tvUrl = { id, s, e -> "https://smashystream.xyz/tv/$id/$s/$e" }
        ),
        // FMHY Streaming Sites / Aggregators / Embed APIs (English, WebView-sniffed with ad filter).
        NativeProvider(
            id = "vidking", name = "VidKing", homeUrl = "https://www.vidking.net",
            movieUrl = { id -> "https://www.vidking.net/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://www.vidking.net/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidcore", name = "VidCore", homeUrl = "https://vidcore.org",
            movieUrl = { id -> "https://vidcore.org/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidcore.org/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidapi", name = "VidAPI", homeUrl = "https://vidapi.xyz",
            movieUrl = { id -> "https://vidapi.xyz/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidapi.xyz/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidbinge", name = "VidBinge", homeUrl = "https://vidbinge.com",
            movieUrl = { id -> "https://vidbinge.com/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://vidbinge.com/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidspark", name = "VidSpark", homeUrl = "https://vidspark.to",
            movieUrl = { id -> "https://vidspark.to/movie/$id" },
            tvUrl = { id, s, e -> "https://vidspark.to/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "moviesapi-to", name = "MoviesAPI.to", homeUrl = "https://moviesapi.to",
            movieUrl = { id -> "https://moviesapi.to/movie/$id" },
            tvUrl = { id, s, e -> "https://moviesapi.to/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "autoembed", name = "AutoEmbed", homeUrl = "https://player.autoembed.cc",
            movieUrl = { id -> "https://player.autoembed.cc/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://player.autoembed.cc/embed/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "embed-su", name = "Embed.su", homeUrl = "https://embed.su",
            movieUrl = { id -> "https://embed.su/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://embed.su/embed/tv/$id/$s/$e" }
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
            id = "hexa", name = "Hexa", homeUrl = "https://hexa.su",
            movieUrl = { id -> "https://hexa.su/watch/movie/$id" },
            tvUrl = { id, s, e -> "https://hexa.su/watch/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidbox", name = "VidBox", homeUrl = "https://vidbox.wtf",
            movieUrl = { id -> "https://vidbox.wtf/movie/$id" },
            tvUrl = { id, s, e -> "https://vidbox.wtf/tv/$id/$s/$e" }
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
            id = "cineby", name = "Cineby", homeUrl = "https://www.cineby.app",
            movieUrl = { id -> "https://www.cineby.app/movie/$id" },
            tvUrl = { id, s, e -> "https://www.cineby.app/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "111movies", name = "111movies", homeUrl = "https://111movies.com",
            movieUrl = { id -> "https://111movies.com/movie/$id" },
            tvUrl = { id, s, e -> "https://111movies.com/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "embedmaster", name = "EmbedMaster", homeUrl = "https://embdmstrplayer.com",
            movieUrl = { id -> "https://embdmstrplayer.com/movie/$id" },
            tvUrl = { id, s, e -> "https://embdmstrplayer.com/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidpro", name = "VidPro", homeUrl = "https://player.vidpro.top",
            movieUrl = { id -> "https://player.vidpro.top/embed/movie/$id" },
            tvUrl = { id, s, e -> "https://player.vidpro.top/embed/$id/$s/$e" }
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
