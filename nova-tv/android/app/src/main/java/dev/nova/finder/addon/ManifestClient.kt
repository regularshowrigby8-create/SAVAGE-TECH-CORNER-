package dev.nova.finder.addon

import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

class ManifestClient {

    enum class Source { URL, FRAME, EXTERNAL, TORRENT, YT }

    data class Stream(
        val source: Source,
        val url: String? = null,
        val infoHash: String? = null,
        val name: String? = null,
        val quality: String? = null,
        val headers: Map<String, String> = emptyMap(),
        val notWebReady: Boolean = false,
        val bingeGroup: String? = null,
        val countries: List<String> = emptyList(),
    )

    private val knownMovie = "tt1254207"
    private val knownSeries = listOf("tt0115341", "tt0944947")
    private val blockedStreamTokens = listOf(
        "magnet:", ".torrent", "btih:", "infohash", "info_hash",
        "torrentio", "torrentsdb", "realdebrid", "real-debrid",
        "alldebrid", "torbox", "premiumize", "debrid"
    )

    private fun root(base: String): String = base.trim().trimEnd('/')

    private fun encodeId(raw: String): String = URLEncoder.encode(raw.trim(), "UTF-8")
        .replace("%3A", ":")
        .replace("+", "%20")

    private fun safeHttpUrl(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (!value.startsWith("http://", ignoreCase = true) &&
            !value.startsWith("https://", ignoreCase = true)
        ) return null
        val low = value.lowercase()
        return if (blockedStreamTokens.any { it in low }) null else value
    }

    fun manifest(base: String): Manifest? {
        // Keep path case: two addon paths that differ only by case can be
        // distinct deployments on case-sensitive hosts.
        val key = root(base)
        val now = System.currentTimeMillis()
        manifestCache[key]?.takeIf { it.expiresAtMs > now }?.let { return it.value }
        // A per-base monitor provides single-flight behavior without caching
        // media responses or holding a global network lock.
        val lock = manifestLocks.computeIfAbsent(key) { Any() }
        return synchronized(lock) {
            val cached = manifestCache[key]?.takeIf { it.expiresAtMs > System.currentTimeMillis() }
            if (cached != null) {
                cached.value
            } else {
                val value = fetchManifest(base)
                // Positive manifests get a short TTL; failures are cached only
                // briefly so a transient outage does not hide the addon.
                manifestCache[key] = CachedManifest(
                    value, System.currentTimeMillis() + if (value == null) 15_000L else 300_000L
                )
                if (manifestCache.size > MAX_MANIFEST_CACHE) manifestCache.clear()
                value
            }
        }
    }

    private fun fetchManifest(base: String): Manifest? =
        Http.get("${root(base)}/manifest.json", emptyMap(), 1_500_000, rateLimitKey = root(base)).body
            .takeIf { it.trimStart().startsWith("{") }
            ?.let { Manifest.parse(it) }

    /**
     * Configurable addons normally serve an HTML `/configure` page, not JSON.
     * Never reject the addon for that: keep the stub manifest, flag
     * [Manifest.needsConfig], and let the sample-stream probe decide.
     */
    fun configured(base: String, m: Manifest): Manifest {
        if (m.configurable != true) return m
        val raw = Http.get("${root(base)}/configure", emptyMap(), 1_500_000, rateLimitKey = root(base)).body
        if (!raw.trimStart().startsWith("{")) return m.copy(needsConfig = true)
        val real = Manifest.parse(raw)
        return if (real != null && real.resourceNames.isNotEmpty()) real else m.copy(needsConfig = true)
    }

    /**
     * Sample ids in the form each declared stream type needs. A series-only
     * addon must not be probed with a movie id (and vice versa); addons that
     * declare both get a fallback so one empty sample does not hide the other.
     */
    fun sampleIds(m: Manifest): List<Pair<String, String>> {
        val withPrefix = m.resources.flatMap { it.idPrefixes } + m.idPrefixes
        val streamTypes = m.resources.filter { it.name.equals("stream", ignoreCase = true) }
            .flatMap { it.types }.ifEmpty { m.types }
            .map { if (it.equals("tv", ignoreCase = true)) "series" else it.lowercase() }
            .distinct()
        val supportsSeries = streamTypes.any { it == "series" || it == "tv" }
        val supportsMovie = streamTypes.any { it == "movie" }
        val out = LinkedHashSet<Pair<String, String>>()
        when {
            withPrefix.any { it.startsWith("kitsu", ignoreCase = true) } ->
                out += "series" to "kitsu:1"
            withPrefix.any { it.startsWith("mal", ignoreCase = true) } ->
                out += "series" to "mal:1"
            supportsSeries && !supportsMovie -> knownSeries.forEach { out += "series" to it }
            supportsMovie && !supportsSeries -> out += "movie" to knownMovie
            else -> {
                out += "movie" to knownMovie
                knownSeries.forEach { out += "series" to it }
            }
        }
        // Some community manifests omit types even though they serve streams.
        // Keep a safe movie/series fallback rather than returning no probe at all.
        if (out.isEmpty()) {
            out += "movie" to knownMovie
            knownSeries.forEach { out += "series" to it }
        }
        return out.toList()
    }

