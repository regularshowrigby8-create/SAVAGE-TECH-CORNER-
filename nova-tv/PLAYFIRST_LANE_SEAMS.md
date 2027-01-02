# Play-first lane seams — patch plan (no code changes yet)

Status: **patches 1-2 implemented and CI-green** — `Nova Android Build (TV + Mobile)`
run `53292941294`: 405 unit tests pass (including the 11 new
`PlayFirstRecoveryTest` guards), TV + mobile debug and release APKs built.
Patches 3-6 remain plan-only, gated on one manual From run with DiagTrace
captured. See §5a.

**Verified-bug batch (14:05 DiagTrace, `The Body` S1E1, 5 sources → 46.3 s → 0
first frames) — implemented and CI-green** in run `53296494719` (commit
`37be4dc`, rebased): see §6. That trace disproved the resolver hypothesis: five
candidates were produced in 886 ms, every one was marked `verdict=Playable`,
and every one then burned its full 8 s startup timeout while the probe had
already answered `ok=false`. Verification and failover were broken, not finding.
The earlier batch that treated the three lanes as one system (global segment
gate, `.vfm` in `FinderRules`, host strikes/demotion, player-queue dedupe) is
fully reverted. Retained from it: `StreamValidatorEngine` probes are
cancellable (`Call.cancel()` on coroutine cancellation, `CancellationException`
rethrown instead of being recorded as a broken host) — no lane semantics.

## 1. What the code actually says (verified, with anchors)

| Seam | File : anchor | Behaviour today |
| --- | --- | --- |
| Play-first resolve | `SourceEngine.playFirstResolve` (1481) | one lane, `resolveRaw`, cap 6, concurrency 6, no probe |
| Zero-stream fallback | `NovaViewModel.kt:950-957` | fires only when `snap.done && snap.streams.isNotEmpty()` is **false** |
| 12 s fallback timer | `NovaViewModel.kt:960-969` | same guard: `detail.sources.streams.isNotEmpty() → return` |
| Legacy fallback body | `NovaViewModel.triggerLegacyFallback` (973) | `if (… streams.isNotEmpty()) return` — third guard |
| First-frame fill | `NovaPlayerHost.kt:71` → `NovaViewModel.startPlayFirstBackgroundFill` (1990) | only producer of extra candidates after play; **first frame only** |
| Queue exhausted hook | `NovaPlayerHost.kt:75` → `NovaViewModel.onPlayFirstQueueExhausted` (2034) | exists, but jumps straight to `resolve(playFirstOverride = false)` (full legacy sweep) and spends `legacyFallbackUsed` |
| Late sources → player | `NovaPlayerHost.kt:161-169` → `NovaPlayer.appendSources` (339) | works, **but** `slots = maxQueueSize - current.sources.size`; with a full dead queue (`6 - 6 = 0`) it returns before inserting anything |
| Shaping boundary | `ServerPlaybackEngine.resolveNow:200-232` | builds the shaped `Stream` (`CHECKED_GROUP`), then `FinderRules.classifyStream` |
| resolveRaw call sites | `SourceEngine:1117` (legacy `raceAndValidate` resolveOne), `1540` (lane), `1613` (fill); `NovaPlayerHost:52` (play-first); `ServerPlaybackEngine.resolve:111` (deep) | **no lane parameter** — one function serves all three lanes |
| Container failures vs host health | `NovaPlayer.fail:1048` | `if (isNetworkFailure(reason))` → only then `HostHealth.noteFailure` / `noteNetworkFailure` (deliberate) |
| §49 budget | `NovaPlayer:1055-1082`, `MAX_AUTO_FAILOVER_OPTIONS = 40`, `MAX_AUTO_FAILOVER_TIME_MS = 45_000` | cap + time budget; `appendSources` → `selectSource` resets `autoFailovers`/`autoFailoverStartedAt` implicitly when a batch lands after failure |
| Embed fallback | `NovaPlayerHost.kt:133-158` | fires on the **first** `failure != null`, picks a candidate from the *tap-time* `request.streams` by `Referer`/URL substring (`/embed`, `vidlink`, `vidsrc`, `vidrock`) |
| Mirror/display dedupe | `SourceEngine:1770` `StreamDedupeRankEngine.dedupeForDisplay` | display only |

**From S1E1, reconstructed from those anchors:** candidates existed, so no
fallback; no first frame, so no fill; queue grew 3 → 6 through `appendSources`
within `maxQueueSize = 6`; on exhaustion `slots == 0`, so the deep-refresh
winners (VidLink DASH, VidSrc.su HLS) had nowhere to land even though
`NovaPlayerHost` was still calling `appendSources`. The producer wasn't missing —
it was locked out. The VidRock docs page in the WebView is the **embed fallback**
firing on the first failure with a `Referer`-derived URL that was a docs page,
not the player page.

## 2. Patch set (revised, feature-preserving)

