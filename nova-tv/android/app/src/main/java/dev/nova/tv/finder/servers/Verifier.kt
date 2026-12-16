package dev.nova.tv.finder.servers

import dev.nova.tv.data.remote.UrlSafety
import dev.nova.tv.finder.website.WebsiteRules
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI
import java.net.URLEncoder

/** SITE evidence and ADDON endpoints have different acceptance contracts. */
class Verifier(
    private val blocklist: Set<String>,
    private val fetch: suspend (String, Int) -> Fetch?
) {
    private val parked = listOf(
        "sedoparking", "parkingcrew", "bodis.com", "hugedomains", "afternic",
        "domain is for sale", "buy this domain", "this domain is parked"
    )
    private val resellers = setOf("sedo.com", "dan.com", "afternic.com", "hugedomains.com", "bodis.com")

    suspend fun verify(candidate: Candidate): Verdict {
        Admission.classify(candidate.url)?.let { return Verdict.Reject(it) }
        var current = candidateUrl(candidate.url) ?: return Verdict.Reject(Outcome.NOT_A_SITE)
        val visited = HashSet<String>()
        var document: Fetch? = null
        for (hop in 0..MAX_REDIRECTS) {
            val host = hostOf(current) ?: return Verdict.Reject(Outcome.NOT_A_SITE)
            if (blocked(host)) return Verdict.Reject(Outcome.BLOCKED)
            if (!visited.add(current)) return Verdict.Reject(Outcome.DEAD_HTTP, "redirect-loop")
            val reply = fetch(current, PAGE_BYTES) ?: return Verdict.Reject(Outcome.DEAD_HTTP, "unreachable")
            if (reply.status in REDIRECTS) {
                val target = resolve(current, reply.location) ?: return Verdict.Reject(Outcome.NOT_A_SITE, "unsafe-redirect")
                val targetHost = hostOf(target) ?: return Verdict.Reject(Outcome.NOT_A_SITE)
                if (resellers.any { Admission.matchesDomain(targetHost, it) }) return Verdict.Reject(Outcome.RESELLER)
                Admission.classify(target)?.let { return Verdict.Reject(it, "redirect-admission") }
                if (blocked(targetHost)) return Verdict.Reject(Outcome.BLOCKED)
                if (hostKey(targetHost) != hostKey(host)) return Verdict.Move(target)
                current = target
                continue
            }
            if (reply.status == 403 || reply.status == 429) return Verdict.Reject(Outcome.BLOCKED, "http-${reply.status}")
            if (reply.status !in 200..299) return Verdict.Reject(Outcome.DEAD_HTTP, "http-${reply.status}")
            document = reply
            break
        }
        val page = document ?: return Verdict.Reject(Outcome.DEAD_HTTP, "redirect-limit")
        val objectBody = objectOf(page.body)
        val explicitManifest = URI(current).path.endsWith("/manifest.json")
        if (objectBody?.containsKey("resources") == true || explicitManifest) {
            return addon(current, page, candidate.source)
        }
        if ("json" in page.type || page.body.trimStart().startsWith('{')) return Verdict.Reject(Outcome.NOT_JSON)
        if (parked.any { page.body.contains(it, ignoreCase = true) }) return Verdict.Reject(Outcome.PARKED)

        val site = site(current, page.body, candidate.source)
        if (site is Verdict.PassSite) return site

        // Addon landing pages need not contain a JSON "resources" literal.
        // A failed manifest probe never replaces a website's own diagnosis.
        val manifestUrl = resolve(current, "manifest.json")
        if (manifestUrl != null) {
            val manifest = endpoint(manifestUrl, MANIFEST_BYTES)
            if (manifest != null && manifest.status in 200..299) {
                val result = addon(manifest.finalUrl, manifest, candidate.source)
                if (result is Verdict.PassAddon) return result
            }
        }
        return site
    }

    private suspend fun site(url: String, html: String, source: Source): Verdict {
        val host = hostOf(url) ?: return Verdict.Reject(Outcome.NOT_A_SITE)
        val links = WebsiteRules.parseResultLinks(html, url).map { it.url }.toMutableSet()
        val nextLink = Regex("""<a\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(html)
            .map { it.value }
            .firstOrNull { "next" in WebsiteRules.attr(it, "rel").split(' ') }
            ?.let { resolve(url, WebsiteRules.attr(it, "href")) }
        // Pagination is navigation evidence, never an extra catalogue title.
        if (nextLink != null) links.remove(nextLink)
        if (nextLink != null && WebsiteRules.sameSite(url, nextLink)) {
            val next = endpoint(nextLink, PAGE_BYTES)
            if (next != null && next.status in 200..299 && "html" in next.type) {
                links += WebsiteRules.parseResultLinks(next.body, next.finalUrl).map { it.url }
            }
        }
        if (links.size < MIN_CATALOGUE) return Verdict.Reject(Outcome.THIN_CATALOGUE, "n=${links.size}")
        val searchable = WebsiteRules.searchTemplatesFromHtml(html, url).isNotEmpty()
        if (!searchable) return Verdict.Reject(Outcome.NOT_SEARCHABLE)

        // Reuse the existing ZeroPlay extractor rules rather than invent a
        // second HTML parser. Catalogue homepages often have no player at all.
        var evidenceUrl = url
        var watch = WebsiteRules.parseWatch(html, url)
        fun embeds(): List<String> = watch.embeds.filter { WebsiteRules.embedScore(it) >= 30 } + watch.direct
        if (embeds().isEmpty()) {
            for (link in links.take(DETAIL_SAMPLES)) {
                val detail = endpoint(link, PAGE_BYTES) ?: continue
                if (detail.status !in 200..299 || "html" !in detail.type) continue
                watch = WebsiteRules.parseWatch(detail.body, detail.finalUrl)
                if (embeds().isNotEmpty()) {
                    evidenceUrl = detail.finalUrl
                    break
                }
            }
        }
        val count = embeds().distinct().size
        if (count == 0) return Verdict.Reject(Outcome.NO_EMBEDS)
        val score = (links.size / 100.0).coerceAtMost(12.0) + count * 1.5 + 4.0
        return Verdict.PassSite(SiteRecord(
            host = host, score = score, catalogue = links.size, embeds = count,
            searchable = searchable, source = source, siteUrl = url, pageUrl = evidenceUrl
        ))
    }

    private suspend fun addon(manifestUrl: String, reply: Fetch, source: Source): Verdict {
        val document = objectOf(reply.body) ?: return Verdict.Reject(Outcome.MANIFEST_PARSE)
        if (document.string("id").isBlank() || document.string("version").isBlank()) {
            return Verdict.Reject(Outcome.MANIFEST_PARSE, "missing-identity")
        }
        val resources = (document["resources"] as? JsonArray).orEmpty().mapNotNull { resource ->
            when (resource) {
                is JsonPrimitive -> resource.takeIf { it.isString }?.contentOrNull
                is JsonObject -> resource.string("name")
                else -> null
            }
        }.toSet()
        if ("catalog" !in resources) return Verdict.Reject(Outcome.MANIFEST_NO_CATALOG)
        if ("stream" !in resources) return Verdict.Reject(Outcome.MANIFEST_NO_STREAM)
        val catalogs = (document["catalogs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        if (catalogs.isEmpty()) return Verdict.Reject(Outcome.MANIFEST_NO_CATALOG)
        val base = URI(manifestUrl).resolve(".").toString()
        val query = URI(manifestUrl).rawQuery
        fun resource(path: String): String = base + path + if (query.isNullOrBlank()) "" else "?$query"
        val items = LinkedHashSet<Pair<String, String>>()
        for (catalog in catalogs.take(CATALOG_SAMPLES)) {
            val type = catalog.string("type")
            val id = catalog.string("id")
            if (type.isBlank() || id.isBlank()) continue
            val path = "catalog/${segment(type)}/${segment(id)}"
            val first = endpoint(resource("$path.json"), PAGE_BYTES) ?: continue
            if (first.status !in 200..299) continue
            val firstItems = items(first.body, type)
            items += firstItems
            if (firstItems.isNotEmpty()) {
                val second = endpoint(resource("$path/skip=${firstItems.size}.json"), PAGE_BYTES)
                if (second != null && second.status in 200..299) items += items(second.body, type)
            }
        }
        if (items.isEmpty()) return Verdict.Reject(Outcome.ENDPOINT_EMPTY, "catalog-empty")
        if (items.size < MIN_CATALOGUE) return Verdict.Reject(Outcome.THIN_CATALOGUE, "n=${items.size}")
        var workingStreams = 0
        for ((type, id) in items.take(STREAM_SAMPLES)) {
            val stream = endpoint(resource("stream/${segment(type)}/${segment(id)}.json"), PAGE_BYTES) ?: continue
            if (stream.status !in 200..299) continue
            val streams = (objectOf(stream.body)?.get("streams") as? JsonArray).orEmpty()
                .filterIsInstance<JsonObject>().map { it.string("url") }
                .filter(UrlSafety::isAllowedUrl).distinct()
            for (url in streams.take(STREAM_SAMPLES)) {
                val media = endpoint(url, MEDIA_BYTES) ?: continue
                if (isMedia(media)) workingStreams++
            }
            if (workingStreams > 0) break
        }
        if (workingStreams == 0) return Verdict.Reject(Outcome.ENDPOINT_EMPTY, "no-live-streams")
        val host = hostOf(manifestUrl) ?: return Verdict.Reject(Outcome.NOT_A_SITE)
        val score = (items.size / 100.0).coerceAtMost(20.0) + workingStreams * 2.0 + 6.0
        return Verdict.PassAddon(DiscoveredAddon(host, manifestUrl, score, items.size, workingStreams, source))
    }

    /** Every endpoint redirect is bounded and checked before the next request. */
    private suspend fun endpoint(url: String, cap: Int): Fetch? {
        var current = candidateUrl(url) ?: return null
        val seen = HashSet<String>()
        for (hop in 0..MAX_REDIRECTS) {
            val host = hostOf(current) ?: return null
            if (blocked(host) || !seen.add(current)) return null
            val reply = fetch(current, cap) ?: return null
            if (reply.status !in REDIRECTS) return reply.copy(finalUrl = current)
            current = resolve(current, reply.location) ?: return null
        }
        return null
    }

    private fun blocked(host: String): Boolean = blocklist.any {
        Admission.matchesDomain(hostKey(host).orEmpty(), hostKey(it).orEmpty())
    }

    private fun resolve(base: String, location: String?): String? {
        if (location.isNullOrBlank()) return null
        return try {
            candidateUrl(URI(base).resolve(location).toString())
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun objectOf(body: String): JsonObject? = try {
        Json.parseToJsonElement(body) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun items(body: String, fallbackType: String): Set<Pair<String, String>> =
        (objectOf(body)?.get("metas") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .mapNotNull { meta ->
                val id = meta.string("id")
                if (id.isBlank()) null else (meta.string("type").ifBlank { fallbackType } to id)
            }.toSet()

    private fun JsonObject.string(name: String): String =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()

    private fun segment(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun isMedia(reply: Fetch): Boolean {
        if (reply.status !in setOf(200, 206)) return false
        val body = reply.body.trimStart()
        if (body.isBlank() || Regex("""^(?:<!doctype\s+html|<html\b|<head\b|<body\b)""", RegexOption.IGNORE_CASE)
                .containsMatchIn(body)
        ) return false
        if (body.startsWith("#EXTM3U")) return "#EXTINF" in body || "#EXT-X-STREAM-INF" in body
        if (body.contains("<MPD", ignoreCase = true)) return body.contains("<Period", ignoreCase = true)
        val bytes = reply.preview
        if (bytes.size >= 12 && bytes.copyOfRange(4, 8).contentEquals("ftyp".toByteArray(Charsets.US_ASCII))) return true
        if (bytes.size >= 4 && bytes.take(4).map { it.toInt() and 0xff } == listOf(0x1a, 0x45, 0xdf, 0xa3)) return true
        return bytes.size > 376 && listOf(0, 188, 376).all { bytes[it] == 0x47.toByte() }
    }

    private companion object {
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
        const val MAX_REDIRECTS = 4
        const val MIN_CATALOGUE = 40
        const val DETAIL_SAMPLES = 3
        const val CATALOG_SAMPLES = 3
        const val STREAM_SAMPLES = 3
        const val PAGE_BYTES = 220_000
        const val MANIFEST_BYTES = 120_000
        const val MEDIA_BYTES = 4_096
    }
}