    /** Backwards-compatible single-sample entry point. */
    fun sampleId(m: Manifest): Pair<String, String>? = sampleIds(m).firstOrNull()

    /**
     * Real video id. A series needs `{id}:{season}:{episode}` [41][42] and the season the addon
     * actually carries has to come from its own meta, or the stream call is answered empty [46].
     */
    fun videoId(base: String, type: String, metaId: String): String {
        if (type != "series") return metaId
        val metaKey = metaId.replace(Regex(""":\d+:\d+$"""), "")
        val raw = Http.get("${root(base)}/meta/series/${encodeId(metaKey)}.json", mapOf("Accept" to "application/json"),
            2_000_000, rateLimitKey = root(base)).body
        val first = runCatching {
            JSONObject(raw).optJSONObject("meta")?.optJSONArray("videos")
                ?.optJSONObject(0)?.optString("id")
        }.getOrNull()
        return first?.takeIf { it.isNotBlank() } ?: "$metaKey:1:1"
    }

    fun streams(base: String, type: String, id: String): List<Stream>? {
        val raw = Http.get("${root(base)}/stream/$type/${encodeId(id)}.json", mapOf("Accept" to "application/json"),
            2_000_000, rateLimitKey = root(base)).body
        if (!raw.trimStart().startsWith("{")) return null
        val arr = runCatching { JSONObject(raw).optJSONArray("streams") }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val hints = o.optJSONObject("behaviorHints")
            val proxy = hints?.optJSONObject("proxyHeaders")?.optJSONObject("request")
            val headers = LinkedHashMap<String, String>()
            headers["Referer"] = "${root(base)}/"
            if (proxy != null) {
                for (k in proxy.keys()) {
                    proxy.optString(k).takeIf { it.isNotBlank() }?.let { headers[k] = it }
                }
            }
            // Community addons use both proxyHeaders.request and a plain
            // behaviorHints.headers object. Preserve either replay contract.
            val alternateHeaders = hints?.optJSONObject("headers") ?: o.optJSONObject("headers")
            if (alternateHeaders != null) {
                for (k in alternateHeaders.keys()) {
                    alternateHeaders.optString(k).takeIf { it.isNotBlank() }
                        ?.let { headers.putIfAbsent(k, it) }
                }
            }
            val countries = hints?.optJSONArray("countryWhitelist")?.let { a ->
                (0 until a.length()).map { a.optString(it).lowercase() }.filter { it.isNotBlank() }
            }.orEmpty()

            val infoHash = o.optString("infoHash").takeIf { it.isNotBlank() }
            // An infoHash makes the item a torrent even if a provider also
            // includes a debrid URL. Never let that URL bypass the policy.
            val url = if (infoHash == null) safeHttpUrl(o.optString("url")) else null
            val frame = if (infoHash == null) safeHttpUrl(o.optString("playerFrameUrl")) else null
            val external = safeHttpUrl(o.optString("externalUrl"))
            val source = when {
                infoHash != null -> Source.TORRENT
                url != null -> Source.URL
                frame != null -> Source.FRAME
                external != null -> Source.EXTERNAL
                o.optString("ytId").isNotBlank() -> Source.YT
                else -> return@mapNotNull null
            }
            Stream(
                source = source,
                url = url ?: frame ?: external,
                infoHash = infoHash,
                name = o.optString("name").takeIf { it.isNotBlank() },
                quality = o.optString("quality").ifBlank { o.optString("description") }.takeIf { it.isNotBlank() },
                headers = headers,
                notWebReady = hints?.optBoolean("notWebReady") ?: false,
                bingeGroup = hints?.optString("bingeGroup")?.takeIf { it.isNotBlank() },
                countries = countries,
            )
        }
    }

    /** Catalogue page; `skip` is Stremio's paging key on catalogs that declare it [37]. */
    fun catalog(base: String, type: String, id: String, skip: Int): Int {
        val raw = Http.get("${root(base)}/catalog/${encodeId(type)}/${encodeId(id)}.json?skip=$skip", emptyMap(), 2_000_000,
            rateLimitKey = root(base)).body
        if (!raw.trimStart().startsWith("{")) return 0
        return runCatching { JSONObject(raw).optJSONArray("metas")?.length() ?: 0 }.getOrDefault(0)
    }

    private data class CachedManifest(val value: Manifest?, val expiresAtMs: Long)

    private companion object {
        const val MAX_MANIFEST_CACHE = 2_048
        val manifestCache = ConcurrentHashMap<String, CachedManifest>()
        val manifestLocks = ConcurrentHashMap<String, Any>()
    }
}

/** True when a sample can actually reach the direct/frame probe path. */
internal fun hasPlayableSample(streams: List<ManifestClient.Stream>): Boolean = streams.any {
    it.source == ManifestClient.Source.URL || it.source == ManifestClient.Source.FRAME
}
