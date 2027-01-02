package dev.nova.tv.finder.website

import dev.nova.tv.data.repo.DiagTrace

/**
 * The ten anchor sources, tried **first** by every producer — ordered by what a
 * real 21-minute playback trace proved, not by how many mirrors the FMHY
 * catalogue lists.
 *
 * The previous order was a hypothesis built from mirror counts, and the trace
 * refuted it: `vixsrc` led the fleet and answered 403 on every title, `vidsrc`
 * followed and spent 30 s per title on a `rcp` chain that never resolved, while
 * `vidrock` — which answered in 466–1255 ms on every single title — sat third.
 * Wave one was being spent on the mirrors that do not answer.
 *
 * The order now:
 *   1. `vidrock`  — direct JSON, answered on every title in the session.
 *   2. `vidzee`   — dcloud/tik backends, 457–3119 ms.
 *   3. `vidlink`  — answers, but 12–16 s and its CDN 403s.
 *   4. `vixsrc`   — 403 bot wall; kept, one attempt, never a wave.
 *   5. `vidsrc`   — 18 mirrors, all `Can't retrieve rcp` / 404 / timeout.
 *   6. `aether`   — every variant: sniff found no stream.
 *   7. `vidcore`  — yields `manifest.vfm`, a wrapper the player cannot open.
 *   8. `flixer`   — WebView-only, was starved by the shared slot lane.
 *   9. `2embed`   — WebView-only, same.
 *  10. `rivestream` — sniff found no stream at 12–30 s.
 *
 * Nothing is deleted: the fleet is still ten families and still a priority list,
 * not a replacement. A family that starts answering climbs again on the next
 * health cycle, which is exactly what the trace-driven order is for.
 */
object AnchorFleet {

    /** The ten families, trace order: what played leads, what never answered follows. */
    val FAMILIES: List<String> = listOf(
        "vidrock",    // 466–1255 ms, every title, never failed
        "vidzee",     // 457–3119 ms via dcloud/tik
        "vidlink",    // answers, but 12–16 s and the CDN 403s
        "vixsrc",     // 403 bot wall on every title
        "vidsrc",     // 18 mirrors, all rcp-fail / 404 / 30 s timeout
        "aether",     // every variant: sniff found no stream
        "vidcore",    // yields manifest.vfm, which the player cannot open
        "flixer",     // WebView-only, starved by the slot cap
        "2embed",     // WebView-only, starved by the slot cap
        "rivestream"  // sniff found no stream at 12–30 s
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