### Patch 1 — failure-triggered fill (P0, fixes From directly)

1. `NovaViewModel.onPlayFirstQueueExhausted(playback)`:
   * keep the title/session guard, drop the `legacyFallbackUsed` spend;
   * call the **existing** `engine.playFirstFill(request, excludeUrls = queue urls, limit = free-or-reclaimed slots, titleKey = …)` (extract the body of `startPlayFirstBackgroundFill` into a private `runPlayFirstFill(playback, reason)` used by both triggers so first-frame fill behaviour is untouched);
   * only if fill returns empty → `triggerLegacyFallback`-style escalation, and only then set `legacyFallbackUsed`.
2. `NovaPlayer.appendSources(more, reclaimExhausted: Boolean = false)`: when
   `slots == 0` and `reclaimExhausted`, drop entries that are in `tried` and are
   not `index` (i.e. failed, not playing) to make room; remap `tried`,
   `triedReasons` for evictions the same way insertion already remaps (shift −1
   for indices after each removed slot).
3. Extract the queue mutation into a pure `dev.nova.tv.player.engine.FailoverQueue`
   (`append`, `reclaimAndAppend`, `remapTried`) so it is unit-testable without
   Android, mirroring `SourceFailoverPolicy`.
4. `NovaPlayerHost` passes `reclaimExhausted = state.playFirst` on the
   `LaunchedEffect(request.token, live)` call. `maxQueueSize` stays 6.

Guardrail: Batman path untouched (fill only runs on failure, first-frame path
unchanged); `tried` mapping test covers the "index 1 skipped / of 6" defect.

### Patch 2 — embed fallback gives the fill its turn

`NovaPlayerHost.kt:133-158`:
* start the effect with `delay(FAILURE_FILL_GRACE_MS = 3_500)` and re-check
  `player.session.value`: if a source became current or `sources.size` grew,
  skip the embed launch;
* candidate selection must require a **player page**, not a substring: same
  registrable host as the failed stream's `sourceBase`, path contains
  `/embed`, `/e/`, `/player/` or `/watch`, and *no* `docs|/api|/terms|/privacy`
  segment (this is the VidRock docs-page false positive);
* keep `embedLaunched` one-shot per token.

Interplay with §49: the grace window sits inside the 45 s budget, so an
auto-failover that is about to succeed suppresses the embed launch; a new fill
batch resets the budget explicitly (Patch 1 step 2 already does it through
`selectSource`, now documented + asserted in a test rather than incidental).

### Patch 3 — `.vfm` at the shaping boundary only

* `ServerPlaybackEngine.resolveRaw(entry: Stream, lane: ResolveLane = ResolveLane.DEEP)`
  with `enum class ResolveLane { PLAY_FIRST, DEEP }`;
* in `resolveNow`, after the shaped stream is built: if
  `SourceAccessClassifierEngine.classify(...).protocol == OBFUSCATED_CONTAINER`
  **and** `lane == PLAY_FIRST` → `recordFailure(embed, entry, FailureInfo(REJECTED_PAGE, "obfuscated container not playable raw"))`, return `null`; DEEP returns it unchanged;
* pass `PLAY_FIRST` from `SourceEngine:1540`, `SourceEngine:1613` and
  `NovaPlayerHost:52`; leave `ServerPlaybackEngine.resolve` (legacy) and
  `SourceEngine:1117` (deep sweep) on `DEEP`.
* `FinderRules.classifyStream` **not touched** — Sources list, extensionless
  CDN links, MKV and native entries keep working.

### Patch 4 — lane health (ranking only), not host strikes

New `dev.nova.tv.finder.LaneHealth` (persisted like
`ProviderHealthEngine.FileHealthStore`), key = `providerId|cdnHost|movie|series`:

* written from `NovaPlayerHost.onServerOutcome` (existing callback) and from
  `NovaPlayer.fail` **in addition to** the existing `isNetworkFailure` gate:
  container/codec failures increment `laneHealth.container(player, cdnHost, type)`
  while `HostHealth` / `ServerPlaybackEngine.shouldStrike` / `noteNativeResolveFailure`
  are untouched;
* read by `SourceEngineOrchestrator.rankSeeded` as a small penalty
  (`-8..-20`) applied to the provider score, so VidRock-style container failures
  demote the (provider, host, series) triple on the series lane and leave the
  movie lane alone;
* decays on next success for the same key; never opens a circuit, never
  suppresses a provider globally.

### Patch 5 — aged-candidate parallel refresh (no blocking tap)

* `SourceEngine` records `playFirstCandidateAt[url] = now` where the lane adds a
  network candidate (1581-1594 in `playFirstResolve`), exposed as
  `fun candidateAgeMs(url: String): Long?`;
* `NovaViewModel.play()` (1936-1951) keeps the current zero-request behaviour for
  linked directs and cache winners; for a network candidate with
  `age > AGED_CANDIDATE_MS = 60_000` it launches an **unawaited**
  `viewModelScope.launch { playFirstFill(...) }` refresh after playback starts —
  play is never blocked, and the picked URL is still used as-is;
