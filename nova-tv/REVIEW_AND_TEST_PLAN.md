# Nova TV: architecture, ethics and real-testing review

**Snapshot:** working branch `arena/52163894-savage-tech-corner` (HEAD `fd64c59` plus uncommitted work). This is an engineering review, not a release sign-off. It must travel with the source ZIP so its limits are not lost.

## Direct answer: browser architecture

The app is **not browserless**, but it also does **not** have a general-purpose browser architecture. `nova-tv/android/app/src/main/java/dev/nova/tv/finder/translated/FinderBrowser.kt` is an Android `WebView` renderer used to obtain a bounded DOM snapshot and a capped URL list. It is not equivalent to Playwright, does not expose complete network responses, and does not provide a per-origin isolated browser profile.

The paths are distinct:

- **Precision website discovery:** `SourceEngine` prefers `ServerFinder` when NovaApplication supplies it. That lane uses `Net`/`Verifier`, not the legacy harvester. It now receives the existing `FinderBrowser` and calls it only when a small HTML page looks like an empty JavaScript mount shell. Ordinary HTML and JSON/API requests stay direct HTTP.
- **Translated server harvester:** uses `FinderHttp`, with `FinderBrowser` for rendering. It now stops before WebView if HTTP has already tripped the host and classifies challenge markers found in rendered DOM.
- **Add-on harvester:** uses direct HTTP for APIs/manifests and uses the same `FinderBrowser` only for small web pages. A blocked HTTP response is no longer sent to WebView as a second attempt.
- **Stremio index discovery and title/source requests:** use `HttpClient` and source-specific requests. A browser is not useful for their JSON APIs. They do not inherit every policy or runtime guarantee of `FinderHttp`.
- **Playback:** Media3/ExoPlayer is the playback engine; WebView is not used to play video. The project contains an ARVIO-derived `ExoPlayerEngine` adapter under Apache-2.0 attribution in `nova-tv/android/THIRD_PARTY_NOTICES.md` and `nova-tv/android/licenses/ARVIO-LICENSE-Apache-2.0.txt`. This turn adds no playback engine dependency or vendored engine code.

**Decision:** do not add another `browser.kt`. That would duplicate the existing WebView owner and increase lifecycle, storage and security risk. The narrow improvement is to reuse `FinderBrowser` in the currently preferred precision-server path, with an explicit shell heuristic and bounded execution. The heuristic is not universal; server-rendered pages, unusual SPA markup, or slow scripts may still be missed.

## Five-step mechanics

The title-resolution path is intentionally described in five stages. Stages 2–4 run concurrently; they are not a claim that every source responds.

1. **Lock intent:** `TitleRequestFactory` keeps the exact clicked id/type/name and normalizes season/episode values. Metadata enrichment cannot silently switch the requested title.
2. **Select sources:** honor enabled finder lanes; gather installed add-ons, eligible discovered add-ons, website-pool entries and user-saved websites.
3. **Fetch and verify:** query the exact stream id/type; validate manifest and response structure; apply URL safety and access-control classification. Only obvious small SPA shells may use the existing WebView fallback.
4. **Filter and measure:** reject malformed, unsafe, torrent-only or empty results; probe network reachability and rank the remaining streams progressively.
5. **Report and hand off:** emit ranked snapshots and the final result to the UI/player; persist only records that passed their acceptance path. A probe result is not a playback guarantee.

The discovery-to-pool path follows the same five-step shape: (1) seed/queue candidates, (2) normalize and admit safe URLs, (3) fetch directly or render a detected shell, (4) verify site/add-on evidence and probe, (5) persist accepted records and surface rejection reasons. CAPTCHA or browser-challenge markers are reported/parked; the app does not solve them, spoof client IP headers, or copy WebView cookies into OkHttp.

## Changes made to remedy the identified gap

