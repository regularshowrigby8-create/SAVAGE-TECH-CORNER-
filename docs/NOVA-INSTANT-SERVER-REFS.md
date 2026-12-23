# Nova instant server refs (§52) — the full record

Windows onto the design: the user-supplied prototype
`NOVA-INSTANT-AUTHORIZED-SERVER-REFS.md` ("opening a title should show
its servers on the first frame"), tweaked to Nova's reality, compared
against existing projects, and implemented. The prototype's one caveat
— *servers that don't have this contract fail* — is a load-bearing rule
below, not a footnote.

## The contract (tweaked prototype)

Four operations, strictly separated. Only **List** is on the
first-frame path:

1. **List** — build server refs from local state only (directory,
   persisted links, saved bindings). No network, no DNS, no token
   exchange, no manifest fetch, no probing. Synchronous.
2. **Refresh** — update the directory/bindings in the background.
3. **Resolve** — exchange one listed ref for playable media. Runs at
   priority for the server the user picks; in the background only for
   a small warm-up set (top 3). One in-flight resolve per ref: a pick
   joins warm-up work instead of racing it.
4. **Probe** — rank already-resolved media for failover order. It
   never gates listing, never gates Play, and (new in §52) never hides
   a row: a probe failure is a FAILED state on the row, nothing more.

### The caveat: non-contract servers fail visibly

Every server class must honor `list(identity) → refs` and
`resolve(ref) → media | verdict`. A server that cannot:

- becomes a **FAILED/UNAVAILABLE row with a reason** (outcome name in
  diagnostics), never a silent absence and never a blocked list;
- is negative-cached briefly (sites already: miss 7 d, timeout/failed
  6 h; natives: §52 adds 10 min) so fast opens stay fast, while a
  manual sweep or a user pick always bypasses the negative cache;
- **embed-host-only registry domains have no contract at all** (§51
  `EMBED_HOST_ONLY`): they route/classify embed URLs other pages
  yield. They are never listed as servers and never counted — the
  original sin this whole line of work (§50 presence, §51 capability
  split, §52 entries) removes;
- native providers without a TMDB id on the catalogue entry are
  `NOT_ELIGIBLE` (§51): counted in diagnostics, explained on the
  Details screen, never faked with a guessed id.

### What changed vs the prototype (Nova has no backend)

| Prototype concept | Nova equivalent |
| --- | --- |
| Server directory (`GET /v1/server-directory`, versioned) | Local registry assembled from `NativeServers.ALL` + built-in/user sites + LibraryStore effective lists (§51 descriptors). No remote backend exists to refresh from; the "refresh" is the existing discovery/pool health machinery re-deriving the same lists. |
| `POST /v1/playback/resolve` → short-lived session | `ServerPlaybackEngine.resolve(entry)` (§50): MoonGetter → Nova host extractors → provider protocols → website chain, deduped in flight (§52). Sessions don't exist for scraped media; their place is taken by persisted `DirectSource`s (READY rows) with age (`createdAt` + 7 d re-verify) and failure counts (§51 `failures`/`markDirectFailed`) instead of token expiry. |
| Title availability endpoint | §51 bindings: `bound` / `page_no_media` (1 d) / `miss` (7 d) / `timeout`+`failed` (6 h) verdicts per (title, site), replayed before search; native failures get the §52 10-min negative cache. |
| `PlaybackSession.expiresAtMs` | DirectSource age + failures. (Wire-up of player-side `markDirectFailed` remains optional polish; the field, the API and the refresh logic are in.) |
| Stable ref ids `api:<provider>:<titleKey>` | `website:native:<providerId>`, `direct:<key>:<hash>`, `website:<host>:<hash>`, `webpage:<host>:<hash>`, `site:<host>`, `addon:<name>:<hash>` — all derived from the tags the engine already stamps (§50/§51), never list indices. |
| Warm-up top 3, selected-first priority | §52 warm-up lane in `SourceEngine.resolve`: plain opens resolve only the top 3 unchecked natives in the background; the other 19 stay LISTED and resolve on pick. Sweep/Title-finder checks the whole fleet. |
| Probe demotion | §52 `shownStreams`: servers → working addons → unprobed addons → probe-failed addons, same 144 cap (+2 tail). Nothing is hidden by a probe anymore; FAILED is a row state. |

## Comparison with existing projects (what was imported, what wasn't)

- **Streamflix Reborn** (upstream on git.gay; mirror
  `BLACKBOXandroid/streamflix`): the contract exists in production as
  `Provider.getServers(id, videoType): List<Video.Server>` (list rows:
  id/name/src) + `getVideo(server)` (resolve-on-pick via the extractor
  registry, cached on the row) + per-provider enable/favorites
  directory (`ProvidersViewModel`) + mirror-URL rotation
  (`ProviderPortalUrl`/`ProviderConfigUrl` + `onChangeUrl` mutex +
  cached URL). Nova §52 imports the *shape* (list-then-resolve,
  registry, directory toggles already present as plugin enable/disable
  + site/native removals + health tombstones). Its 68 site providers
  bundle catalogue+streams per site; Nova deliberately splits them
  (addon catalogue = identity only, §51) — same contract, different
  ownership. Its ~40 extractors overlap MoonGetter's 33 host modules +
  Nova's tier-1/tier-2 ladders almost entirely, so no extractor code
  was imported; the generic packed-JS extractor pattern already exists
  as `PackerUnpacker`.
- **CloudStream**: `load(id)` → `loadLinks(data, callback)` is the
  same two-stage contract; Nova's site leg is its `findSiteResult` /
  `findDirectResult` (§51) producing the media stage directly.
- **Nuvio**: `getStreams(tmdbId, type, s, e)` returning `[]` never
  throwing — Nova's §51 `PluginResult`/`PluginOutcome` (EMPTY is data,
  not an exception) is this rule; §52 surfaces it as rows.
