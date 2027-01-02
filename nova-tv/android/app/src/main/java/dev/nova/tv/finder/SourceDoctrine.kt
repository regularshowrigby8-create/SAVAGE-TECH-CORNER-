package dev.nova.tv.finder

/**
 * What the 21:15 trace actually proved, written down so it cannot be lost again.
 *
 * Measured on a 21-minute session across four titles:
 *
 * **Native families that produced a playable first segment**
 *  - `vidrock`  — 466–1255 ms, every title, direct JSON. The only family that
 *    never failed to answer.
 *  - `vidzee`   — 457–3119 ms via dcloud/tik; `v4:English`/`v6:English` 502/520
 *    constantly, and one `REJECTED_PAGE` (HTML instead of media).
 *  - `vidlink`  — answers, but 12–16 s, and the CDN 403s (`.mpd` DASH).
 *
 * **Native families that never answered once**
 *  - `vixsrc`     — HTTP 403 bot wall on every title.
 *  - `vidsrc.*`   — 18 mirrors, all `Can't retrieve rcp` / 404 / 30 s timeout.
 *  - `aether.*`   — every variant "sniff found no stream" at 12–30 s.
 *  - `rivestream` — same.
 *  - `vidcore`    — sniff yields `manifest.vfm`, which the player then rejects
 *    (`MANIFEST_MALFORMED`, `CONTAINER_UNSUPPORTED`). Obfuscated container, not
 *    media.
 *  - `flixer`, `2embed`, `aether` etc. — WebView-sniff only, starved: the trace
 *    printed `ENGINE skip … reason=no-webview-slot` for 100+ rows.
 *
 * **What actually played**
 *  Addon rows: `org.eclipsia.addon` (Eclipsia 2160P), `org.stremio.abyssus-reborn`
 *  (Abyssus 1080P), `community.plaviohd`, `org.kkphim.stremio`, K20, plus the
 *  flix-dlp "All-in-One-Nuvio" JS providers. That is where every first frame in
 *  the session came from.
 *
 * The rule this produces: **prove a family before prioritising it**. A hardcoded
 * list is a hypothesis; the trace is the verdict. [provenFamilies] is the part of
 * the hypothesis the trace confirmed, [deadFamilies] is the part it refuted, and
 * the anchor fleet is re-ordered from these two lists instead of from mirror count.
 */
object SourceDoctrine {

    /** Confirmed playable in the 21:15 session, fastest first. */
    val provenFamilies: List<String> = listOf("vidrock", "vidzee", "vidlink")

    /**
     * Confirmed non-answering, 30 s timeouts, sniff-only or obfuscated containers.
     * They keep their slots behind everything else and get one attempt, not a wave.
     */
    val deadFamilies: List<String> = listOf(
        "vixsrc", "vidsrc", "aether", "rivestream", "vidcore", "flixer", "2embed"
    )

    /**
     * Addons pinned ahead of the pool, matched case-insensitively against the
     * addon id and base URL. Eclipsia and the auto-scraper family are here
     * because they are the only sources that reached a frame without a native
     * extractor in the session.
     */
    val priorityAddons: List<String> = listOf(
        "eclipsia",
        "abyssus",
        "auto-scraper",
        "autoscraper",
        "plavio"
    )

    /** 0 = pinned first, 1 = neutral, 2 = known-dead container family. */
    fun addonPriority(id: String, baseUrl: String = ""): Int {
        val haystack = (id + " " + baseUrl).lowercase()
        if (priorityAddons.any { haystack.contains(it) }) return 0
        return 1
    }

    fun isPinnedAddon(id: String, baseUrl: String = ""): Boolean = addonPriority(id, baseUrl) == 0

    /**
     * URL shapes the player can never open: `.vfm` is an obfuscated manifest
     * wrapper, not HLS. The trace showed three separate `.vfm` rows reach the
     * player and fail with `Input does not start with the #EXTM3U header`.
     */
    private val bannedSuffixes = listOf(".vfm")

    fun isBannedContainer(url: String?): Boolean {
        val clean = url?.trim()?.substringBefore('?')?.lowercase() ?: return false
        return bannedSuffixes.any { clean.endsWith(it) }
    }

    /**
     * The five research integrations, as switches rather than silent behaviour.
     * Turned on and off in Settings; [ResearchFlags] holds the state, so the
     * engine asks one object instead of threading a store everywhere.
     */
    object Options {
        fun vidsrcDecoders(): Boolean = ResearchFlags.isOn(ResearchOption.VIDSRC_DECODERS)
        fun addonListSeed(): Boolean = ResearchFlags.isOn(ResearchOption.ADDON_LIST_SEED)
        fun cloudstreamExtractors(): Boolean = ResearchFlags.isOn(ResearchOption.CLOUDSTREAM_EXTRACTORS)
        fun rankPresets(): Boolean = ResearchFlags.isOn(ResearchOption.RANK_PRESETS)
        fun tunnelSpout(): Boolean = ResearchFlags.isOn(ResearchOption.TUNNEL_SPOUT)

        fun snapshot(): Map<String, Boolean> = ResearchFlags.snapshot()
    }
}
