package dev.nova.tv.finder

/**
 * Everything the assistant knows when answering: the event memory plus
 * the current title/screen facts, assembled by the ViewModel.
 */
data class AssistantContext(
    val events: List<AssistantEvent> = emptyList(),
    val titleName: String = "",
    val titleOverview: String = "",
    val titleYear: String = "",
    val isSeries: Boolean = false,
    val serverCount: Int = 0,
    val addonCount: Int = 0,
    val resolving: Boolean = false,
    val websitesSaved: Int = 0,
    val embedServersOffered: Int = 0,
    val nativeProvidersOffered: Int = 0,
    /** Summary of the most recent persisted crash, or "" when none. */
    val lastCrash: String = ""
)

/**
 * The assistant's local brain: deterministic answers built from
 * AssistantMemory + the live context. No API, no model - same honesty
 * rule as FinderNarrator (it says what actually happened, with counts,
 * never invents). Swap point for a real on-device model later: this
 * one file behind `answer(question, ctx)`.
 */
object AssistantBrain {

    val QUESTIONS: List<String> = listOf(
        "Why are my servers missing?",
        "Run diagnostics",
        "Suggest sources for this title",
        "What's the plot?",
        "How are sources wired?",
        "Why is it buffering?"
    )

    fun greeting(ctx: AssistantContext): String {
        val last = ctx.events.lastOrNull { it.tag != "ASK" }?.message
        val head = if (ctx.titleName.isNotBlank()) {
            "I'm watching ${ctx.titleName} with you — ${ctx.serverCount} direct server(s) on the board."
        } else {
            "Try a direct action: 'fix server communication', 'refresh repos', 'switch DNS to Cloudflare', 'analyze crashes', or paste an HTTPS Nuvio JS manifest URL."
        }
        return if (!last.isNullOrBlank()) "$head\n\nLast event: $last" else head
    }

    fun answer(question: String, ctx: AssistantContext): String {
        val q = question.lowercase()
        return when {
            "diagnos" in q -> diagnostics(ctx)
            "plot" in q || "story" in q || ("about" in q && ctx.titleName.isNotBlank()) -> plot(ctx)
            "suggest" in q || "recommend" in q || "what should" in q -> suggest(ctx)
            "server" in q && ("missing" in q || "few" in q || "none" in q || "where" in q || "gone" in q || "no server" in q) -> missingServers(ctx)
            "wiring" in q || "wired" in q || "rank" in q ||
                ("why" in q && ("server" in q || "addon" in q || "source" in q)) -> wiring(ctx)
            "buffer" in q || "stall" in q -> buffering(ctx)
            "last" in q || "happen" in q || "doing" in q -> lastActions(ctx)
            else -> fallback(ctx)
        }
    }

    // -- answers ---------------------------------------------------------------

    private fun diagnostics(ctx: AssistantContext): String {
        val resolves = ctx.events.count { it.tag == "RESOLVE" }
        val fails = ctx.events.filter { it.tag == "FAIL" }
        val switches = ctx.events.count { it.tag == "SWITCH" }
        val stalls = ctx.events.count { it.tag == "STALL" }
        val removals = ctx.events.count { it.tag == "REMOVE" }
        val lastResolve = ctx.events.lastOrNull { it.tag == "RESOLVE" }?.message
        val lastExtract = ctx.events.lastOrNull { it.tag == "ACTIVITY" }?.message
        val sb = StringBuilder("Diagnostics from my event log (${ctx.events.size} events kept):")
        sb.append("\n• Resolves run: $resolves · source switches: $switches · stalls: $stalls · your removals: $removals")
        if (lastResolve != null) sb.append("\n• Last resolve: $lastResolve")
        if (lastExtract != null) sb.append("\n• Last extraction activity: $lastExtract")
        if (fails.isEmpty()) {
            sb.append("\n• Playback failures: none recorded this session.")
        } else {
            sb.append("\n• Recent playback failures:")
            fails.takeLast(3).forEach { sb.append("\n  – ${it.message}") }
        }
        if (ctx.lastCrash.isNotBlank()) {
            sb.append("\n• Last crash (kept across restarts; full trace in Sources -> Diagnostics): ${ctx.lastCrash}")
        }
        sb.append("\n• Library now: ${ctx.websitesSaved} saved website(s), ${ctx.nativeProvidersOffered} native servers, ${ctx.embedServersOffered} embed servers offered.")
        return sb.toString()
    }

    private fun missingServers(ctx: AssistantContext): String {
        val sb = StringBuilder()
        if (ctx.serverCount > 0) {
            sb.append("Servers ARE on the board for ${ctx.titleName.ifBlank { "this title" }}: " +
                "${ctx.serverCount} server source(s) vs ${ctx.addonCount} addon(s). " +
                "Open Sources and pick the Servers tab - they're always listed now, probed or not.")
        } else {
            sb.append("No server sources for ${ctx.titleName.ifBlank { "this title" }} yet. " +
                "Servers come from three places: your saved websites (${ctx.websitesSaved} saved), " +
                "the ${ctx.nativeProvidersOffered} built-in native providers (auto-imported per title, " +
                "stopping after 4 that answer), and links you paste.")
        }
        val lastNative = ctx.events.lastOrNull { it.tag == "ACTIVITY" && ("Native servers" in it.message || "native" in it.message.lowercase()) }?.message
        if (lastNative != null) sb.append("\n\nLast native-server report: $lastNative")
        sb.append("\n\nTo get more: paste a watch-page link from a site with players, add a favourite site " +
            "under Sources → Added by you, or press Find sources on the title.")
        return sb.toString()
    }

