package dev.nova.tv.finder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The checked-in seed file, and the health gate that keeps dead seeds out.
 *
 * Two failures from the 2026-12-17 live simulation are fixed here:
 *
 *  1. `WebCrawler.LIST_PAGES` hard-coded three awesome-lists that 404 and two
 *     HTML search engines (DuckDuckGo / Yandex) that answer a 202 challenge
 *     with zero links. Seeds now come from `res/raw/crawler_seeds.json`, the
 *     same list the effectiveness checker validates, and the search engines
 *     are off by default (available only as an explicit debug flag).
 *  2. `ServerSeeds.SEEDS` shipped twelve anime mirrors as the only source and
 *     every one of them timed out or 404'd. The embedded list is kept as
 *     *retired* data; a seed is only offered while it is not retired and has
 *     not failed [SeedHealth.MAX_FAILURES] probes in a row.
 *
 * Pure JSON and stdlib only, so `ops/test_finder_logic.py` compiles and runs
 * this against a fixture of the real file.
 */
object SeedRules {

    /** One seed URL and the checker's verdict on it. */
    data class SeedEntry(val url: String, val status: String = "live", val reason: String = "") {
        val retired: Boolean get() = status.equals("retired", ignoreCase = true)
    }

    /** Parsed `crawler_seeds.json`. Empty lists mean "fall back to embedded". */
    data class CrawlerSeeds(
        val schema: Int = 1,
        val generatedAt: String = "",
        val listPages: List<SeedEntry> = emptyList(),
        val serverSeeds: List<SeedEntry> = emptyList(),
        /** Off by default: DuckDuckGo/Yandex HTML are a bot wall, not a directory. */
        val searchEnabledByDefault: Boolean = false,
        val searchReason: String = ""
    ) {
        val liveListPages: List<String> get() = listPages.filterNot { it.retired }.map { it.url }.distinct()
        val retiredListPages: List<String> get() = listPages.filter { it.retired }.map { it.url }
        val retiredServerSeeds: List<String> get() = serverSeeds.filter { it.retired }.map { it.url }
        val liveServerSeeds: List<String> get() = serverSeeds.filterNot { it.retired }.map { it.url }.distinct()
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * Parse the seed asset. A null, blank or malformed file returns an empty
     * [CrawlerSeeds], never an exception: a missing resource must degrade to
     * the embedded list, not crash a crawl.
     */
    fun parseCrawlerSeeds(text: String?): CrawlerSeeds {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty()) return CrawlerSeeds()
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return CrawlerSeeds()
        val pages = entries(root["list_pages"])
        val servers = entries(root["server_seeds"])
        val search = root["web_search"] as? JsonObject
        val enabled = (search?.get("default_enabled") as? JsonPrimitive)?.booleanOrNull ?: false
        val reason = (search?.get("reason") as? JsonPrimitive)?.contentOrNull.orEmpty()
        return CrawlerSeeds(
            schema = (root["schema"] as? JsonPrimitive)?.intOrNull ?: 1,
            generatedAt = (root["generated_at"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
            listPages = pages,
            serverSeeds = servers,
            searchEnabledByDefault = enabled,
            searchReason = reason
        )
    }

    private fun entries(element: kotlinx.serialization.json.JsonElement?): List<SeedEntry> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { SeedEntry(it) }
                is JsonObject -> {
                    val url = (item["url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    if (url.isEmpty()) null else SeedEntry(
                        url = url,
                        status = (item["status"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifEmpty { "live" },
                        reason = (item["reason"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    )
                }
                else -> null
            }
        }
    }

    /** Normalised form used to compare seeds with health records. */
    fun normalize(url: String?): String = url.orEmpty().trim().lowercase().trimEnd('/')
}

/**
 * Seed health: a seed that failed twice in a row is skipped until it is
 * cleared, and a seed declared retired in the seed file is never offered at
 * all. The counters are plain ints so the state can be persisted as JSON and
 * the selection rule runs in the focused JVM suite.
 */
object SeedHealth {
    const val MAX_FAILURES = 2

    /** Seeds still worth trying: not retired and under the failure ceiling. */
    fun liveSeeds(all: List<String>, retired: Collection<String>, failures: Map<String, Int>): List<String> {
        val retiredKeys = retired.map { SeedRules.normalize(it) }.toSet()
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (seed in all) {
            val key = SeedRules.normalize(seed)
            if (key.isEmpty() || !seen.add(key)) continue
            if (key in retiredKeys) continue
            if ((failures[key] ?: 0) >= MAX_FAILURES) continue
            out += seed
        }
        return out
    }

    /** Failure count after one attempt. A success clears the record. */
    fun afterAttempt(previous: Int, ok: Boolean): Int = if (ok) 0 else previous + 1
}
