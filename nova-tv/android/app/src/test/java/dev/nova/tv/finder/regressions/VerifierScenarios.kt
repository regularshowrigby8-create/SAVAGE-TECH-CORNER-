package dev.nova.tv.finder.regressions

import dev.nova.tv.finder.servers.Candidate
import dev.nova.tv.finder.servers.Fetch
import dev.nova.tv.finder.servers.Outcome
import dev.nova.tv.finder.servers.Source
import dev.nova.tv.finder.servers.Verifier
import dev.nova.tv.finder.FinderBlockClassifier
import dev.nova.tv.finder.FinderBlockReason
import dev.nova.tv.finder.retryAfterDelayMillis
import dev.nova.tv.finder.servers.Verdict
import kotlinx.coroutines.runBlocking
import java.time.Instant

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
        "retry-after-seconds" -> {
            check(retryAfterDelayMillis("2", 0L) == 2_000L)
            check(retryAfterDelayMillis("300", 0L) == 30_000L)
        }
        "retry-after-date" -> {
            val now = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
            check(retryAfterDelayMillis("Thu, 01 Jan 2026 00:00:05 GMT", now) == 5_000L)
            check(retryAfterDelayMillis("Wed, 31 Dec 2025 23:59:59 GMT", now) == 0L)
        }
        "retry-after-invalid" -> {
            check(retryAfterDelayMillis("later", 0L) == null)
            check(retryAfterDelayMillis(null, 0L) == null)
        }
        "access-policy-markers" -> {
            check(FinderBlockClassifier.classify(403, mapOf("Cf-Mitigated" to "challenge"), "") ==
                FinderBlockReason.BROWSER_CHALLENGE)
            check(FinderBlockClassifier.classify(200, emptyMap(), "challenge-platform") ==
                FinderBlockReason.BROWSER_CHALLENGE)
            check(FinderBlockClassifier.classify(200, emptyMap(), "Please complete the h-captcha to continue") ==
                FinderBlockReason.CAPTCHA_REQUIRED)
            check(FinderBlockClassifier.classify(200, emptyMap(), "<div class='h-captcha'></div>") == null)
            check(FinderBlockClassifier.classify(429, emptyMap(), "slow down") == FinderBlockReason.RATE_LIMITED)
            check(FinderBlockClassifier.classify(403, emptyMap(), "Forbidden") == FinderBlockReason.ACCESS_DENIED)
        }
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
        "blocked-addon-catalog" -> {
            val pages = addonFixture()
            val catalog = "$ADDON/catalog/movie/featured.json"
            pages[catalog] = Fetch(403, "text/html", "Access denied", catalog)
            val result = verifier(pages).verify(Candidate("$ADDON/", Source.GITHUB))
            check(result is Verdict.Reject && result.outcome == Outcome.BLOCKED &&
                result.detail == "catalog:access_denied"
            ) { "a blocked add-on endpoint should be reported and stop the probe loop: $result" }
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
        "spa-render-fallback" -> {
            val shell = """<html><body><div id="root"></div><script src="/assets/app.js"></script></body></html>"""
            val pages = mapOf("$SITE/" to htmlPage("$SITE/", shell))
            var renders = 0
            val checker = Verifier(
                blocklist = emptySet(),
                render = { url, _ ->
                    renders++
                    check(url == "$SITE/") { "renderer received the wrong URL: $url" }
                    htmlCatalogue()
                },
                fetch = { url, _ -> pages[url] }
            )
            val result = checker.verify(Candidate("$SITE/", Source.LISTICLE))
            check(result is Verdict.PassSite && renders == 1) {
                "the existing renderer should turn a detected SPA shell into normal verification evidence: $result renders=$renders"
            }
        }
        "server-rendered-skips-browser" -> {
            val pages = mapOf("$SITE/" to htmlPage("$SITE/", htmlCatalogue()))
            var renders = 0
            val checker = Verifier(
                blocklist = emptySet(),
                render = { _, _ -> renders++; null },
                fetch = { url, _ -> pages[url] }
            )
            val result = checker.verify(Candidate("$SITE/", Source.LISTICLE))
            check(result is Verdict.PassSite && renders == 0) {
                "ordinary HTML must stay on direct HTTP: $result renders=$renders"
            }
        }
        "challenge-header-blocked" -> {
            val page = Fetch(
                403, "text/html", "", "$SITE/",
                headers = mapOf("Cf-Mitigated" to "challenge")
            )
            val result = verifier(mapOf("$SITE/" to page)).verify(Candidate("$SITE/", Source.LISTICLE))
            check(result is Verdict.Reject && result.outcome == Outcome.BLOCKED &&
                result.detail == "candidate:browser_challenge"
            ) { "header-only challenge must be reported as blocked: $result" }
        }
        "blocked-candidate-cooldown" -> {
            var calls = 0
            val checker = Verifier(emptySet(), fetch = { url, _ ->
                calls++
                Fetch(403, "text/html", "Forbidden", url)
            })
            val first = checker.verify(Candidate("$SITE/", Source.LISTICLE))
            val second = checker.verify(Candidate("$SITE/", Source.LISTICLE))
            check(first is Verdict.Reject && first.outcome == Outcome.BLOCKED)
            check(second is Verdict.Reject && second.detail == "access-cooldown" && calls == 1) {
                "a blocked host must be parked without a second request: $second calls=$calls"
            }
        }
        "challenge-200-blocked" -> {
            val challenge = """<html><body><div class="h-captcha">Please complete the h-captcha to continue</div></body></html>"""
            val pages = mapOf("$SITE/" to htmlPage("$SITE/", challenge))
            var renders = 0
            val checker = Verifier(
                blocklist = emptySet(),
                render = { _, _ -> renders++; htmlCatalogue() },
                fetch = { url, _ -> pages[url] }
            )
            val result = checker.verify(Candidate("$SITE/", Source.LISTICLE))
            check(result is Verdict.Reject && result.outcome == Outcome.BLOCKED && renders == 0) {
                "a 200 human-verification page must be parked before browser fallback: $result renders=$renders"
            }
        }
        "rendered-challenge-blocked" -> {
            val shell = """<html><body><div id="root"></div><script src="/assets/app.js"></script></body></html>"""
            val challenge = """<html><body><div class="h-captcha">Please complete the h-captcha to continue</div></body></html>"""
            val pages = mapOf("$SITE/" to htmlPage("$SITE/", shell))
            val checker = Verifier(
                blocklist = emptySet(),
                render = { _, _ -> challenge },
                fetch = { url, _ -> pages[url] }
            )
            val result = checker.verify(Candidate("$SITE/", Source.LISTICLE))
            check(result is Verdict.Reject && result.outcome == Outcome.BLOCKED) {
                "the rendered result must be reclassified, not accepted as a page: $result"
            }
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
