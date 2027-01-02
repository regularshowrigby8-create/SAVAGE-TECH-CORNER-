package dev.nova.tv.finder

/**
 * The five source-engine integrations from `SOURCE_ENGINE_RESEARCH.md`, as
 * switches the viewer owns instead of behaviour that silently happened.
 *
 * Each one is a different kind of bet, so each one is separate: nothing here
 * replaces a lane, and turning one off can only make the run cheaper, never
 * leave a title with no producers.
 */
enum class ResearchOption(
    val id: String,
    val label: String,
    /** One line for the Settings row. */
    val detail: String,
    val defaultOn: Boolean
) {
    VIDSRC_DECODERS(
        "vidsrc_decoders",
        "Vidsrc decoders",
        "Try the rcp / prorcp decode chain. Off: skip the family (30 s saved per title).",
        true
    ),
    ADDON_LIST_SEED(
        "addon_list_seed",
        "Curated addon seed",
        "Install the curated live addon manifests on boot (stremio-addons-list pattern).",
        true
    ),
    CLOUDSTREAM_EXTRACTORS(
        "cloudstream_extractors",
        "CloudStream extractors",
        "Include the dood / streamwish / filecdn extractor family. Off: ranked last.",
        false
    ),
    RANK_PRESETS(
        "rank_presets",
        "Rank presets",
        "AIOStreams-style criteria: proven English 1080p+ first. Off: arrival order.",
        false
    ),
    TUNNEL_SPOUT(
        "tunnel_spout",
        "Tunnel spout",
        "Run Cloudflare-walled / obfuscated containers (CNCVerse). Off: skip .vfm shells.",
        false
    );

    companion object {
        val defaults: Set<String> = entries.filter { it.defaultOn }.map { it.id }.toSet()
        fun of(id: String): ResearchOption? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Process-wide readable copy of the switches. `SettingsStore` owns the truth and
 * pushes it here on load and on every toggle, so the finder layers can ask a
 * plain object instead of threading a store through every call site.
 */
object ResearchFlags {
    @Volatile
    private var enabled: Set<String> = ResearchOption.defaults

    fun isOn(option: ResearchOption): Boolean = option.id in enabled

    fun isOn(id: String): Boolean = id in enabled

    fun snapshot(): Map<String, Boolean> =
        ResearchOption.entries.associate { it.id to (it.id in enabled) }

    fun set(ids: Set<String>) {
        enabled = ids
    }
}
