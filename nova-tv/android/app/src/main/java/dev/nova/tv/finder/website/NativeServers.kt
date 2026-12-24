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

    // Vidzee fan-out (§58): upstream sr=0..13 backends as first-class
    // roster entries (own health keys; base "vidzee" keeps the old id).
    private val vidzeeBackends = listOf(
        "vidzee" to ("Nflix" to 0),
        "vidzee-duke" to ("Duke" to 1),
        "vidzee-glory" to ("Glory" to 2),
        "vidzee-nazy" to ("Nazy" to 3),
        "vidzee-atlas" to ("Atlas" to 4),
        "vidzee-drag" to ("Drag" to 5),
        "vidzee-achilles" to ("Achilles" to 6),
        "vidzee-viet" to ("Viet" to 7),
        "vidzee-velocita" to ("Velocità" to 8),
        "vidzee-hindi" to ("Hindi" to 9),
        "vidzee-bengali" to ("Bengali" to 10),
        "vidzee-tamil" to ("Tamil" to 11),
        "vidzee-telugu" to ("Telugu" to 12),
        "vidzee-malayalam" to ("Malayalam" to 13)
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
