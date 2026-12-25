package dev.nova.tv.assistant

/**
 * Redacts secrets and raw media URLs before any context leaves the device,
 * and enforces the strict NO addons / NO torrents guardrail locally.
 */
object MrNovaRedactor {

    private val SECRET_KV = Regex(
        """(authorization|cookie|set-cookie|token|api[_-]?key|password|secret)\s*[:=]\s*[^\s,;]+""",
        RegexOption.IGNORE_CASE
    )
    private val BEARER = Regex("""Bearer\s+[A-Za-z0-9._\-]+""", RegexOption.IGNORE_CASE)
    private val DEVICE_TOKEN = Regex("""mnv_dev_[A-Za-z0-9]+""")
    private val STREAM_URL = Regex("""https?://[^\s"'<>]+(\.m3u8|\.mpd|\.mp4|\.mkv)[^\s"'<>]*""", RegexOption.IGNORE_CASE)

    private val ADDON_TORRENT_PATTERN = Regex(
        """\b(stremio|torrent|magnet:|infohash|debrid|real-?debrid|alldebrid|premiumize|torbox|piratebay|1337x|rarbg|yts|nyaa|stremio-addons\.net|api\.strem\.io)\b""",
        RegexOption.IGNORE_CASE
    )

    fun redact(input: String, maxLen: Int = 3500): String {
        if (input.isBlank()) return ""
        return input
            .replace(SECRET_KV) { m -> "${m.groupValues[1]}=[REDACTED]" }
            .replace(BEARER, "Bearer [REDACTED]")
            .replace(DEVICE_TOKEN, "[DEVICE_TOKEN]")
            .replace(STREAM_URL, "[STREAM_URL_REDACTED]")
            .take(maxLen)
    }

    fun containsAddonOrTorrent(input: String): Boolean =
        ADDON_TORRENT_PATTERN.containsMatchIn(input)

    fun isHardTask(query: String): Boolean = Regex(
        """\b(repo|github|codeberg|git\.gay|gitgud|manifest|import|plugin|provider|js\s+provider|nuvio|kotlin|compose|crash|stacktrace|architecture|exoplayer|media3|build|ci|duplicate)\b""",
        RegexOption.IGNORE_CASE
    ).containsMatchIn(query)
}
