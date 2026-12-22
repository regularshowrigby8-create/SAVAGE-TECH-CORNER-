# Nova APK + Server-Adding — today's focus

> Scope set 2026-12-22: **server adding only, not the add-on aspect.**
> Add-on manifest adding (`CatalogRepository.add()`, the "Add addon" sheets,
> `StremioFinder`) is parked today except where it touches the shared pool.

## 1. Latest Nova branches (remote, newest first)

| Branch | HEAD | Date | Head commit |
|---|---|---|---|
| `arena/nova-servers-20261125` | `94a3bcb` | 2026-11-25 | `nova(finder): two-nature, precision-governed server discovery` |
| `nova-fix` | `a1c5e3d` | 2026-11-24 | harvester `MAX_SHELL_RENDERS` |
| `arena/nova-savage-changes` | `241b7d9` | 2026-11-23 | pool coverage tests |
| `arena/nova-finder` | `47f5d6c` | 2026-11-23 | shared delay formatter fix |
| `nova-tv-v2` | `f9cebcc` | 2026-11-21 | records CI run + APK digests for `c7c8042` |
| `arena/nova-final-debug` | `3347198` | 2026-11-20 | `fix(sources): make the website adder work, and add an addon adder` |
| `arena/nova-mobile-downloads` | `d322cc2` | 2026-11-20 | CI build diagnostics |

`main` (`bdf87d1`, 2026-10-13) has no `nova-tv/` source tree at all — the Nova
app only exists on the branches above.

## 2. The APKs (found, extracted, verified)

Extracted onto this branch from `origin/arena/nova-servers-20261125` (blob
extraction only — this session stays on its own branch):

| APK | Path here | Size | SHA-256 (verified `sha256sum -c` ✅) |
|---|---|---|---|
| Mobile | `artifacts/nova-mobile/nova-mobile-release.apk` | 8,885,347 B | `49fb94385a12ddacc0a679825dbcfcad3095eda05cf992140983ecb8536d7eaa` |
| TV | `artifacts/nova-tv/nova-tv-release.apk` | 8,557,684 B | `e5241b87b4d4e2651de2851b156d570efc81a41c3397da780f4efbd4be599694` |

⚠️ **The committed APK is stale.** The mobile/TV blobs
(`71bce8a…` / `271db2a…`) are byte-identical on *every* recent Nova branch —
they were built at `c7c8042` (per `f9cebcc` docs). They do **not** contain:

- `94a3bcb` — the new `finder/servers/` discovery package (servers branch HEAD)
- `3347198` — the website-adder fix (final-debug branch)

So the APK above is good for sideload-testing the `c7c8042` build only.
Anything we change today needs a rebuild before it can be tested on-device.

## 3. Server adding = three separate mechanisms

```
① Manual website adder        user types a site ──► SavedWebsite ──► WebsiteFinder.findStreams()
② 3000-slot ServerPool fill   directories/GitHub ──► ServerHarvester ──► ServerPool ──► SourceEngine
③ New servers/ discovery      listicles/Reddit/GitHub ──► Admission ──► Verifier(SITE) ──► Pool
                              (94a3bcb, SITE nature only today; ADDON nature parked, code unwired)
```

### ① Manual "Add website" (the viewer-facing server adder)

- UI: TV `NovaSources.kt` → `AddWebsiteSheet` (D-pad sheet, `saveWebsite`);
  Mobile `MobileSources.kt` → `OutlinedTextField` dialog. Both call
  `NovaViewModel.saveWebsite()`.
- Flow: `WebsiteFinder.profile(url)` fetches the typed address, extracts
  search templates (`WebsiteRules.searchTemplatesFromHtml`, falling back to
  `commonSearchTemplates`), derives the display name → `SavedWebsite`
  persisted via `LibraryStore.addWebsite()`. At playback,
  `SourceEngine` runs `websites.findStreams(site, query)` per title and the
  resolver follows page → ≤2 player frames → direct `.m3u8/.mp4/.mpd`.
- ⚠️ **Branch gap:** the fix in `3347198` (browser headers, try typed/root/
  http, *save-with-fallback-templates even if the first GET fails*, focus
  retry on TV) is on `arena/nova-final-debug`, `nova-finder` and
  `nova-savage-changes` — **not** on `arena/nova-servers-20261125`. On the
  servers branch the adder still fails hard on Cloudflare/redirect/slow sites.

### ② Automatic pool fill — `ServerPool` (3,000 slots) + `ServerHarvester`

