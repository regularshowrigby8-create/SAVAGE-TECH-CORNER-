package dev.nova.tv.finder.regressions

import dev.nova.tv.finder.CandidateScorer
import dev.nova.tv.finder.CuratedHttpSources
import dev.nova.tv.finder.FilterTally
import dev.nova.tv.finder.RedundantNames
import dev.nova.tv.finder.RouteId
import dev.nova.tv.finder.RouteState
import dev.nova.tv.finder.RouteStatus
import dev.nova.tv.finder.SeedHealth
import dev.nova.tv.finder.SeedRules
import dev.nova.tv.finder.StreamRules
import dev.nova.tv.finder.StreamSignals

/**
 * Executable checks for the finder-effectiveness rules, run by
 * `ops/test_finder_logic.py` (focused JVM compiler) and by Gradle's
 * `FinderRegressionTest`. No Android types, no network.
 */
fun runEffectivenessScenario(name: String): Boolean {
    when (name) {
        "stream-classification-parity" -> {
            // The same decisions the shipped FinderRules.classifyStream made:
            // HLS / DASH / direct media playable, torrents and pages refused.
            check(StreamRules.classify("https://cdn.example/a/master.m3u8?t=1").kind == StreamRules.Kind.HLS)
            check(StreamRules.classify("https://cdn.example/a.mpd").kind == StreamRules.Kind.DASH)
            check(StreamRules.classify("https://cdn.example/film.mkv").kind == StreamRules.Kind.DIRECT)
            check(StreamRules.classify("https://cdn.example/resolve/abc123").kind == StreamRules.Kind.DIRECT)
            check(StreamRules.classify(null, infoHash = "abc").rejection == "torrent-only")
            check(StreamRules.classify("https://x.example/a.mp4", infoHash = "abc").rejection == "torrent-only") {
                "an infoHash must beat a playable-looking URL"
            }
            check(StreamRules.classify("magnet:?xt=urn:btih:abc").rejection == "magnet")
            check(StreamRules.classify("https://x.example/a.torrent").rejection == "torrent-file")
            check(StreamRules.classify("https://x.example/embed/123").rejection == "page-not-stream")
            check(StreamRules.classify("ftp://x.example/a.mp4").rejection == "unsupported-scheme")
            check(StreamRules.classify("https://x.example/a.mp4", notWebReady = true).rejection == "not-web-ready")
            check(StreamRules.classify("https://x.example/a.mp4", sizeBytes = StreamRules.MAX_FILE_BYTES + 1).rejection == "oversize")
            check(StreamRules.classify(null, externalUrl = "https://site.example/watch").rejection == "external-page")
            check(StreamRules.classify("  ").rejection == "no-url")
            check(StreamRules.classify("https://x.example/a.mp4", nzbUrl = "https://n.example/a.nzb").rejection == "usenet-only")
            check(StreamRules.classify("https://x.example/a.mp4", ytId = "abc").rejection == "youtube-only")
            check(StreamRules.isExtensionless("https://cdn.example/resolve/abc123"))
            check(!StreamRules.isExtensionless("https://cdn.example/film.mp4?token=1"))
        }
        "redundant-name-token-precision" -> {
            // Whole tokens drop torrent indexes and setup-only front-ends...
            check(RedundantNames.isRedundant("Torrentio"))
            check(RedundantNames.isRedundant("Jackettio"))
            check(RedundantNames.isRedundant("IPTV Xtream"))
            check(RedundantNames.isRedundant(null, "https://jackett.example/x"))
            check(RedundantNames.isRedundant(null, "https://torrentio.strem.fun/x"))
            check(RedundantNames.isRedundant("Internet Archive"))
            check(RedundantNames.isRedundant("Public Domain", "https://archive.org/download/x"))
            check(RedundantNames.isRedundant("PenguPlay"))
            // ...and no longer drop a name that merely contains a banned word.
            check(!RedundantNames.isRedundant("nontorrent2")) { "nontorrent is not a torrent index" }
            check(!RedundantNames.isRedundant("myiptvhelper")) { "myiptvhelper is not an IPTV panel" }
            check(!RedundantNames.isRedundant("Cinemeta"))
            check(!RedundantNames.isRedundant("FenixFlix", "https://fenixflix.fenixhub.online"))
            check(RedundantNames.isRedundant(null, "https://ia-archive.org/x")) { "ia archive phrase is matched" }
        }
        "filter-tally-summary" -> {
            val tally = FilterTally(
                candidates = 52,
                playable = 3,
                torrent = 41,
                authOrConfig = 6,
                blockedHost = 2
            )
            val expected = "Checked 52 sources · 3 playable · 41 torrent · 6 need setup · 2 blocked"
            check(tally.summary() == expected) { "summary was ${tally.summary()}" }
            // Bucket mapping: every rejection reason lands in exactly one counter.
            val counted = FilterTally.of(
                listOf(
                    "torrent-only", "magnet", "torrent-file",
                    "not-web-ready", "oversize", "no-url",
                    "blocked", "page-not-stream", "wrong-title", "duplicate", "probe-failed"
                )
            )
            check(counted.candidates == 11)
            check(counted.torrent == 3)
            check(counted.notWebReady == 1)
            check(counted.oversize == 1)
            check(counted.empty == 2) { "no-url and probe-failed are empty, was ${counted.empty}" }
            check(counted.blockedHost == 1)
            check(counted.other == 1) { "page-not-stream is other, was ${counted.other}" }
            check(counted.titleMismatch == 1)
            check(counted.duplicate == 1)
            check(counted.playable == 0)
            check(counted.rejected == 10) { "a duplicate is not a rejection; was ${counted.rejected}" }
            val combined = FilterTally(candidates = 1, playable = 1).plus(FilterTally(candidates = 2, torrent = 2))
            check(combined.candidates == 3 && combined.playable == 1 && combined.torrent == 2)
            // A clean run still states both counts.
            check(FilterTally(candidates = 3, playable = 3).summary() == "Checked 3 sources · 3 playable")
        }
        "route-status-line" -> {
            val line = RouteStatus.line(
                listOf(
                    RouteStatus(RouteId.A, RouteState.OK, playable = 2),
                    RouteStatus(RouteId.B, RouteState.EMPTY),
                    RouteStatus(RouteId.C, RouteState.ERROR, error = "HTTP 403")
                )
            )
            check(line == "A: ok · B: empty · C: error · D: skipped") { "line was $line" }
            val labelled = RouteStatus(RouteId.C, RouteState.ERROR, error = "HTTP 403").label()
            check(labelled == "C: error (HTTP 403)")
            check(RouteStatus(RouteId.A, RouteState.RUNNING).label() == "A: running")
        }
        "candidate-score-order" -> {
            // Configuration-required addons sink; curated keyless HTTP rises.
            val config = CandidateScorer.score("BasedOn", "https://basedon.example", stars = 500, configRequired = true)
            val keyless = CandidateScorer.score("Keyless", "https://keyless.example", stars = 3, curated = true)
            check(keyless > config) { "keyless $keyless must beat config-required $config" }
            check(CandidateScorer.score("X", "https://x.example", configRequired = true) == -100)
            check(CandidateScorer.score("X", "https://x.example", streamOnly = true) == 20)
            check(CandidateScorer.score("X", "https://x.example", previouslyPlayable = true) == 50)
            check(CandidateScorer.score("X", "https://x.example", curated = true, streamOnly = true) == 120) {
                "curated stream-only base scores 100 + 20"
            }
            check(CandidateScorer.score("X", "https://x.example", curated = true) == 100) {
                "curated base is +100 regardless of resource shape"
            }
            // The shipped allowlist is empty today, so nothing gets the bonus by accident.
            check(CandidateScorer.score("Unaffiliated", "https://una.example") == 0)
            // Star score is log-scaled and capped: a famous torrent index cannot outrank curated.
            check(CandidateScorer.starsScore(0) == 0)
            check(CandidateScorer.starsScore(9) == 10)
            check(CandidateScorer.starsScore(99) == 20)
            check(CandidateScorer.starsScore(1_000_000) == CandidateScorer.STAR_CAP)
            check(CandidateScorer.score("Peerflix", "https://peerflix.example", stars = 100_000) == CandidateScorer.STAR_CAP)
            // A torrent index that got past the earlier filters still sorts last.
            check(CandidateScorer.score("Torrentio", "https://torrentio.strem.fun/abc", stars = 10_000, streamOnly = true) < 0)
            check(CandidateScorer.score("SomeTorrent", "https://x.example", stars = 10_000, streamOnly = true) == CandidateScorer.STAR_CAP) {
                "a torrent-ish name gets no stream-only bonus but is not whole-token redundant"
            }
            check(CandidateScorer.TARGET_PLAYABLE == 8)
            val ordered = CandidateScorer.order(listOf("a", "b", "c")) { mapOf("a" to -100, "b" to 120, "c" to 20).getValue(it) }
            check(ordered == listOf("b", "c", "a")) { "order was $ordered" }
        }
        "curated-http-sources" -> {
            // The allowlist is empty until a provider passes the strict rule; the
            // candidate that failed is recorded with its reason, not shipped.
            check(CuratedHttpSources.isCurated(null) == false)
            check(!CuratedHttpSources.isCurated("https://torrentio.strem.fun"))
            check(!CuratedHttpSources.isCurated("https://fenixflix.fenixhub.online")) {
                "notWebReady-only candidate must not be in the allowlist"
            }
            check(CuratedHttpSources.REJECTED.any { it.first == "https://fenixflix.fenixhub.online" && "notWebReady" in it.second }) {
                "rejected candidate keeps its observed reason"
            }
            for ((base, reason) in CuratedHttpSources.REJECTED) {
                check(!CuratedHttpSources.isCurated(base)) { "rejected base must not be allowlisted: $base" }
                check(reason.length > 10) { "rejected base needs a reason: $base" }
            }
            check(CuratedHttpSources.manifestUrl("https://curated.example/") == "https://curated.example/manifest.json")
            check(CuratedHttpSources.streamUrl("https://curated.example", "movie", "tt0111161") ==
                "https://curated.example/stream/movie/tt0111161.json")
            check(CuratedHttpSources.streamUrl("https://curated.example", "series", "tt0903747:1:1") ==
                "https://curated.example/stream/series/tt0903747:1:1.json") { "colons stay literal" }
            check(CuratedHttpSources.streamUrl("https://curated.example/manifest.json", "movie", "tt0111161") ==
                "https://curated.example/stream/movie/tt0111161.json")
            check(CuratedHttpSources.streamUrl("", "movie", "tt1") == "")
            check(CuratedHttpSources.encodeSegment("a b") == "a%20b")
            check(CuratedHttpSources.encodeSegment("x/y") == "x%2Fy")
            // The membership helpers work for whatever the allowlist holds: checked
            // against every entry it actually has today.
            for (base in CuratedHttpSources.MANIFEST_BASES) {
                check(CuratedHttpSources.isCurated(base))
                check(CuratedHttpSources.isCurated(base + "/manifest.json"))
                check(CuratedHttpSources.isCurated(base.uppercase() + "/"))
                check(CuratedHttpSources.basesForHost(java.net.URI(base).host).contains(base))
                check(CuratedHttpSources.basesForHost("www." + java.net.URI(base).host).isNotEmpty())
            }
            check(CuratedHttpSources.basesForHost("torrentio.strem.fun").isEmpty())
            check(CuratedHttpSources.isCurated("https://CURATED.example") == false) { "only listed bases are curated" }
            check(CuratedHttpSources.SOFT_BUDGET_MS == 4_000L)
            check(CuratedHttpSources.HARD_BUDGET_MS == 6_000L)
            check(CuratedHttpSources.VERIFY_TIMEOUT_MS == 6_000L)
            // Every curated base is https and carries no key or token.
            for (base in CuratedHttpSources.MANIFEST_BASES + CuratedHttpSources.REJECTED.map { it.first }) {
                check(base.startsWith("https://")) { "curated base must be https: $base" }
                check(!base.contains('@')) { "no credentials in $base" }
                check(!base.contains("key=") && !base.contains("token=")) { "no key in $base" }
            }
        }
        "seed-file-and-health-gate" -> {
            val file = """
                {
                  "schema": 1,
                  "generated_at": "2026-12-17",
                  "list_pages": [
                    {"url": "https://raw.githubusercontent.com/Stremio/addon-helloworld/master/README.md", "status": "live"},
                    {"url": "https://raw.githubusercontent.com/Stremio/stremio-addons-list/main/README.md", "status": "retired", "reason": "HTTP 404"},
                    {"url": "https://api.github.com/search/repositories?q=topic%3Astremio-addon&per_page=100", "status": "live"}
                  ],
                  "server_seeds": [
                    {"url": "https://hianime.to", "status": "retired", "reason": "timeout"},
                    {"url": "https://9anime.pl", "status": "retired", "reason": "timeout"}
                  ],
                  "web_search": {"default_enabled": false, "reason": "DuckDuckGo HTML 202 challenge"}
                }
            """.trimIndent()
            val parsed = SeedRules.parseCrawlerSeeds(file)
            check(parsed.schema == 1)
            check(parsed.generatedAt == "2026-12-17")
            check(parsed.listPages.size == 3)
            check(parsed.retiredListPages == listOf("https://raw.githubusercontent.com/Stremio/stremio-addons-list/main/README.md"))
            check(parsed.liveListPages.size == 2) { "retired list page must not be offered: ${parsed.liveListPages}" }
            check(parsed.retiredServerSeeds == listOf("https://hianime.to", "https://9anime.pl"))
            check(parsed.liveServerSeeds.isEmpty())
            check(!parsed.searchEnabledByDefault)
            check("challenge" in parsed.searchReason)
            // A missing or malformed asset degrades to the embedded fallback, never throws.
            check(SeedRules.parseCrawlerSeeds(null).listPages.isEmpty())
            check(SeedRules.parseCrawlerSeeds("{ not json").listPages.isEmpty())
            check(SeedRules.parseCrawlerSeeds("[]").listPages.isEmpty())
            // Plain string entries are accepted too.
            val plain = SeedRules.parseCrawlerSeeds("""{"list_pages":["https://a.example/list.md"],"server_seeds":["https://b.example"]}""")
            check(plain.liveListPages == listOf("https://a.example/list.md"))
            check(plain.liveServerSeeds == listOf("https://b.example"))
            // Health gate: retired or twice-failed seeds are skipped.
            val all = listOf("https://a.example", "https://b.example", "https://c.example", "https://A.example/")
            val live = SeedHealth.liveSeeds(
                all = all,
                retired = listOf("https://b.example"),
                failures = mapOf("https://c.example" to 2)
            )
            check(live == listOf("https://a.example")) { "live seeds were $live" }
            check(SeedHealth.liveSeeds(all, emptyList(), mapOf("https://a.example" to 1)) ==
                listOf("https://a.example", "https://b.example", "https://c.example")) {
                "one failure is not dead yet, and the duplicate seed is dropped"
            }
            check(SeedHealth.MAX_FAILURES == 2)
            check(SeedHealth.afterAttempt(1, true) == 0)
            check(SeedHealth.afterAttempt(1, false) == 2)
            check(SeedHealth.afterAttempt(0, false) == 1)
        }
        "stream-signals-content-type" -> {
            check(StreamSignals.mediaKind("video/mp4") == StreamSignals.MediaKind.VIDEO)
            check(StreamSignals.mediaKind("video/mp4; charset=utf-8") == StreamSignals.MediaKind.VIDEO)
            check(StreamSignals.mediaKind("application/vnd.apple.mpegurl") == StreamSignals.MediaKind.PLAYLIST)
            check(StreamSignals.mediaKind("application/x-mpegURL") == StreamSignals.MediaKind.PLAYLIST)
            check(StreamSignals.mediaKind("application/dash+xml") == StreamSignals.MediaKind.PLAYLIST)
            check(StreamSignals.mediaKind("audio/mpeg") == StreamSignals.MediaKind.AUDIO)
            check(StreamSignals.mediaKind("text/html; charset=utf-8") == StreamSignals.MediaKind.HTML)
            check(StreamSignals.mediaKind("application/xhtml+xml") == StreamSignals.MediaKind.HTML)
            check(StreamSignals.mediaKind("application/json") == StreamSignals.MediaKind.TEXT)
            check(StreamSignals.mediaKind("") == StreamSignals.MediaKind.UNKNOWN)
            check(StreamSignals.mediaKind(null) == StreamSignals.MediaKind.UNKNOWN)
            check(StreamSignals.looksLikeHtml("<!DOCTYPE html><html>"))
            check(StreamSignals.looksLikeHtml("  <html lang=en>"))
            check(!StreamSignals.looksLikeHtml("#EXTM3U"))
            check(!StreamSignals.looksLikeHtml(""))
            check(StreamSignals.confirmsMedia("video/mp4"))
            check(StreamSignals.confirmsMedia("application/vnd.apple.mpegurl"))
            check(!StreamSignals.confirmsMedia("text/html"))
            check(!StreamSignals.confirmsMedia(""))
            // HTML is refused however the path looked, at the merge boundary.
            check(StreamSignals.mergeRejection("https://x.example/a.mp4", probed = true, probeOk = true, contentType = "text/html") == "html-page")
            check(StreamSignals.mergeRejection("https://x.example/a.mp4", probed = false, probeOk = false, contentType = null, bodyLooksHtml = true) == "html-page")
            // Extensionless needs a probe that confirms media bytes.
            check(StreamSignals.mergeRejection("https://cdn.example/resolve/abc", probed = false, probeOk = false, contentType = null) == "awaiting-probe")
            check(StreamSignals.mergeRejection("https://cdn.example/resolve/abc", probed = true, probeOk = true, contentType = "video/mp4") == null)
            check(StreamSignals.mergeRejection("https://cdn.example/resolve/abc", probed = true, probeOk = true, contentType = "") == "unconfirmed-media")
            check(StreamSignals.mergeRejection("https://cdn.example/resolve/abc", probed = true, probeOk = true, contentType = "application/json") == "unconfirmed-media")
            // Media extension with a good probe still passes as before.
            check(StreamSignals.mergeRejection("https://cdn.example/film.mp4", probed = true, probeOk = true, contentType = null) == null)
            check(StreamSignals.mergeRejection("https://cdn.example/film.mp4", probed = true, probeOk = false, contentType = null) == "probe-failed")
            check(StreamSignals.tallyReason("html-page") == "page-not-stream")
            check(StreamSignals.tallyReason("probe-failed") == "empty")
        }
        "structured-log-line" -> {
            // One structured line per title, with the tally, the top reasons,
            // the per-route status and the latency to the first playable.
            val tally = FilterTally(candidates = 52, torrent = 41, authOrConfig = 6, blockedHost = 2, playable = 3)
            val routes = listOf(
                RouteStatus(RouteId.A, RouteState.OK, playable = 3),
                RouteStatus(RouteId.B, RouteState.EMPTY),
                RouteStatus(RouteId.C, RouteState.SKIPPED, error = "no curated providers verified"),
                RouteStatus(RouteId.D, RouteState.OK, playable = 1)
            )
            val line = dev.nova.tv.finder.FinderLog.titleLine(
                titleId = "tt0111161",
                type = "movie",
                finders = listOf("TITLE", "STREMIO"),
                tally = tally,
                routes = routes,
                firstPlayableMs = 1240,
                elapsedMs = 8110,
                installed = 2,
                streams = 5
            )
            check(line.startsWith("title=tt0111161 ")) { "title id must lead the line: $line" }
            check(line.contains("type=movie")) { "type missing: $line" }
            check(line.contains("finders=STREMIO,TITLE")) { "finders must be sorted: $line" }
            check(line.contains("tally=\"Checked 52 sources · 3 playable · 41 torrent · 6 need setup · 2 blocked\"")) {
                "tally summary differs: $line"
            }
            check(line.contains("playable=3 checked=52")) { "counts missing: $line" }
            check(line.contains("reasons=torrent=41,setup=6,blocked=2")) { "top reasons differ: $line" }
            check(line.contains("routes=A: ok · B: empty · C: skipped · D: ok")) { "routes missing: $line" }
            check(line.contains("firstPlayableMs=1240ms")) { "first playable latency missing: $line" }
            check(line.contains("elapsedMs=8110")) { "elapsed missing: $line" }
            check(line.contains("installed=2") && line.contains("streams=5")) { "install/stream counts missing: $line" }
            val empty = dev.nova.tv.finder.FinderLog.titleLine(
                titleId = "", type = "", finders = emptyList(), tally = FilterTally(), routes = emptyList()
            )
            check(empty.contains("title=unknown type=unknown")) { "blanks must not yield empty fields: $empty" }
            check(empty.contains("firstPlayableMs=none")) { "no playable must say none: $empty" }
            check(empty.contains("reasons=none")) { "no reasons must say none: $empty" }
        }
        else -> return false
    }
    return true
}
