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

Tests and evidence are recorded under ignored `nova-tv/reports/`. Neither
source assertions nor these focused JVM tests substitute for both Android
flavor builds and a real discovery round.
