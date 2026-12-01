# Finder fix progress

## Baseline: existing imported player source is not tested

- Observed: `test_real_player_core_constants` skips because the historical
  `tv/zeroplay-debrid/lib/player-core.js` path is absent on this branch.
- Inspection: the complete 989-line source is already tracked at
  `nova-tv/python/nova/imported/player_core.js`, alongside extracted constants.
  No external implementation or guessed fixture is needed.
- Plan: require the raw source to exist, prefer the original when present,
  otherwise use the complete checked-in import; remove conditional skipping.
  Keep all eight timing, skip and hold-reason assertions unchanged.
- Regression: assert the resolved raw source exists before reading it. Record
  failure with the coordinator, then run the full verifier after the change.

## First finder regression: startup ledger and lifecycle

- Inspection: ServerFinder constructs `finder/rounds/<id>.log` without creating
  `rounds`. RoundLog opens FileOutputStream before any parent-directory setup.
  A clean install can fail before the round performs any verification.
- Plan: reproduce against the actual Kotlin RoundLog and Types with the pinned
  Kotlin 2.0.21 compiler. Add constructor invariants, create missing parents,
  and test append/audit, unresolved tickets, duplicate settlement and escaped
  details. Do not claim recovery from SIGKILL or power failure.
- Further lifecycle work (budgets, cancellation, owner jobs and repeated rounds)
  remains separate and must not be marked complete by this startup regression.

## Admission and network safety

- Before-fix JVM regressions exercise the actual Admission implementation,
  transport host parsing, and URL guard extracted unchanged from HttpClient.
- Reproduced: corporate/CDN hosts admitted; unrelated `co.uk` sites collapsed;
  uppercase/escaped asset paths missed; non-HTTP/private URLs admitted by the
  finder; alternate loopback authorities accepted; `www` stripped from the
  transport destination.
- Plan: share URL safety across both network clients; reject corporate/static
  targets at discovery admission rather than block their legitimate use as
  search/index adapters; use parsed paths and label-boundary exclusions.
  Retain exact host identities (with only `www` folded in dedupe keys) instead
  of pretending the last two labels are a public-suffix calculation. Preserve
  the actual transport host and configured addon paths. Reject private DNS
  resolutions before connecting. Propagate cancellation and bound HTTP bodies.
- No new network library is needed: reuse the existing OkHttp/Okio and NovaDns
  dependencies; keep helper logic independently executable on the JVM.

## Two-nature verification

- Before-fix deterministic HTTP fixtures reproduced: configured manifest paths
  discarded, root JSON manifests refetched at nonexistent paths, catalogue pages
  double-counted, subtitles/error URLs counted as streams, substring resource
  matches accepted, forbidden media unprobed, detail-page embeds missed, valid
  overlapping pagination rejected, and relative redirects losing their paths.
- Reuse: the new verifier calls the existing `WebsiteRules` result, search and
  watch parsers instead of introducing a competing HTML parser. JSON uses the
  application's existing kotlinx.serialization dependency, not hand-written
  JSON matching. The HTTP fetch function is injectable for deterministic tests.
- Acceptance: full manifest base/config/query retained, exact resource names,
  unique top-level meta IDs, structured stream entries plus bounded media-content
  checks; SITE records retain their homepage and actual embed-evidence page.
  Extraction must use that evidence page before the pool write.
- The same scenario sources are compiled by the standalone runner and Gradle's
  parameterized regression suite, so both flavors test their declared libraries.
  Media sniffing is a lightweight availability check, not proof of full playback.
- Additional RED fixtures reproduced fake `video/*` error bodies being accepted
  and boolean manifest identity fields being coerced into strings. The verifier
  now requires JSON strings and recognizes HLS/DASH content or bounded binary
  MP4/WebM/transport-stream signatures, not a media MIME assertion alone. Net
  preserves the bounded original bytes alongside the decoded text for this check.
- Latest offline checkpoint: **30/30 Kotlin scenarios pass**, all offline gates
  pass, translated audit remains **193/193**. Evidence directory:
  `reports/verify-20261201T001135-8a57dbea/`. The sequential coordinator marks
  `two-nature-verification` VERIFIED for those offline checks only.
- Previous commit `b185215` completed Android run `46541147831` successfully:
  both flavor debug/unit-test/lint/release tasks and all four APK verifications
  passed; TV/mobile release and combined debug artifacts were uploaded. That
  run does **not** validate this subsequent verifier increment. The next build
  is versionCode **4**, versionName **1.3.0** (`-mobile` suffix for mobile).

Tests and evidence are recorded under ignored `nova-tv/reports/`. Neither
source assertions nor these focused JVM tests substitute for both Android
flavor builds and a real discovery round.