* no TTL eviction in the detail list; the refresh only adds fresh candidates
  through the existing snapshot → `appendSources` path.

### Patch 6 — family-wave scheduling in the legacy race only

`SourceEngineOrchestrator.raceAndValidate` (used by legacy/deep only):
one mirror per `NativeProvider.family` per wave; the next mirror of that family
is eligible only after a host-level failure (`DNS_DEAD`/`TRANSPORT`) or when the
wave has no other family left. Pool, Sources list, `dedupeForDisplay` and DEEP
depth unchanged — this only orders scheduling inside a wave.

## 3. Explicitly dropped from the earlier list

Global segment gate before candidates · `.vfm` in `FinderRules.classifyStream` ·
per-URL host strikes and permanent host quarantine · mirror deletion from pool ·
global WebView cap · blanket strikeable failures · moving harvesters/registry off
the resolve path · candidate TTL eviction.

## 4. Guardian tests (each maps to a stated guardrail)

| Guardrail | Test |
| --- | --- |
| Batman candidate time & request count unchanged | `PlayFirstMetricsTest` + `InstantSpeedTest` unchanged (no gate in the lane) |
| From failure triggers fill without a manual deep refresh | new `FailureFillTest`: exhausted + empty → `playFirstFill` called once, `legacyFallbackUsed` false |
| DEEP still sweeps the full pool | `SourceEngineTierTest`/`DualLaneMaxSourcesTest` unchanged; `ResolveLane.DEEP` keeps `.vfm` |
| Mirrors still listed in Sources | `PoolHygieneTest` + new assertion that family-wave only reorders |
| Bot wall → zero mass strikes | `ServerPlaybackEngine` tests + new `LaneHealthTest` (container failures never reach `shouldStrike`) |
| Extensionless addon/native entries still playable | `FinderRulesTest` unchanged (no classifier edit) |
| Failover index mapping | new `FailoverQueueTest`: append, reclaim, `tried` remap, "index 1 never skipped" |
| Budget reset explicit | new assertion in `PlayFirstMetricsTest`/`SourceFailoverTest`: new batch resets `autoFailovers`, keeps 45 s rule |

## 5a. Implemented in this commit: patches 1-2

Decisions D1-D3 are locked as written (legacy escalation on a failed fill, host
joins the recovery job under `FAILURE_FILL_JOIN_MS = 20 s`, `LaneHealth` keyed
by show). What landed:

| File | Change |
| --- | --- |
| `player/PlayFirst.kt` | `ExhaustionKind`, pure `classifyExhaustion`, `producerEligible`, pure `embedCandidate`, `FAILURE_FILL_JOIN_MS` |
| `player/NovaPlayer.kt` | `onQueueExhausted(PlaybackFailure)`; `exhaustionNotified`/`embedLaunched`; terminal branch classifies exhaustion and fires the producer once, publishing session → callback → `_failure`; `appendSources(more, reclaimExhausted)` reclaims tried-non-anchor rows with one index remap for `index`/`tried`/`triedReasons`; `selectSourceInternal(recovery)` so a recovered pick does not refund the §49 budget; `hasUntriedSource()`, `markEmbedLaunched()` |
| `ui/screens/NovaViewModel.kt` | `failureFillJob`/`failureFillToken`, `legacyEscalationJob`/token, `firstFrameToken`; `startPlayFirstFailureFill` (fill → escalate); `triggerLegacyFallbackFromPlayback` (bypasses only `streams.isNotEmpty()`); shared `mergePlayFirstFill`; `awaitPlayFirstRecovery(token)`; `play()` cancels recovery producers; fills key `playFirstFill` by `identity.canonicalKey` so the attempted-provider set actually matches the lane's |
| `ui/screens/NovaPlayerHost.kt` | `onQueueExhausted` → `startPlayFirstFailureFill`; embed effect joins the recovery, re-reads session, requires no untried source, and takes its candidate from `embedCandidate` (identity, never `Referer`/name substrings); `appendSources(..., reclaimExhausted = state.playFirst)` |
| `test/.../player/PlayFirstRecoveryTest.kt` | 11 guardian tests (exhaustion classification, producer once/pre-frame only, reclaim-adjacent embed rules, join deadline inside the budget) |

From-trace expectations after this commit:

```text
PLAYFIRST queue exhausted pre-first-frame index=5 sources=6 reason=...
PLAYFIRST failure fill start token=... exclude=6
PLAYFIRST failure fill fresh=N            (or: empty, escalating legacy)
PLAY append reclaim dropped=3 kept=3 fresh=3 index=2
PLAYFIRST failure fill fresh=... → PLAY ... select recovery (autoFailovers+1, start time kept)
PLAYFIRST embed grace join=complete       (only if the failure is still terminal; no embed from a docs page)
```

