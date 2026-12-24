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
    val tvUrl: (Long, Int, Int) -> String,
    /** §56 metadata-addressed API form (Videasy): when set, seeding and
     *  the sweep build this URL from title/year/imdb instead of the
     *  page templates above. Params: (tmdbId, title, year, imdbId). */
    val movieMetaUrl: ((Long, String, String, String) -> String)? = null,
    /** Params: (tmdbId, season, episode, title, year, imdbId). */
    val tvMetaUrl: ((Long, Int, Int, String, String, String) -> String)? = null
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
 *
 * §55 roster expansion (38 servers): union of the Streamflix TmdbProvider
 * global roster (its per-service Extractor mainUrls/templates: VidsrcNet,
 * VidsrcRu, Vidflix, VixSrc, VidRock, Vidzee, PrimeSrc, MoviesAPI.club),
 * Astralchemist/tmdb-embed-providers (verified-alive core/extras), and
 * moodmoviebot's provider table (Vidy, Vidora, Vidrift, VidNest, CineSrc,
 * AnyEmbed, VidSrc.sh). Extraction protocols for the new families land
 * with the §55 embed-service stage; until then §54 health demotion
 * retires mirrors that don't answer.",
 */
object NativeServers {

    val ALL: List<NativeProvider> = listOf(
        NativeProvider(
            id = "vidfast", name = "VidFast", homeUrl = "https://vidfast.pro",
            movieUrl = { id -> "https://vidfast.pro/movie/$id?autoPlay=true" },
            tvUrl = { id, s, e -> "https://vidfast.pro/tv/$id/$s/$e?autoPlay=true" }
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
            tvUrl = { id, s, e -> "https://player.videasy.net/tv/$id/$s/$e" },
            // §56: Streamflix never opens the player page; it calls the
            // metadata API (Neon endpoint) and unwraps with enc-dec.
            // VideasyExtractor in the registry speaks that protocol.
            movieMetaUrl = { id, title, year, imdb ->
                "https://api.videasy.net/mb-flix/sources-with-title" +
                    "?title=${qEncode(title)}&mediaType=movie&year=${qEncode(year)}" +
                    "&tmdbId=$id&imdbId=${qEncode(imdb)}"
            },
            tvMetaUrl = { id, s, e, title, year, imdb ->
                "https://api.videasy.net/mb-flix/sources-with-title" +
                    "?title=${qEncode(title)}&mediaType=tv&year=${qEncode(year)}" +
                    "&tmdbId=$id&imdbId=${qEncode(imdb)}&episodeId=$e&seasonId=$s"
            }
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
            movieUrl = { id -> "https://vidfast.vc/movie/$id?autoPlay=true" },
            tvUrl = { id, s, e -> "https://vidfast.vc/tv/$id/$s/$e?autoPlay=true" }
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
        ),
        // -- §55 roster expansion (Streamflix/moodmoviebot templates) -
        NativeProvider(
            id = "vidsrc-net", name = "VidSrc.net", homeUrl = "https://vidsrc-embed.ru",
            movieUrl = { id -> "https://vidsrc-embed.ru/embed/movie?tmdb=$id" },
            tvUrl = { id, s, e -> "https://vidsrc-embed.ru/embed/tv?tmdb=$id&season=$s&episode=$e" }
        ),
        NativeProvider(
            id = "vidsrc-ru", name = "VidSrc.ru", homeUrl = "https://vidsrc.ru",
            movieUrl = { id -> "https://vidsrc.ru/movie/$id" },
            tvUrl = { id, s, e -> "https://vidsrc.ru/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidsrc-sh", name = "VidSrc.sh", homeUrl = "https://vidsrc.sh",
            movieUrl = { id -> "https://vidsrc.sh/embed/movie?tmdb=$id&autoplay=1" },
            tvUrl = { id, s, e -> "https://vidsrc.sh/embed/tv?tmdb=$id&season=$s&episode=$e&autoplay=1" }
        ),
        NativeProvider(
            id = "vidflix", name = "Vidflix", homeUrl = "https://vidflix.club",
            movieUrl = { id -> "https://vidflix.club/api/movie/$id" },
            tvUrl = { id, s, e -> "https://vidflix.club/api/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vixsrc", name = "VixSrc", homeUrl = "https://vixsrc.to",
            movieUrl = { id -> "https://vixsrc.to/api/movie/$id" },
            tvUrl = { id, s, e -> "https://vixsrc.to/api/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidrock", name = "VidRock", homeUrl = "https://vidrock.net",
            movieUrl = { id -> "https://vidrock.net/api/movie/${vidrockEncode(id.toString())}" },
            tvUrl = { id, s, e -> "https://vidrock.net/api/tv/${vidrockEncode("${id}_${s}_$e")}" }
        ),
        NativeProvider(
            id = "vidzee", name = "Vidzee", homeUrl = "https://player.vidzee.wtf",
            movieUrl = { id -> "https://player.vidzee.wtf/api/server?id=$id" },
            tvUrl = { id, s, e -> "https://player.vidzee.wtf/api/server?id=$id&ss=$s&ep=$e" }
        ),
        NativeProvider(
            id = "primesrc", name = "PrimeSrc", homeUrl = "https://primesrc.me",
            movieUrl = { id -> "https://primesrc.me/api/v1/s?tmdb=$id&type=movie" },
            tvUrl = { id, s, e -> "https://primesrc.me/api/v1/s?tmdb=$id&season=$s&episode=$e&type=tv" }
        ),
        NativeProvider(
            // Streamflix MoviesapiExtractor is movie-only (TV delegates to
            // Vidora); the tv template is the unverified mirror guess.
            id = "moviesapi-club", name = "MoviesAPI.club", homeUrl = "https://moviesapi.club",
            movieUrl = { id -> "https://moviesapi.club/movie/$id" },
            tvUrl = { id, s, e -> "https://moviesapi.club/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "smashystream", name = "SmashyStream (player)", homeUrl = "https://player.smashystream.com",
            movieUrl = { id -> "https://player.smashystream.com/playere.php?tmdb=$id" },
            tvUrl = { id, s, e -> "https://player.smashystream.com/playere.php?tmdb=$id&season=$s&episode=$e" }
        ),
        NativeProvider(
            id = "anyembed", name = "AnyEmbed", homeUrl = "https://player.smashystream.com",
            movieUrl = { id -> "https://player.smashystream.com/movie/$id" },
            tvUrl = { id, s, e -> "https://player.smashystream.com/tv/$id?s=$s&e=$e" }
        ),
        NativeProvider(
            id = "vidy", name = "Vidy", homeUrl = "https://www.vidy.st",
            movieUrl = { id -> "https://www.vidy.st/movie/$id?autoplay=true" },
            tvUrl = { id, s, e -> "https://www.vidy.st/tv/$id/$s/$e?autoplay=true" }
        ),
        NativeProvider(
            id = "vidora", name = "Vidora", homeUrl = "https://vidora.ac",
            movieUrl = { id -> "https://vidora.ac/movie/$id" },
            tvUrl = { id, s, e -> "https://vidora.ac/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "vidrift", name = "Vidrift", homeUrl = "https://embed.vidrift.net",
            movieUrl = { id -> "https://embed.vidrift.net/embed2/play#type=movie&id=$id&autonext=0" },
            tvUrl = { id, s, e -> "https://embed.vidrift.net/embed2/play#type=tv&id=$id&season=$s&episode=$e&autonext=0" }
        ),
        NativeProvider(
            id = "vidnest", name = "VidNest", homeUrl = "https://vidnest.fun",
            movieUrl = { id -> "https://vidnest.fun/movie/$id" },
            tvUrl = { id, s, e -> "https://vidnest.fun/tv/$id/$s/$e" }
        ),
        NativeProvider(
            id = "cinesrc", name = "CineSrc", homeUrl = "https://cinesrc.st",
            movieUrl = { id -> "https://cinesrc.st/embed/movie/$id?autoPlay=true" },
            tvUrl = { id, s, e -> "https://cinesrc.st/embed/tv/$id?s=$s&e=$e&autoPlay=true" }
        )
    )

    /**
     * VidRock path segment: AES/CBC (key = passphrase bytes, IV = first
     * 16 key bytes), base64url without padding — the same encoding
     * Streamflix's VidrockExtractor builds its /api/movie|tv/ URLs with.
     */
    private fun vidrockEncode(data: String): String {
        val key = "x7k9mPqT2rWvY8zA5bC3nF6hJ2lK4mN9".toByteArray(Charsets.UTF_8)
        val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.IvParameterSpec(key.copyOfRange(0, 16))
        )
        return java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(cipher.doFinal(data.toByteArray(Charsets.UTF_8)))
    }

    /** Query-value encoding for metadata-addressed API templates (§56). */
    private fun qEncode(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")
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
