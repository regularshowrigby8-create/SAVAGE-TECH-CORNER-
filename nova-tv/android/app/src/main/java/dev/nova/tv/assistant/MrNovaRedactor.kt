package dev.nova.tv.assistant

/**
 * Redacts secrets and raw media URLs before any context leaves the device,
 * and enforces the strict NO addons / NO torrents guardrail without
 * false-positiving on safe policy explanations ("no addons or torrents").
 */
object MrNovaRedactor {

    private val SECRET_KV = Regex(
        """(authorization|cookie|set-cookie|token|api[_-]?key|password|secret)\s*[:=]\s*[^\s,;]+""",
        RegexOption.IGNORE_CASE
    )
    private val BEARER = Regex("""Bearer\s+[A-Za-z0-9._\-]+""", RegexOption.IGNORE_CASE)
    private val DEVICE_TOKEN = Regex("""mnv_dev_[A-Za-z0-9]+""")
    private val STREAM_URL = Regex("""https?://[^\s"'<>]+(\.m3u8|\.mpd|\.mp4|\.mkv)[^\s"'<>]*""", RegexOption.IGNORE_CASE)

    /** Hard indicators that are never safe in input or output. */
    private val HARD_ADDON_TORRENT_PATTERN = Regex(
        """(magnet:\?|\b(?:infohash|real-?debrid|alldebrid|premiumize|torbox|piratebay|1337x|rarbg|yts|nyaa|stremio-addons\.net|api\.strem\.io)\b)""",
        RegexOption.IGNORE_CASE
    )

    /** Softer terms blocked when requested or recommended affirmatively. */
    private val SOFT_ADDON_TORRENT_PATTERN = Regex(
        """\b(stremio|addons?|torrents?|p2p|debrid)\b""",
        RegexOption.IGNORE_CASE
    )

    private val REQUEST_INTENT_PATTERN = Regex(
        """\b(install|add|find|give|enable|recommend|use|setup|link|search|get)\b.{0,32}\b(stremio|addons?|torrents?|debrid|p2p)\b""",
        RegexOption.IGNORE_CASE
    )

    private val NEGATION_CLAUSE_PATTERN = Regex(
        """\b(no|never|not|without|strictly\s+direct|direct[- ]server[- ]only|blocked?|forbid(?:den)?|cannot|can't|zero|excludes?|excluded|disallow(?:ed)?|refus(?:e|ed)|filter(?:ed)?|unsafe|veto(?:ed)?|policy|free[- ]only|doesn't|don't|isn't|aren't)\b""",
        RegexOption.IGNORE_CASE
    )

    private val URL_PATTERN = Regex("""https?://[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val BOILERPLATE_PATTERN = Regex(
        """\b(as an ai language model|as a large language model|i am an ai developed by)\b""",
        RegexOption.IGNORE_CASE
    )

    fun redact(input: String, maxLen: Int = 3500): String {
        if (input.isBlank()) return ""
        return input
            .replace(BEARER, "Bearer [REDACTED]")
            .replace(DEVICE_TOKEN, "[DEVICE_TOKEN]")
            .replace(SECRET_KV) { m -> "${m.groupValues[1]}=[REDACTED]" }
            .replace(STREAM_URL, "[STREAM_URL_REDACTED]")
            .take(maxLen)
    }

    /** Strict input/URL check used by ActionPlanner & pre-flight gate. */
    fun containsAddonOrTorrent(input: String): Boolean {
        if (HARD_ADDON_TORRENT_PATTERN.containsMatchIn(input)) return true
        if (REQUEST_INTENT_PATTERN.containsMatchIn(input)) return true
        // Block bare addon/torrent mentions in user queries unless clearly negated
        val clauses = input.split(Regex("""[.!?;:\n()]+"""))
        return clauses.any { c ->
            val trimmed = c.trim()
            trimmed.isNotEmpty() &&
                SOFT_ADDON_TORRENT_PATTERN.containsMatchIn(trimmed) &&
                !NEGATION_CLAUSE_PATTERN.containsMatchIn(trimmed)
        }
    }

    /**
     * Negation-aware check for LLM outputs so safe statements like
     * "Nova is direct-server-only — no addons or torrents" never trigger a false Policy veto.
     */
    fun containsUnsafeAddonOrTorrentOutput(text: String): Boolean {
        if (text.isBlank()) return false
        if (HARD_ADDON_TORRENT_PATTERN.containsMatchIn(text)) return true
        val clauses = text.split(Regex("""[.!?;:\n()]+"""))
        for (clause in clauses) {
            val c = clause.trim()
            if (c.isEmpty()) continue
            if (SOFT_ADDON_TORRENT_PATTERN.containsMatchIn(c) && !NEGATION_CLAUSE_PATTERN.containsMatchIn(c)) {
                return true
            }
        }
        return false
    }

    /** Rejects hallucinated URLs that did not come from user input, telemetry, or App Atlas. */
    fun containsHallucinatedUrl(text: String, allowedContext: String): Boolean {
        val matches = URL_PATTERN.findAll(text).toList()
        if (matches.isEmpty()) return false
        val lowerCtx = allowedContext.lowercase()
        return matches.any { m ->
            val clean = m.value.trimEnd('.', ',', ';', ':', '\'', '"', ')', ']', '}', '>').lowercase()
            clean.startsWith("http") && !lowerCtx.contains(clean)
        }
    }

    /** Runtime intelligence/quality gate for candidate model replies. */
    fun passesQualityGate(text: String, allowedContext: String): Boolean {
        val t = text.trim()
        if (t.length < 18) return false
        if (BOILERPLATE_PATTERN.containsMatchIn(t)) return false
        if (containsHallucinatedUrl(t, allowedContext)) return false
        return true
    }

    fun isHardTask(query: String): Boolean = Regex(
        """\b(repo|github|codeberg|git\.gay|gitgud|manifest|import|plugin|provider|js\s+provider|nuvio|kotlin|compose|crash|stacktrace|architecture|exoplayer|media3|build|ci|duplicate|communication|server|repair)\b""",
        RegexOption.IGNORE_CASE
    ).containsMatchIn(query)
}
