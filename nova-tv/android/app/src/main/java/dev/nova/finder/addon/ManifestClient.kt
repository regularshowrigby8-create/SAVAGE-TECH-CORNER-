package dev.nova.finder.addon

import org.json.JSONObject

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

    fun manifest(base: String): Manifest? =
        Http.get("$base/manifest.json", emptyMap(), 1_500_000).body
            .takeIf { it.trimStart().startsWith("{") }
            ?.let { Manifest.parse(it) }

    /** Uses the configured manifest when the addon is configurable; null means unusable. */
    fun configured(base: String, m: Manifest): Manifest? {
        if (m.configurable != true) return m
        val raw = Http.get("$base/configure", emptyMap(), 1_500_000).body
        if (!raw.trimStart().startsWith("{")) return null
        val real = Manifest.parse(raw) ?: return null
        return if (real.resourceNames.isEmpty()) null else real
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
        val raw = Http.get("$base/meta/series/$metaKey.json", mapOf("Accept" to "application/json"),
            2_000_000).body
        val first = runCatching {
            JSONObject(raw).optJSONObject("meta")?.optJSONArray("videos")
                ?.optJSONObject(0)?.optString("id")
        }.getOrNull()
        return first?.takeIf { it.isNotBlank() } ?: "$metaKey:1:1"
    }

    fun streams(base: String, type: String, id: String): List<Stream>? {
        val raw = Http.get("$base/stream/$type/$id.json", mapOf("Accept" to "application/json"),
            2_000_000).body
        if (!raw.trimStart().startsWith("{")) return null
        val arr = runCatching { JSONObject(raw).optJSONArray("streams") }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val hints = o.optJSONObject("behaviorHints")
            val proxy = hints?.optJSONObject("proxyHeaders")?.optJSONObject("request")
            val headers = LinkedHashMap<String, String>()
            headers["Referer"] = "$base/"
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

            val url = o.optString("url").takeIf { it.startsWith("http") }
            val frame = o.optString("playerFrameUrl").takeIf { it.startsWith("http") }
            val external = o.optString("externalUrl").takeIf { it.startsWith("http") }
            val source = when {
                url != null -> Source.URL
                frame != null -> Source.FRAME
                o.optString("infoHash").isNotBlank() -> Source.TORRENT
                external != null -> Source.EXTERNAL
                o.optString("ytId").isNotBlank() -> Source.YT
                else -> return@mapNotNull null
            }
            Stream(
                source = source,
                url = url ?: frame ?: external,
                infoHash = o.optString("infoHash").takeIf { it.isNotBlank() },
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
        val raw = Http.get("$base/catalog/$type/$id.json?skip=$skip", emptyMap(), 2_000_000).body
        if (!raw.trimStart().startsWith("{")) return 0
        return runCatching { JSONObject(raw).optJSONArray("metas")?.length() ?: 0 }.getOrDefault(0)
    }
}