    private fun suggest(ctx: AssistantContext): String {
        val sb = StringBuilder()
        when {
            ctx.serverCount > 0 -> sb.append(
                "For ${ctx.titleName.ifBlank { "this title" }} start with a server - they're primary tier and " +
                    "usually the direct m3u8s. You have ${ctx.serverCount} to choose from; the sheet's Servers tab " +
                    "lists them all, and the player fails over inside your pick."
            )
            ctx.addonCount > 0 -> sb.append(
                "Only addon sources (${ctx.addonCount}) for ${ctx.titleName.ifBlank { "this title" }} so far. " +
                    "Press Find sources to import the built-in native servers, or paste a watch link from a " +
                    "streaming site and I'll extract its servers straight into your list."
            )
            ctx.resolving -> sb.append("Sources are still arriving - give the sweep a moment, then open Sources.")
            else -> sb.append(
                "Nothing on the board yet. Press Find sources, or paste a watch-page link under " +
                    "Sources → Paste a link and I'll pull its servers out."
            )
        }
        sb.append("\n\nIf playback stalls: keep the source and let it downshift quality first; " +
            "lock it if it's the only working one.")
        return sb.toString()
    }

    private fun plot(ctx: AssistantContext): String {
        val name = ctx.titleName.ifBlank { "This title" }
        val sb = StringBuilder("$name${if (ctx.titleYear.isNotBlank()) " (${ctx.titleYear})" else ""} - ")
        if (ctx.isSeries) sb.append("series. ")
        if (ctx.titleOverview.isNotBlank()) {
            sb.append(ctx.titleOverview.trim().take(420))
        } else {
            sb.append("my catalogue copy doesn't carry a synopsis for this one. " +
                "What I can tell you: it's ${if (ctx.isSeries) "a series" else "a film"} with " +
                "${ctx.serverCount + ctx.addonCount} playable source(s) lined up.")
        }
        val lastPlay = ctx.events.lastOrNull { it.tag == "PLAY" }?.message
        if (lastPlay != null) sb.append("\n\n$lastPlay")
        return sb.toString()
    }

    private fun wiring(ctx: AssistantContext): String =
        "How sources are wired, end to end:\n" +
            "• Catalogue rows come from addons; opening a title runs the source engine - " +
            "installed addons, finders, your saved websites, imported directs and the " +
            "${ctx.nativeProvidersOffered} built-in native servers (VidFast, VidLink… auto-imported per title) all race in parallel.\n" +
            "• Embed pages are cracked by 265 registered server domains routed to family extractors; " +
            "hardwired-but-dead ones auto-remove after two failed health sweeps.\n" +
            "• Everything merges into one ranked list: servers (website/direct) are the primary tier, addons secondary. " +
            "Probing measures real throughput; sources are re-ranked by headroom, quality preference and host history.\n" +
            "• The Sources sheet lets you pick Servers or Addons first - servers are always listed there now.\n" +
            "• Play hands the queue to the player, which owns failover, stall blame, source locks and the seek ladder (SeekEngine)."

    private fun buffering(ctx: AssistantContext): String {
        val sb = StringBuilder(
            "When it stalls, the player first drops quality on the same source, then asks you - " +
                "keep (locks it for this title) or change (resumes at the same spot). Nothing auto-switches."
        )
        val lastStall = ctx.events.lastOrNull { it.tag == "STALL" }?.message
        val lastFail = ctx.events.lastOrNull { it.tag == "FAIL" }?.message
        if (lastStall != null) sb.append("\n\nLast stall: $lastStall")
        if (lastFail != null) sb.append("\nLast failure: $lastFail")
        sb.append("\n\nGlobals I watch: probe throughput vs the file's own bitrate (under 1.3× headroom sinks a source), " +
            "per-host reputation, and per-source playback health.")
        return sb.toString()
    }

    private fun lastActions(ctx: AssistantContext): String {
        val tail = ctx.events.takeLast(6)
        if (tail.isEmpty()) return "Nothing recorded yet this session - open a title or run Find sources and I'll log it all here."
        return "Latest activity:\n" + tail.joinToString("\n") { "• ${it.message}" }
    }

    private fun fallback(ctx: AssistantContext): String {
        val last = ctx.events.lastOrNull { it.tag != "ASK" }?.message
        val sb = StringBuilder(
            "Ask me something specific so my 7 agents can act: " +
                "'fix server communication', 'find more servers', 'switch DNS to Cloudflare', " +
                "'analyze crashes', 'import https://.../manifest.json', or 'run diagnostics'."
        )
        if (last != null) sb.append("\n\nLatest app event: $last")
        return sb.toString()
    }
}
