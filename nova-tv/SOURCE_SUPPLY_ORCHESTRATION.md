# Nova source supply: addon power + self-updating servers

Goal: play-first must never open on an empty shelf. Sources have to be there
**before** the first frame, keep themselves current when a host dies or 404s, and
arrive over the repo in a way that cannot burn rate limits.

No fourth engine was added. Everything below is rewiring + hardening of the
three existing addon engines and the existing server registry/pool engines.

---

## 1. Addons — directory discovers, AddonFinder validates

| Engine | Old role | New role |
|---|---|---|
| `StremioAddonDirectory` | manual only (`AddonManagerActivity`) | **discovery engine** — structured directory data + hosted instances, fed straight into the validation queue |
| `AddonFinder` | harvest → manifest → sample probe, collect-then-probe | **validator** — manifest fetch, `needsConfig` stubs, sample probe only for top-ranked entries |
| `AddonContinuousHarvester` | boot-time code-search fan-out (32 workers) | **idle top-up only** (`startIdleTopUp()`, 2 workers, 45 s delay, 30 s between waves) |

### Funnel fixes (each maps to one of the diagnosed gates)

| Diagnosis | Fix |
|---|---|
| Harvest ate the probe budget (`budget.exhausted` everywhere) | `BaseHarvester.collectInto(sink, …)` streams candidates into the probe channel **as each harvest leg returns**. Harvest is capped at `HARVEST_BUDGET_FRACTION = 0.25` of the run budget (2 s–25 s). Directory discovery runs first inside that same window. |
| `/configure` HTML killed addons (`manifest.bad`) | `ManifestClient.configured()` returns `Manifest` (never null). HTML config page ⇒ keep the stub, set `needsConfig = true`, let the stream probe decide. `AddonPool` persists `needsConfig`; the manager installs it with a "configurable addon" description. |
| Candidate cap shrank as the pool grew | Fresh candidates are `(goal - pool) * 3`, clamped 12–600. Pool entries are skipped by `construct` (before a slot is used) instead of being re-probed and rejected as `pool.dup`. |
| Deep hosted hosts rejected | `BaseGate` now allows up to 6 dots (was > 3). |
| Pool ≠ installed counts unreadable | Funnel tally is persisted: `filesDir/handoff/funnel-last.json` plus `filesDir/handoff/funnel-sync.json` (`pool` / `eligible` / `installed`). `DiagTrace` tag `ADDON_FINDER` logs `accepted / needsConfig / entered / ok / tally` at the end of every run. |

Pool admission is now classified so the funnel is readable at a glance:

* `pool.add_streams` — a live stream was probed
* `pool.add_needs_config` — configurable stub kept
* `pool.add_meta` — catalog/metadata/subtitle addon, no stream probe
* `pool.dup`, `budget.exhausted`, `manifest.bad`, `gate.rejected:*` — terminal failures

### Play-first wiring

`NovaApplication` previously disabled addon discovery entirely in the play-first
lane, so addons only appeared through legacy fallback or manual screens. Now,
8 s after boot (behind the first frame), play-first runs:

1. `AddonManagerStore.syncFromFinderPool()` — install whatever the pool already knows
2. `AddonLaneEngine.prewarm(limit = 12)`
3. `AddonFinder.run(budgetMs = 30_000, workers = QUIET_WORKERS = 12)` with
   directory discovery → streaming harvest → validator
4. `AddonContinuousHarvester.startIdleTopUp()`

---

## 2. Servers — repo catalog, conditional fetch, self-healing

### In-app orchestrator: `FmhyServerOrchestrator`

```
bundled asset  ──(zero network)──▶ DynamicServerPoolEngine ──▶ rankSeeded ──▶ play-first
raw GitHub URL ──(ETag/If-None-Match, 6 h min, backoff)──▶ pool + cache + sniff hosts
playback 404/death ──▶ quarantine + (15 min gated) refresh ──▶ standby promotion
```

* **Instant seed.** `assets/fmhy_server_catalog.json` (322 servers + 193 verified
  hosts) is read locally and ingested into `DynamicServerPoolEngine`. Play-first
  boot calls it *before* any network work, so the roster exists offline.
* **Rate-limit safety.** One `raw.githubusercontent.com` URL (not `api.github.com`,
  so the 60 req/h API quota is never touched), `If-None-Match` from the stored
  ETag, 6 h minimum interval, single-flight mutex, no retries, exponential
  backoff (15 m → 30 m → 1 h → 2 h, capped 6 h), and a 15 min cooldown after a
  death event. A normal day costs **0–4 requests**.
* **Self-healing.** Hard transport death (DNS/5xx) or 404/410 quarantine through
  `DynamicServerPoolEngine.recordFailure`; a swap to the best standby happens
  inline and a gated refresh pulls fresh hosts. Any successful play calls
  `recordSuccess` and un-quarantines. Legacy path re-probes 3 expired quarantines
  a minute after boot; play-first never probes before playback.
* **`hosts` array.** Live-verified FMHY hostnames with no template are carried as
  sniff + expansion metadata only. They are **not** bulk-added as fake servers.

### Repo → app chain (self-updating)

`.github/workflows/fmhy-server-check.yml` (weekly cron + dispatch + push to the
catalog) merges hosts that answered **HTTP 200 with no Cloudflare wall** into
`nova-tv/android/app/src/main/assets/fmhy_server_catalog.json` and commits it with
the report. The app's next conditional fetch picks it up. Spread over a week of
staggered devices this is a handful of CDN requests, not a stampede.

### ServerFinder (idle enrichment only, never the backbone)

* `Discovery.offer()` checks the source gate **before** claiming the domain key —
  a parked source can no longer burn a domain for later good URLs.
* Parking **decays**: <5% after 40 attempts parks for 6 h, then the ledger is
  divided by 4 and the source gets a fresh trial. Never permanent.
* A round now waits for in-flight workers before ending, so expansion candidates
  discovered by those workers are used in the same round.
* `refill()` seeds stems from **known** hosts (pool + native registry + FMHY
  catalog), not only accepted ones — zero accepts no longer means zero refill.
* Bootstrap is a 6 h cooldown (retry in 5 min if nothing plausible) instead of
  "4 attempts ever, and any non-empty noise locks it out".

---

## 3. Reading the funnel on a device

```
filesDir/handoff/funnel-last.json    # per-run tally + audit (entered/sum/ok/missing)
filesDir/handoff/funnel-sync.json    # pool → eligible → installed
filesDir/handoff/streams.txt         # cross-lane handoff
```

`adb logcat -s DiagTrace` (or Sources → Diagnostics) shows `ADDON_FINDER`,
`FMHY_ORCHESTRATOR` and `DYNAMIC_POOL` lines.

* high `budget.exhausted` → harvest window too small for the device
* high `manifest.bad` → manifests genuinely invalid (config parses now)
* high `pool.add_*` with low `installed` → the sync filter in `AddonManagerStore`
* `tally`/`audit` mismatch (`missing != 0`) → an unaccounted path in the lane

---

## 4. Guardrails kept

* Play-first still resolves from pre-mapped catalog/registry entries; no runtime
  pre-play probing, no validator pass before the first frame, top 6 by health,
  concurrency 6–8, cancel-on-play, player-error failover, background fill after
  first frame only.
* The catalog refresh is a **metadata/roster** fetch, not a title probe, and runs
  behind boot on its own coroutine.
