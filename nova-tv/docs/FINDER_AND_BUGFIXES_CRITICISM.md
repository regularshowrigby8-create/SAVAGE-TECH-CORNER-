# Nova finder fixes and BugFixes markdown — criticism and effectiveness review

Date: 2026-12-17. Reviewed branch `arena/e433ee9a-savage-tech-corner` at `61e6d5b` (finder changes `130336f`, CI import correction `61e6d5b`). This is a pre-application review of the two uploaded markdown revisions; no BugFixes markdown code has been applied at the time this review was written.

## Executive verdict

- **Finder fixes:** materially better failure visibility and more resilient multi-route discovery, with substantial passing offline and JVM evidence. They are **not yet proven effective against live provider discovery or playback**. The first real Android compile on `130336f` caught a genuine missing-import defect; `61e6d5b` adds the imports, and its CI run has passed debug assembly, unit tests, and Android lint, while release/R8 and APK verification were still running at review time.
- **BugFixes-1 vs BugFixes-2:** the first 3,635 lines are byte-identical. Version 2 adds Parts 13–14; it is not an independent alternative implementation. Part 14's claim of being authoritative and drop-in is contradicted by the repository APIs and by changes already present in Nova. Applying its complete-file replacements would regress working protections and several snippets cannot compile or be wired as written.
- **Disposition:** do not bulk-apply either markdown. Keep the audited, narrowly useful behavior; apply only the verified request-keyed probe-cache correction below, preserving current response validation and current player APIs. Treat the other proposals as backlog pending source-by-source integration and tests.

## 1. Criticism and effectiveness of the committed finder fixes

### Evidence that supports the work

- `python3 ops/test_finder_logic.py`: **43 tests pass**, including the nine effectiveness scenarios exercised by the focused Kotlin/JVM harness.
- `PYTHONPATH=python python3 -m unittest discover -s ops/tests -q`: **17 pass**.
- `PYTHONPATH=python python3 -m unittest discover -s python/tests -q`: **159 pass**.
- `python3 python/scripts/qa_translated.py --json`: **193/193 proven**.
- `python3 ops/verify_work.py`: **PASS for offline scope only**. The report explicitly leaves live device discovery, playback, production signing, Android tests/lint/build, and APK artifacts unverified by that offline gate.
- `python3 nova-tv/ops/kotlin_lint.py`: structural checks clean; this is not a Kotlin/Android compile.
- GitHub Actions run `49963686435` for `61e6d5b` concluded **success**. It uploaded `nova-tv-release-apk`, `nova-mobile-release-apk`, `nova-tv-debug-apk`, and `nova-verification-evidence`. This validates the corrected import build, tests, lint, release/R8, APK verification and artifact upload for that commit. It does not yet include the later request-keyed cache patch in this working tree.
- The preceding Android run `49962646367` for `130336f` failed at `compileMobileDebugKotlin`: `Servers.kt` could not resolve `SeedRules` and `SeedHealth`. This was a real integration defect, not a flaky assertion. `61e6d5b` adds both imports. The failure demonstrates why the earlier “not compiled here” gap mattered.
- `finder_effectiveness_checker.py --strict --curated --json` provides useful counter-evidence rather than a false green: five offline checks proven; four live-source checks unverified because the sandbox cannot reach those services; one contradicted because the curated manifest allowlist is deliberately empty. A passing empty-allowlist unit test proves fail-closed behavior, **not** that route C currently discovers streams.

### What is effective, and what is not established

- The tally, route reporting, candidate ordering and merge reclassification make no-result cases more diagnosable and reduce known classes of bad candidates. The scenario/unit checks establish local behavior for those fixtures.
- Running routes independently and returning per-route outcomes prevents one route's exception/latency from automatically suppressing all other route results. It does not prove route A/B/C/D returns playable streams against production services.
- Retired seed filtering and search-engine opt-out prevent known dead/bot-wall seeds from being treated as healthy. No live provider coverage or playback success rate has been established.
- The user-facing count/logging can prove what this run considered; it cannot prove a candidate decodes, is authorized, or will keep playing. Probe-level HTTP evidence is not a decoder/playback test.
- The static checker has false-positive/false-negative limits and relies on network availability. `--strict` intentionally exits non-zero for the empty curated list. Do not describe that as a green discovery evaluation.

### Critical limitations / follow-ups

