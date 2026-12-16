package dev.nova.tv.finder.regressions

import dev.nova.tv.finder.servers.Candidate
import dev.nova.tv.finder.servers.Fetch
import dev.nova.tv.finder.servers.Outcome
import dev.nova.tv.finder.servers.Source
import dev.nova.tv.finder.servers.Verifier
import dev.nova.tv.finder.servers.Verdict
import kotlinx.coroutines.runBlocking

private const val ADDON = "https://addon.example"
private const val SITE = "https://watch.example"

private fun manifest(resources: String = "[\"catalog\",\"stream\"]"): String = """
    {"id":"example.test","version":"1.0.0","resources":$resources,
     "types":["movie"],"catalogs":[{"type":"movie","id":"featured"}]}
""".trimIndent()

private fun metas(count: Int): String {
    val items = (1..count).joinToString(",") { index -> """{"id":"tt${1000000 + index}","type":"movie"}""" }
    return """{"metas":[$items]}"""
}

private fun htmlCatalogue(first: Int = 1, last: Int = 40, embed: Boolean = true): String {
    val links = (first..last).joinToString("\n") { """<a href="/movie/title-$it">Title $it</a>""" }
    val player = if (embed) """<iframe src="https://vidstream.example/embed/1"></iframe>""" else ""
    return """<html><form><input name="q" type="search"></form>$links$player</html>"""
}

private fun jsonPage(url: String, body: String) = Fetch(200, "application/json", body, url)
private fun htmlPage(url: String, body: String) = Fetch(200, "text/html", body, url)

private fun addonFixture(base: String = ADDON): MutableMap<String, Fetch> = mutableMapOf(
    "$ADDON/" to jsonPage("$ADDON/", manifest()),
    "$base/manifest.json" to jsonPage("$base/manifest.json", manifest()),
    "$base/catalog/movie/featured.json" to jsonPage("$base/catalog/movie/featured.json", metas(40)),
    "$base/stream/movie/tt1000001.json" to jsonPage(
        "$base/stream/movie/tt1000001.json", """{"streams":[{"url":"https://media.example/movie.m3u8"}]}"""
    ),
    "https://media.example/movie.m3u8" to Fetch(
        200, "application/vnd.apple.mpegurl", "#EXTM3U\n#EXTINF:10,\nsegment.ts", "https://media.example/movie.m3u8"
    )
)

private fun verifier(pages: Map<String, Fetch>) = Verifier(emptySet()) { url, _ -> pages[url] }

