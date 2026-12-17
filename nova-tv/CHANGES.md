# Nova finder effectiveness changes

Date: 2026-12-17. Scope: the Nova APK finders (`src/main/java/dev/nova/tv/finder`,
`player/StreamProbe`, the Sources screens) with tests and an offline checker.
`build.gradle.kts` is untouched (versionCode 4, version "1.3.0").

## What changed, by fix

**Fix 1 — route C (curated keyless HTTP).** `finder/CuratedHttpSources.kt` is an
explicit `MANIFEST_BASES` allowlist with `VERIFY_TIMEOUT_MS = 6_000L` and a
4 s soft wave budget. `MANIFEST_BASES` ships **empty** on purpose: fenixflix
answers `tt0111161` with five streams, all `behaviorHints.notWebReady: true`,
so it is recorded in `CuratedHttpSources.REJECTED` rather than allowlisted.
`finder_effectiveness_checker.py --strict` fails until a qualifying provider
exists — that failure is the design. `SourceEngine.routeC` asks every listed
base at `{base}/stream/{type}/{id}.json` in wave 0, classifies each stream with
the shared rule (`FinderRules.classifyStream` → `StreamRules.classify`), ranks
what passes into the first snapshot, and reports `C: skipped` when the
allowlist is empty.

**Fix 2 — seeds.** `res/raw/crawler_seeds.json` (schema 1) is the new home of
the crawl seeds. `WebCrawler` takes `seedAsset: () -> String?` and
`allowSearchEngines: Boolean = false`; `liveSeedPages()` parses through
`SeedRules.parseCrawlerSeeds` and falls back to the embedded `LIST_PAGES` only
when the asset is missing or malformed. The three 404 lists
(`Stremio/stremio-addons-list`, `varun-raj/awesome-stremio-addons`,
`itsmepvr/awesome-stremio`) are gone from `LIST_PAGES` and marked retired with
a reason in the JSON; GitHub API searches, `Stremio/addon-helloworld` and
`mrcanelas/tmdb-addon` remain. DuckDuckGo/Yandex HTML search is off unless
`allowSearchEngines` is turned on. `ServerSeeds.SEEDS` keeps its 12 names (the
audit canaries `hianime.to` and `9anime.pl` are present) but is no longer
crawled directly: `ServerSeeds.liveSeeds(seedAsset, failures)` drops the 11
retired mirrors (`api.github.com` could not verify them from the sandbox, and
live probes showed 9anime.org.lv is the only one answering), and
`SeedHealth.liveSeeds` additionally skips any seed with ≥2 probe failures.
`NovaApplication` reads the asset once and passes it to both `WebCrawler` and
the engine's `seedProvider`. `EMBEDDED_FALLBACK_SEEDS` is the embedded
`LIST_PAGES`/`SEEDS` set used only when the asset is unusable; it is never the
only source once the asset parses.

**Fix 3 — filter tally.** `finder/FilterTally.kt` counts `candidates`,
`torrent`, `authOrConfig`, `notWebReady`, `oversize`, `empty`, `playable`,
`blockedHost`, `titleMismatch`, `duplicate`, `other` and renders one line:
`Checked 52 sources · 3 playable · 41 torrent · 6 need setup · 2 blocked`.
`SourceEngine` fills it from `FinderRules.classifyStream` reasons and
`FinderBlockClassifier`; `SourceSnapshot` carries `tally` and `routes`. The TV
`NovaSources` screen, the title-finder panel and source sheet (`NovaDetail`),
and the mobile `MobileSources` screen show the tally and the per-route line
(`A: ok · B: empty · C: skipped · D: ok`).

**Fix 4 — score before verify.** `finder/ScoreRules.kt` (`CandidateScorer`):
`configurationRequired` −100, manifest with only `stream` and no "torrent" in
the name +20, previously playable +50, curated +100, stars `+log(stars)`
capped. `FinderCandidate` gained `configRequired` and `streamOnly`
(trailing defaults) from `FinderRules.parseManifest`; `SourceFinder.verifyDetailed`
keeps one result per candidate with its rejection reason; `SourceEngine`
sorts by `verifyScore`, verifies in that order, and stops early at
`CandidateScorer.TARGET_PLAYABLE` (8) playable streams or the 12 s verify wall.

**Fix 5 — redundant-name precision.** `finder/RedundantNameRules.kt` tokenises
on non-alphanumeric boundaries and matches phrases ("internet archive",
"setup required", …); `nontorrent` and `myiptvhelper` are not false positives
(executable scenarios).