## 5. Order and gates

1. Patch 1 + `FailoverQueueTest` → run `nova-build` (compiles + unit tests).
2. Patch 2 (embed fallback) → same run.
3. Patch 3 (`ResolveLane`) → same run; check `PLAYFIRST` logs still show
   `candidates=N` from the lane only.
4. Patch 4 (`LaneHealth`) → ranking only, watch `DYNAMIC_POOL rank` lines.
5. Patch 5, then Patch 6 last (legacy-only, easiest to isolate).

Nothing in Patches 1-6 touches `PlayFirstConfig`, the lane's concurrency, or the
request-count metric, so the Batman numbers stay comparable.

## 6. Open questions before I write code

1. Patch 1 escalation: when failure fill returns nothing, do you want the full
   legacy sweep (current `onPlayFirstQueueExhausted` behaviour) or the AI
   zero-source recovery path (`triggerAiZeroSourceFallback`, reserve pool) on the
   first miss and legacy only after that?
2. Embed fallback grace: 3.5 s, or "wait until the failure fill coroutine
   completes" (a suspend join, cleaner but couples the host to the ViewModel job)?
3. `LaneHealth` key: is `provider|cdnHost|movie|series` the granularity you want,
   or should series be keyed by season/episode since expiry is often per-episode
   token?

## 7. Verified-bug batch (14:05 DiagTrace) — implemented

The trace (`dev.nova.mobile`, `The Body` tmdb=291507 S1E1) measured the tap→picture
path end to end: `candidate=886ms`, tap at `8346ms`, `candidates=5`, `requests=16`,
then **5 sources → 46 331 ms → 0 first frames**, `failovers=4`. Per source: VidRock
9.6 s, Vidzee DCloud 12.6 s, Vidzee V4 8.0 s, VidLink 8.0 s, 2Embed 8.0 s. Every
one was `verdict=Playable`; the probe for each answered `ok=false status=0` or
`variants=0` inside a second; `PLAYFIRST queue exhausted pre-first-frame index=4`,
then `failure fill start exclude=5` re-returned the identical four URLs.

Fix map (all in `37be4dc`, CI run `53296494719` green, 6 artifacts):

| # | Bug | Seam | Change |
| - | --- | ---- | ------ |
| 1 | Manifest-only candidates treated as verified | `SourceEngine.benchVerify` | Recovery candidates pass one segment-level `StreamValidatorEngine` read (6 s cap) before entering the failover queue; `Invalid` is dropped, an inconclusive timeout keeps the row. The **first** candidate is never gated — ExoPlayer stays the test |
| 2 | Resolve kept running through playback | `ServerPlaybackEngine.cancelInflight` + `NovaViewModel.play` | Play tap bumps a generation, cancels every in-flight extraction (and its WebView); a cancelled caller now cancels *its own* extraction instead of abandoning a 12–30 s sniff |
| 3 | Probe verdict and player verdict disagreed | `NovaPlayer.prepareCurrent` + `definitivelyDead` | The startup probe that already fetched the manifest now fails the source over on definitive death (4xx/5xx, 200-not-media, fast `status=0`); slow/inconclusive stays with the player. One request per prepare instead of probe + variant probe |
| 4 | Prepare ran twice per attempt | `NovaPlayer.setSubtitles` | Subtitles update metadata only; before the first frame they are stored and applied once, 2.5 s after READY. Never more than one post-start re-prepare per source |
| 5 | Slow resolvers occupied fast slots | `PlayFirstConfig.FAST_WORKERS/SLOW_WORKERS` + `SourceEngine` worker pool | 4 API workers + 2 WebView workers with independent gates and per-attempt deadlines (6 s / 12 s); a shared cursor replaces wave-of-six `awaitAll`, so one sniff can no longer hold the queue for a whole wave |
| 6 | Failure fill re-served failed providers | `PlayFirstConfig.familyOrdered` + `SourceEngine.notePlaybackFailure` | Session-level failed **family** set fed by the player (`onSourceFailed`); Vidzee DCloud/Tik/V4/V6 count as one family. Mirrors stay in the pool — only scheduling is deduped |
| 7 | AddonFinder budget and sync ran during playback | `AddonFinder.run`, `PlaybackGate`, `AddonManagerStore` | `budgetMs` is wall clock (`withTimeoutOrNull` + 2 s grace, `overBudget` in the done line); pool sync and discovery defer while `PlaybackGate.playing`; `sync … installed=N total=M` removes the false `installed=0` regression |

Expected trace after this batch: no `prepare` twice for one URL; `probe-dead
abandon` lines instead of 8 s `timeout` per source; `bench verified=/rejected=`
before recovery rows land; `fill excluding families=` on every failure fill;
`elapsedMs` on AddonFinder ≤ budget + 2 s.