/** JSON parsing and verification run on the real implementation, with deterministic HTTP fixtures. */
fun runVerifierScenario(name: String): Boolean = runBlocking {
    when (name) {
        "configured-addon" -> {
            val pages = addonFixture("$ADDON/config/secret")
            pages.remove("$ADDON/")
            val result = verifier(pages).verify(Candidate("$ADDON/config/secret/manifest.json", Source.GITHUB))
            check(result is Verdict.PassAddon) { "configured manifest path must survive verification: $result" }
        }
        "root-manifest" -> {
            val pages = addonFixture()
            pages.remove("$ADDON/manifest.json")
            val result = verifier(pages).verify(Candidate("$ADDON/", Source.GITHUB))
            check(result is Verdict.PassAddon) { "manifest served at the root must not be refetched at another path: $result" }
        }
        "duplicate-catalogue" -> {
            val pages = addonFixture()
            pages["$ADDON/catalog/movie/featured.json"] = jsonPage("$ADDON/catalog/movie/featured.json", metas(20))
            for (url in listOf(
                "$ADDON/catalog/movie/featured.json?skip=20", "$ADDON/catalog/movie/featured/skip=20.json"
            )) pages[url] = jsonPage(url, metas(20))
            val result = verifier(pages).verify(Candidate("$ADDON/", Source.GITHUB))
            check(result is Verdict.Reject && result.outcome == Outcome.THIN_CATALOGUE) {
                "repeated catalogue page must not fabricate 40 entries: $result"
            }
        }
        "structured-streams" -> {
            val pages = addonFixture()
            val url = "$ADDON/stream/movie/tt1000001.json"
            pages[url] = jsonPage(url, """{"streams":[],"subtitles":[{"url":"https://media.example/subtitle.srt"}]}""")
            val result = verifier(pages).verify(Candidate("$ADDON/", Source.GITHUB))
            check(result is Verdict.Reject && result.outcome == Outcome.ENDPOINT_EMPTY) {
                "URLs outside streams must not count as playable streams: $result"
            }
        }
        "exact-resources" -> {
            val pages = addonFixture()
            for (url in listOf("$ADDON/", "$ADDON/manifest.json")) {
                pages[url] = jsonPage(url, manifest("[\"catalogue\",\"upstream\"]"))
            }
            val result = verifier(pages).verify(Candidate("$ADDON/", Source.GITHUB))
            check(result is Verdict.Reject && result.outcome == Outcome.MANIFEST_NO_CATALOG) {
                "manifest capabilities require exact resource names: $result"
            }
        }
        "live-media" -> {
            val pages = addonFixture()
            val media = "https://media.example/movie.m3u8"
            pages[media] = Fetch(403, "text/html", "forbidden", media)
            val result = verifier(pages).verify(Candidate("$ADDON/", Source.GITHUB))
            check(result is Verdict.Reject && result.outcome == Outcome.ENDPOINT_EMPTY) {
                "a stream URL that is forbidden must not be accepted: $result"
            }
        }
        "fake-video-type" -> {
            val pages = addonFixture()
            val media = "https://media.example/movie.m3u8"
            pages[media] = Fetch(200, "video/mp4", "Access denied", media)
            val result = verifier(pages).verify(Candidate("$ADDON/", Source.GITHUB))
            check(result is Verdict.Reject && result.outcome == Outcome.ENDPOINT_EMPTY) {
                "a video MIME type without media bytes must not pass: $result"
            }
        }
        "manifest-field-types" -> {
            val pages = addonFixture()
            for (url in listOf("$ADDON/", "$ADDON/manifest.json")) {
                pages[url] = jsonPage(url, manifest().replace("\"1.0.0\"", "true"))
            }
            val result = verifier(pages).verify(Candidate("$ADDON/", Source.GITHUB))
            check(result is Verdict.Reject && result.outcome == Outcome.MANIFEST_PARSE) {
                "manifest identity fields must be strings: $result"
            }
        }
        "site-detail-embed" -> {
            val pages = mutableMapOf("$SITE/" to htmlPage("$SITE/", htmlCatalogue(embed = false)))
            pages["$SITE/movie/title-1"] = htmlPage(
                "$SITE/movie/title-1", """<iframe src="https://vidstream.example/embed/1"></iframe>"""
            )
            val result = verifier(pages).verify(Candidate("$SITE/", Source.LISTICLE))
            check(result is Verdict.PassSite) { "catalogue with a real detail-page embed is a SITE, not an addon: $result" }
        }
        "site-pagination" -> {
            val home = htmlCatalogue() + """<a rel="next" href="/browse?page=2">Next</a>"""
            val pages = mapOf(
                "$SITE/" to htmlPage("$SITE/", home),
                "$SITE/browse?page=2" to htmlPage("$SITE/browse?page=2", htmlCatalogue(2, 41))
            )
            val result = verifier(pages).verify(Candidate("$SITE/", Source.LISTICLE))
            check(result is Verdict.PassSite && result.record.catalogue == 41) {
                "overlapping real pages must be deduped, not required to double: $result"
            }
        }
        "relative-redirect" -> {
            val pages = mapOf(
                "$SITE/" to Fetch(302, "text/html", "", "$SITE/", "/home/"),
                "$SITE/home/" to htmlPage("$SITE/home/", htmlCatalogue(1, 60))
            )
            val result = verifier(pages).verify(Candidate("$SITE/", Source.LISTICLE))
            check(result is Verdict.PassSite) { "relative redirects must preserve destination paths: $result" }
        }
        else -> return@runBlocking false
    }
    true
}
