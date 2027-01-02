package dev.nova.finder.addon

import org.json.JSONArray
import org.json.JSONObject

/** One resource object. `types` and `idPrefixes` are per-resource, not global [28][38]. */
data class Resource(val name: String, val types: List<String>, val idPrefixes: List<String>)

data class Manifest(
    val id: String?,
    val name: String?,
    val version: String?,
    val resources: List<Resource>,
    val types: List<String>,
    val idPrefixes: List<String>,
    val catalogs: List<Catalog>,
    val configurable: Boolean?,
    /** True when /configure returned an HTML config page: keep the stub manifest. */
    val needsConfig: Boolean = false,
) {
    data class Catalog(val type: String?, val id: String?, val name: String?, val extra: Set<String>)

    val resourceNames: List<String> get() = resources.map { it.name }

    /** True when the addon can answer a stream request for a known id. */
    val streamOnly: Boolean get() = resources.any { it.name == "stream" } && catalogs.isEmpty()

    companion object {
        private val VIDEO_TYPES = setOf("movie", "series", "tv", "anime")

        private fun strings(arr: JSONArray?): List<String> =
            if (arr == null) emptyList()
            else (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }

        fun parse(raw: String): Manifest? = runCatching {
            val o = JSONObject(raw)
            if (o.optString("id").isBlank() || o.optString("name").isBlank()) return null

            val res = o.optJSONArray("resources")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val obj = arr.optJSONObject(i)
                    if (obj != null) {
                        val n = obj.optString("name")
                        if (n.isBlank()) null else Resource(n, strings(obj.optJSONArray("types")),
                            strings(obj.optJSONArray("idPrefixes")))
                    } else {
                        val n = arr.optString(i)
                        if (n.isBlank()) null else Resource(n, emptyList(), emptyList())
                    }
                }
            }.orEmpty().distinctBy { it.name }

            val types = strings(o.optJSONArray("types"))
            if (res.isEmpty() || types.isEmpty()) return null

            val cats = o.optJSONArray("catalogs")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val c = arr.optJSONObject(i) ?: return@mapNotNull null
                    Catalog(c.optString("type"), c.optString("id"), c.optString("name"),
                        c.optJSONArray("extra")?.let { e ->
                            (0 until e.length()).mapNotNull { k ->
                                e.optJSONObject(k)?.optString("name")?.takeIf { s -> s.isNotBlank() }
                            }.toSet()
                        }.orEmpty())
                }
            }.orEmpty()

            Manifest(
                o.optString("id"), o.optString("name"), o.optString("version"),
                res, types, strings(o.optJSONArray("idPrefixes")), cats,
                o.optBoolean("configurable", false),
            )
        }.getOrNull()

        /** Returns null when valid, a reason when not. A catalogue is optional. */
        fun validate(m: Manifest): String? {
            val names = m.resourceNames
            if (names.none { it == "stream" || it == "catalog" }) return "no stream or catalog"
            if (m.types.none { it in VIDEO_TYPES }) return "no video type"
            if (names.contains("stream") && m.types.all { it == "other" }) return "meta only"
            return null
        }

        /** `configurable` only counts once `/configure` has actually produced a manifest. */
        fun score(m: Manifest, configured: Boolean): Int = (
            (if (m.resourceNames.contains("stream")) 40 else 0) +
                (if (m.resourceNames.contains("catalog")) 15 else 0) +
                (minOf(m.catalogs.size, 4) * 5) +
                (m.types.count { it in VIDEO_TYPES } * 5) +
                (if (m.idPrefixes.isNotEmpty()) 5 else 0) +
                (if (configured) 10 else 0)
            ).coerceAtMost(100)
    }
}
