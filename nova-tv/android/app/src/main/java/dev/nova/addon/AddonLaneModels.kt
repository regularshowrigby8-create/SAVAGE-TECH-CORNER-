package dev.nova.addon

import kotlinx.serialization.Serializable

/**
 * Pure models for the isolated non-torrent Addon Lane (`dev.nova.addon`).
 * Kept completely separate from `dev.nova.tv.finder` and `dev.nova.tv.player`.
 */
@Serializable
data class BundledAddon(
    val id: String,
    val name: String,
    val category: String = "http_streams",
    val manifestUrl: String,
    val base: String = manifestUrl.removeSuffix("/manifest.json"),
    val description: String = "",
    val providesStreams: Boolean = true,
    val source: String = "curated",
    val score: Int = 50,
    val torrentFree: Boolean = true,
    val removable: Boolean = true,
    val isCustom: Boolean = false
)

@Serializable
data class AddonSubtitle(
    val url: String,
    val lang: String = "en",
    val label: String = ""
)

@Serializable
data class AddonStream(
    val addonId: String,
    val addonName: String,
    val title: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<AddonSubtitle> = emptyList(),
    val qualityHint: String = ""
)

@Serializable
data class SeedAddonsEnvelope(
    val schema: Int = 3,
    val torrentFree: Boolean = true,
    val count: Int = 0,
    val entries: List<BundledAddon> = emptyList()
)

data class AddonResolveResult(
    val streams: List<AddonStream> = emptyList(),
    val queriedAddons: Int = 0,
    val respondingAddons: Int = 0,
    val blockedTorrentCount: Int = 0
)

/**
 * One deduplicated source row representing an addon (e.g. `Addon Latam`),
 * aggregating all of its quality/mirror variants so the Sources list stays
 * clean and qualities live inside the Player's `Quality` panel.
 */
data class AddonSourceGroup(
    val addonId: String,
    val addonName: String,
    val bestQuality: String,
    val qualitySummary: String,
    val bestStreamIndex: Int,
    val streams: List<AddonStream>
)

fun List<AddonStream>.groupByAddonSource(): List<AddonSourceGroup> {
    if (isEmpty()) return emptyList()
    val grouped = LinkedHashMap<String, MutableList<Pair<Int, AddonStream>>>()
    forEachIndexed { idx, s ->
        val key = s.addonId.ifBlank { s.addonName.lowercase() }
        grouped.getOrPut(key) { mutableListOf() }.add(idx to s)
    }
    return grouped.map { (_, pairs) ->
        val bestPair = pairs.maxByOrNull {
            qualityRank(it.second.qualityHint, it.second.title) + containerPriorityBonus(it.second.url, it.second.title)
        } ?: pairs.first()
        val qualities = pairs.mapNotNull { (_, s) ->
            s.qualityHint.trim().uppercase().takeIf { it.isNotBlank() }
        }.distinctBy { it }
            .sortedByDescending { qualityRank(it, "") }
        val summary = when {
            pairs.size == 1 -> bestPair.second.qualityHint.takeIf { it.isNotBlank() } ?: "Ready"
            qualities.isNotEmpty() -> "${pairs.size} options · ${qualities.take(3).joinToString(", ")}"
            else -> "${pairs.size} options"
        }
        AddonSourceGroup(
            addonId = bestPair.second.addonId,
            addonName = bestPair.second.addonName.ifBlank { "Addon" },
            bestQuality = bestPair.second.qualityHint.uppercase(),
            qualitySummary = summary,
            bestStreamIndex = bestPair.first,
            streams = pairs.map { it.second }
        )
    }.sortedWith(
        compareByDescending<AddonSourceGroup> { qualityRank(it.bestQuality, "") }
            .thenByDescending { it.streams.size }
    )
}

private fun qualityRank(qualityHint: String, title: String): Int {
    val blob = "$qualityHint $title".uppercase()
    return when {
        "2160P" in blob || "4K" in blob -> 400
        "1080P" in blob -> 300
        "720P" in blob -> 200
        "480P" in blob -> 100
        "360P" in blob -> 60
        else -> 50
    }
}