- Added shared `finder/AccessPolicy.kt` so direct HTTP, WebView results and the precision verifier use one conservative CAPTCHA/challenge classifier. `Net` retains only policy-relevant response headers (`cf-mitigated`, `retry-after`), not `Set-Cookie`. The capped `Retry-After` parser is currently a tested helper, not a scheduled wait/retry; the finders park/report blocks instead.
- Wired the already existing `FinderBrowser` into `ServerFinder` via an optional renderer. `Verifier` first uses direct HTTP, parks detected block responses, and renders only bounded pages with script tags, an app/root mount marker and very few anchors. Tests cover both a detected shell and normal server-rendered HTML.
- A rendered result is classified again before it can become a site/add-on result. Add-on catalogue/stream endpoints stop on detected access blocks instead of probing further paths on that host.
- Hardened `FinderBrowser`: validates initial and referer URLs with the existing URL policy; checks navigation and subresource URLs; disables file/content access, file-origin access and mixed content; enables Safe Browsing; disables third-party cookies; bounds DOM/network-log sizes; decodes JavaScript's JSON string correctly; stops loads after failure/cancellation; and rejects main-frame HTTP errors.
- Updated comments that previously implied WebView was Playwright-equivalent. `StreamProbe.ProbeResult.ok` now explicitly means transport/byte-level success, not successful decoding, seeking or DRM.
- No new third-party finder implementation was imported. The MIT SDK/MediaMTX snapshots stay isolated under `nova-tv/test-tools/`, retain their upstream licenses and are not wired into Gradle or app startup.

## Self-critique / ethics check

I used the repository's `docs/PROJECT_WORK_ETHIC.md` as the check: no success-shaped stubs or false-green claims; preserve visible failure reasons; reuse the existing browser owner; keep the test tools out of production dependencies; record provenance and unknowns; and distinguish selected-source JVM evidence from Android/runtime evidence. No APK, live discovery, or playback success is claimed.

The earlier review correctly warned that `ServerFinder` and `StremioFinder` use different HTTP clients, but did not call out the more important wiring detail: `SourceEngine` prefers the precision `ServerFinder` whenever NovaApplication provides it, so the legacy browser-backed server harvester was not the primary site-discovery path. The current change reuses the existing renderer there. The earlier wording also described WebView as doing the “same job” as Playwright; that was too strong and has been corrected in source comments and here.

| Risk or possible failure | What is mitigated now | What remains uncertain / required |
| --- | --- | --- |
| Unsafe WebView navigation or subresources | Scheme/private-literal URL checks on navigation and resource callbacks; file/content access is off | WebView resolves hostnames with Android's resolver, not the app's `PublicDns` pinning. DNS rebinding/TOCTOU is **not** solved. Do not treat the browser guard as a complete SSRF firewall. Test redirects, iframe and subresource cases on devices. |
| CAPTCHA or bot challenge | Shared body/header classifier; precision `Verifier` parks a detected host for 60 seconds in a bounded, per-instance map; translated/add-on harvesters stop their current path on a block. No browser-cookie transfer or automatic solver. | This is not a global cooldown across all finder clients. `Retry-After` parsing is tested but not wired into a retry scheduler. Marker detection can miss new challenges or conservatively park an ordinary page with an actionable CAPTCHA widget. Some `HttpClient` callers report a generic endpoint error rather than a typed challenge reason. No live bot-gated site was tested. |
| JS-rendering coverage | Existing WebView is reused only for likely SPA shells; timeout and size limits prevent unbounded waiting/DOM reads | Shell detection is heuristic; server-side rendered sites, alternate SPA roots, late hydration and pages needing POST/XHR replay may fail. WebView's URL log is not a full Playwright network trace. One shared view serializes render work and can become a throughput bottleneck. |
| Cookies and privacy | Third-party cookies are disabled; no cookies move from WebView into OkHttp | First-party cookies/DOM storage still belong to Android's shared WebView profile and may persist. There is no verified isolated ephemeral profile or user-facing cookie-retention control. Finder/title requests disclose the chosen title/episode to configured external sources. |
| Discovery results | The precision verifier now recognizes more block responses and reports a `BLOCKED` outcome. Empty rounds have rejection tallies. | Catalogue counts, source metadata, stream URLs and quality labels are remote claims. They can be stale, misleading, region-locked or legally unauthorized. A discovered URL is not proof that the content is licensed or appropriate. |
| Probe / media engines | `StreamProbe` bounds its request and records HTTP/TTFB/bytes; Media3/ExoPlayer remains the actual playback path. | HLS/DASH playlist reachability and a short byte signature do not prove audio/video decode, codec support, seek behavior, DRM/license access, signed-URL lifetime, subtitle correctness or long-play stability. A stream can pass the probe and fail in ExoPlayer. |
| Failure reporting | Candidate rejection reasons and access-block classes are recorded in several finder paths. | `FinderBrowser` still degrades to an empty DOM for startup, timeout and network errors; those can look like “no embeds” unless the caller's HTTP fallback supplies a clearer cause. Not every direct HTTP lane has identical retry/circuit-breaker behavior. |
| Android integration | Both `tv` and `mobile` flavors share the finder and player source tree. | No current Android SDK/usable Gradle environment was available for a full build, JUnit run, lint or APK assembly. No TV/phone/emulator playback or lifecycle result is claimed. |

