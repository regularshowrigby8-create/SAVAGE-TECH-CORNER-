package dev.nova.tv.finder.engines

import dev.nova.tv.data.repo.DiagTrace
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Supabase `nova-sources` remote Core-10 config & zero-source AI fallback client.
 *
 * Connected to `https://wqofotkiajukweuxbamq.supabase.co/functions/v1/nova-sources`
 * (backed by `public.nova_servers` holding 10 core servers + 126+ reserve servers,
 * `public.nova_title_sources`, and `public.nova_probe_events`).
 *
 * When a title resolves with 0 local streams, [probeZeroSourceFallback] asks the
 * Supabase backend to check cached title hits and probe the large reserve pool in
 * parallel, returning live installable server(s) so the UI can install them and
 * prompt the user to play immediately.
 */
class SupabaseSourcesClient(
    baseClient: OkHttpClient = OkHttpClient(),
    private val baseUrl: String = BASE_URL
) {
    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(22, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    @Volatile
    var cachedCore: List<CoreServerConfig> = core10Defaults()
        private set

    @Volatile
    var reserveCount: Int = 0
        private set

    @Serializable
    data class CoreServerConfig(
        val id: String,
        val name: String,
        val slot: Int = 0,
        val category: String = "movies_tv",
        val mirrors: List<String> = emptyList(),
        @SerialName("movie_template") val movieTemplate: String? = null,
        @SerialName("tv_template") val tvTemplate: String? = null,
        @SerialName("anime_template") val animeTemplate: String? = null,
        val protocol: String = "embed_sniff",
        val headers: Map<String, String> = emptyMap(),
        @SerialName("sub_servers") val subServers: List<String> = emptyList(),
        val qualities: List<String> = emptyList(),
        @SerialName("audio_modes") val audioModes: List<String> = emptyList(),
        @SerialName("health_score") val healthScore: Double = 0.5,
        @SerialName("avg_latency_ms") val avgLatencyMs: Int = 0,
        val notes: String? = null
    ) {
        fun urlFor(
            mediaType: String,
            tmdbId: Long = 0L,
            anilistId: Long = 0L,
            season: Int = 1,
            episode: Int = 1,
            query: String = "",
            audio: String = "sub",
            mirrorIndex: Int = 0
        ): String? {
            val mirror = mirrors.getOrNull(mirrorIndex) ?: mirrors.firstOrNull().orEmpty()
            val tpl = when (mediaType.lowercase()) {
                "anime" -> animeTemplate ?: tvTemplate ?: movieTemplate
                "series", "tv", "drama", "telenovela" -> tvTemplate ?: movieTemplate
                else -> movieTemplate ?: tvTemplate
            } ?: return mirror.ifBlank { null }
            val encQuery = URLEncoder.encode(query, "UTF-8")
            val isDub = if (audio.equals("dub", ignoreCase = true)) "true" else "false"
            return tpl
                .replace("{mirror}", mirror)
                .replace("{tmdb}", tmdbId.takeIf { it > 0L }?.toString().orEmpty())
                .replace("{anilist}", anilistId.takeIf { it > 0L }?.toString() ?: tmdbId.takeIf { it > 0L }?.toString().orEmpty())
                .replace("{s}", season.coerceAtLeast(1).toString())
                .replace("{e}", episode.coerceAtLeast(1).toString())
                .replace("{audio}", audio.lowercase())
                .replace("{isDub}", isDub)
                .replace("{query}", encQuery)
                .replace("{id}", tmdbId.takeIf { it > 0L }?.toString().orEmpty())
                .takeIf { !it.contains('{') && it.startsWith("http") }
        }
    }

    @Serializable
    data class ConfigResponse(
        val ok: Boolean = false,
        val version: Int = 1,
        val core: List<CoreServerConfig> = emptyList(),
        val reserveCount: Int = 0,
        val updatedAt: String = ""
    )

    @Serializable
    data class FallbackProbeRequest(
        val titleKey: String,
        val mediaType: String,
        val tmdbId: Long = 0L,
        val anilistId: Long = 0L,
        val title: String,
        val originalTitle: String = "",
        val season: Int = 1,
        val episode: Int = 1,
        val audio: String = "sub",
        val triedServerIds: List<String> = emptyList(),
        val maxFound: Int = 3,
        val maxProbe: Int = 20
    )

    @Serializable
    data class FallbackServer(
        val id: String,
        val name: String,
        val category: String = "movies_tv",
        val url: String = "",
        val homeUrl: String = "",
        val movieTemplate: String? = null,
        val tvTemplate: String? = null,
        val animeTemplate: String? = null,
        val protocol: String = "embed_sniff",
        val headers: Map<String, String> = emptyMap(),
        val latencyMs: Int = 0,
        val reason: String = "",
        val autoInstall: Boolean = true,
        val quality: String? = null,
        val audio: String? = null
    ) {
        fun toDynamicRecord(): DynamicServerPoolEngine.DynamicServerRecord =
            DynamicServerPoolEngine.DynamicServerRecord(
                id = id,
                name = name,
                homeUrl = homeUrl.ifBlank { url },
                movieTemplate = movieTemplate ?: url,
                tvTemplate = tvTemplate ?: url,
                family = id.substringBefore('-').substringBefore('.'),
                tier = "A",
                state = DynamicServerPoolEngine.State.ACTIVE.name,
                lastLatencyMs = latencyMs.toLong(),
                lastReason = "supabase_ai:$reason"
            )
    }

    @Serializable
    data class FallbackProbeResponse(
        val ok: Boolean = false,
        val fromCache: Boolean = false,
        val found: List<FallbackServer> = emptyList(),
        val probedCount: Int = 0,
        val durationMs: Int = 0,
        val suggestion: String = ""
    )

    @Serializable
    private data class ReportRequest(
        val serverId: String,
        val titleKey: String,
        val ok: Boolean,
        val latencyMs: Long = 0L,
        val streamUrl: String? = null,
        val quality: String? = null,
        val audio: String? = null
    )

    /** Pulls live Core-10 config from Supabase; falls back cleanly to offline defaults. */
    fun fetchCoreConfig(): ConfigResponse? {
        return runCatching {
            val req = Request.Builder().url("$baseUrl/config").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    DiagTrace.log("SUPABASE_CFG", "http=${resp.code} using offline core-10 defaults")
                    return@runCatching null
                }
                val raw = resp.body?.string().orEmpty()
                val parsed = parseConfig(raw)
                if (parsed != null && parsed.ok && parsed.core.isNotEmpty()) {
                    cachedCore = parsed.core
                    reserveCount = parsed.reserveCount
                    DiagTrace.log("SUPABASE_CFG", "synced core=${parsed.core.size} reserve=${parsed.reserveCount} v=${parsed.version}")
                }
                parsed
            }
        }.onFailure { e ->
            DiagTrace.log("SUPABASE_CFG", "offline fallback err=${e.javaClass.simpleName}")
        }.getOrNull()
    }

    /** Zero-source AI recovery: asks Supabase to probe the reserve pool and return installable backup servers. */
    fun probeZeroSourceFallback(request: FallbackProbeRequest): FallbackProbeResponse {
        return runCatching {
            val body = json.encodeToString(request).toRequestBody(jsonMedia)
            val req = Request.Builder().url("$baseUrl/probe-fallback").post(body).build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    DiagTrace.log("SUPABASE_AI", "probe-fallback http=${resp.code} key=${request.titleKey}")
                    return@runCatching FallbackProbeResponse(ok = false, suggestion = "AI fallback backend returned HTTP ${resp.code}.")
                }
                val parsed = parseFallbackResponse(raw) ?: FallbackProbeResponse(ok = false)
                DiagTrace.log(
                    "SUPABASE_AI",
                    "key=${request.titleKey} cache=${parsed.fromCache} probed=${parsed.probedCount} found=${parsed.found.size} (${parsed.found.joinToString { it.id }}) ms=${parsed.durationMs}"
                )
                parsed
            }
        }.onFailure { e ->
            DiagTrace.log("SUPABASE_AI", "probe-fallback err=${e.javaClass.simpleName}: ${e.message?.take(60)}")
        }.getOrElse {
            FallbackProbeResponse(ok = false, suggestion = "Could not reach Supabase backup pool.")
        }
    }

    /** Best-effort feedback loop so Supabase continuously tunes health scores & title cache. */
    fun reportOutcome(
        serverId: String,
        titleKey: String,
        ok: Boolean,
        latencyMs: Long = 0L,
        streamUrl: String? = null,
        quality: String? = null,
        audio: String? = null
    ) {
        if (serverId.isBlank()) return
        runCatching {
            val payload = ReportRequest(serverId, titleKey, ok, latencyMs, streamUrl, quality, audio)
            val req = Request.Builder()
                .url("$baseUrl/report")
                .post(json.encodeToString(payload).toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().close()
        }
    }

    internal fun parseConfig(raw: String): ConfigResponse? =
        runCatching { json.decodeFromString<ConfigResponse>(raw) }.getOrNull()

    internal fun parseFallbackResponse(raw: String): FallbackProbeResponse? =
        runCatching { json.decodeFromString<FallbackProbeResponse>(raw) }.getOrNull()

    companion object {
        const val BASE_URL: String = "https://wqofotkiajukweuxbamq.supabase.co/functions/v1/nova-sources"

        /**
         * Offline Core-10 lineup verified in GitHub Actions Rounds 1–2 against movies,
         * series, anime (sub+dub), telenovelas, classic TV, and K-dramas.
         */
        fun core10Defaults(): List<CoreServerConfig> = listOf(
            CoreServerConfig(
                id = "vidrock", name = "VidRock (Meta-Server)", slot = 1, category = "meta",
                mirrors = listOf("https://vidrock.net"),
                movieTemplate = "{mirror}/api/movie/{tmdb}",
                tvTemplate = "{mirror}/api/tv/{tmdb}/{s}/{e}",
                protocol = "meta_api",
                headers = mapOf("Origin" to "https://vidrock.net", "Referer" to "https://vidrock.net/"),
                subServers = listOf("Orion", "Luna"),
                qualities = listOf("1080p", "720p"),
                audioModes = listOf("orig", "multi"),
                healthScore = 0.99
            ),
            CoreServerConfig(
                id = "vidnest", name = "VidNest (Meta-Server)", slot = 2, category = "meta",
                mirrors = listOf("https://new.vidnest.fun", "https://vidnest.fun"),
                movieTemplate = "{mirror}/movie/{tmdb}",
                tvTemplate = "{mirror}/tv/{tmdb}/{s}/{e}",
                animeTemplate = "{mirror}/anime/{anilist}/{e}/{audio}",
                protocol = "meta_api",
                headers = mapOf("Origin" to "https://new.vidnest.fun", "Referer" to "https://new.vidnest.fun/"),
                subServers = listOf("FlixHQ", "YFlix", "VidZee", "RogFlix"),
                qualities = listOf("2160p", "1080p", "720p"),
                audioModes = listOf("orig", "sub", "dub", "multi"),
                healthScore = 0.88
            ),
            CoreServerConfig(
                id = "multiembed", name = "MultiEmbed (Meta-Server)", slot = 3, category = "meta",
                mirrors = listOf("https://getsuperembed.link"),
                movieTemplate = "{mirror}/?video_id={tmdb}&tmdb=1",
                tvTemplate = "{mirror}/?video_id={tmdb}&tmdb=1&s={s}&e={e}",
                protocol = "direct_json",
                headers = mapOf("Referer" to "https://getsuperembed.link/"),
                subServers = listOf("SuperEmbed"),
                qualities = listOf("1080p", "720p"),
                audioModes = listOf("orig"),
                healthScore = 0.99
            ),
            CoreServerConfig(
                id = "vidzee", name = "VidZee Standalone", slot = 4, category = "movies_tv",
                mirrors = listOf("https://core.vidzee.wtf", "https://player.vidzee.wtf"),
                movieTemplate = "https://core.vidzee.wtf/streams/movie/{tmdb}?s=dcloud&e=0",
                tvTemplate = "https://core.vidzee.wtf/streams/tv/{tmdb}/{s}/{e}?s=dcloud&e=0",
                protocol = "direct_json",
                headers = mapOf("Referer" to "https://player.vidzee.wtf/", "Origin" to "https://player.vidzee.wtf"),
                subServers = listOf("dcloud", "tik", "ipcloud", "v6:English"),
                qualities = listOf("1080p", "720p"),
                audioModes = listOf("orig", "en", "hi"),
                healthScore = 0.92
            ),
            CoreServerConfig(
                id = "vixsrc", name = "VixSrc", slot = 5, category = "movies_tv",
                mirrors = listOf("https://vixsrc.to"),
                movieTemplate = "{mirror}/api/movie/{tmdb}",
                tvTemplate = "{mirror}/api/tv/{tmdb}/{s}/{e}",
                protocol = "direct_json",
                headers = mapOf("Referer" to "https://vixsrc.to/"),
                qualities = listOf("720p", "480p"),
                audioModes = listOf("orig", "en", "it"),
                healthScore = 0.90
            ),
            CoreServerConfig(
                id = "2embed-online", name = "2Embed.online", slot = 6, category = "movies_tv",
                mirrors = listOf("https://www.2embed.online"),
                movieTemplate = "{mirror}/embed/movie/{tmdb}",
                tvTemplate = "{mirror}/embed/tv/{tmdb}/{s}/{e}",
                protocol = "embed_sniff",
                headers = mapOf("Referer" to "https://www.2embed.online/"),
                qualities = listOf("1080p", "720p"),
                audioModes = listOf("orig"),
                healthScore = 0.98
            ),
            CoreServerConfig(
                id = "megaplay", name = "MegaPlay", slot = 7, category = "anime",
                mirrors = listOf("https://megaplay.buzz"),
                animeTemplate = "{mirror}/stream/ani/{anilist}/{e}/{audio}",
                protocol = "hls_png_strip",
                headers = mapOf("Referer" to "https://megaplay.buzz/", "Origin" to "https://megaplay.buzz"),
                subServers = listOf("tcdn", "bcdn"),
                qualities = listOf("1080p", "720p"),
                audioModes = listOf("sub", "dub"),
                healthScore = 0.98
            ),
            CoreServerConfig(
                id = "anikoto", name = "AniKoto API", slot = 8, category = "anime",
                mirrors = listOf("https://anikoto.tv", "https://anikoto.site", "https://anikoto.bz"),
                animeTemplate = "{mirror}/search?keyword={query}",
                protocol = "direct_json",
                headers = mapOf("Referer" to "https://anikoto.tv/"),
                subServers = listOf("MegaPlay", "VidStream", "Kiwi"),
                qualities = listOf("1080p", "720p"),
                audioModes = listOf("sub", "dub"),
                healthScore = 0.88
            ),
            CoreServerConfig(
                id = "wlext", name = "WLEXT", slot = 9, category = "telenovela_niche",
                mirrors = listOf("https://wlext.is"),
                tvTemplate = "{mirror}/?s={query}",
                protocol = "embed_sniff",
                headers = mapOf("Referer" to "https://wlext.is/"),
                qualities = listOf("720p", "480p"),
                audioModes = listOf("en", "sub", "dub"),
                healthScore = 0.96
            ),
            CoreServerConfig(
                id = "internet-archive", name = "Internet Archive", slot = 10, category = "classic",
                mirrors = listOf("https://archive.org"),
                movieTemplate = "https://archive.org/advancedsearch.php?q=title:({query})+AND+mediatype:(movies)&fl[]=identifier,title,year,downloads&sort[]=downloads+desc&rows=10&output=json",
                tvTemplate = "https://archive.org/advancedsearch.php?q=title:({query})+AND+mediatype:(movies)&fl[]=identifier,title,year,downloads&sort[]=downloads+desc&rows=10&output=json",
                protocol = "archive_api",
                headers = mapOf("Referer" to "https://archive.org/"),
                subServers = listOf("Archive-MP4", "ClassicTV", "Prelinger"),
                qualities = listOf("720p", "480p", "360p"),
                audioModes = listOf("orig", "en"),
                healthScore = 0.99
            )
        )
    }
}
