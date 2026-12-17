package dev.nova.tv.finder

/**
 * Route C: keyless direct-HTTP manifests, tried first and independent of every
 * directory.
 *
 * The public Stremio directories answer, but ranking puts torrent indexes,
 * debrid configurations and auth-gated addons first; Nova correctly refuses
 * all of those and the viewer sees "no sources". A small allowlist of manifests
 * that have been live-verified to return plain `http(s)` stream URLs for
 * public IMDb ids -- anonymous, no configurationRequired -- is the one lever
 * that reliably fills the first source list.
 *
 * Rules for this list:
 *  - a base is added only after [python/scripts/finder_effectiveness_checker.py]
 *    proves at least one `http(s)` stream for `tt0111161` (and `tt0903747:1:1`
 *    for series) passing [StreamRules.classify] with no infoHash and no
 *    notWebReady flag;
 *  - a base that starts returning only torrents or starts banning is removed
 *    before release;
 *  - no key, token or account is ever stored here; a provider that needs one
 *    does not belong in route C.
 *
 * Pure, so `ops/test_finder_logic.py` executes the membership and URL rules.
 */
object CuratedHttpSources {

    /**
     * Manifest bases proven to return http(s) streams unconfigured.
     *
     * **Empty on 2026-12-17, deliberately.** The design's own rule is that a
     * curated base must return at least one `http(s)` stream for `tt0111161`
     * that passes [StreamRules.classify] -- no infoHash, no notWebReady. The
     * candidate checked live that day, `fenixflix.fenixhub.online`, answered a
     * valid manifest and five `https://stream.fenixhub.online/...` URLs, but
     * **every** stream carried `behaviorHints.notWebReady: true`, so
     * `classifyStream` rejects it as `not-web-ready` and it is not a curated
     * provider a normal player can use. It is recorded in [REJECTED] rather
     * than shipped as a false positive.
     *
     * Add a base here only after
     * `python3 python/scripts/finder_effectiveness_checker.py --strict` has
     * shown its streams passing the same rule; until one does, strict mode
     * fails on purpose.
     */
    val MANIFEST_BASES: List<String> = emptyList()

    /**
     * Bases examined and refused, with the observed reason. Kept beside the
     * allowlist so the decision is visible instead of the host silently
     * disappearing (the same habit as `docs/SOURCES.md`'s rejected table).
     */
    val REJECTED: List<Pair<String, String>> = listOf(
        "https://fenixflix.fenixhub.online" to
            "returns 5 https stream URLs for tt0111161, but all carry behaviorHints.notWebReady=true; classifyStream rejects them as not-web-ready"
    )

    /** Soft budget for the curated wave; the first snapshot does not wait longer. */
    const val SOFT_BUDGET_MS = 4_000L
    /** Hard budget: past this the curated wave is cancelled and A/B/D continue. */
    const val HARD_BUDGET_MS = 6_000L
    /** Per-request timeout for a curated manifest or stream call. */
    const val VERIFY_TIMEOUT_MS = 6_000L

    private val normalized: Set<String> = MANIFEST_BASES.map(::normalize).toSet()

    /** Trailing slash and `/manifest.json` stripped, lower case, no scheme change. */
    fun normalize(baseUrl: String?): String =
        baseUrl.orEmpty().trim().lowercase()
            .replace(Regex("""/manifest\.json$"""), "")
            .trimEnd('/')

    fun isCurated(baseUrl: String?): Boolean {
        val key = normalize(baseUrl)
        return key.isNotEmpty() && key in normalized
    }

    /** Curated bases whose host is [host], for the checker and for route status. */
    fun basesForHost(host: String?): List<String> {
        val wanted = host.orEmpty().trim().lowercase().removePrefix("www.")
        if (wanted.isEmpty()) return emptyList()
        return MANIFEST_BASES.filter { base ->
            runCatching { java.net.URI(base).host?.lowercase() }.getOrNull() == wanted
        }
    }

    fun manifestUrl(baseUrl: String): String {
        val base = normalize(baseUrl)
        return if (base.isEmpty()) "" else "$base/manifest.json"
    }

    /** `/stream/{type}/{id}.json`, keeping the id's colons literal (Stremio requires it). */
    fun streamUrl(baseUrl: String, type: String, id: String): String {
        val base = normalize(baseUrl)
        if (base.isEmpty()) return ""
        val safeType = type.lowercase().filter { it.isLetterOrDigit() }
        if (safeType.isEmpty()) return ""
        return "$base/stream/$safeType/${encodeSegment(id)}.json"
    }

    /** URLEncoder, `+` -> `%20`, `%3A` -> `:`; identical to `FinderRules.streamSegment`. */
    fun encodeSegment(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")
            .replace("+", "%20")
            .replace("%3A", ":", ignoreCase = true)
}