1. **Curated route C has no providers.** This is safer than promoting a page whose streams are all `notWebReady`, but route C currently contributes zero candidates. The strict checker exposes this honestly.
2. **Probe results are keyed only by URL in `SourceEngine` and `probeAll`.** The internal `StreamProbe.probe` cache is now keyed by a stable SHA-256 identity of URL plus normalized request headers, with a regression test. However, the map-returning `probeAll` / `SourceEngine` contract remains URL-keyed and cannot represent two variants of the same URL at once. Full end-to-end identity propagation remains a follow-up.
3. **Effectiveness thresholds are primarily fixtures and structural counters.** They are not production metrics, device playback tests, or a controlled comparison of time-to-first-playable over real catalogs.
4. **Build gates are not all green.** The initial compile failed as above; the corrective run was still in R8/APK verification when this review was drafted. The root quality/factory workflows also fail on this commit; those are not Android artifact proof and need their own failure-log review.
5. **Agent checks are not an independent code review.** `agent_correctness.py` found two unrelated dead helpers in `frontend/search_providers/webview_crawler.py` and `nova-tv/python/nova/cli.py`; `agent_critic.py` returned “SHIP” with zero blockers but did not replace compilation, source review, live checks, or playback validation.

## 2. Criticism of the uploaded BugFixes revisions (before application)

### Revision relationship

- `NovaTV-BugFixes-1.md`: 3,635 lines, Parts 1–12.
- `NovaTV-BugFixes-2.md`: 5,228 lines, same byte-identical prefix plus Part 13 (second self-review) and Part 14 (purported complete integration code).
- Therefore, “both versions” do not describe two independently testable patchsets. Version 2 supersedes/version-extends version 1; building both document variants as separate app versions would require explicitly selecting a baseline and defining how to apply the extra Parts 13–14.

### Blocking integration faults found by comparison with the repository

1. **Part 14.1 `StreamProbe.kt` complete-file replacement is destructive.** The checked-in implementation adds `StreamSignals`-based `Content-Type` and HTML-body rejection, stores `contentType`, extracts `Content-Range`, and uses `safePlaybackHeaders()`. The proposed replacement removes the `StreamSignals` checks and `contentType`, drops the current header-sanitizing helper, and adds a `seekable` field that existing code does not expose. It would erase protections specifically added in the finder work and is not an acceptable replacement.
2. **Part 14.2 `StreamRanker.kt` conflicts with existing user-visible quality policy.** Current Nova already has a 4K ceiling, a preferred-quality setting, and live `setQualityCap` through the imported `TrackOptions` helper. The proposed `QualityCeiling` model is not threaded through current app settings or callers; a wholesale replacement changes policy/API rather than integrating the setting. It also must not be merged before the probe-map key semantics are settled.
3. **Part 14.3 is not drop-in against `NovaPlayer.kt`.** Actual `Session` has no `titleId`; `load` takes no title id; there is no `setTitleId`, `SkipHandler`, `SeekPlan`, `BufferPrompt`, `SkipWindow`, `setCredits`, `requestRestartConsent`, `preloader.requestTarget`, or `preloader.spanCovers` in the production source tree. `StreamProbe.identityKey(stream, probe)` does not exist. Existing `NovaPlayer` has its own buffering watchdog, source failover, intro skip and seek path. The pasted methods reference absent fields/types and would replace/compete with working methods.
4. **Part 14.6 `NovaPlayerHost` wiring calls APIs that do not exist.** The actual host already wires intro lookup and subtitles, but `IntroLookup.creditsFor`, `player.setTitleId`, and `request.title` (the current request surface differs) are not implemented. It omits existing late-source append, progress-save, playback-ended and lifecycle wiring present in the actual host; replacement would regress those behaviors.
5. **Part 14.7 credits lookup is not an integrated implementation.** The current `IntroLookup` owns a private `HttpClient` and supports `introFor` / `parseIntro`; there is no top-level `http`, `fetchCredits`, `urlIntroDb`, `SkipWindow`, or `SkipKind`. The markdown gives no repository-side tests or validated API fixture for its new `credits` shape. It must not be pasted as a free-standing function.
6. **Part 14.4 is a partial section, not a complete `SettingsStore`.** Its extra caption enum/type names and settings fields are not present in the current store/style model. Replacing only the shown section risks dropping persisted existing fields and breaking serialization/default compatibility. A schema/migration plan and actual UI callsites are missing.
7. **Part 14.5 transfer excerpts should not replace the existing manager wholesale.** The current `DownloadManager` already has persistent job restore, retry/backoff, partial-resume and range-transfer logic. The proposed free-space guard proceeds when `StatFs` returns zero, and the range worker assumes a positional `FileChannel.write` writes the entire buffer in one call (Java permits partial writes). These are correctness hazards. The full implementation also needs to preserve current cancellation, persistence, and per-slice retry semantics; test it with a local HTTP server before any integration.
8. **Earlier sections are not consistently “complete code.”** The document itself uses “existing body” / ellipsis excerpts (e.g. Parts 3, 5, 6, 8, 12); Parts 13–14 are meant to supersede some, but not every dependency has a matching production type, caller, resource, or test. A method block is not a complete patch merely because the block is syntactically whole.
9. **Potential concurrency/state hazards need targeted tests.** The proposed buffer prompt has timeout/countdown jobs plus a separate stall job; the shown lock is nullable/current-title state and needs synchronization with player listener callbacks and request changes. Download slice progress and actual on-disk bytes can diverge after cancellation/retries. Resume position and network-metered behavior depend on lifecycle/network ownership absent from the snippets.
10. **User-facing feature scope is broad and overlaps shipped code.** Intro skip, quality selection, source failover, subtitle delay, progress saving, downloads and the player host already exist. Reimplementing them in parallel would create duplicate states and settings rather than close a proven gap.