**Fix 6 — Content-Type beats extension.** `StreamSignals` (`mediaKind`,
`looksLikeHtml`, `mergeRejection`) is used by `StreamProbe.read` (Content-Type
and the first 256 bytes beat a `.mp4` path; an HTML body is never ok) and by
the engine's merge filter (`passesMerge`): a probed HTML stream never reaches
the list, and an extensionless URL is hidden until a probe confirms media.

**Fix 7 — budgets and first snapshot.** `SourceEngine` runs routes in
parallel with separate budgets: C 4 s/6 s (`CuratedHttpSources`), A 20 s soft
(the 45 s crawl budget inside `StremioFinder` is unchanged), B 15 s soft
(30 s crawl), D 20 s/40 s constants documented alongside; first snapshot by
2.5 s (`FIRST_SNAPSHOT_MS`) or on the first playable stream.

**Fix 8 — pool learning.** `ServerPool`/`WebsitePool` record `lastHitAt` only
when a stream actually played (title-matched and playable) via
`noteResult(baseUrl, hit)`; a hit clears the miss count and stamps the play
time. `batch()` puts warm hosts first (same-host boost), cold hosts (≥2 misses
with no hit, for 24 h) last. `PLAYED_WINDOW_MS`, `COLD_AFTER_FAILS`,
`COLD_WINDOW_MS`, and `coldAt` are new; `ServerPool.CAPACITY = 6000` is
unchanged.

**Fix 9 — block warning at add time.** `WebsiteFinder.blockWarning` runs
`FinderBlockClassifier` over the fetched page; `warningFor(url)` returns a
message for a CAPTCHA/challenge page, and `NovaViewModel.saveWebsite` toasts
it immediately ("This site blocks automated access; may not work"). It does
not block saving. Search templates are already cached per host by
`WebsiteFinder.profile` (`SavedWebsite.templates`).

**Fix 10 — structured log.** `FinderLog.titleLine` emits one line per title:
`title=… type=… finders=… tally="…" playable=… checked=… streams=… reasons=torrent=…,setup=… routes=A: ok · B: … firstPlayableMs=…ms elapsedMs=… installed=…`.
`SourceEngine.resolve` calls it once with the final snapshot's tally/routes;
the default sink is `android.util.Log.i("NovaFinder", line)`. `FilterTally.topReasons(5)`
provides the top-5 reasons field.

**Backup routes.** `SourceEngine.resolve` runs A (Stremio directories → `StremioFinder`),
B (GitHub + checked-in lists → `SourceFinder.find(listOf("web"))`), C (curated
HTTP) and D (website pool, viewer's sites, addon pool) as independent `launch`
blocks in one `coroutineScope`; there is no `if (A.isEmpty())` chaining, one
route's failure never cancels another, and re-classification at the merge
boundary is enforced in `EngineState.snapshot` (`passesMerge`). No route persists
`infoHash`, `magnet` or `nzbUrl`; the torrent ban is applied at manifest parse
(`parseManifest` rejects `behaviorHints.p2p`), candidate name (`isRedundantSource`),
stream object (`classifyStream`), probe (Content-Type/HTML), and merge.

## Tests and gates

- `ops/test_finder_logic.py`: 34 → 43 tests (9 new effectiveness scenarios,
  including `structured-log-line`). The focused JVM compile list now includes
  the seven pure finder modules and `EffectivenessScenarios.kt`.
- `python/tests/test_finder_effectiveness.py` (new, 13 tests): classification
  mirror, tally wording, seed/list readers, empty-allowlist strict behaviour,
  and the kill-`stremio-addons.net` double (local HTTP server; B/C pass at
  100 % with A = 503).
- `python/scripts/finder_effectiveness_checker.py` (new): `--strict`,
  `--curated`, `--json`. Offline probes degrade to `unverified`; `--strict`
  exits 1 while `MANIFEST_BASES` is empty. In this sandbox the last run reported
  4 proven (`list_pages` partial, `server_seeds`, tally fixtures, kill double),
  1 proven (GitHub topic 200), 4 unverified (Stremio collection,
  stremio-addons.net, Cinemeta ×2 — no route from the sandbox), and 1
  contradicted (curated allowlist, strict).
- `python/tests` 146 → 159; `qa_translated` still 193/193 proven;
  `ops/verify_work.py` PASS (offline).

## Not exercised here

No Android SDK/Gradle in this sandbox: Compose UI (`NovaSources.kt`,
`NovaDetail.kt`, `MobileSources.kt`), `NovaApplication`'s `R.raw` read,
`android.util.Log`, and the Android-only files were **not compiled**. The
pure rules (`StreamRules`, `RedundantNameRules`, `FilterTally`, `ScoreRules`,
`CuratedHttpSources`, `SeedRules`, `StreamSignals`, `FinderLog`) and the
executable scenarios were compiled and run on the focused JVM toolchain.
Live device discovery, playback, APK build and signing remain unverified.