Still open (secondary, not in this batch): manifest/catalog ETag-TTL cache (7
manifests refetched ~12 s after boot; 555 KB series catalog twice), `open=0ms`
metric never updating, `RESOLVE seeded=0`, and the 74 dynamic-pool swaps before
first open. Next up per the user: the `nova-source-fountain.md` introduction,
then `nova-source-mesh-52-systems.md`.

## 8. 14:41 batch — patches 6, 9, 10 (commit `0bde98e`)

The user's scope correction for this batch: the producers are **multiple and
independent**. Each change below adds a producer or removes waste *inside* one
producer; none introduces a shared ledger, and none makes one lane wait on
another. Run `53305032092` green, 421 tests.

### 6 — idle segment verifier (`SourceEngine.preverifyTopCandidates`)
* Own `coroutineScope`, own `async(io)` per stream, own
  `PREVERIFY_BUDGET_MS = 8_000` inside `withTimeoutOrNull`, own
  `PLAYFIRST idle preverify` log line. It reads the candidate down to its first
  media segment with the player's headers (`validator.validate`) and returns
  `PreverifyVerdict(stream, verified, reason)`. It mutates **nothing**.
* `NovaViewModel.startIdlePreverify` launches it when the first candidate lands,
  at most twice per detail session, only when `playback == null`, and is
  cancelled by the play tap *before* `cancelInflight`. `applyPreverifyVerdicts`
  reorders (verified → unproven → dead), never drops a row, and refuses to run
  if `titleSessionId` moved or the player started — so no index the player holds
  can shift under it. Disproven rows are additionally reported as failed
  families, which the recovery fill already honours.
* Why it matters in the trace: the top three candidates sat unresolved from
  ~18 s until the tap at 92 s. When they were finally probed, one had a
  malformed container, one 403'd twice, one worked. Verification had 74 s of
  idle time available and used none of it.

### 9 — addon bandwidth
* `AddonFinder` scoring no longer calls `client.catalog(...)`. The 555 KB
  `series/top` and 628 KB `imdbRating` fetches at +15.9 s were that call, spent
  to compute a score for a decision the health probe already makes. Scored now
  by `catalogCount = m.catalogs.size`, which is free.
* `run(..., alreadyInstalled: Set<String>)`: bases the app already has are
  skipped at the https gate (and in the host pool), so a run stops re-validating
  the 22 installed addons. `NovaApplication` passes the installed bases as a
  **one-way hint**; the finder keeps its own pool file and still works with an
  empty set, so nothing depends on the addon store.
* Result in the trace this targets: `AddonFinder elapsedMs=123049
  overBudget=true accepted=25 streams=13` — 2 minutes of work for 25 accepts,
  overlapping both resolve and playback.

### 10 — pool ceiling + session dedupe
* `maxActive = 140`, `FAMILY_ACTIVE_CAP = 4`, enforced on feed ingest and on
  every AI install (`installActive`). Surplus is demoted to standby worst tier
  first; family mirrors are demoted before a second family is touched, so ten
  VidSrc mirrors cannot hold ten slots.
* The ceiling exists because pool growth is what degraded ranking: 120 → 136
  actives mid-resolve, `swaps=74`, with four fast API families competing against
  130 sniff hosts.
* `action=NO_STANDBY_LEFT` is now emitted only when `standby == 0`; the
  misleading case (`standby=218`) prints `NO_ELIGIBLE_STANDBY`.
* AI suggestions are deduped per title per session. The trace had VidSrc.me
  suggested three times in one run, one of them a WCO search page with
  `NO_EXTRACTOR`. One suggestion per server id per title, and only servers that
  produced a playable route are installed.

### Still open
`ManifestClient.catalog(...)` has no TTL cache (only `manifest(base)` has, 300 s
+ single-flight). `open=0ms` in `PlayFirstMetrics.Snapshot.logLine` is a literal.
`RESOLVE step0 linked directs=0 []` — the zero-request anchor is empty.
MD-drive producers (`nova-source-fountain.md`, `nova-source-mesh-52-systems.md`)
are next, each as its own independent producer.

## 9. Source mesh (`finder/mesh/`) — commit `c64dc3d`

`nova-source-mesh-52-systems.md` is implemented as **one producer among
several**. It has its own supervisor, its own per-session budget, its own
cancellation and its own output. Play-first, the legacy sweep, the idle
verifier and AddonFinder do not read it, and it reads none of them; the only
thing it shares with the app is the row list it may append to. Its spec's
"nothing waits for another system to fail" is enforced by the code shape: each
system runs in its own coroutine with its own share and its own timeout, and a
system that hangs or throws costs its own share and is reported.

* `DynamicGate` — deadline gates **dispatch**. This is the trace's
  `CANCELLED after 25427ms` fixed where it starts: a fetch not yet issued when
  the phase ends never starts, and each fetch carries
  `withTimeoutOrNull(remaining)`, so an uninterruptible socket costs one permit
  instead of the phase.
