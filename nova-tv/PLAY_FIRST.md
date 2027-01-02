# Play-First (main resolution path)

Ported from `Nova Stripped: Play-First Test Harness` into the live Nova app.
The old multi-engine sweep is preserved as the fallback.

## Hypothesis
Time-to-first-frame is fixed by **subtraction**, not another engine. 7Movies
hands playback to a small pre-mapped server set and lets the player be the
test; failure is deferred, not pre-verified. Nova was trying to prove 24
streams before playing.

## Invariants (post-review enforcement)
1. **Hard 6-candidate cap** (`PlayFirstConfig.MAX_CANDIDATES`) at every queue
   boundary: `seedEntries` / `seedSnapshot`, `SourceEngine.resolve` seed add,
   `EngineState.snapshot` (`maxShown = 6`), `NovaViewModel.play()`,
   `NovaPlayer.load()`, `NovaPlayer.appendSources()`, and
   `startPlayFirstBackgroundFill()` (fills only free slots).
2. **Episode reset**: `selectEpisode` calls `PlayFirstMetrics.onDetailOpen`
   (CAS timestamps + counters reset) and clears `legacyFallbackUsed`.
   `onResolveStart` never resets counters, so a metadata re-resolve keeps the
   original request total and candidate timestamp.
3. **Cancel on tap everywhere**: `NovaViewModel.play()` logs tap and cancels
   `resolveJob`/`fallbackJob` **before** the `openWebPlayerIfWeb` early return.
4. **Legacy fallback on player exhaustion**: `NovaPlayer.onQueueExhausted`
   fires once when the whole failover queue dies, invoking
   `NovaViewModel.onPlayFirstQueueExhausted` → `resolve(playFirstOverride = false)`.
   Also fires on zero candidates or 12s with nothing at all.
5. **Refill inside the lane**: health-ranked providers are attempted in bounded
   waves of 6 (up to `MAX_LANE_ATTEMPTS = 18`) until the queue reaches 6, so
   failed extractions do not silently shrink the candidate list.
6. **Actual HTTP request count**: `HttpClient` tags scraper requests and its
   OkHttp network interceptor increments `PlayFirstMetrics.addHttpRequest()`
   only while `countHttp` is on, counting retries/redirect hops and excluding
   ExoPlayer media segment traffic.
7. **Quiet boot**: plane, harvesters, AddonFinder, bundled pack/feed ingest,
   gateway metadata refresh, registry sync and automatic download resume all
   gated on boot; toggling play-first on also stops running harvesters live.

## Harness rule → code mapping
| Harness rule | Where applied |
|---|---|
| One lane only | `SourceEngine.playFirstResolve`; `NovaApplication.onCreate` |
| Top 6 by past health, concurrency 6 | `SourceEngineOrchestrator.rankSeeded` + `resolveRaw`, `Semaphore(6)` |
| No validation, no probing before play | `playFirstResolve` returns before legacy sweep; `resolveRaw` instead of `ServerPlaybackEngine.resolve`; no `StreamProbe.probeAll` |
| First plausible candidate plays; player error fails over | `NovaViewModel.resolve` → `play(0)` → `NovaPlayer` failover queue |
| Cancel resolve on play | `NovaViewModel.play()` |
| Background fill only after first frame, capped, quiet | `NovaPlayer.onRenderedFirstFrame` → `NovaPlayerHost` → `NovaViewModel.startPlayFirstBackgroundFill` (2s settle, concurrency 3, free slots only) |
| Log `open`, `candidate`, `tap`, `firstFrame`, request count | `PlayFirstMetrics` → `DiagTrace` `PLAYFIRST` + on-screen line in `DetailScreen` / `MobileDetail` |

## Fallback (old logic, untouched)
- Settings → **Play-first (fast start)** off restores the legacy full sweep.
- Explicit deep sweeps (`runTitleFinder`, `refreshNative`, `ServerDepth.DEEP`)
  always use the legacy path.

## A/B test
Full code for both flavours is in `PLAY_FIRST_FULL_CODE_BOTH_FLAVOURS.md`.
On the same title and network, record `open → candidate → tap → firstFrame`
and `requests` from the on-screen line or `DiagTrace` (`PLAYFIRST`), then
toggle play-first off and repeat. If play-first is fast and legacy is slow,
the machinery was the bug. Never reintroduce pre-play probing.
