# Nova hybrid wiring (§53) — fleet brought back, doc architecture applied

Source spec: `NOVA-HYBRID-FULL-WIRING.md` (uploaded). User direction:
bring back the old **200+ servers** (the pre-embeds fleet) and **600+
embeds/sites**, and apply the hybrid wiring architecture instead of
hardening the old wiring further.

## Fleet (verified counts in repo)

| Class | Count | Source |
|---|---|---|
| Embed hosts ("servers" in the old fleet sense) | **266** `ServerEntry` | `finder/website/ServerRegistry.kt` |
| Built-in searchable sites | **678** sites (679 https lines) | `finder/website/BuiltInWebsites.kt` |
| Native `tmdbId`-addressed providers | **22** | `finder/website/NativeServers.kt` |

## What the hybrid doc assumed vs Nova's reality

The doc's catalogue is a **data catalogue**: JSON documents served by
multiple catalogue servers, fetched with ETag revalidation, merged
into canonical titles with sources/subtitles embedded per item. Nova's
fleet is **scrape-based**: no server hands Nova a JSON catalogue, no
endpoint answers `If-None-Match`, and a "server" is reached by
building a search query or an embed-page URL and extracting.

Applied literally, the doc's networking layer (CatalogueSyncEngine
HTTP fetch, WorkManager periodic sync) has nothing to talk to. What
transfers — and what §53 implements — is the doc's **merge and
lifecycle semantics**, which are exactly the weaknesses diagnosed in
§51/§52:

1. **Versioned directory with publish-from-cache.** `ServerDirectory`
   (`finder/ServerDirectory.kt`) unifies all three fleet classes into
   one persisted snapshot: `version`, `generatedAtEpochMs`, entries
   with stable ids (`native:…`, `site:…`, `embed:…`), enabled flags,
   priorities (user site 100 > native 75 > built-in 50), capabilities
   (§51 vocabulary), expiry. `LibraryStore` publishes the persisted
   copy instantly at startup and regenerates+merges behind the first
   frame whenever the fleet mutates (`syncWebsites`, persist funnels,
   init). Merge follows the doc's delta rules: tombstoned ids
   (`deletedItemIds` ← removed/dead sets) are deleted, incoming wins,
   expired entries drop, version advances only when content changed.
2. **Canonical-first dedupe, fuzzy second.** `mergeIdentityAware`
   gains the doc's fuzzy pass: normalized titles (diacritics/articles/
   punctuation stripped) compared with Jaro-Winkler ≥ 0.94 inside
   year|type|first-letter buckets (≤400 rows), skipped whenever both
   rows carry TMDB/IMDB ids — different ids are different works.
3. **Subtitle ranking.** `rankSubtitles` (doc SubtitleEngine.rank):
   preferred language (en/eng, prefix-tolerant) → format score
   (ASS/SSA > VTT > SRT > TTML). Nova's `SubtitleRef` has no
   forced/SDH flags, so those keys are skipped, not faked.
4. **Preload lanes.** On title open (`NovaViewModel.openTitle`):
   subtitles load in the background and are cached per title
   (`preloadedSubtitles`, consumed by `play()` — which previously
   re-fetched), and poster/backdrop warm through Coil. Nothing blocks
   Play; failures are silent by design.
5. **Embed hosts are visible again.** §§51–52 deliberately kept
   `EMBED_HOST_ONLY` rows out of search counts (correct), but the
   shipped sheets lost the embed section entirely — `state.embedServers`
   existed with no UI. §53 restores an **"Embed servers"** section in
   both TV and mobile Sources sheets (266 hosts, show-all pager,
   remove = stop routing that host to its extractor), with copy that
   keeps the category honest: extractors, not title sources.
   Diagnostics now carry `directory=<natives>/<sites>/<embeds>`.

## Deliberately NOT ported (would need a real catalogue backend)

- `CatalogueSyncEngine` HTTP sync + `WorkManager` worker: nothing
  serves Nova a JSON title catalogue; the directory above is
  generated from the fleet instead. If a remote directory endpoint
  ever exists, `ServerDirectoryBuilder.merge` already accepts an
  external snapshot + tombstones.
- Dual player engines (Media3Engine + LibVLC `VlcEngine` fallback,
  `PlayerController` failover ladder): Nova already has one engine
  with a hard-failure failover policy (`SourceFailoverPolicy`), and
  the standing rule **no automatic source change on stall** conflicts
  with engine-fallback-on-stall. LibVLC is also a new native dep
  (not in `libs.versions.toml` today). Revisit only with a device
  corpus of Media3-unplayable containers.
- `SimpleCache` manifest/range preload: Nova's playback goes through
  extracted direct URLs behind the existing player; warming via
  CacheWriter needs the dual-engine player first. Subtitle+artwork
  preload (above) is the part that works with today's player.
- kotlinx-serialization / Jaro-Winkler deps: not needed — the
  directory reuses the app's existing serializer patterns and
  Jaro-Winkler is ~50 lines of pure Kotlin (unit-tested).

## Acceptance

- Device check: Sources → Embed servers lists ~266 hosts; removing
  one persists across relaunch and stops routing failures for it.
- Diagnostics line shows `directory=22/678/266`-ish counts (minus
  removed/dead).
- Searching a title still merges near-duplicate catalogue rows from
  different addons into one.
- Open a title, press Play quickly: subtitles from the preload cache
  (no second fetch), artwork already warm.
