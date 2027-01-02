package dev.nova.tv.finder.website

import dev.nova.tv.data.repo.DiagTrace

/**
 * The ten anchor sources, tried **first** by every producer.
 *
 * Why a hardcoded fleet is not the same as hardcoding the answer: these ten are
 * the families that carry the widest catalogues (the FMHY catalogue's own mirror
 * counts put `vidsrc` at 18 mirrors, `aether` at 7, `rivestream`/`vidcore` at 6,
 * `arrowtv`/`flixer`/`spacedom` at 5, `vidzee`/`vidnest`/`vidbox` at 4), and
 * within each family the mirrors are the same backend. Trying them first means
 * wave one answers with a *family verdict* in a second or two instead of
 * spending that second on 98 EMBED_ONLY rows that share one absence.
 *
 * The order is deliberate:
 *   1. `vixsrc`     — VixCloud, direct JSON, fastest in the 14:41 trace.
 *   2. `vidlink`    — Orion/Luna, direct HLS.
 *   3. `vidrock`    — plaintext path + AES, direct JSON.
 *   4. `vidzee`     — four EN backends (dcloud/tik/v4:English/v6:English), the
 *                     one family that produced a `REG … OK` verdict early.
 *   5. `vidsrc`     — the 18-mirror family; one mirror per wave, never two.
 *   6. `aether`     — FMHY multi-server family (7 mirrors).
 *   7. `rivestream` — 6 mirrors, own extractor.
 *   8. `vidcore`    — 6 mirrors (org/net/nest), own extractor.
 *   9. `flixer`     — 5 mirrors, EN-only catalogue.
 *  10. `2embed`+`multiembed` — JSON `srcUrl` shells, single request each.
 *
 * Anything outside the fleet keeps its existing health ordering behind these,
 * so this is a priority list, not a replacement.
 */
object AnchorFleet {

    /** Family keys in the order they are tried. */
    val FAMILIES: List<String> = listOf(
        "vixsrc",
        "vidlink",
        "vidrock",
        "vidzee",
        "vidsrc",
        "aether",
        "rivestream",
        "vidcore",
        "flixer",
        "2embed"
    )

    /** Families that are also recorded under an alias by the FMHY catalogue. */
    private val ALIASES: Map<String, String> = mapOf(
        "multiembed" to "2embed",
        "getsuperembed" to "2embed",
        "embed" to "2embed",
        "vidsrcme" to "vidsrc",
        "vidsrc-net" to "vidsrc",
        "vidsrc-sh" to "vidsrc",
        "vidsrc-pm" to "vidsrc",
        "vidzee-wtf" to "vidzee",
        "aether-server" to "aether",
        "rive" to "rivestream",
        "vidcore-org" to "vidcore",
        "vidnest" to "vidcore",
        "flixer-gd" to "flixer"
    )

    /** 0 for the first anchor, [FAMILIES].size for everything else. */
    fun rank(provider: NativeProvider): Int {
        val family = normalize(provider.family.ifBlank { provider.id })
        val idx = FAMILIES.indexOf(family)
        return if (idx >= 0) idx else FAMILIES.size
    }

    fun isAnchor(provider: NativeProvider): Boolean = rank(provider) < FAMILIES.size

    fun normalize(raw: String): String {
        val key = raw.trim().lowercase().substringBefore('-').substringBefore('.')
        return ALIASES[key] ?: key
    }

    /**
     * Anchor-first ordering with one mirror per family before any second mirror
     * of the same family. Everything not in the fleet keeps its relative order
     * behind the anchors, so health ranking still decides among the rest.
     */
    fun order(providers: List<NativeProvider>): List<NativeProvider> {
        if (providers.size < 2) return providers
        val anchors = providers.filter { isAnchor(it) }
        val rest = providers.filterNot { isAnchor(it) }
        val firstMirror = ArrayList<NativeProvider>(FAMILIES.size)
        val laterMirrors = ArrayList<NativeProvider>()
        val seenFamilies = HashSet<String>()
        val rankedAnchors = anchors.sortedBy { rank(it) }
        for (p in rankedAnchors) {
            val family = normalize(p.family.ifBlank { p.id })
            if (seenFamilies.add(family)) firstMirror += p else laterMirrors += p
        }
        val ordered = firstMirror + laterMirrors + rest
        if (anchors.isNotEmpty()) {
            DiagTrace.log(
                "ANCHOR",
                "fleet=" + firstMirror.size + "/" + FAMILIES.size +
                    " [ " + firstMirror.joinToString(", ") { it.family } + " ]" +
                    " mirrors=" + laterMirrors.size + " rest=" + rest.size
            )
        }
        return ordered
    }

    /** Line for the metrics/assistant: which anchors are resident right now. */
    fun coverage(providers: List<NativeProvider>): String {
        val present = providers.map { normalize(it.family.ifBlank { it.id }) }.toSet()
        val missing = FAMILIES.filter { it !in present }
        return if (missing.isEmpty()) {
            "anchors=10/10"
        } else {
            "anchors=" + (FAMILIES.size - missing.size) + "/10 missing=" + missing.joinToString(",")
        }
    }
}