/**
 * Prefers adaptive HLS/DASH and standard MP4 over extensionless download blobs
 * or `.mkv` files (ExoPlayer rejects zlib-compressed MKV with `ContentCompAlgo 0`
 * as seen in real HDHub/Pixeldrain device traces).
 */
private fun containerPriorityBonus(url: String, title: String): Int {
    val path = url.substringBefore('?').substringBefore('#').lowercase()
    val lowTitle = title.lowercase()
    val lowUrl = url.lowercase()
    return when {
        path.endsWith(".m3u8") || path.endsWith(".mpd") -> 180
        path.endsWith(".mp4") -> 140
        "pixeldrain" in lowUrl || ".mkv" in path || ".mkv" in lowTitle -> -160
        else -> 0
    }
}

/** Hard non-torrent gate shared across the entire isolated Addon Lane. */
object AddonTorrentGuard {
    private val BAD_URL_TOKENS = listOf(
        "magnet:", ".torrent", "btih:", "infohash", "info_hash",
        "torrentio", "torrentsdb", "realdebrid", "real-debrid",
        "alldebrid", "torbox", "premiumize"
    )

    private val FAKE_NOTICE_TOKENS = listOf(
        "you must sign in",
        "sign in to",
        "please sign in",
        "login required",
        "please log in",
        "must log in",
        "account required",
        "api key required",
        "configure this addon",
        "supporter only",
        "subscribe to",
        "upgrade to",
        "debrid required",
        "trial ended",
        "trial expired",
        "token expired",
        "unauthorized",
        "rate limit",
        "no streams found",
        "no results found"
    )

    /** Filters out placeholder "You must sign in" / paywall / error cards disguised as streams. */
    fun isFakeNoticeStream(name: String, title: String): Boolean {
        val low = "$name $title".lowercase()
        return FAKE_NOTICE_TOKENS.any { it in low }
    }

    fun isSafeManifestUrl(raw: String): Boolean {
        val u = raw.trim()
        if (!u.startsWith("https://", ignoreCase = true)) return false
        if (!u.substringBefore('?').endsWith("/manifest.json", ignoreCase = true)) return false
        val low = u.lowercase()
        if ("localhost" in low || "127.0.0.1" in low || "0.0.0.0" in low) return false
        return BAD_URL_TOKENS.none { it in low }
    }

    fun isPlayableNonTorrentUrl(rawUrl: String?, infoHash: String? = null): Boolean {
        if (!infoHash.isNullOrBlank()) return false
        val u = rawUrl?.trim().orEmpty()
        if (u.isEmpty()) return false
        val low = u.lowercase()
        if (!low.startsWith("https://") && !low.startsWith("http://")) return false
        if (BAD_URL_TOKENS.any { it in low }) return false
        return true
    }

    fun isNonTorrentMetadata(name: String, description: String, url: String): Boolean {
        // Match against addon name and host/URL only — never description prose,
        // so legitimate addons saying "no torrents" or "torrent-free" are not dropped
        // (mirrors FinderRules.isRedundantSource).
        val low = "$name $url".lowercase()
        if (BAD_URL_TOKENS.any { it in low }) return false
        val extraBlocked = listOf(
            "torrent", "thepiratebay", "pirate bay", "1337x", "rarbg",
            "yts", "nyaa", "eztv", "kickass", "limetorrents", "magnetdl",
            "bitsearch", "debrid", "seedr", "offcloud"
        )
        return extraBlocked.none { it in low }
    }

    val WATCHABLE_VIDEO_TYPES: Set<String> = setOf("movie", "series", "tv", "anime")

    /** True only when an addon actually declares the `stream` resource for watchable video types. */
    fun isWatchableStreamAddon(resources: Collection<String>, types: Collection<String>): Boolean {
        val hasStream = resources.any { it.equals("stream", ignoreCase = true) }
        if (!hasStream) return false
        return types.isEmpty() || types.any { it.lowercase() in WATCHABLE_VIDEO_TYPES }
    }
}
