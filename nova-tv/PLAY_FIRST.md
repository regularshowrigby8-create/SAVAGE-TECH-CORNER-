# Play-First (main resolution path)

Ported from `Nova Stripped: Play-First Test Harness` into the live Nova app.
The old multi-engine sweep is preserved as the fallback.

## Hypothesis
Time-to-first-frame is fixed by **subtraction**, not another engine. 7Movies
hands playback to a small pre-mapped server set and lets the player be the
test; failure is deferred, not pre-verified. Nova was trying to prove 24
streams before playing.

## What is now the main path (`playFirst = true`, default)
| Harness rule | Where applied |
|---|---|
| One lane only; kill System B, site search, JS plugins, harvesters during detail/playback | `SourceEngine.playFirstResolve`; `NovaApplication.onCreate` gates plane boot, `AddonFinder`, `serverHarvester`, `AddonContinuousHarvester`, `NativeServerHealth.sweepIfDue`, HTTPS registry sync |
| Top 6 candidates by past health, concurrency 6–8 | `PlayFirstConfig.MAX_CANDIDATES = 6`, `CONCURRENCY = 6`; `SourceEngineOrchestrator.rankSeeded` + `resolveRaw` in `SourceEngine` |
| No validation, no probing before first play | `playFirstResolve` returns before the legacy sweep; `ServerPlaybackEngine.resolveRaw` (not `resolve` + `StreamValidatorEngine`); no `StreamProbe.probeAll` |
| First plausible candidate plays; player error fails over | `NovaViewModel.resolve` → `play(0)` → `NovaPlayer` automatic failover queue |
| Cancel resolve the moment playback starts | `NovaViewModel.play()` cancels `resolveJob` / `fallbackJob` when `playFirstResolveActive` |
| Background fill only after first frame, capped and quiet | `NovaPlayer.onRenderedFirstFrame` → `NovaPlayerHost` → `NovaViewModel.startPlayFirstBackgroundFill` (2s settle, 3 workers, max 6 extra) |
| Log `open`, `candidate`, `tap`, `firstFrame`, request count | `PlayFirstMetrics` → `DiagTrace` `PLAYFIRST` tag + on-screen line in `DetailScreen` / `MobileDetail` |

## Fallback (old logic, untouched)
- Settings → **Play-first (fast start)** off restores the legacy full sweep
  (`SettingsStore.playFirst`, `NovaViewModel.togglePlayFirst`).
- Automatic fallback: if the play-first lane finishes with zero candidates, or
  has produced nothing after `FALLBACK_AFTER_MS` (12s), `NovaViewModel.triggerLegacyFallback`
  runs the original multi-engine sweep once per title visit.
- Explicit deep sweeps (`runTitleFinder`, `refreshNative`, `ServerDepth.DEEP`)
  always use the legacy path.

## A/B test
1. On the same title and network, record `open → candidate → tap → firstFrame`
   and `requests` from the on-screen line or `DiagTrace` (`PLAYFIRST`).
2. Toggle **Play-first** off and repeat with the legacy sweep.
3. If play-first is fast and legacy is slow, the machinery was the bug. If
   both are slow, the extracted-link path or network is the bottleneck —
   reintroduce one removed thing at a time (provider list, failover depth,
   background fill), never pre-play probing.
