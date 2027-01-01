package dev.nova.tv.assistant

/**
 * Conversational Front-Desk & Translator (Middleman) sitting in front of Mr. Nova's
 * 7 literal worker agents.
 *
 * Why this exists:
 *  - Worker models behind the 7-agent pipeline excel at telemetry checks and strict rules,
 *    but respond robotically to casual human chat and sometimes invent "Red-zone" excuses.
 *  - The Concierge handles:
 *      1. Casual chat directly in a warm, natural tone (no jargon or fake policy blocks).
 *      2. Inbound translation: converts loose human phrasing into a crisp task brief for the 7 agents.
 *      3. Outbound translation: turns stiff agent output into plain, helpful human English.
 */
object MrNovaConcierge {

    const val CASUAL_SYSTEM_PROMPT: String =
        "You are Mr. Nova's friendly front-desk assistant inside the Nova streaming app (TV & Mobile). " +
            "Chat naturally, warmly, and concisely (1-3 short sentences, plain English, no robotic jargon). " +
            "Never mention 'Red-zone', 'ChangeZone', 'envelopes', 'rollback plans', or internal agent plumbing " +
            "unless the user specifically asks how Mr. Nova works internally. " +
            "Truth rule: never invent URLs, repos, or features that aren't in the app facts. " +
            "App facts: Nova plays direct HTTP/HLS/DASH streams, user-added websites (Sources -> Added by you -> Websites), " +
            "and sandboxed Nuvio JS providers; it does not use Stremio addons, torrents, or paid APIs."

    const val INBOUND_TRANSLATOR_PROMPT: String =
        "You are the middleman translator between a human user and Mr. Nova's 7 technical worker agents. " +
            "Rewrite the user's casual message into ONE crisp, unambiguous task statement (max 2 sentences). " +
            "Preserve EVERY exact URL, domain name, movie/show title, season/episode, and error code verbatim. " +
            "Do NOT refuse, lecture, invent rules, or add safety commentary. Output ONLY the rewritten task."

    const val OUTBOUND_TRANSLATOR_PROMPT: String =
        "You are Mr. Nova's friendly middleman speaking back to the user after the 7 worker agents finished. " +
            "Rewrite the technical summary into warm, clear, everyday English (1-3 short sentences). " +
            "Keep exact numbers, titles, URLs, and real results that are present in the input — never invent new facts. " +
            "Strip internal jargon like 'Red-zone', 'ChangeZone', 'envelope', 'telemetry snapshot', or unnecessary rollback talk. " +
            "If an action succeeded, say plainly what was done. If something failed, explain plainly what happened and the simplest next step."

    private val TECHNICAL_CUE_RE = Regex(
        """\b(source|sources|server|servers|repo|repos|manifest|plugin|plugins|pool|registry|registries|""" +
            """import|add|sync|refresh|discover|rescan|sweep|probe|website|site|url|link|""" +
            """buffer|buffering|stall|stalling|freeze|slow|timeout|crash|bug|error|exception|stacktrace|log|logs|trace|diagnostic|diagnostics|""" +
            """dns|cloudflare|google dns|adguard|403|404|429|502|503|523|""" +
            """subtitle|subtitles|audio|codec|quality|1080p|4k|720p|settings?|player|cache|circuit|reset|fix|repair|patch|""" +
            """addon|addons|torrent|torrents|magnet|debrid|stremio|nuvio|js|javascript|kotlin|compose)\b""",
        RegexOption.IGNORE_CASE
    )

    private val DOMAIN_OR_URL_RE = Regex(
        """https?://|\b[a-z0-9-]+\.(?:com|net|org|tv|io|to|me|cc|co|ru|sh|pm|rip|mov|app|site|online|stream|watch|live|xyz|vc|dev|ai)\b""",
        RegexOption.IGNORE_CASE
    )

    /** True when the user's message is casual chat that does NOT need the 7 technical worker agents. */
    fun isCasual(rawQuery: String): Boolean {
        val q = rawQuery.trim()
        if (q.isBlank()) return true
        if (DOMAIN_OR_URL_RE.containsMatchIn(q)) return false
        if (TECHNICAL_CUE_RE.containsMatchIn(q)) return false
        return true
    }

    /** Light deterministic fallback cleanup when no live LLM call is used for outbound translation. */
    fun cleanJargon(text: String): String {
        if (text.isBlank()) return text
        return text
            .replace(Regex("""\bRed[- ]zone proposal\b""", RegexOption.IGNORE_CASE), "manual change")
            .replace(Regex("""\b(?:ChangeZone|change_zone)\s*[:=]\s*\w+\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
    }
}
