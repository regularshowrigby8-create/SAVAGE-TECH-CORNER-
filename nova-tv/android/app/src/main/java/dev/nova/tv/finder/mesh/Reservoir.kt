package dev.nova.tv.finder.mesh

/**
 * The reservoir: the mesh's only output. Dedupe by canonical URL, count by
 * family, keep the order a player wants (diverse families first, verified
 * first inside a family).
 *
 * It is *not* a ledger the other lanes read. Nothing here can stall the
 * play-first lane, the legacy sweep or the player: a caller that ignores the
 * reservoir loses nothing but the mesh's own finds.
 */
class Reservoir(
    private val maxPerFamily: Int = 6,
    private val maxTotal: Int = 120
) {
    private val entries = LinkedHashMap<String, MeshCandidate>()
    private val families = HashMap<String, MutableList<String>>()
    private val dead = HashSet<String>()

    @Synchronized
    fun add(candidate: MeshCandidate): Boolean {
        if (candidate.url.isBlank()) return false
        val key = canonical(candidate.url)
        if (key.isEmpty() || dead.contains(key) || entries.containsKey(key)) return false
        val family = candidate.familyKey.ifBlank { hostFamily(candidate.url) }
        val members = families.getOrPut(family) { ArrayList() }
        if (members.size >= maxPerFamily) return false
        if (entries.size >= maxTotal) return false
        entries[key] = candidate.copy(familyKey = family)
        members += key
        return true
    }

    @Synchronized
    fun addAll(candidates: List<MeshCandidate>): Int = candidates.count { add(it) }

    /** A system proved this URL dead (S50 verdict): never emit it again. */
    @Synchronized
    fun markDead(url: String) {
        val key = canonical(url)
        dead += key
        entries.remove(key)?.let { families[it.familyKey]?.remove(key) }
    }

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun familyCount(): Int = families.count { it.value.isNotEmpty() }

    @Synchronized
    fun familyOf(url: String): String? = entries[canonical(url)]?.familyKey

    /**
     * Player order, computed on read: families round-robin, verified rows first
     * inside a family. Round-robin is what stops one prolific backend from
     * owning the list — the same failure the play-first lane had when 98
     * EMBED_ONLY rows starved the four fast API families.
     */
    @Synchronized
    fun snapshot(): List<MeshCandidate> {
        val byFamily = families
            .filterValues { it.isNotEmpty() }
            .mapValues { (_, keys) ->
                keys.mapNotNull { entries[it] }
                    .sortedWith(compareByDescending<MeshCandidate> { it.verified }.thenBy { it.label })
            }
        val order = ArrayList<MeshCandidate>(entries.size)
        val cursors = HashMap<String, Int>()
        var progressed = true
        while (progressed) {
            progressed = false
            for (family in byFamily.keys) {
                val idx = cursors[family] ?: 0
                val rows = byFamily.getValue(family)
                if (idx < rows.size) {
                    order += rows[idx]
                    cursors[family] = idx + 1
                    progressed = true
                }
            }
        }
        return order
    }

    @Synchronized
    fun clear() {
        entries.clear()
        families.clear()
    }

    companion object {
        private val TRACKING = setOf(
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
            "fbclid", "gclid", "ref", "referrer", "spm", "si"
        )

        /** Scheme+host lowercased, tracking params dropped, trailing slash gone. */
        fun canonical(url: String): String {
            val trimmed = url.trim()
            if (trimmed.isEmpty()) return ""
            val schemeEnd = trimmed.indexOf("://")
            val (scheme, rest) = if (schemeEnd > 0) {
                trimmed.substring(0, schemeEnd).lowercase() to trimmed.substring(schemeEnd + 3)
            } else {
                "" to trimmed
            }
            val hashless = rest.substringBefore('#')
            val hostEnd = hashless.indexOf('/').let { if (it < 0) hashless.length else it }
            val host = hashless.substring(0, hostEnd).lowercase()
            val pathAndQuery = hashless.substring(hostEnd)
            val path = pathAndQuery.substringBefore('?')
            val query = pathAndQuery.substringAfter('?', "")
                .split('&')
                .filter { it.isNotBlank() }
                .filterNot { TRACKING.contains(it.substringBefore('=').lowercase()) }
                .joinToString("&")
            val cleanPath = if (path.length > 1) path.trimEnd('/') else path
            val prefix = if (scheme.isEmpty()) "" else "$scheme://"
            return prefix + host + cleanPath + if (query.isEmpty()) "" else "?$query"
        }

        /** Registrable-ish host family for candidates whose system gives none. */
        fun hostFamily(url: String): String {
            val host = url.substringAfter("://", url).substringBefore('/').substringBefore(':')
            return host.lowercase().split('.').takeLast(2).joinToString(".")
        }
    }
}