- **CocoScrapers/ResolveURL (Kodi)**: scraper yields the embed page,
  resolver exchanges it for media — Nova's native leg exactly
  (presence entry → `ServerPlaybackEngine`).
- **AIOStreams groups**: fan-out with Dynamic early-exit — already
  §48's engine; §52's warm-up is the same idea applied to resolution
  instead of listing.

Imports into the build were therefore pattern-level, with MoonGetter
(§50) remaining the one new runtime dependency. Nothing was imported
from Streamflix code directly; its contracts were verified against the
mirror and re-expressed in Nova's types.

## Implementation map (§52)

- `finder/ServerRef.kt` — `SourceEntry` (+state/kind enums),
  `Stream.sourceKind()/sourceRefId()/toSourceEntry()`, state captions.
- `finder/SourceEngine.kt` — `SourceSnapshot.entries/revision`;
  `ServerDiagnostics` entry tallies; `seedEntries()/seedSnapshot()`
  (listed directs READY, natives LISTED, bindings LISTED — local state
  only); resolve() emits the seed before any producer; warm-up lane
  (top 3, negative-cache skip, RESOLVING marks); outcome rows via
  `EngineState.noteOutcome` (sites: NO_MATCH/EMPTY → UNAVAILABLE,
  TIMEOUT/FAILED → FAILED; natives: EMPTY → UNAVAILABLE,
  TIMEOUT/FAILED → FAILED + 10-min binding); native outcome overrides
  a LISTED row in place; `importNativeProviders(onlyProviderIds)`;
  shared `serverEngine` resolve path in `extractNativeUrl`;
  probe-demoted `shownStreams(tiered, working, probes)`.
- `player/engine/ServerPlaybackEngine.kt` — in-flight dedupe by embed
  URL (`resolve()` joins, `resolveNow()` is the old body).
- `NovaApplication.kt` — wires the one engine into both SourceEngine
  and the player host.
- `ui/screens/NovaViewModel.kt` — `openTitle` seeds the first
  `DetailState` synchronously (`engine.seedSnapshot`).
- `ui/screens/NovaDetail.kt` + `mobile/MobileDetail.kt` — sheets read
  entries: state captions on rows, an "Unavailable / failed" lane for
  outcome rows (tap = sweep), count line `X ready · Y`. "Finding
  sources" shows only when the seed is genuinely empty.
- Tests: `ServerRefTest` (kinds, stable ids, ready/pickable, captions),
  `SourceEngineTierTest` probe-demotion ordering.

## Acceptance check against the prototype's definition of done

- ✅ Title opens with server rows on the first detail frame (seeded
  synchronously in `openTitle`; engine re-emits before producers).
- ✅ No network/token/manifest/DRM/probe work gates the list.
- ✅ Rows upgrade in place (stable ref ids; revision per snapshot);
  focus stability preserved by the existing streamId generation guard.
- ✅ Play works from a LISTED native ref and resolves it at priority
  in the player (§50 path, now deduped with warm-up).
- ✅ Warm-up is top-3; full fleet check only on sweep/Title-finder.
- ✅ Probing cannot hide listed servers or addons; it only orders.
- ✅ Mobile and TV share the entry/state model; sheets differ only in
  layout.
- ⚠️ Deviation (recorded): outcome-only rows render in the sheet once
  at least one stream exists; a title with zero streams and only
  outcome rows still shows the empty state on mobile (TV shows the
  lane). Also `markDirectFailed` is implemented and stored but not
  yet called from the player — wiring it is a one-line follow-up when
  a failure callback lands in the host.

## Session lineage

§50 presence + check-on-click → §51 identity/bindings/waves/outcomes/
diagnostics → §52 instant refs (this doc). Known pending device
retests carry over: FROM zero-source behavior, wlext.is, on-device
MoonGetter runtime.
