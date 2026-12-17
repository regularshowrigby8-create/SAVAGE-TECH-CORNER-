package dev.nova.finder.server

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

class Harvester(private val ctx: Context, private val pool: ServerPool) {

    private val seen = ConcurrentHashMap.newKeySet<String>()
    private val junk = Regex(
        "(^|[-.])(ad|ads|adserver|banner|pixel|stat|stats|analytics|beacon|track|tracker|" +
        "doubleclick|prebid|vast|cdn|cdn|static|assets|img|image|images|js|css|fonts?|" +
        "mail|smtp|imap|webmail|ns\\d?|dns|vpn|proxy|test|dev|staging)([-.]|$)"
    )

    fun collect(deadline: Long): List<String> {
        val out = LinkedHashSet<String>()
        val add: (String?) -> Unit = { raw ->
            val h = raw?.trim()?.lowercase()?.removePrefix("https://")
                ?.removePrefix("http://")?.substringBefore('/')?.substringBefore(':')?.removePrefix("www.")
            if (!h.isNullOrBlank() && h.contains('.') && !junk.containsMatchIn(h) && seen.add(h)) out += h
        }

        anchors().forEach(add)
        handoffHosts().forEach(add)
        // CT is the highest-yield keyless index; one query per piracy-heavy TLD.
        HOT_TLDS.take(6).forEach { tld -> ct(tld).forEach(add) }
        hotnames().forEach(add)
        passive().forEach(add)
        out.toList().take(6).forEach { cdx(it).forEach(add) }
        hop(out.toList().take(24)).forEach(add)
        return out.toList()
    }

    /** TLDs where brands actually park. Cheap to poll, low noise. */
    private val HOT_TLDS get() = listOf("top", "to", "st", "sx", "ws", "cx", "gd", "lol", "buzz", "cc", "tv", "ac", "ru", "su", "ink")

    private fun anchors(): List<String> = ANCHORS

    private fun handoffHosts(): List<String> = runCatching {
        File(ctx.filesDir, "handoff/hosts.txt").readLines()
            .mapNotNull { it.substringBefore('\t').substringAfter("://").substringBefore('/').takeIf { h -> h.contains('.') } }
    }.getOrDefault(emptyList())

    /** crt.sh wildcard search. Returns HTML on error, so parse defensively. */
    private fun ct(tld: String): List<String> = runCatching {
        val body = Http.get(
            "https://crt.sh/?q=%25.$tld&output=json",
            maxBody = 400_000,
        ).body
        if (!body.trimStart().startsWith("[")) return emptyList()
        val arr = JSONArray(body)
        val names = mutableListOf<String>()
        for (i in 0 until minOf(arr.length(), 400)) {
            val nv = arr.optJSONObject(i)?.optString("name_value").orEmpty()
            nv.split('\n').forEach { n ->
                val h = n.trim().removePrefix("*.").lowercase()
                if (h.endsWith(".$tld")) names += h
            }
        }
        names.distinct().take(120)
    }.getOrDefault(emptyList())

    /** Common piracy brand stems crossed with live TLDs. */
    private fun hotnames(): List<String> = runCatching {
        val out = mutableListOf<String>()
        for (stem in STEMS.take(40)) {
            for (tld in HOT_TLDS.take(4)) {
                val h = "$stem.$tld"
                if (Http.head("https://$h/") in 200..399) out += h
            }
        }
        out.take(40)
    }.getOrDefault(emptyList())

    /** Passive DNS mirrors. Keyless, so expect truncation and HTML noise. */
    private fun passive(): List<String> = runCatching {
        val out = mutableListOf<String>()
        val q = pool.topHosts(8)
        for (h in q) {
            val rd = Http.get("https://rapiddns.io/subdomain/$h?full=1", maxBody = 120_000).body
            Regex("([a-z0-9-]+\\.)+[a-z]{2,10}").findAll(rd).map { it.value.lowercase() }
                .filter { it.endsWith(h) || it.contains("cdn") }
                .forEach { out += it }
            val otx = Http.get("https://otx.alienvault.com/api/v1/indicators/domain/$h/passive_dns", maxBody = 120_000).body
            Regex("\"hostname\"\\s*:\\s*\"([^\"]+)\"").findAll(otx).forEach { out += it.groupValues[1].lowercase() }
        }
        out.distinct().take(80)
    }.getOrDefault(emptyList())

    /** Wayback CDX for URL paths, which is where embed and watch routes leak. */
    private fun cdx(host: String): List<String> = runCatching {
        val body = Http.get(
            "https://web.archive.org/cdx/search/cdx?url=$host/*&output=json&collapse=urlkey&fl=original&limit=120",
            maxBody = 120_000,
        ).body
        if (!body.trimStart().startsWith("[")) return emptyList()
        val arr = JSONArray(body)
        (1 until minOf(arr.length(), 120)).mapNotNull { i ->
            arr.optJSONArray(i)?.optString(0)
        }
    }.getOrDefault(emptyList())

    /** Follows 301/302 from known-live hosts to their current domain. */
    private fun hop(hosts: List<String>): List<String> = runCatching {
        val out = mutableListOf<String>()
        for (h in hosts) {
            val res = Http.get("https://$h/", follow = true, maxBody = 2_048)
            val final = runCatching { java.net.URI(res.finalUrl).host.removePrefix("www.") }.getOrNull() ?: continue
            if (final != h && final.contains('.')) out += final
        }
        out
    }.getOrDefault(emptyList())

    private companion object {
        val STEMS = listOf(
            "animesuge", "gogoanime", "9anime", "animekisa", "hianime", "cineby", "fmovies",
            "soap2day", "putlocker", "flixhq", "sflix", "primewire", "lookmovie", "yesmovies",
            "moviejoy", "vumoo", "tinyzone", "hurawatch", "dopebox", "aniwave", "zoro",
        )
        val ANCHORS = listOf(
            "hianime.to", "animesuge.to", "vumoo.to", "fmovies.to", "cineby.app",
            "tinyzone.dad", "sflix.to", "aniwave.to", "lookmovie2.to", "dopebox.to",
        )
    }
}
