package dev.nova.tv.assistant

/**
 * Planned executable action chosen by Mr. Nova's Mechanic + verified by policy.
 * Pure Kotlin (no Android deps) so unit tests verify every intent & safety rule.
 */
enum class MrNovaActionType(
    val id: String,
    val label: String,
    val zone: ChangeZone,
    val permission: PermissionLevel
) {
    IMPORT_DIRECT_REPO("import_direct_repo", "Import & sync direct repo", ChangeZone.AMBER, PermissionLevel.L2),
    IMPORT_WEBSITE("import_website", "Add website to user sources", ChangeZone.AMBER, PermissionLevel.L2),
    REFRESH_DIRECT_REPOS("refresh_direct_repos", "Discover & sync direct repos", ChangeZone.GREEN, PermissionLevel.L1),
    RESCAN_SOURCES("rescan_sources", "Rescan direct servers", ChangeZone.GREEN, PermissionLevel.L1),
    RESET_CIRCUITS("reset_circuits", "Reset provider circuit breakers", ChangeZone.GREEN, PermissionLevel.L1),
    CLEAR_STREAM_CACHE("clear_stream_cache", "Flush expired stream & 404 cache", ChangeZone.GREEN, PermissionLevel.L1),
    SWITCH_DNS("switch_dns", "Switch DNS resolver & clear cache", ChangeZone.GREEN, PermissionLevel.L1),
    ANALYZE_CRASHES("analyze_crashes", "Analyze crash & trace logs", ChangeZone.GREEN, PermissionLevel.L0),
    OPEN_DIAGNOSTICS("open_diagnostics", "Open Diagnostics trace view", ChangeZone.GREEN, PermissionLevel.L0),
    FULL_SELF_REPAIR("full_self_repair", "Run all-in-one communication repair", ChangeZone.GREEN, PermissionLevel.L2),
    QUEUE_SOURCE_PATCH("queue_source_patch", "Queue Kotlin/source patch proposal", ChangeZone.RED, PermissionLevel.L3)
}

data class MrNovaPlannedAction(
    val type: MrNovaActionType,
    val targetUrl: String? = null,
    val targetDns: String? = null,
    val rationale: String,
    val rollbackHint: String? = null
)

data class MrNovaActionOutcome(
    val action: MrNovaPlannedAction,
    val ok: Boolean,
    val summary: String,
    val undoLabel: String? = null,
    val undoToken: String? = null
)

/**
 * Pure intent planner translating plain-English prompts into real, safe, executable
 * Mechanic actions — covering server finding/importing, server communication repairs,
 * crash/internal-error diagnosis, DNS switching, cache resets, and source patch proposals.
 */
object MrNovaActionPlanner {

