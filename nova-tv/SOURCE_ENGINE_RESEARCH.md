# Source-engine research — what on GitHub / git.gay would move our output most

Researched 2027-01-02. Ranked by **expected effect on our own failure modes**, not by
popularity. Every claim below was read from the repository tree/API on that date.

## The blocker first: git.gay

StreamFlix Reborn moved to **`https://git.gay/streamflix-reborn2/streamflix`** (v1.7.264)
after DMCA takedowns of both GitHub accounts; `github.com/streamflix-reborn2/streamflix-reborn`
now only holds a redirect README. git.gay is **not reachable from this build sandbox**
(only github / codeload / api.github.com / npm / PyPI egress), so its source cannot be
read here and no code from it can be vendored from this environment. What *is* readable
and covers the same ground is `streamflix-one/providers` (see #7).

Practical route: someone with network access clones git.gay/streamflix-reborn2/streamflix
into this repo as a **subtree** (`third_party/streamflix/`, GPL — pattern + attribution
only, never merged into our Apache-2.0 sources), and the extractor contract in
`finder/streamflix/extractors/` grows against it. Until then the FMHY catalogue
(322 hosts, already bundled) is our widest readable source of families.

---

## 1. `NivinCNC/CNCVerse-Bridge` — the Cloudflare tunnel, Kotlin
354★ · Kotlin Multiplatform · **NOASSERTION (read before using)** · pushed 2026-12-08

This is the origin of `addon:cncverse-http`, the **only source that reached a frame in the
14:41 trace** (workers.dev, 1.6 GB range, DIRECT, 6.98 s). Its distinctive mechanic is not
the streams — it is `shared/src/androidMain/.../tunnel/CloudflaredPlatform.android.kt` plus
`jniLibs/arm64-v8a/libcloudflared.so`: an in-process **cloudflared tunnel** with a
`CloudflareSolverState`, i.e. a way to reach hosts behind a Cloudflare challenge (Videasy
523, PrimeSrc 403, Hexa challenge — all providers we pruned as "unfixable" in the roster
comment). Also carries `FastExtractorMatch`, `ResponseCache`, `StreamCacheManager`,
`SubtitleLangs` and an OTA/repo-pinning model.

**Where it plugs in:** a new fountain spout (`TunnelFountainSpout`) that only handles hosts
currently classified `CF_BLOCKED`, and a `SourceDelivery.TUNNELED` variant. It does not
touch the anchor fleet — those hosts are exactly the ones the fleet skips.
**Effect:** recovers a category of provider we currently cannot use at all. Highest ceiling
of anything on this list, and the most work (native lib, licence review).

## 2. `cool-dev-guy/vidsrc-api` — the vidsrc family, decoded
105★ · Python · GPL-3.0 · 2024-09-16 · 18 files

`vidsrc` is anchor family **#5** and the largest family in the FMHY catalogue (18 mirrors).
This repo is a compact, complete decoder set for exactly that family:
`models/vidsrcme.py`, `vidsrcpro.py`, `vidsrcto.py`, `vidplay.py`, `filemoon.py`,
`superembed.py` + `decoders/packed.py` and `decoders/hunter.py`.

**Where it plugs in:** `finder/streamflix/extractors/` — the packed-JS decoder and the
vidsrc endpoint forms. Our VidRock/Vidzee paths already do AES-GCM and packed-JS decoding,
so `hunter.py` is the missing counterpart for the net/sh/to mirrors.
**Effect:** the widest family in our fleet starts returning streams instead of
`PARSING_CONTAINER_MALFORMED`/`probe-dead`. GPL — port the *algorithm*, write the Kotlin.

## 3. `Viren070/AIOStreams` — the ranking/filter pipeline
3 627★ · TypeScript · AGPL-3.0 · pushed today

The reference implementation of everything we hand-rolled in the last two batches: a
filter → dedupe → sort pipeline over addon results with *named* sort criteria (quality,
resolution, cached, language, size, release group, seeders) and **per-addon budget +
result caching**. Our `LanguageFilter`, family dedupe and `RankedStream` scoring are
poorer versions of specific pieces of it.

**Where it plugs in:** `StreamDedupeRankEngine` + `LanguageFilter` + the detail sheet's
sort. Adopt the criteria naming so our traces read like theirs, and copy the "preset"
idea (a filter bundle the viewer picks) for the English filter instead of one boolean.
AGPL — patterns only, no code.

## 4. `hexated/cloudstream-extensions-hexated` + `phisher98/cloudstream-extensions-phisher`
397★ / 595★ · Kotlin · GPL-3.0 · hexated stale (2024-08), phisher active

Kotlin extractors for hosts our generic `GenericPackedSourceExtractor` gives up on
(dood/streamwish/filemoon family, plus the newer embed shells). Because both are Kotlin,
the *shape* of their extractor API maps onto ours almost one-to-one: `load()`, `loadLinks()`,
regex suites, and a `mainPage`/`search` split we can ignore.

**Where it plugs in:** `finder/streamflix/extractors/` behind the anchor families
(`vidcore`, `flixer`, `rivestream` mirrors all land on one of these hosts).
**Effect:** turns "extractor missing → row that plays nothing" into a row that plays.

## 5. `stremio-community/stremio-addons-list` — addon discovery as data
1 158★ · MIT · JavaScript · 2025-11-06

A machine-readable catalogue of community addons. Our `AddonFinder` currently *harvests*
and guesses score from a manifest; this is the curated list, MIT, so it can be a first-class
input.

**Where it plugs in:** `AddonFinder` seed set + `MeshRegistry` S47/S48. It also directly
addresses "most stored sources are never installed": the list is what tells us an addon is
worth keeping when its manifest is slow.

## 6. `flixclusiveorg/flx-providers` — provider contract, and what *not* to copy
6★ · Kotlin · no licence file · 331 files · pushed today

Modern Kotlin provider plugin framework. The provider set is thin (`providers/`: Discord,
Dummy, Letterboxd, Nightjar, SkipIt, Stremio, TMDB, Trakt) — mostly **metadata**, not
streams — so the value is the *contract*: `FastExtractorMatch`, `CacheInterceptors`, a
plugin-per-provider loader. Worth reading for the cache-interceptor idea; not worth
porting wholesale, and with no licence file, don't vendor it.

## 7. `streamflix-one/providers` — the readable StreamFlix provider set
53★ · Python · no licence file · 2024-04-21

`scrapers/` + `scrapers/embeds/` is the closest readable analogue of the git.gay project:
vixcloud, vidsrcme, vidsrcto, twoembed, frembed, filecdn, streamwish, dood, dreamfilm,
showflix, meinecloud, streamium. Old, but it enumerates **which families exist** and which
extractor each needs — useful as a checklist against our roster and against
`streamflix/extractors/`.

## 8. `fmhy/edit` — the catalogue we already ship
The bundled `assets/fmhy_server_catalog.json` (322 servers, families counted) is generated
from this repo's `docs/video.md`. Worth an automated re-generation check: our copy can drift
from upstream without anyone noticing.

## 9. `yt-dlp/yt-dlp` — extractor patterns for free
220 362★ · **Unlicense** · Python

Unlicense means code may be ported freely, and its extractor set covers most of the hosts
our engine meets behind embeds. Not an engine for title→source discovery; it is the best
available library of *host* knowledge, and it is the only entry here whose licence puts no
constraint on a Kotlin port.

## 10. `tapframe/NuvioStreamsAddon` — scoring for an aggregator addon
354★ · MIT · JavaScript · 2026-02-07

Small, MIT, and its scoring/filtering choices are a sanity check for ours (it is the same
"many addons, dedupe, sort, cap" problem at addon scale).

---

## What I would do, in order

| Order | Item | Effort | Why first |
|---|---|---|---|
| 1 | **vidsrc decoders (#2)** | small | The widest family in our fleet; algorithmic port, no native code, immediately visible in the sheet |
| 2 | **stremio-addons-list (#5)** | small | MIT data, fixes addon discovery *and* the "installed but never queried" class |
| 3 | **Cloudstream extractors (#4)** | medium | Fills the specific hosts our generic extractor fails on, Kotlin-to-Kotlin |
| 4 | **AIOStreams criteria (#3)** | medium | Makes the English filter and ranking a real preset system instead of a boolean |
| 5 | **CNCVerse tunnel (#1)** | large | Only route to Cloudflare-walled hosts; needs a native lib + licence review |
| — | **git.gay StreamFlix Reborn** | blocked here | Needs a human with network access to vendor it; the rest of this list is the bridge until then |

### Status — 2027-01-02

All five are now **switches** (`tv/finder/ResearchOptions.kt`, Settings → Source
engines), not a single integration path. Item 1–2 ship on, 3–5 ship off:

| # | Option id | State |
|---|---|---|
| 1 | `vidsrc_decoders` | wired: orchestrator skips the family when off |
| 2 | `addon_list_seed` | wired: curated live manifests installed post-first-frame |
| 3 | `cloudstream_extractors` | wired: dood/streamwish/filecdn family gated |
| 4 | `rank_presets` | wired: proven families join the tier-1 lane |
| 5 | `tunnel_spout` | wired: obfuscated/CF containers attempted only when on |

The two sources the trace actually played now lead everything, hardcoded in
`addon/PrimaryAddons.kt`: **Eclipsia** as a Nuvio plugin repository
(`plugin.eclipsia.dpdns.org`, 52 providers) and the **auto-scraper**
(`nuvio-stremio-addon-nine.vercel.app`, Eclipsia's bundle run server-side in
addon shape). The anchor fleet order in §11/§12 of `PLAYFIRST_LANE_SEAMS.md` was
rewritten from the playback trace that refuted the mirror-count hypothesis.

Deliberately not recommended: `flixclusiveorg/flx-providers` (metadata-only, no licence),
`streamflix-one/providers` as *code* (unlicensed, stale — checklist only), any repo whose
mechanic duplicates a producer we already have (more races over the same six families is
what the last two batches removed).