* `Reservoir` — canonical-URL dedupe (host case, tracking params, trailing
  slash), family counting, per-family cap (6), verified-first inside a family,
  round-robin across families on read.
* `MeshSupervisor` — UCB-ish share (`weight * (avgFamiliesPerCheck + explore)`)
  from measured yield, exploration for unmeasured systems, RAMP starting at t=0
  while families < 6, `MESH sys=… checks=… emitted=… families=… reason=` per
  system plus a session `MESH done` line.
* Systems implemented (credential-free, each a different mechanic): S25
  Internet Archive, S26 Wikimedia Commons, S27 PeerTube/Sepia, S30 LibriVox.
  Groups A/B/C/E/F/G are stage 2+: each needs a device permission, a user
  credential or a signing story, and a system that cannot answer is not
  registered as if it could — `configured()` exists exactly so the log can say
  `skipped=setup` rather than lie.
* Seam: `NovaApplication.mesh`; `NovaViewModel.startMeshProducer` runs one
  session per title, appends ≤ 8 rows, never reorders or removes, stops at the
  play tap, cancelled by a title-session change. `meshEnabled` (default on) turns
  the producer off without touching anything else.

### What the trace says this buys
The one source that reached a frame in the trace was an addon; 27 installed
stream addons are invisible to the play-first lane because that lane only draws
from `library.nativeSweepTargets()`. The mesh is the first producer that does
not depend on that list at all — its systems answer from open catalogues, so a
title the native families all fail can still get a row from a lane that shares
nothing with them.

### Next
`nova-source-fountain.md` (958 lines) as its own producer, then stage 2 systems.

## 10. Source fountain (`finder/fountain/`) — commit `e3311f9`

`nova-source-fountain.md` implemented as a **gear**, per the scope rule that the
systems are separate and each runs toward the same goal. It is its own job with
its own gate, ledger, reservoir and publication cadence. It replaces nothing:
play-first still publishes the instant bench, the mesh still runs, the legacy
sweep is untouched. Whichever producer answers first, the others keep going.

### The numbers it bets on
`FountainConfig.trialsFor95(p)` is in the code, not the docs: 149 checks for 95%
certainty at p=2%, 299 at 1%, 598 at 0.5%. That is why the unit of work is
hundreds of cheap checks over families rather than six providers.

### What each piece fixes from the trace
* **`FountainLedger`** — only completed checks count. The old path marked all
  10,000 *queued* ids as tried inside a 22 s cap, so thousands of providers were
  blacklisted by never being reached. Unchecked ids come first next wave.
* **`FountainGate`** — limit drops mid-flight, in-flight work is never
  cancelled, released permits are handed to waiters so a cancelled waiter cannot
  leak one. The play tap sets `BUFFERING(8)` instead of cancelling; first frame
  sets `PLAYING(32)`. Inflow no longer stops exactly when failover depth starts
  to matter.
* **`SourceFountain`** — waves 48 → 96 → 192 → 384, hard stop 6,000 checks,
  reservoir 1,200, coalesced publication (first candidate instantly, then one
  batch per 250 ms or per 8 rows), trickle every 20 s after the target instead
  of stopping. `enough` means "enough to play", not "the fountain stopped".
* **`fountainFamily()` / `admitDiverse()`** — family identity and round-robin
  admission, so a bench of 40 is 40 independent chances.
* **`NativeFountainSpout`** — the fleet play-first capped at six, health-ranked
  with `skipOpen`, next *unchecked* id per worker (the trace's shared cursor
  walked four fast workers past 98 EMBED_ONLY rows in about a millisecond).
* **`PoolFountainSpout`** — dynamic-pool rows checked with the same segment
  validator the idle verifier uses.
* **Nozzle** — `SourceEngine.fountainNativeCheck(provider, request)`: one
  provider, resolved the way play-first does, reporting stream / absent /
  failed. No shared state, no behaviour change; duplicate checks join the server
  engine's existing in-flight map.