    private val URL_RE = Regex("""https://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val BARE_DOMAIN_RE = Regex(
        """\b((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,12})\b""",
        RegexOption.IGNORE_CASE
    )
    private val NON_DOMAIN_TLDS = setOf(
        "json", "kt", "kts", "java", "js", "ts", "xml", "txt", "log", "md",
        "png", "jpg", "jpeg", "webp", "svg", "mp4", "mp3", "m3u8", "mpd",
        "cs3", "apk", "dex", "zip", "html", "htm", "css", "py", "sh", "gz", "vfm"
    )

    fun extractHttpsUrl(text: String): String? =
        URL_RE.find(text)?.value?.trimEnd('.', ',', ';', ')', ']')

    fun extractWebsiteUrl(text: String): String? {
        extractHttpsUrl(text)?.let { return it }
        val lower = text.lowercase()
        val hasImportCue = lower.contains("import") || lower.contains("add") ||
            lower.contains("from") || lower.contains("site") || lower.contains("website") ||
            lower.contains("server")
        if (!hasImportCue) return null
        val match = BARE_DOMAIN_RE.findAll(text)
            .map { it.groupValues[1].trimEnd('.', ',', ';', ')', ']').lowercase() }
            .firstOrNull { domain ->
                val tld = domain.substringAfterLast('.')
                tld !in NON_DOMAIN_TLDS && !domain.startsWith("www.") || (tld !in NON_DOMAIN_TLDS && domain.count { it == '.' } >= 2)
            } ?: return null
        return "https://$match/"
    }

    private fun isManifestLike(url: String, lowerQuery: String): Boolean =
        url.contains("manifest.json", true) || url.contains("repo.json", true) || url.contains("plugins.json", true) ||
            lowerQuery.contains("repo") || lowerQuery.contains("manifest") || lowerQuery.contains("plugin") ||
            url.substringBefore('?').endsWith(".json", true) || url.substringBefore('?').endsWith(".js", true)

    fun plan(rawQuery: String): List<MrNovaPlannedAction> {
        val q = rawQuery.trim()
        val lower = q.lowercase()
        if (q.isBlank() || MrNovaRedactor.containsAddonOrTorrent(q)) return emptyList()

        val actions = mutableListOf<MrNovaPlannedAction>()

        // 1. Direct HTTPS repo manifest import from a single prompt
        val url = extractHttpsUrl(q)
        if (url != null && isManifestLike(url, lower) && (
                lower.contains("import") || lower.contains("add") || lower.contains("sync") ||
                    lower.contains("repo") || lower.contains("manifest") || lower.contains("plugin") ||
                    url.contains("manifest.json", true) || url.contains("repo.json", true) || url.contains("plugins.json", true)
                )
        ) {
            actions += MrNovaPlannedAction(
                type = MrNovaActionType.IMPORT_DIRECT_REPO,
                targetUrl = url,
                rationale = "Import and live-sync the HTTPS direct-server manifest into Nova's pool.",
                rollbackHint = "Remove the newly added registry from Sources -> Direct repo manifests."
            )
            return actions
        }

        // 1b. User-supplied website / bare domain import (no repo entry required; excludes addons/torrents)
        val siteUrl = extractWebsiteUrl(q)
        if (siteUrl != null && !isManifestLike(siteUrl, lower) && (
                lower.contains("import") || lower.contains("add") || lower.contains("use") ||
                    lower.contains("save") || lower.contains("website") || lower.contains("site")
                )
        ) {
            actions += MrNovaPlannedAction(
                type = MrNovaActionType.IMPORT_WEBSITE,
                targetUrl = siteUrl,
                rationale = "Add the user-supplied website to Sources -> Added by you -> Websites with default search templates.",
                rollbackHint = "Remove the website from Sources -> Added by you -> Websites (or tap Undo)."
            )
            return actions
        }

        // 2. All-in-one repair ("fix everything", "repair nova", "fix server communication")
        val wantsAllInOne = Regex(
            """\b(fix everything|repair everything|full repair|auto.?fix|all.?in.?one|fix all|server communication|communication issue|fix connection|not connecting|repair nova|self.?repair|fix servers? and|heal)\b""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(lower)
        if (wantsAllInOne) {
            actions += MrNovaPlannedAction(
                type = MrNovaActionType.FULL_SELF_REPAIR,
                targetDns = if (lower.contains("cloudflare")) "CLOUDFLARE" else if (lower.contains("google")) "GOOGLE" else "AUTO",
                rationale = "Reset tripped provider circuits, flush DNS & expired stream caches, switch to resilient DNS, refresh direct repos, and rescan current title.",
                rollbackHint = "Previous DNS profile is saved for one-tap Undo."
            )
            return actions
        }

        // 3. Explicit DNS switches
        if (Regex("""\b(dns|cloudflare|google dns|adguard|resolve host|unknown host|isp block|hostname)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
            val target = when {
                lower.contains("cloudflare") -> "CLOUDFLARE"
                lower.contains("google") -> "GOOGLE"
                lower.contains("adguard") -> "ADGUARD"
                lower.contains("system") -> "SYSTEM"
                else -> "CLOUDFLARE"
            }
            actions += MrNovaPlannedAction(
                type = MrNovaActionType.SWITCH_DNS,
                targetDns = target,
                rationale = "Switch DNS resolver to $target and flush cached lookups to fix blocked or slow hostnames.",
                rollbackHint = "Restore previous DNS resolver."
            )
        }

        // 4. Find / discover / refresh / import direct repos
        if (Regex("""\b(find\s+(a\s+|an\s+|some\s+|more\s+|working\s+|new\s+|better\s+)?(servers?|repos?|sources?)|discover|refresh\s+repos?|sync\s+repos?|import\s+repos?|get\s+more\s+(servers?|sources?)|more\s+sources?|add\s+servers?|working\s+servers?|dead\s+providers?|empty\s+pool|no\s+sources?|no\s+streams?|nothing\s+plays)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
            actions += MrNovaPlannedAction(
                type = MrNovaActionType.RESET_CIRCUITS,
                rationale = "Clear tripped circuit breakers so recovered direct hosts can respond."
            )
            actions += MrNovaPlannedAction(
                type = MrNovaActionType.REFRESH_DIRECT_REPOS,
                rationale = "Run live GitHub direct-server repo discovery and sync all enabled manifests (no addons/torrents)."
            )
            actions += MrNovaPlannedAction(
                type = MrNovaActionType.RESCAN_SOURCES,
                rationale = "Trigger a fresh direct-server scan for the active title."
            )
        }

        // 5. Buffering / stalls / expired links / timeout / 403 / 404
        if (actions.none { it.type == MrNovaActionType.CLEAR_STREAM_CACHE } &&
            Regex("""\b(buffer|stall|freeze|slow|timeout|403|404|429|expired|cache|reset|retry|sweep|rescan|broken link|won'?t play|fail)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)
        ) {
            actions += MrNovaPlannedAction(
                type = MrNovaActionType.CLEAR_STREAM_CACHE,
                rationale = "Flush stale stream URLs and negative 404 caches so fresh direct links are fetched."
            )
            if (actions.none { it.type == MrNovaActionType.RESET_CIRCUITS }) {
                actions += MrNovaPlannedAction(
                    type = MrNovaActionType.RESET_CIRCUITS,
                    rationale = "Reset tripped provider circuit breakers so hosts retry cleanly."
                )
            }
            if (actions.none { it.type == MrNovaActionType.RESCAN_SOURCES }) {
                actions += MrNovaPlannedAction(
                    type = MrNovaActionType.RESCAN_SOURCES,
                    rationale = "Re-run verified direct-server resolution."
                )
            }
        }

        // 6. Bugs, crashes, internal errors, logs, diagnostics
        if (Regex("""\b(crash|bug|internal error|exception|stacktrace|duplicate|trace|diagnostic|log|nullpointer|freeze)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
            actions += MrNovaPlannedAction(
                type = MrNovaActionType.ANALYZE_CRASHES,
                rationale = "Inspect real persisted crash reports and live REGISTRY/PLAYBACK trace lines."
            )
            if (Regex("""\b(open|show|view)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
                actions += MrNovaPlannedAction(
                    type = MrNovaActionType.OPEN_DIAGNOSTICS,
                    rationale = "Open Sources -> Diagnostics view."
                )
            }
        }

        // 7. Code-level / Kotlin / build / architecture bugs -> queue structured Source Patch proposal
        if (Regex("""\b(fix code|patch code|source patch|kotlin|compose bug|gradle|ci fail|compile|recompile|edit code|pull request|hotfix|refactor)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
            actions += MrNovaPlannedAction(
                type = MrNovaActionType.QUEUE_SOURCE_PATCH,
                rationale = "Android APKs cannot recompile Kotlin bytecode on-device; queue a verified Source Patch proposal in Supabase for the build/CI lane.",
                rollbackHint = "Proposal-only; no live APK mutation occurs without CI verification."
            )
        }

        return actions.distinctBy { it.type }
    }
}