Ethically, the app should not turn a human verification wall into an automation target. It must honor rate limits, avoid fabricated identities/IPs, avoid copying browser clearance state, and make external-source behavior understandable. Before release, verify applicable content rights and the privacy implications of sending title/episode identifiers to third-party sites/add-ons. This review is technical, not a legal determination.

## Validation performed

- `python3 nova-tv/ops/verify_work.py --scope offline`: **PASS, offline scope only**. The recorded report is `nova-tv/reports/verify-20261217T004517-dafc4ed9/report.json`. It ran 17 harness tests, Kotlin structural checks, 34 focused JVM logic tests, 146 Python tests, and the 193-check translated audit (193 proven, zero contradicted/unverified). The new JVM scenarios cover SPA fallback, ordinary-page no-render, HTTP-200 and header-only challenge classification, rendered challenge rejection, per-instance block cooldown, retry parsing, and add-on block stopping.
- This selected-source Kotlin/JVM runner compiles production logic with a pinned standalone toolchain and deterministic fixtures. It **does not compile Android/WebView code** and does not replace Gradle/JUnit.
- Earlier `nova-tv/test-tools/` SDK/fixture checks were isolated protocol tests; their MPEG-TS fixture uses null packets and does not test playable media. They are not app integration evidence.
- `git diff --check` passed before packaging.

The attempted Android Gradle command could not start because the build environment did not expose a system Java 17 runtime. The Android SDK is also absent. The cached standalone test JDK is only for the JVM logic harness; it does not supply the Android SDK or a Gradle distribution. The Gradle wrapper points to `services.gradle.org`, outside this sandbox's allowed network hosts, so no attempt was made to fetch it.

## Required real testing before release

1. **Build:** on a supported Android build machine, run both flavors' debug compilation, JUnit suites and lint; assemble the TV and mobile debug/release variants. Inspect signing/package/version metadata and preserve the exact commit/build provenance.
2. **WebView security/lifecycle:** test allowed HTTP/HTTPS pages, private literal URLs, redirects to loopback/private addresses, unsafe iframes/subresources, HTTP errors, TLS errors, DNS rebinding, timeout/cancellation, app background/foreground and destruction. Confirm third-party cookies are blocked and document how first-party data is retained or cleared.
3. **Finder accuracy:** on both a physical Android TV and phone/tablet, run direct-HTML, SPA-shell, JSON API, empty, malformed, slow, 401/403, 429 with both Retry-After forms, 503, and human-challenge fixtures. Inspect source-by-source admitted candidates, `BLOCKED`/other rejection counts, empty rounds, duplicate suppression and budget/cancellation behavior.
4. **Title/add-on results:** use known licensed test endpoints and compare the exact clicked id/type/season/episode with each requested URL and returned stream metadata. Verify no disabled finder contributes results, and that failures are visible rather than converted into false success.
5. **Playback engines:** exercise Media3/ExoPlayer with real short HLS, DASH and progressive fixtures; supported/unsupported audio-video codecs; seeking near boundaries; subtitles; range requests; redirects; expiring URLs; network changes; DRM/license failures where applicable; and extended playback. A green HTTP probe is not a substitute.

## ZIP contents and exclusions

The companion source ZIP contains the complete `nova-tv/android` Gradle project (app source, resources, tests, wrapper and build configuration), this review, and the repository's `docs/PROJECT_WORK_ETHIC.md` check. It intentionally excludes `.git`, generated build/cache outputs, local SDK paths, keystores and the separate `test-tools` vendor sandbox. Third-party attribution/notices already in the Android project are included. The ZIP is a source snapshot, not a signed APK or a build artifact.