- `finder/pool/ServerPool.kt` — `CAPACITY = 3000`, `PER_HOST = 4`,
  `RETIRE_AFTER_MISSES = 2`. Entries keyed by scheme-less host+path
  (`key()` strips `manifest.json`). `add()` merges discoveries (never twice,
  never retired ones); `scramble()` retires 2-miss/0-hit servers, keeps proven
  ones, shuffles fresh untried ones in, pushes history (max 3) for `revert()`.
  Only `hits > 0` entries are shown as "working servers".
- `finder/pool/ServerHarvester.kt` — feeds the pool one slice ("round") per
  call via a persisted `cursor`: stremio-addons.net (8 pages, manifests
  inline), Stremio official collection + Cinemeta community/official
  catalogues, GitHub repo search (`topic:stremio-addon`, `stremio addon`;
  description/homepage/README manifest links, 45 s budget).
- `finder/SourceEngine.kt` — `syncPoolFill(kinds)` keeps filling from whichever
  finders are switched **on** until 3,000 or 4 empty rounds; `fillPool()` =
  harvest + `pool.add(found + cachedCandidates)`; `scramblePool()` = harvest +
  `pool.scramble(...)` (also auto-fired when a title finds nothing).
- Wiring: `NovaApplication.serverPool` → `filesDir/server_pool.json`
  (tmp-write + rename), injected as `SourceEngine(pool, harvester)`.
- UI (both apps, Sources screen): **Servers** section — working count,
  `Fill` / `Scramble servers` / `Revert` buttons (`fillServers`,
  `scrambleServers`, `revertServers` in the ViewModel).
  Note: the pool's candidates are historically addon-manifest-shaped
  (`FinderCandidate.manifestUrl`); the *pool mechanics* are server-adding,
  the manifest payloads belong to the parked add-on aspect.

### ③ New discovery package — `finder/servers/` (`94a3bcb`, servers branch only)

10 files, 976 insertions, **not wired into the app yet** (zero references from
`NovaApplication` / `SourceEngine` / ViewModel — it is library code awaiting
integration). Pipeline:

| File | Role |
|---|---|
| `Admission.kt` | Gate 0, offline: kills static assets, bad paths, >4-dot hosts; caps 3 per registrable-domain key (platform-aware). |
| `Discovery.kt` | Priority frontier (`priority = source.base × (1 + agreement×0.5)`) + per-source precision ledger — parks a source under 5% after 40 tries, reopens at 25%. |
| `Verifier.kt` | Judges the two natures separately. **SITE:** embed/catalogue/search-form evidence, parked-domain + reseller rejection → `ACCEPT_SITE`. **ADDON:** manifest + live catalogue/stream endpoints → `ACCEPT_ADDON` *(parked today)*. |
| `ServerFinder.kt` | `bootstrap()` with **no seed list** — listicles, subreddits, GitHub awesome-lists (`FreshSearch`); `runRound(budgetMs=240s, cap=10_000)` with expansion/fresh semaphores, `RoundLog` audit; `expandSite()` feeds accepted sites' outlinks + similar-domain votes back as `SITELINKS`/`SIMILAR`. |
| `Pool.kt` | Score-ordered pool, evicts lowest on insert when full, `recheck()` two-strike eviction, persisted `pool.json`. |
| `Types.kt` | `Outcome` (incl. `STATIC_ASSET`, `DEAD_DNS/TCP/HTTP`, `PARKED`, `RESELLER`, `NO_EMBEDS`…), `Nature { SITE, ADDON }`, `Source` priors (SITELINKS 0.55 → LISTICLE 0.05). |

## 4. Deliberately out of scope today (add-on aspect)

- "Add addon" sheets + `CatalogRepository.add()` retry/scheme logic (`3347198`)
- `StremioFinder`, `SourceFinder.candidateFor` manifest parsing as an end in itself
- `Verifier`'s `PassAddon` branch and `ADDON_GRAPH` expansion (keep the code,
  don't build on it today)

## 5. Today's decision points

1. **Wire `ServerFinder` SITE path in?** Hook `runRound()` into
   `NovaApplication`/`SourceEngine.syncPoolFill` so accepted `SiteRecord`s
   become `SavedWebsite`s (or pool entries) — currently dead code.
2. **Port the website-adder fix** (`3347198` website half only, not the addon
   half) onto `arena/nova-servers-20261125`, since that branch lacks it.
3. **Rebuild the APK** after 1–2 — the committed APK predates both changes
   and cannot validate any of today's server work on-device.