### Deliberately not done
`NovaPlayer` bench admission (the spec's §7) is left alone: the player already
receives every detail update, and changing queue admission in the same batch as
a new producer would make a regression impossible to attribute. `admitDiverse`
is in place for it when it lands.

## 11. Anchor fleet, English gate, warm-up window, addon persistence

### Ten anchor families first (`website/AnchorFleet.kt`)
`vixsrc · vidlink · vidrock · vidzee · vidsrc · aether · rivestream · vidcore ·
flixer · 2embed`, ordered by how wide the catalogue is (FMHY's own mirror counts:
vidsrc 18, aether 7, rivestream/vidcore 6, arrowthv/flixer/spacedom 5,
vidzee/vidnest/vidbox 4). One mirror per family leads; second mirrors and
everything else follow in health order, so a dead anchor costs a slot, never the
ordering. Aliases (`vidsrc-me`, `vidsrc-sh`, `vidnest`, `multiembed`, …) resolve
to their family, which is what lets the 322-row FMHY catalogue and the native
roster agree. Wired into `rankSeeded` (read by both play-first and the fountain)
and into boot via `promoteAnchorFamilies` (≤2 rows/family, under the 140 ceiling).

### The stored-source bug
`RESOLVE step0 linked directs=0 []` on a title that had stored rows: the filter
was one exact string. `linkedDirectSources` now matches an alias set (canonical,
legacy, bare/typed ids, `:sNeM` forms), canonical first, and the secondary tail
the sheet keeps reachable went from 12 to 40.

### Non-English findings (`finder/LanguageFilter.kt`)
Whole-token label filter applied once in `EngineState.add`, so the sheet, the
player queue, failover and the fountain merge share one rule. `multi-lang`,
VOSTFR/VF, Latino/Dublado, Deutsch/Arabic/Indian/Indo/Thai/Viet, `ru`/`rus`, CJK
and Korean markers; Cyrillic/CJK/Arabic/Devanagari text refused; English words
("trusted", "brush") untouched; a non-Latin title disables the filter.

### Launch animation = warm-up window (`ui/components/NovaLaunchScreen.kt`)
Four offline steps (anchors, FMHY, addons, roster) plus the catalogue's first
rows. Gate: min 1.8 s, hand over when local steps are done **and** the catalogue
answered, hard hand-over at 4.5 s. Credit: *animation by EMPEROR SAVAGE*.
Wired into both shells.

### Addons no longer reset
`installDefaults` dropped any addon whose manifest missed the boot deadline and
`persist()` then wrote the shorter list back, making the loss permanent.
Unanswered saved addons now keep a placeholder row and `persist()` unions with
what is stored — only an explicit removal shrinks the list.

### More options while watching
The play tap no longer kills the mesh (only the fountain's phase changes), and
the mesh merge works during playback again; both append at the end of the list,
where no index the player holds can move.

## §12 — The fleet is now ordered by what played (`finder/SourceDoctrine.kt`)

A real 21-minute playback trace, four titles, replaced the mirror-count
hypothesis behind §11. `SourceDoctrine` records the verdict and the fleet reads
it instead of a guess:

* **Proven** (`provenFamilies`): `vidrock` (466–1255 ms, answered every title),
  `vidzee` (457–3119 ms), `vidlink` (answers, 12–16 s, CDN 403s).
* **Refuted** (`deadFamilies`): `vixsrc` (403 bot wall), `vidsrc` (18 mirrors, all
  `Can't retrieve rcp` / 404 / 30 s), `aether` and `rivestream` (sniff found no
  stream), `vidcore` (`manifest.vfm`), `flixer`/`2embed` (WebView-only, starved).

`AnchorFleet.FAMILIES` is still exactly ten entries and still a priority list —
the proven three lead, the refuted seven follow. Nothing is deleted; a family
that recovers climbs back on the next health cycle.

**`.vfm` is banned at admission** (`SourceDoctrine.isBannedContainer`): it is an
obfuscated wrapper, not HLS, and three such rows reached the player in the trace
and failed the `#EXTM3U` check. `SourceEngine` now refuses them before emission.

**WebView starvation fixed without a global cap.** The orchestrator had one
2-permit lane, so the trace printed `skip … reason=no-webview-slot` for 100+ rows
while two slot-holders fought every socket. Each anchor family now owns its own
lane (1 permit, 2 for proven families) and only non-family SPA rows share the old
one. `EmbedWebProtocols.sniffGate` still bounds live WebViews underneath, so this
re-orders the queue without raising the ceiling.

**Mesh candidates must share the title** (`mesh/systems/TitleMatch.kt`): the trace
merged a Vietnamese awards recording and a trailer under one title because
nothing compared the label to the query. Two shared content words are the floor.

## §13 — The addon lane is the main source, and it has two hardcoded primaries

Every first frame in the trace came from an addon row, not from a native family.
So addons are no longer a discovery pool that occasionally produces; they lead.

* **Eclipsia** — `https://plugin.eclipsia.dpdns.org/manifest.json`, a *Nuvio
  plugin repository* (52 providers: Vidrock, VidBolt, VidLink, VidFast, VidNest,
  VixSrc, KissKH, AnimeWorld …). Registered as a plugin registry
  (`PrimaryAddons.registries`, registered during warm-up, synced 20 s after first
  frame) because that is what it actually publishes. Loading a plugin repo as a
  Stremio addon is precisely the "wired incorrectly" class of bug.
* **Auto-scraper** — `https://nuvio-stremio-addon-nine.vercel.app/manifest.json`,
  a Stremio-format addon that runs Eclipsia's scraper bundle server-side, so it
  answers in addon shape even when the device cannot run JS plugins. A mirror
  deployment sits next to it.
* Both are in `PrimaryAddons.pinned`, prepended to the seeded bundle, sorted ahead
  of every other addon (`SourceDoctrine.addonPriority`), and **not removable** —
  a reset that deletes the only sources that work is the bug, not the fix. They
  are added, never substituted: the 100 seeded rows keep their ids.

## §14 — The five researched engines are options, not a silent path

`ResearchOption` + `ResearchFlags` + `SettingsStore.researchOptions`, five rows
under *Settings → Source engines*, persisted one switch per key:

| Option | Default | What the switch actually does |
|---|---|---|
| `vidsrc_decoders` | on | Off: the vidsrc family is skipped, saving its 30 s rcp chain. |
| `addon_list_seed` | on | Curated live addon manifests installed 20 s after first frame. |
| `cloudstream_extractors` | off | Off: dood/streamwish/filecdn family skipped. |
| `rank_presets` | off | On: proven families join the tier-1 fast lane (AIOStreams criteria). |
| `tunnel_spout` | off | On: obfuscated/CF-walled containers are attempted; off: skipped. |

Each switch can only make a run cheaper; none can replace a lane, and turning
all five off still leaves the play-first lane, the addon lane, the mesh and the
fountain intact.

---

## §15 · Addons never leave: the durability contract (2027-01-02)

### 15.1 What was actually deleting them

`NovaViewModel.refresh()` ran a prune on every home refresh:

```kotlin
val dead = repository.deadAddons()          // one 6 s manifest fetch each
val enabled = repository.addons.value.count { it.enabled }
if (dead.isNotEmpty() && dead.size < enabled) {
    dead.forEach { repository.remove(it.baseUrl) }   // permanent
    toast("Removed ${dead.size} unavailable addons")
}
```

The `dead.size < enabled` guard was meant to catch "everything is down, that's
an outage", but it only needs *one* survivor. So on a phone — cold radio, app
paused 700 ms in, nine manifests landing 3.5 s late — the addon that missed its
deadline was deleted, on every launch. That is the "they keep vanishing, almost
like they are being rechecked" report: they were being re-checked, and the check
was a coin toss that uninstalled them.

It also defeated the earlier `installDefaults` fix: the placeholder written for
an unanswered manifest survived install, then the prune ran and removed it.

### 15.2 The rule now

1. **A miss is a strike, not a deletion.** `dev.nova.tv.data.repo.AddonHealthLedger`
   counts manifest misses per base URL, persisted in `nova_addon_health`.
2. **Three strikes and six quiet hours** (`MIN_FAILURES = 3`, `QUIET_MS = 6 h`) before
   anything changes at all. One bad launch can never reach it, and an addon that
   answers once clears its record.
3. **Even then it is paused, never removed.** `CatalogRepository.pause(url)` flips
   `enabled = false` and records the URL in `Settings.pausedAddonUrls`; the row
   stays in the list and the URL stays saved, so a restore does not need the
   viewer to type anything.
4. **A starved boot is not evidence.** If any installed addon is still a
   `installDefaults` placeholder ("Waiting for this addon to answer"), the whole
   probe round is skipped — the network, not the addon, is the suspect.
5. **Restore is one row.** *Settings → Restore paused addons* (row 11, "N paused")
   clears the ledger, resumes every paused URL and re-enables the rows in place.
6. **The hardcoded primaries cannot be removed at all** — `CatalogRepository.remove`
   refuses a URL that `PrimaryAddons.isPinned` recognises, and the lane store's
   `Create` path subtracts `pinnedIds` from the persisted removed-set.

### 15.3 The lane store keeps two copies

`AddonManagerStore` writes the installed (non-seed) list to preferences **and** to
`filesDir/finder-addon/custom-addons.json`. `loadCustom()` decodes preferences
first, falls back to the file, and only overwrites the file from a list it
actually loaded. A single bad decode used to empty the list silently; now it
recovers and logs `ADDONS custom addons recovered=N from file copy`, or
`ADDONS lane store: bundled=… custom=… source=… pinned=…` on a healthy boot.

`AddonManagerStore.shared(context)` is now the only constructor callers use (app,
Manage Addons, the lane card, the mobile player). Four independent instances over
one preference file could overwrite each other's fresh state — another silent
"they vanished".

### 15.4 UI wiring checked, not assumed

| Surface | Wiring | Verified |
|---|---|---|
| Settings row 11 "Restore paused addons" | `NovaViewModel.restorePausedAddons()` → `resumePaused` + `settings.resumeAllAddons()` + `addonHealth.forgetAll()` | row indices 0–16, `SETTINGS_ROWS = 12 + 5` |
| Manage Addons header | `"N installed · M pinned"` from `activeInstalled`, not the per-tick *new* count | `ADDON_FINDER sync installed=0` was accounting, not loss |
| Manage Addons rows | pinned rows show a disabled **Pinned** pill; `store.remove` is not called | a click that does nothing reads as a bug |
| Settings → 5 research switches | `ResearchFlags.set` on load and on toggle; gates read `isOn` in `SourceEngineOrchestrator` | unchanged by this arc |