### Proposal-level disposition

| Proposal | Review status | Decision |
|---|---|---|
| Request/header-aware probe cache (Parts 3.6, 5.1, 10.3, 13.2) | Valid defect; narrow internal cache fix is compatible. Finder's outward URL-keyed map remains a known limitation. | Apply narrowly; preserve `StreamSignals`/`safePlaybackHeaders` and test identity. |
| 4K as a user choice / quality menu | The app already has preferred quality, 4K filtering and a quality-cap UI path. Proposed ceiling/context isn't integrated. | Do not replace ranker; separately audit current UX and add only if a verified gap remains. |
| Resume/save progress, late source append, intro skip, downloads | Significant existing implementation. | No duplicate implementations; compare behavior and test targeted gaps. |
| Credits auto-skip, broad subtitle customization, curated shelves, 10+ catalogs, TMDB key embedding | New remote/data/product behavior; interfaces and service responses not established by the spec. | Defer; require source/API validation, privacy/key handling, actual UI/VM wiring and tests. Never bundle a private API key in the APK. |
| Full-file replacements (Parts 14.1, 14.2) and pasted class methods (14.3–14.7) | Conflict with current code and erase validated behavior. | Reject as written; port individual requirements only. |

## 3. External code and licensing

The repository already records genuine external code and license obligations in `nova-tv/android/THIRD_PARTY_NOTICES.md` and `nova-tv/android/licenses/ARVIO-LICENSE-Apache-2.0.txt`. In particular, `player/imported/TrackOptions.kt` retains Google ExoPlayer demo attribution (Apache-2.0), and the ARVIO engine is attributed under Apache-2.0. These are the appropriate existing reusable implementations for track selection and player-engine behavior.

No new external source code was copied as part of this pre-application audit. The BugFixes snippets are authored in the uploaded document, not verified external implementations, and should not be mislabeled as upstream code. Additional code will only be adapted where the exact upstream source and license are verified, with the repository's attribution header and full required notice preserved; no GPL/unknown/no-code-license source will be copied. Avoiding an incompatible or unverified copy is preferable to adding bulk code that would regress the application.

## 4. Final build and remaining unverified work

- GitHub Actions run `49965245909` for the final code commit `3900965` concluded **success** (13m32s). Debug assembly, unit tests, Android lint, release/R8, APK verification, renderer marker check and upload all passed. Uploaded artifacts: `nova-tv-release-apk`, `nova-mobile-release-apk`, `nova-tv-debug-apk`, and `nova-verification-evidence`. The separate earlier correction commit `61e6d5b` also has successful APK artifacts in run `49963686435`.
- The updated request-keyed cache regression test ran in the final Android unit-test step; no Android toolchain is installed locally, so the GitHub runner is the build evidence.
- Real catalog/provider availability, live source finding, decoder compatibility, seek behavior, offline download integrity and playback buffering on Android TV/mobile hardware remain unverified.
- End-to-end handling of multiple streams with one URL but different headers in the finder result map remains unimplemented; only the internal cache has request identity.
- Any deferred Part 8–11 UI/data features remain unimplemented and must not be represented otherwise.
