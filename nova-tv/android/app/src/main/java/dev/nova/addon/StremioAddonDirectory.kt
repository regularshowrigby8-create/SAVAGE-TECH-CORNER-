package dev.nova.addon

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Live Stremio Community Addon Directory provider for the isolated Addon Lane.
 *
 * Pulls real community addons from the official Stremio addon collection API
 * (`https://api.strem.io/addonscollection.json`) plus the community directory
 * mirror (`https://stremio-addons.net/api/addons`), strictly filtering out all
 * torrent / P2P / debrid / non-HTTPS addons via [AddonTorrentGuard].
 *
 * Zero imports from `dev.nova.tv.*`.
 */
data class DirectoryFetchResult(
    val addons: List<BundledAddon>,
    val sourceLabel: String,
    val isLive: Boolean,
    val blockedCount: Int = 0
)

class StremioAddonDirectory(
    private val client: OkHttpClient = defaultClient()
) {
    suspend fun fetchCatalog(): DirectoryFetchResult = withContext(Dispatchers.IO) {
        val merged = LinkedHashMap<String, BundledAddon>()
        var blockedTotal = 0
        val hitSources = mutableListOf<String>()

        for ((label, url) in DIRECTORY_ENDPOINTS) {
            val body = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "NovaAddonDirectory/1.0")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                }
            }.getOrNull() ?: continue

            val (parsed, blocked) = parseDirectoryJsonWithStats(body, label)
            blockedTotal += blocked
            if (parsed.isNotEmpty()) {
                hitSources += label
                parsed.forEach { a ->
                    val key = canonicalManifestKey(a.manifestUrl)
                    merged.putIfAbsent(key, a)
                }
            }
        }

        // Always include curated non-torrent stream/subtitle essentials if absent.
        CURATED_FALLBACK.forEach { a ->
            merged.putIfAbsent(canonicalManifestKey(a.manifestUrl), a)
        }

        val sorted = merged.values.sortedWith(
            compareByDescending<BundledAddon> { it.providesStreams }
                .thenByDescending { it.score }
                .thenBy { it.name.lowercase() }
        )

        if (hitSources.isNotEmpty()) {
            DirectoryFetchResult(
                addons = sorted,
                sourceLabel = "Live: ${hitSources.joinToString(" + ")} · ${sorted.size} non-torrent addons",
                isLive = true,
                blockedCount = blockedTotal
            )
        } else {
            DirectoryFetchResult(
                addons = sorted,
                sourceLabel = "Curated Stremio directory · ${sorted.size} addons (offline fallback)",
                isLive = false,
                blockedCount = blockedTotal
            )
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        val DIRECTORY_ENDPOINTS: List<Pair<String, String>> = listOf(
            "api.strem.io" to "https://api.strem.io/addonscollection.json",
            "stremio-addons.net" to "https://stremio-addons.net/api/addons"
        )

        private fun canonicalManifestKey(url: String): String =
            url.trim().substringBefore('?').lowercase().trimEnd('/')

        fun parseDirectoryJson(raw: String, sourceLabel: String = "stremio"): List<BundledAddon> =
            parseDirectoryJsonWithStats(raw, sourceLabel).first

        fun parseDirectoryJsonWithStats(
            raw: String,
            sourceLabel: String = "stremio"
        ): Pair<List<BundledAddon>, Int> {
            val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList<BundledAddon>() to 0
            val array: JsonArray = when (root) {
                is JsonArray -> root
                is JsonObject -> {
                    val nested = listOf("addons", "items", "data", "results")
                        .firstNotNullOfOrNull { k -> (root[k] as? JsonArray) }
                    nested ?: return emptyList<BundledAddon>() to 0
                }
                else -> return emptyList<BundledAddon>() to 0
            }

            val out = LinkedHashMap<String, BundledAddon>()
            var blocked = 0
            for (elem in array) {
                val obj = elem as? JsonObject ?: continue
                val manifest = (obj["manifest"] as? JsonObject) ?: obj
                val transportUrl = (
                    obj["transportUrl"]?.str()
                        ?: obj["manifestUrl"]?.str()
                        ?: obj["url"]?.str()
                        ?: ""
                    ).trim()
                if (transportUrl.isEmpty()) continue
                val manifestUrl = normalizeManifestUrl(transportUrl)
                val name = manifest["name"]?.str()?.trim().orEmpty().ifBlank {
                    manifestUrl.removePrefix("https://").substringBefore('/')
                }
                val description = manifest["description"]?.str()?.trim().orEmpty()

                if (!AddonTorrentGuard.isSafeManifestUrl(manifestUrl) ||
                    !AddonTorrentGuard.isNonTorrentMetadata(name, description, manifestUrl)
                ) {
                    blocked++
                    continue
                }

                val resources = extractStringTokens(manifest["resources"])
                val types = extractStringTokens(manifest["types"])
                val providesStreams = resources.any { it.equals("stream", ignoreCase = true) }
                val providesSubs = resources.any { it.equals("subtitles", ignoreCase = true) }
                val lowText = "$name $description ${types.joinToString(" ")}".lowercase()
                val category = when {
                    providesStreams && ("live" in lowText || "iptv" in lowText || "channel" in lowText || "tv" in types && "movie" !in types && "series" !in types) -> "live_tv"
                    providesStreams && ("anime" in lowText || "kitsu" in lowText || "anilist" in lowText) -> "anime"
                    providesStreams -> "http_streams"
                    providesSubs -> "subtitles"
                    else -> "metadata"
                }

                val rawId = manifest["id"]?.str()?.trim().orEmpty()
                    .ifBlank { "dir-" + manifestUrl.lowercase().hashCode().toUInt().toString(16) }
                val safeId = rawId.lowercase().replace(Regex("[^a-z0-9._-]"), "-").take(64)
                val key = canonicalManifestKey(manifestUrl)
                if (key in out) continue

                out[key] = BundledAddon(
                    id = "stremio-$safeId",
                    name = name.take(60),
                    category = category,
                    manifestUrl = manifestUrl,
                    base = manifestUrl.removeSuffix("/manifest.json"),
                    description = description.replace('\n', ' ').take(140),
                    providesStreams = providesStreams,
                    source = sourceLabel,
                    score = if (providesStreams) 82 else if (providesSubs) 75 else 60,
                    torrentFree = true,
                    removable = true,
                    isCustom = true
                )
            }
            return out.values.toList() to blocked
        }

        private fun normalizeManifestUrl(raw: String): String {
            val trimmed = raw.trim().replaceFirst(Regex("^stremio://", RegexOption.IGNORE_CASE), "https://")
            val noQuery = trimmed.substringBefore('?')
            return if (noQuery.endsWith("/manifest.json", ignoreCase = true)) {
                trimmed
            } else {
                trimmed.trimEnd('/') + "/manifest.json"
            }
        }

        private fun extractStringTokens(elem: JsonElement?): List<String> {
            val arr = elem as? JsonArray ?: return emptyList()
            return arr.mapNotNull { item ->
                when (item) {
                    is JsonObject -> item["name"]?.str()
                    else -> item.str()
                }
            }
        }

        private fun JsonElement.str(): String? = runCatching { jsonPrimitive.contentOrNull }.getOrNull()

        /** Clean, deduplicated non-torrent fallback catalog mirroring top community addons. */
        val CURATED_FALLBACK: List<BundledAddon> = listOf(
            BundledAddon("nuvio-streams", "Nuvio Streams", "http_streams", "https://nuviostreams.hayd.uk/manifest.json", description = "Direct HTTP/HLS movie & TV streams", providesStreams = true, score = 100),
            BundledAddon("webstreamr", "WebStreamr", "http_streams", "https://webstreamr.hayd.uk/manifest.json", description = "Direct HTTPS/HLS streams from web hosts", providesStreams = true, score = 98),
            BundledAddon("ggplay-http", "GGPlay HTTP", "http_streams", "https://ggplay-gf.vercel.app/manifest.json", description = "Direct HTTP/HLS 4K & 1080p movie/series streams", providesStreams = true, score = 95),
            BundledAddon("flix-streams", "Flix-Streams", "http_streams", "https://flixnest.app/flix-streams/manifest.json", description = "Direct HTTP movie and series streams", providesStreams = true, score = 93),
            BundledAddon("stremify-http", "Stremify HTTP", "http_streams", "https://stremify.elfhosted.com/manifest.json", description = "Multi-provider direct HTTP streams", providesStreams = true, score = 92),
            BundledAddon("penguplay-http", "PenguPlay HTTP", "http_streams", "https://pengu.uk/manifest.json", description = "Direct HTTPS movie & series streams", providesStreams = true, score = 90),
            BundledAddon("sootio-http", "Sootio HTTP", "http_streams", "https://sootiofortheweebs.midnightignite.me/manifest.json", description = "Direct HTTP streams (movies, series, anime)", providesStreams = true, score = 88),
            BundledAddon("vidsrc-strem", "VidSrc Strem", "http_streams", "https://vidsrc-api-stremio.vercel.app/manifest.json", description = "Direct HTTPS stream resolver addon", providesStreams = true, score = 85),
            BundledAddon("public-domain-movies", "Public Domain Movies", "http_streams", "https://stremio-public-domain-foreign.now.sh/manifest.json", description = "Official public domain movie streams", providesStreams = true, score = 84),
            BundledAddon("archive-org-movies", "Archive.org Movies", "http_streams", "https://caching.stremio.net/stremio-archive-org.now.sh/manifest.json", description = "Classic & public domain Archive.org streams", providesStreams = true, score = 82),
            BundledAddon("anime-kitsu", "Anime Kitsu", "anime", "https://anime-kitsu.strem.fun/manifest.json", description = "Anime catalog & metadata (Kitsu IDs)", providesStreams = false, score = 80),
            BundledAddon("one-pace", "One Pace", "anime", "https://fed-onepace.vercel.app/manifest.json", description = "One Pace direct anime episodes", providesStreams = true, score = 78),
            BundledAddon("usa-tv", "USA TV", "live_tv", "https://848b3516657c-usatv.baby-beamup.club/manifest.json", description = "Live US television channels (HLS)", providesStreams = true, score = 85),
            BundledAddon("usa-tv-next", "USA TV Next", "live_tv", "https://raw.githubusercontent.com/yowmamasita/usa-tv-next/main/manifest.json", description = "Curated live US TV streams", providesStreams = true, score = 80),
            BundledAddon("pluto-tv", "Pluto TV Live", "live_tv", "https://dev.nebulawp.org/stremio/pluto-tv-addon/manifest.json", description = "Free ad-supported live channels", providesStreams = true, score = 78),
            BundledAddon("opensubtitles-v3", "OpenSubtitles v3", "subtitles", "https://opensubtitles-v3.strem.io/manifest.json", description = "Official multilingual subtitles", providesStreams = false, score = 99),
            BundledAddon("subdl-official", "SubDL Official", "subtitles", "https://stremio.subdl.com/manifest.json", description = "Multilingual subtitles from SubDL", providesStreams = false, score = 92),
            BundledAddon("subsource", "SubSource Subtitles", "subtitles", "https://subsource.strem.bar/manifest.json", description = "Community subtitles from SubSource", providesStreams = false, score = 86),
            BundledAddon("cinemeta", "Cinemeta", "metadata", "https://v3-cinemeta.strem.io/manifest.json", description = "Official Stremio movie & series metadata", providesStreams = false, score = 95)
        )

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
