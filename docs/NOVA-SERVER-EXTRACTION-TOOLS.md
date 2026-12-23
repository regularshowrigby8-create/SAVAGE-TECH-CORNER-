# Server extraction tools on GitHub vs Nova + BingeBox24 live test

> Date: 2026-12-22 · Scope: **server adding / m3u8 extraction only** (add-ons parked).
> Test harness: `tools/server-extraction-test/nova_pipeline_sim.py` ·
> Fixtures: `tools/server-extraction-test/fixtures/` · Raw results: `results.txt`, `results.json`

## Verdict up front

- **Nova extracts m3u8s only when they sit in plain sight in static HTML.** Its resolver
  (`WebsiteFinder.resolveDirect`, branch `arena/nova-servers-20261125`) fetches raw HTML with
  OkHttp, regex-harvests `.m3u8/.mp4/.mpd` URLs and iframe embeds, follows the *first* embed,
  max 2 frames deep. No JS execution, no `p.a.c.k.e.r` unpacking, no per-host logic,
  no token/crypto flows, no network sniffing.
- **Every serious GitHub tool does at least one of those four things Nova doesn't.**
  The two Kotlin/Android ones (MoonGetter, OpenStream) are directly portable — both MIT.
- **BingeBox24 as-is: Nova gets 0 servers.** The site is alive and its catalogue/episode
  structure is crawlable, but the player + server picker (~29 servers/title, not ~20) are
  JS-loaded — absent from server-rendered HTML. Static pipeline finds nothing to extract.
  BingeBox needs a WebView-sniff fallback or direct calls to its player API (see §4).

---

## 1. What Nova has today (from source)

`nova-tv/.../finder/website/WebsiteFinder.kt` + `WebsiteRules.kt`:

| Stage | Behavior |
|---|---|
| `profile()` | Fetch typed URL, extract search templates (fallback: common templates), save `SavedWebsite` |
| `findOnSite()` | Fetch home + up to 8 search URLs, score result links (`titleScore ≥ 80` to accept), pick episode page |
| `resolveEpisode()` | Adjust episode in URL (`/(ep\|episode)-N`, `?ep=`, `?episode=`…), else guess candidate URLs |
| `resolveDirect()` | Page → `parseWatch` → follow `embeds[0]` → repeat, depth ≤ 2, stop at first direct media, max 6 |
| `parseWatch()` | Embeds from `<iframe src>`, `data-src/url/embed/video/link/player`, and raw URLs matching `/(embed\|player)/…` or `?embed/player/video=`; direct from `<video>/<source>` + `https?://…\.(m3u8\|mp4\|mpd)` regex (max 5); subtitle `.vtt/.srt/.ass` regex; server *names* via text heuristic |
| Guards | `guardUrl` public-https only; 1.5 MB body cap; 8 s/doc, 25 s/site budget; `FinderRules` size/probe gate on streams; Referer passed via `ProxyHeaders` |

Discovery-side (`finder/servers/Verifier.kt`, SITE nature): presence heuristics only —
known embed-host substrings (~35 names: vidstream, filemoon, streamwish, voe, …),
`<iframe|<video|.m3u8|data-embed|player-class` marks, catalogue slug links, search form.

**Missing entirely:** JS execution · p.a.c.k.e.r unpacking · per-host player-config parsing ·
encrypted/API payloads (Byse AES-GCM + proof-of-work, VidSrc RC4) · request sniffing ·
obfuscation decoders (rot13/base64/reverse).

## 2. GitHub tools surveyed

| Tool | Stack | What it does that Nova doesn't |
|---|---|---|
| **[darkryh/MoonGetter](https://github.com/darkryh/MoonGetter)** (MIT, Kotlin Multiplatform, Maven Central) | Kotlin/KMP + OkHttp adapter | **33 server modules** (29 ✅ supported: FileMoon/Byse, StreamWish, VOE, Mp4Upload, Mixdrop, Streamtape, Abyss, Doodstream, Fireload, Hexload, Lulustream, RPMStream, Uqload, Vihide, OK.ru, VK, + file-hosts). `JsUnpacker` for p.a.c.k.e.r; FileMoon = Byse API (`/api/videos/{code}/embed`) → **proof-of-work challenge** → **AES-GCM playback decrypt** (`BysePlayback.kt`), packed-script fallback (`unpackAndCombine`). Ships HTML *fixtures* incl. parked-domain cases. Closest possible fit: same language, Android target, dependency-ready. |
| **[Ivorisnoob/OpenStream](https://github.com/Ivorisnoob/OpenStream)** (MIT, native Android/Kotlin) | Kotlin + OkHttp, hidden WebView fallback | `HosterExtractors.kt` written from scratch: **Filemoon** inner-iframe → packed `file:"…"`; **StreamWish/VidHide** packed jwplayer `links.hls4/hls2/hls3` (+`/f/`→`/e/` rewrite); **Voe** mirror redirect + `'hls'` base64/URL or rot13+junk+base64+shift+reverse JSON config; **Mp4Upload** `player.src`; **Vidmoly** inline jwplayer; **ok.ru** `data-options`. `PackerUnpacker.kt`. Unknown hosts → `WebEmbedResolver` **hidden WebView network sniffing** (6 s native pass first). Streams carry hoster Referer/Origin headers. |
| **[IamJony/streamvid](https://github.com/IamJony/streamvid)** (MIT, Python lib + CLI) | Python | Per-host extractors (FileMoon, StreamWish, Voe, Mp4Upload, Streamtape, Mixdrop, OK.ru, Universal). FileMoon dual-path: modern **Byse API + AES-256-GCM** (reimplements JS `Qa()`/`Ea()` key-part reordering) → legacy **eval-unpacker** fallback. Uniform contract `soporta()/extraer()/obtener_headers()` — returns the headers the CDN demands. Daily smoke tests against live embeds. |
| **[Skyluker4/m3u8-extractor](https://pypi.org/project/m3u8-extractor/)** (PyPI) | Selenium + headless Chrome | Renders JS-heavy pages, sniffs network for `.m3u8`, yt-dlp-first routing, batch/watch modes. The "just render it" approach. |
| **[yeflixlite/GDYeflix](https://github.com/yeflixlite/GDYeflix)** | Node/Express + Puppeteer | Per-host services (filemoon, streamwish, vidhide, voe, goodstream, nupload…) **plus** `puppeteerExtractor.js`: real headless Chrome, stealth plugin, intercepts requests/responses, `master.m3u8` fast-path, auto-clicker for Cloudflare interstitials. Also rewrites/proxies m3u8. |
| **[pratikkarbhal/m3u8_StreamSniper](https://github.com/pratikkarbhal/m3u8_StreamSniper)** | Selenium + GitHub Actions | Headless capture of `.m3u8` from live-streaming sites, scheduled runs. |
| **[sussy-code/providers](https://deepwiki.com/sussy-code/providers/3.1-vidsrc.to-provider)** (movie-web, TS) | TypeScript | VidSrc.to: base64 + **RC4 decrypt** (`WXrUARXb1aDLaZjI`) of source URLs; VidPlay `fuToken`→mediainfo→HLS; FileMoon packed-JS unpack (+ subtitles cribbed from VidPlay, `/hls2/`→`/download/` mp4 transform). |
| **yt-dlp** | Python framework | The reference extractor framework (generic + site extractors). Not bundleable into Nova directly; its *patterns* are the catalog the Kotlin tools port from. |

## 3. Capability comparison

| Extraction situation | Nova today | GitHub tools |
|---|---|---|
| `.m3u8` in plain static HTML / `<video>` | ✅ | ✅ |
| Embed iframe → page with plain `.m3u8` (depth ≤ 2, first embed only) | ✅ | ✅ (often *all* embeds, not just first) |
| **p.a.c.k.e.r packed** player script (FileMoon/StreamWish/VidHide) | ❌ (URL is dictionary-fragmented; regex sees tokens) | ✅ unpack then parse config |
| JWPlayer `links: {hls2: …}` / `player.src` / inline config | ❌ (unless literal `.m3u8` survives) | ✅ per-host regexes |
| Obfuscated config (Voe: base64 / rot13+junk+reverse JSON) | ❌ | ✅ decoders |
| Encrypted API payloads (Byse AES-GCM + PoW; VidSrc RC4) | ❌ | ✅ protocol reimplementations |
| **JS-rendered player / server picker** (BingeBox-class) | ❌ (no JS engine) | ✅ headless Chrome / WebView sniffing |
| CDN wants Referer/Origin | ✅ (`ProxyHeaders`) | ✅ (`obtener_headers`, `HosterStream.headers`) |
| Unknown-host fallback | ⚠️ regex only | ✅ Universal extractor / WebView sniff |

## 4. BingeBox24 live test (2026-12-22)

Tested: `https://bingebox24.org`, `/watch/movie-dune-part-three-2ysl99rc`,
`/watch/tv-breaking-bad-3gpmifjb` (via page fetch; sandbox bash egress to the site and to
embed hosts is blocked by allowlist — TLS connection closed — so live m3u8 capture could not
run from here; see caveat below).

| Check | Result |
|---|---|
| Site reachable, catalogue renders | ✅ 118k+ titles claimed; home + watch pages serve metadata, posters, episode lists |
| Title URL scheme | `/watch/movie-<slug>-<id>`, `/watch/tv-<slug>-<id>` — Nova's `parseResultLinks`/`titleScore` would match these |
| Episode addressing | `?s=1&e=2` — ⚠️ **Nova's `EP_IN_URL` doesn't cover `s`/`e` params** (only `ep`/`episode`), so `resolveEpisode` would likely land on E1 or guess wrong |
| Server count | **29 servers/title** ("Show all 29 servers", "Best servers", "More servers", "Other languages" — per search-index copy of watch pages; e.g. a report dialog names "KeepFast (NO ADS)"). User's "~20" is close; sampled titles show 29. |
| Servers in static HTML | ❌ **None.** Both fetched watch pages contain zero server buttons, iframes, embed URLs or media URLs — the picker/player mount client-side (ad-blocker wall + "press play" flow confirm a JS player). |
| Nova pipeline outcome | **0 / 29 servers extracted.** `profile()` would likely save the site (200 + search fallback), `findOnSite` can match the title page, then `resolveDirect` → `parseWatch` finds no embeds/direct media → returns `[]`. Reproduced offline in fixture 05 (§5). |
| Hoster-aware static tools outcome | Also 0 — unpacking doesn't help when there's no player markup at all. |
| What *would* work | (a) Hidden-WebView sniffing (OpenStream pattern): load watch page, tap server/play, capture `.m3u8` requests — generic, slow, ad-ridden. (b) Reverse BingeBox's own player API: its JS must fetch a server list from some endpoint; calling that JSON directly is fast and static-friendly. |

⚠️ **Caveat:** the fetch used here returns rendered text (scripts/iframes stripped), and direct
raw-HTML download is egress-blocked in this sandbox. If BingeBox server-renders a JSON blob
(e.g. `__NEXT_DATA__`/RSC payload) containing `/embed/…` URLs, Nova's raw-URL scan in
`parseWatch` *could* catch the first embed. Verify in one minute on an open network:

```bash
curl -A "Mozilla/5.0" https://bingebox24.org/watch/movie-dune-part-three-2ysl99rc -o page.html
python3 tools/server-extraction-test/nova_pipeline_sim.py --html page.html
# embeds>0 + a stream printed  => Nova's static path already works on raw HTML
# embeds=0                      => JS-API/WebView route required (expected)
```

## 5. Offline functional test (pipeline sim)

Faithful Python port of Nova's `parseWatch`+`resolveDirect` vs a hoster-aware comparator
(p.a.c.k.e.r unpack + OpenStream/streamvid-style config regexes), run on synthetic fixtures
modeled on the documented page structures (`example-*.test` hosts; full output in `results.txt`):

| Fixture | Nova | Hoster-aware |
|---|---|---|
| 01 static inline `.m3u8` | ✅ 2 streams | ✅ 1 |
| 02 FileMoon packed (iframe → packed `file:`) | ❌ 0 (finds iframe, dead-ends) | ✅ 1 |
| 03 StreamWish packed jwplayer `links.hls2` | ❌ 0 | ✅ 3 |
| 04 Voe base64 `'hls'` | ❌ 0 | ✅ 1 |
| 05 BingeBox-style JS-player page | ❌ 0 (embeds=0, direct=0) | ❌ 0 (needs JS/API) |

**Score: Nova 1/5 patterns · hoster-aware static 4/5 · remaining pattern (JS pages) needs rendering.**

## 6. Recommended adoption path for Nova (server-adding only)

1. **Port a `PackerUnpacker`** (Dean Edwards p.a.c.k.e.r; ~100 lines Kotlin — algorithm is
   public-domain folklore, cf. OpenStream `PackerUnpacker.kt`, MoonGetter `JsUnpacker.kt`).
   In `resolveDirect`, if a page contains `eval(function(p,a,c,k,e,d)`, unpack and re-run
   `parseWatch` on the unpacked text. This alone unlocks the FileMoon/StreamWish/VidHide
   embed class that most static sites iframe.
2. **Add a per-host extractor layer** behind `supports(url)/extract(url, referer) -> streams+headers`
   (streamvid's contract), starting Filemoon / StreamWish+VidHide / Voe / Mp4Upload / Vidmoly / ok.ru.
   Evaluate **MoonGetter as a dependency** before hand-writing: Kotlin/KMP, OkHttp adapter,
   Maven Central, MIT, fixture-tested — but its FileMoon module now speaks the Byse
   PoW+AES-GCM protocol, so pinning/importing beats re-deriving. (Also audit its transitive deps.)
3. **Teach the SITE verifier about packed pages**: today a packed-only embed scores
   `NO_EMBEDS`-adjacent evidence; unpacked-config hits (known host + `hls2`/`file:` keys)
   should count as embed evidence so discovery stops parking good sites.
4. **BingeBox-class JS sites:** try the player-API route first (one `player.js` read will show
   the endpoint shape); keep a hidden-WebView sniff as the generic fallback (OpenStream's
   `WebEmbedResolver` is the reference pattern — native pass capped ~6 s, WebView only if needed).
5. **Small fix regardless:** add `[?&]s=\d+&e=\d+` (and `season`/`episode` params) to
   `EP_IN_URL`/`adjustEpisodeInUrl` — BingeBox-style episode URLs currently resolve to the
   season's first episode or a guessed URL.

---

## 7. Wired in + re-test (2026-12-22, same day)

All of the above is now implemented in Nova as one failsafe chain in
`WebsiteFinder.resolveMedia()` (`nova-tv/.../finder/website/`):

| Stage | Implementation | Fires when |
|---|---|---|
| 1 static | existing `parseWatch` direct regexes | plain `.m3u8` in HTML (unchanged behavior) |
| 2 unpacked | **new `PackerUnpacker.kt`** (p.a.c.k.e.r) + `HosterExtractors.extractFromHtml` (`links.hls*`, `file:`, `player.src`, Voe `'hls'`, ok.ru `data-options`) | packed/obfuscated player configs |
| 3 hoster | **new `HosterExtractors.kt`**: FileMoon (iframe walk), StreamWish/VidHide (packed jwplayer, `/f/`→`/e/`), Voe (mirror redirect + rot13/junk/base64/shift/reverse JSON), Mp4Upload, Vidmoly, ok.ru — each returns empty on mismatch, never throws | known embed hosts by URL |
| 4 byse-api | inside FileMoon: `POST /api/videos/{code}/embed/captcha` → **PoW solve** (port of MoonGetter's hash) → `captcha/verify` → `playback` → **AES-GCM decrypt** (`key_parts` reordered by payload version, several key derivations tried) | modern Byse player shells; packed page is its fallback |
| 5 webview | **new `WebEmbedSniffer.kt`**: hidden WebView, media-request sniffing, play-tap on page finish; injected from `NovaApplication` | JS-player sites (BingeBox-class) — last resort only |

Pages are visited breadth-first (watch page + embed frames, depth ≤ 2, max 4 fetches);
the first stage on any page that yields direct media ends the search, and every
failure falls through to the next stage instead of aborting. Streams carry the
host page as Referer (per-host extractors keep their own page referer).
Also landed: `?s=&e=` / `?season=&episode=` episode addressing in `WebsiteRules`
(BingeBox fix), packed-text embed evidence in the `servers.Verifier` SITE check,
unit tests (`PackerUnpackerTest`, `WebsiteRulesTest` s/e cases).

### Re-test: `tools/server-extraction-test/nova_pipeline_sim.py` (mirrors the chain stage-for-stage)

| Fixture | Before | Now |
|---|---|---|
| 01 static inline | ✅ stage1 | ✅ **stage1-static** (2 streams) |
| 02 FileMoon packed (iframe → packed) | ❌ 0 | ✅ **stage2-unpacked** |
| 03 StreamWish packed `links.hls2` | ❌ 0 | ✅ **stage2-unpacked** (3 streams) |
| 04 Voe base64 `'hls'` | ❌ 0 | ✅ **stage2-unpacked** |
| 05 BingeBox-style JS player | ❌ 0 | ⏳ stages 1–4 = 0 → **stage5 WebView** (device-only; correctly the last resort) |
| 06 Mp4Upload packed `player.src` | — (new) | ✅ **stage2-unpacked** |
| 07 ok.ru `data-options` | — (new) | ✅ **stage1-static** (literal URLs in options; stage2's ok.ru parser is the best-source picker when stage1 misses) |
| 08 Byse shell → PoW + AES-GCM API | — (new) | ✅ **stage4 byse-api** (PoW solved by the ported hash, solution verified; AES-256-GCM payload decrypted, source extracted) |

**Score: 7/8 fixture patterns extract in the sim (was 1/5 patterns for static-only Nova);
the 8th (JS-rendered player) is exactly what stage-5 WebView exists for and can only
be exercised on-device.** Raw output: `tools/server-extraction-test/results.txt`.

⚠️ Kotlin could not be compiled in this sandbox (no JVM/Android SDK, egress restricted) —
the sim is a faithful port of the same regexes/stage order, and `PackerUnpacker` +
episode rules are pinned by JVM unit tests, but a real `gradle` build on a dev machine
is still required before this goes on-device. First on-device checks: packed FileMoon
embed, Byse-fronted FileMoon mirror, and BingeBox24 (expect stage5 to capture the
first server's `.m3u8`).

## 8. Tier 1/2/3 wired in + paste-a-link (2026-12-22)

Everything in `docs/NOVA-NICHE-EXTRACTION-METHODS.md` that is portable to
Kotlin is now in the `nova-tv/` tree, and the Sources screen can extract
servers from a pasted link.

### New stages/components

| Piece | File | What it does |
|---|---|---|
| Remote bundle | `extractor-bundle.json` (repo root) + `finder/website/RemoteExtractorBundle.kt` | Rotating keys (VidCloud/VidPlay) + embed-host domain aliases, fetched on launch; built-in defaults on failure. Mirrors drift without an app release. |
| Tier-1 handshakes | `HostProtocols` in `ProviderProtocols.kt` | Doodstream `/pass_md5` token handshake, Abyss `datas` blob (MD5-hex key → AES-CTR → validated `.sssrr.org` parts), RPMStream hex AES-CBC `cfNative` API, Fireload single-use `window.Fl` ticket jump, Hexload `data:{}` form POST. |
| Tier-1 packed hosts | `PackedHosts` + 10 new `Host` kinds in `HosterExtractors.kt` | Streamtape robotlink split, Mixdrop `wurl`, Uqload/Savefiles `sources[].file`, Lulustream/Vimeos packed `.m3u8`, Senvid `<source>`. Also run inside stage 2 (`extractFromHtml`). |
| Tier-2 providers | `ProviderExtractors` in `ProviderProtocols.kt` | Stage 4b in `WebsiteFinder.resolveMedia`: VidCloud encrypted `getSources` (CryptoJS AES, key from bundle), VidPlay RC4 id-encode + `fuToken` handshake, VidSrc.to RC4 source list, Miruro base64+gzip pipe (no AES; Chrome-110 header set). |
| Tier-3 string arrays | `StringArrayDeobfuscator.kt` | Static obfuscator.io decoder: string-array extraction, index-offset arithmetic, rotation-checksum re-implementation (decimal + hex), adjacent-literal joining. Runs as stage 2.5 texts in `extractFromHtml`; returns the page unchanged on any mismatch. |
| Tier-3 JS hooks | `WebEmbedSniffer.kt` | Stage 5 upgrade: wraps `fetch`/XHR at page start and polls `window.__novaMedia`, catching media URLs built at runtime that request interception misses (cache/service-worker). |
| Paste-a-link UI | `NovaSources.kt` (TV sheet), `MobileSources.kt` (mobile dialog), `NovaViewModel` (`showPaste/pasteDraft/pasting/pastedResults`, `submitPaste()`, `playPasted()`) | Sources → **Paste a link**: runs the whole chain on the pasted URL (90 s budget), lists the servers found, tap plays (rest stay as failover). Back closes the sheet like the website sheet. |

### Sim v3 re-test — 7/7 (`tools/server-extraction-test/results3.txt`)

Fixtures 09–13 are real protocol payloads (generated by `gen_fixtures3.py`);
14–15 validate the Tier-2 crypto math. The Python ports mirror the Kotlin
regex-for-regex, and network round-trips are replayed from fixtures.

| Case | Method | Result |
|---|---|---|
| 09 Doodstream | `/pass_md5` handshake, seconds-mode expiry | EXTRACT (`…?token=tok_9f8e7d&ref=1` + epoch s) |
| 10 Streamtape | robotlink split | EXTRACT |
| 11 Mixdrop | p.a.c.k.e.r-packed `wurl` | EXTRACT |
| 12 Abyss | AES-CTR `datas` blob + `.sssrr.org` validation | EXTRACT |
| 13 String array | obfuscator.io (comma-operator form, hex rotation) + literal joining | EXTRACT (`…/hls/mastervid77.m3u8?tok=zzz`) |
| 14 VidPlay | RC4 id-encode + fuToken construction | EXTRACT (math round-trip) |
| 15 VidSrc.to | base64url + RC4 wrap/unwrap | EXTRACT |

The sim caught two real Kotlin bugs before shipping: the deobfuscator's
replacement pattern didn't consume the closing `)` of an index call, and the
rotation-target search started after the `(` it needed. Both fixed in Kotlin
and sim (see git diff on `StringArrayDeobfuscator.kt`).

### Caveats

- **Kotlin still not compiled in this sandbox** (no JVM/Android SDK). New JVM
  tests in `Tier1ProtocolsTest.kt` pin the pure parsers; run
  `./gradlew test` + a device build before on-device use. Committed APKs are
  stale — rebuild required.
- Miruro's pipe sits behind Cloudflare: from blocked IPs the stage yields
  nothing and the chain moves on (expected; noted in the niche doc).
- Fireload hands the player the resolved file-server URL with the watch page
  as Referer; the one-use ticket URL is never exposed.
- Tier 4 (embedded JS engine / WASM KDF / bundled yt-dlp / TLS impersonation)
  remains reference-only, per the license and maturity findings in
  `docs/NOVA-NICHE-EXTRACTION-METHODS.md`. The stage-5 JS-hook sniffer covers
  the same "run the page's JS" ground through the platform WebView.

## 9. Live verification against bingebox24.org (2026-12-22, GitHub Actions)

Workflow `.github/workflows/server-extraction-live-test.yml` (manual dispatch
supported, optional `watch_url` input; also auto-runs on harness changes).
Harness: `tools/server-extraction-test/live_bingebox.py` + MoonGetter JVM
harness. Every run publishes `artifacts/live/report.md` back to this branch.

What the live runs proved, step by step:

- **BingeBox watch pages sit behind a custom JS proof-of-work gate**
  ("Quick check", `/?__hvchk=1`). Headless Chromium passes it intermittently;
  once past, the page sometimes redirects to a mirror brand
  (press4tv.st / push2play.st / 1taptv.st — same catalogue).
- **The server picker is plain GET forms**: `?x=<index>` on the watch URL
  re-renders the page with that server's embed iframe server-side
  (`#embed-iframe` carries `data-x` / `data-srv` / `data-h` / `data-names` =
  all 29 server names). Enumerating `?x=` values in the browser harvests every
  provider embed URL — no API reverse-engineering needed. (Raw HTTP requests
  fail: the gate state lives in the browser.)
- **Per-embed top-level browser visits** (click play, capture media requests)
  beat iframe sniffing (many hosts send `X-Frame-Options`) and static parsing.
- **MoonGetter 2.0.0-beta02 does not cover these mirror domains**: the real
  library compiles/runs (Java 21 + Kotlin 2.2.21 `-Xskip-metadata-version-check`,
  cookie factory `MoonCookie.Management.newEmptyFactory()` — beta02 has no
  java-net cookie artifact) and correctly returns `no_evidence` per URL.
- **streamvid** has no strategies for these embed hosts; **yt-dlp** has no
  extractor for the watch page. Both fail soft as designed.
- Nova's own static chain (sim-verified in §7/§8) finds nothing on the gated
  static HTML — expected; the browser stage is what works live.

Final run (50960373972): **21 embed URLs discovered across 21 providers,
15 media server URLs extracted** — KeepFast (img1.fcxmb.com + workers.dev
proxy segments), embedbandit (p1.obj1.top), vidnest (ss-cf workers.dev,
referer-signed HLS). Signed URLs expire; treat them as proof-of-extraction,
not permanent links. Still blocked from CI datacenter IPs: vidfast/vidbuzz
(Cloudflare/403), vixsrc/vidlink/vidsrc.mov (player needs deeper interaction).

Re-run anytime: Actions → "Live BingeBox24 server extraction" → Run workflow.

## 10. AniSuge + Re:ANIME + own-player playback checks (2026-12-22)

Extra targets run through the same CI pipeline (target via committed
`tools/server-extraction-test/target_watch_url.txt` — recreate the file to
re-target; deleted after use). Playback is now verified in-harness: every
extracted server is fetched (1) bare, (2) with Nova-player headers
(`Referer` = origin embed + browser UA, mirroring `ProxyHeaders`), and
(3) replayed inside the browser session that produced it.

### AniSuge — anisuge.tv (One Piece ep-1)

- Mechanism: server rows are `<div class="server" data-link-id=…>`; player
  iframes load on click. Servers on page: Vidstream-2 / HD-2 / VidPlay (SUB
  + DUB), Kiwi (DL).
- Harvested embeds: `vidtube.site` (sub + dub), `megaplay.buzz`.
- **Extracted: 9 media servers** (Vidstream-2 family: `0arx3.crystaldrift.world`,
  `ncdn.imgnex.top`, `fetch1.nexabloom.top` HLS, tokenised master playlists).
- **App listing: YES** — all 3 embeds list as individual servers (stage-5
  sniff, labels = embed hosts).
- **Own-player playback: NOT from CI** — 403 on bare, Referer, browser-context
  and in-page fetch alike (the player page's own fetch throws = CORS/network
  block). Consistent with CDN IP/ASN filtering of datacenter ranges; the same
  requests from a residential/mobile IP (the app on-device) are expected to
  work but must be confirmed on-device.
- Gaps found: Nova's VidPlay matcher (`"vidplay" in host`) does **not** claim
  `megaplay.buzz`; megaplay/vidtube are the same "MegaPlay" player family, so
  adding `megaplay` to that matcher is a candidate fix (verify protocol
  compatibility on-device before shipping).

### Re:ANIME — reanime.cz (episode watch page)

- Mechanism: `GET /api/flix/{anilistId}/{ep}?mal={malId}` returns
  `servers[]` with `serverName` + clean `dataLink` (e.g. HD-1 →
  `flixcloud.cc/e/…`). Harness parses this into labelled embeds.
- **Extracted: 0.** FlixCloud embeds 404 on top-level visit (even with
  Referer) and sit behind Cloudflare "Just a moment" in-browser; extraction
  additionally needs the FlixCloud WASM-KDF method (consumet ReAnimePR —
  reference only, not implemented in Nova, MoonGetter or streamvid).
- **App listing: discovered + labelled (HD-1) but NOT usable** — no media,
  so Nova shows no playable server for this page today.
- MoonGetter: `no_evidence` for flixcloud.cc; streamvid: no strategy.

### BingeBox playback re-check (harness v16, run 51115989820)

- **22 servers extracted; own-player playback proven for 12**: 5 playable
  bare, 7 playable with `Referer`+UA (exactly Nova's `ProxyHeaders` model).
- 8 `fgfdh…workers.dev` URLs fail all three attempts from CI — session/IP-bound
  proxy tokens (same class as crystaldrift); plausibly fine on-device where
  sniff and playback share the device IP, but unproven.

Bottom line per site: BingeBox = harvest ✓ listing ✓ playback ✓ (12/22 from
CI). AniSuge = harvest ✓ listing ✓ playback ✗-from-CI (403 ASN-style block,
on-device test needed). Re:ANIME = harvest ✓ (API-labelled) listing ✗-usable
playback — blocked on implementing the FlixCloud WASM-KDF extractor.

## 11. Site-agnostic paste-a-link (generic stages, no per-site constants)

Pasting any watch/embed link must work whatever the site's layout. The
extraction chain is therefore generic-first; site-specific protocols
(FileMoon Byse, VidPlay RC4, …) are accelerators, never requirements.

**App (`WebEmbedSniffer` + `WebsiteFinder`, this round):**

- The WebView sniffer now harvests *responses*, not just requests: fetch/XHR
  wrappers scan JSON/text bodies for embed URLs under
  `dataLink|embedUrl|iframeUrl|embed|sourceUrl|url|link|src` keys and for
  player-path URLs (`/e/`, `/embed/`, `/stream/`, `/player/`, `/watch/`) —
  the generic version of Re:ANIME's `/api/flix` server list — plus iframe
  srcs and subframe navigations. Results return as `SniffResult(media,
  embeds)`; discovered embeds re-enter the static BFS.
- Generic interaction on every poll tick: dismiss overlays, tap play,
  start `<video>`, expand "show all servers", and click server entries by
  class (`…server…`), by data attributes (`data-link-id`, `data-sv-id`,
  `data-ep-id`, `data-server`, `data-embed`, `data-source` — AniSuge's
  shape), or by short known server-name text.
- `resolveMedia(collectAll = true)` (paste flow): sniff the page FIRST to
  surface JS/API-only embeds, run every static stage on every page (no
  first-hit break), then WebView-visit each uncracked embed top-level.
  Search flow keeps the fast first-hit path. Embed dedupe uses
  `WebsiteRules.embedKey` (host+path, volatile params stripped).
  ⚠️ Kotlin is balance-scanned but not compile-verified (no Android SDK in
  CI/sandbox) — first on-device build is the real check.

**Live results with the generic chain:**

- **BingeBox24:** 21–22 servers; 12/22 proven playable with Nova-player
  headers from CI (§10).
- **AniSuge:** 7–9 servers (Vidstream-2/MegaPlay family), all embeds listed
  individually; CDN 403s CI IPs even in-page — playback needs on-device
  confirmation. (`megaplay` host-pattern gap for the static VidPlay
  matcher noted in §10.)
- **Re:ANIME:** generic sniff now extracts FlixCloud media (3 servers,
  `fetch8.flixcloud.cc/_v8/…`) because the player's own WASM handshake runs
  in the sniffer browser. Playback probe: HTTP 200,
  `application/vnd.apple.mpegurl`, but the body is an **encrypted blob** —
  FlixCloud encrypts its HLS; only its own player decrypts. So: harvest ✓,
  listing ✓, Nova-player playback ✗ until a dedicated FlixCloud WASM-KDF
  extractor (consumet ReAnime method) is implemented. That extractor is
  the next scoped project; everything else about Re:ANIME already works
  through the generic path.

Re-targeting: drop a watch URL into
`tools/server-extraction-test/target_watch_url.txt` and push (removed
after use; blank/absent = bingebox24 auto-discovery).

## 12. Debug audit — wiring, false greens, silent failures (2026-12-22)

Scope: everything changed this session (Kotlin app, Python harness, CI).
Commits `764cc30` (harness), `9f50f12` (extraction logging), `bded605`
(player/engine fixes), `40f7e86` (workflow). Validation run
**51143282286**: success, 21 embeds, **12 extracted, 12/12 playable**,
0 ANSI escapes. (Run 51140741498's 8 was keepfast/vidnest visit
flakiness — both returned this run; not a regression.)

### Real bugs fixed

1. **`NovaPlayer.appendSources` tried-index shift.** Website servers are
   inserted at `index+1`, shifting every later source — but
   `Session.tried` stores integer indices and was not remapped. A fresh,
   never-tried server could land on a tried index and be skipped forever
   by `nextFailoverIndex`; the identity-exclusion set also pointed at the
   wrong streams. Fix: remap `tried` entries `> index` by `+inserted`.
   (`downshifted`/`recoveredOnce` are URL-keyed, unaffected.)
2. **Snapshot cap could evict every addon.** `working.take(24)`: with
   >24 probe-ok servers the player's failover queue contained no addon
   fallback — and probe-ok ≠ player-ok (an encrypted playlist answers
   the probe but dies in ExoPlayer). Fix: `SourceEngine.shownStreams()`
   keeps the best 2 secondaries reachable behind a full server tier
   (`MAX_FALLBACK_TAIL`), +3 unit tests.
3. **Null-unsafe probe urls.** `Stream.url` is `String?`; the probe
   filter and snapshot working-filter now guard null/blank explicitly.

### False greens removed (harness / CI)

4. **ANSI-polluted URLs counted as servers.** `run_cmd` returned raw
   tool output; streamvid colours produced a phantom server
   (`…index.m3u8?cdn=s4\x1b[0m`, playable=False) inside the old
   "12 extracted". Escapes are now stripped at capture (0 ESC in
   reports since).
5. **Stale-artifact resurrection.** Publish-back commits
   `artifacts/live/` every run, so a crash before write could re-publish
   the previous run's report under a new run id. `phase_fetch` now
   deletes known outputs at run start.
6. **Polling attribution** now keys on host+path (ts-variant URLs match
   the clean `dataLink`); exact-URL matching missed attributions.
7. **Workflow masked crashes.** The extract step's `continue-on-error`
   turned a crashed extractor chain into a green run. Removed (Report /
   Publish keep `if: always()`, so partials still publish and the job
   goes red). Explicit `pipefail` on every `tee` pipeline (fetch /
   extract / MoonGetter / report) so python/gradle failures can't hide
   behind tee's exit 0 — the MoonGetter retry loop now actually sees
   gradle's exit code. `continue-on-error` kept only where failure is
   normal operation: the Maven diagnostic probes and MoonGetter
   (upstream `no_evidence` on unknown domains is expected).

### Silent failures made diagnosable (fail-soft kept, now logged)

8. There was **zero `android.util.Log`** in the finder tree: dispatch
   failures vanished. `Log.w("NovaFinder", …)` added at provider/host
   extractor dispatch, the three sniff stages, the sniffer crash catch,
   `RemoteExtractorBundle.refresh` (silent keep-builtIn), and the
   VidCloud empty-key path. Intentional fail-soft is unchanged: a dead
   stage/host must not kill resolution, and routine stage failures
   (gated pages etc.) stay unlogged to avoid noise — host-level dispatch
   is the logged boundary.

### Verified OK, no change

Single `WebsiteFinder` construction (`NovaApplication`);
`StringArrayDeobfuscator` wired into `HosterExtractors.extractFromHtml`;
`ProviderProtocols.supports` host substrings; `Stream.label` prefers
`sourceName` (pasted host labels verified); pasted streams carry no
`website:` bingeGroup by design (paste playback bypasses SourceEngine
tiering — harmless); `probe()` runs in-loop and at end (next-10 each
call); snapshot's working-empty fallback to the tiered list is the
intended pre-probe behaviour; no TODO/stub markers in touched Kotlin.

### Still pending (unchanged by this audit)

First Android build/compile check (no SDK in sandbox — all Kotlin,
audit fixes included, is compile-unverified; committed APKs predate
everything); AniSuge on-device playback (CI ASN-blocked); Re:ANIME
FlixCloud WASM-KDF extractor (encrypted HLS, §11).

## 13. UI wiring audit — what's wired, what wasn't (2026-12-22)

Traced every UI surface against the full-app wiring (catalogue →
SourceEngine → snapshot → PlaybackRequest → NovaPlayerHost → NovaPlayer;
paste → collect-all → same player). Commit: the fix pass below.

### Was broken / missing — fixed

1. **TV `PasteLinkSheet` did not exist.** `NovaSources.kt` called it;
   no definition anywhere in main/mobile/tv — a hard compile break in
   the TV source set (the ViewModel paste API and the mobile dialog
   were complete). Written mirroring `AddWebsiteSheet`: URL keyboard,
   extracting/error states, results list with host labels → `playPasted`.
2. **Website servers were indistinguishable.** `WebsiteFinder.toStream`
   set sourceName = site name only, so every server from a site shared
   one picker label. Now `site · mediaHost` (same treatment paste links
   got in §11-era fix `1e5dd68`).
3. **Mobile paste results showed raw signed URLs** (tokenised,
   unreadable). Now host labels.
4. **No tier visibility.** `isWebsiteServer` existed but no UI used it:
   added "Server" badge to both pre-play sheets and "· Server" detail
   in both player panels (TV `PlayerSurface.Panel` + mobile
   `MobilePlayer.Panel` — note the panel logic is duplicated per
   flavor and must be kept in sync).
5. **TV downloads had no UI.** Backend complete (`downloadBest`, jobs
   state, pause/resume/remove), mobile had screen + trigger; TV had
   neither. Added the Detail "Download" trigger (downloads prefer the
   top-ranked stream = first server, automatically). A TV
   downloads-management screen is still missing — see below.
6. Minor: TV pre-play sheet now shows resolving state (mobile already
   did); player chrome shows `label · index/count` (the TV `Controls`
   already received sourceIndex but never rendered it).

### Verified wired correctly (no change)

- `NovaPlayerHost`: full PlaybackRequest load, late subtitles,
  live-snapshot `appendSources` (meta/season/episode-matched), progress
  autosave on interval/ended/dispose. Paste playback correctly gets no
  appends (meta id "paste" never matches a detail).
- Detail: Play/Resume/Finding state machine, live-updating source
  sheet, `play(i)` into the same ranked list; quality badge = top
  stream (first server post-tiering).
- Player (both flavors): failover notice, failure overlay with
  retry/other-sources, buffering %, preload-ahead bar, persisted
  speed/preload, audio + subtitle panels from engine tracks, external
  subs arriving after Play. In-stream HLS subs of website/paste
  streams surface automatically.
- Sources settings (both flavors): finder toggles/running/found
  counts, server-pool fill/scramble/revert, websites add/remove,
  addon remove, paste entry. Settings: autoplay/motion/preload/DNS/
  English-audio/history/reload all wired to the same ViewModel state.

### Still not wired / not adjusted (flagged, not fixed here)

- **No quality readout or picker.** `PlayerPanel` = Sources/Audio/
  Subtitles only, and `PlayerEngineState` exposes no video-track or
  bitrate fields — quality is adaptive-only and invisible. Needs
  engine plumbing (track enumeration) before any UI is possible.
- **No probe status in pickers.** `SourceSnapshot.probes` is dropped
  by both pre-play sheets (they receive only `streams`); rows show
  tier/quality/size but not probe-ok/unprobed. Player panel shows
  in-session Failed (tried) only.
- **TV downloads management screen** (list/pause/resume/remove):
  backend + mobile UI exist; TV can now start a download but cannot
  see or manage jobs. Needs a Route + screen + rail entry.
- **Paste entry-point discoverability:** only on the Sources settings
  screen (both flavors) — not on Home or Detail.
- **`play(i)` index race (pre-existing, low impact):** the sheet's
  index is resolved against the *current* snapshot at click time; if
  resolve re-ranked in between, a neighbouring stream may play.
- **Panel duplication:** TV and mobile each implement `Panel(...)`
  over `PlayerPanel` with identical logic — fixes must land twice.

## 14. NovaTV-Changes-Overview cross-check + ServerEngine (2026-12-22)

The attached `NovaTV-Changes-Overview.md` was treated as a *spec to verify*,
not a changelog: every claim was checked against both flavours (TV `main`
and `mobile`). Roughly half was already present; the rest is now added or
recorded below with reasons.

**Already present in both flavours (verified, unchanged):** failover with
resume-at-position and `nextFailoverIndex`; `classifyError` kinds;
`StallTracker` (3/min, 8s long-stall); ARVIO buffer profile; ranker adaptive
bonus, >1440p penalty, bandwidth seed; `SourceEngine` incremental
snapshots; mobile downloads pause/resume/delete; search debounce; browse
grid; Continue Watching/My List shelves; resume 95%/30s rules; per-series
`saveLastSource`; server-primary tiering (§12–§13).

**New player engine — `player/engine/ServerEngine.kt`** (Apache-2.0; concepts
adapted from ARVIO `PlayerSourceDiscovery.kt` / `AutoPlaySourcePlanner.kt`,
recorded in `THIRD_PARTY_NOTICES.md`). Pure decision logic, unit-tested
(`ServerEngineTest`): decayed per-request-identity health (10-min half-life,
known-bad ≤ −25), per-title source lock, stall blame only when the measured
link could have carried the stream (≥0.75×; unknown ⇒ blame), network-only
failure counting, per-host seekability, `acceptBatch` (a batch counts only
if it carries a playable, not-known-bad source). Wired into `NovaPlayer`:
locked sources are never auto-abandoned by stall/failover (downshift, then
the keep-or-change prompt cards in both player UIs, 6s countdown); seek
ladder (known-unseekable → buffered-range seek → switch-to-seekable +
resume-at-target → 2× fast-forward ≤60s → notice, with verification);
8s startup timeout + "Still connecting…"; preload pauses while buffering;
prewarm skips known-bad. `HostHealth` decays the same way, and `Verifier`
now skips known-bad hosts this session.

**Downloads hardening** (`DownloadManager` + `NovaApplication`): range
support probed once per job and persisted; finish requires written ==
total; free-space precheck; 12s no-progress stall → one resume-retry;
metered (mobile-data) connections pause with auto-resume on unmetered
networks. **TV gains a Downloads screen** (rail route; pause/resume/remove)
mirroring mobile's.

**Overview items added this round:**
- Audio lanes in both pre-play source sheets (Dual / English / Original /
  Unspecified, ranked order preserved; entering a title from the Dual Audio
  shelf scrolls to the Dual lane; entries still play by original rank).
- Subtitle axes in both player panels with persistence (`SettingsStore`):
  font (Sans, Sans bold, Serif, Monospace, Condensed — Android has no
  "rounded" face, so it is not offered), text colour, real border edges,
  size to 175%. Legacy tones migrate (High contrast → bold + yellow, etc.).
- Quality: the engine now publishes video tracks (`VideoTrackItem`,
  `selectVideoTrack`, Auto override); both players get a Quality panel;
  a global ceiling (Auto / 1080p / 4k — Auto only allows 4K when the
  measured link sustains it) in both settings screens. Ranker gained the
  adaptive speed-margin bonus.
- Home: cross-shelf dedupe (Continue Watching / My List win), a
  "Because you watched" shelf seeded by the most recent title, and
  long-press removal from Continue Watching on both flavours (TV via
  `combinedClickable` around the card — verify on device).
- Search: direct TMDB multi-search merged behind addon results
  (`CatalogRepository.searchDirect`), dormant until a TMDB v3 key is set
  (`TMDB_API_KEY`, currently blank — this build ships no key).
- Catalogue health: dead-addon prune on refresh (manifest check; addons
  removed only when at least one other addon answered, so an outage
  cannot wipe the list).

**Not shipped, deliberately:** an intro/credits skipper. No Nova stream or
addon feed carries chapter/intro markers today, and a timestamp-guessing
button would skip real content on most titles. The seek plumbing to add it
exists (`NovaPlayer` seek ladder); the missing piece is a metadata field
(e.g. `Stream` skip ranges) for a feed to populate. Also still open:
subtitle settings screen with live preview, on-device Kotlin compile (no
Java toolchain in the sandbox), AniSuge on-device playback, and a FlixCloud
WASM-KDF extractor if Re:ANIME playback is pursued (§11).

## 15. Embed-extractor suites + M3U8 harvesters — community research (2026-12-23)

### Embed extractor projects (complete suites)

| Project | Stars | License | Verdict for Nova |
|---|---|---|---|
| darkryh/MoonGetter | 16 | MIT | Already Nova's tier-1 pattern source (33 host modules: streamtape, doodstream, filemoon, streamwish, vidhide, voe, mixdrop, abyss, rpmstream, fireload, hexload, uqload, lulustream, savefiles, senvid, vimeos, mp4upload, okru, + file-hosts/Drive). |
| mhdzumair/mediaflow-proxy | 851 | MIT | 25 extractors. Six hosts Nova lacked were ported this round (below). F16Px skipped (AES-GCM device-fingerprint handshake, niche host); Maxstream skipped (curl_cffi TLS impersonation + OCR captcha pipeline for uprot.net — not portable); City skipped (source embeds a hardcoded per-site login cookie). |
| MunifTanjim/stremthru | 581 | MIT | Checked: no host-embed extractors any more (debrid/torrent/store focus; its stream_extractor_* modules read other addons' output). Not an embed suite. |
| consumet/consumet.ts | — | — | DMCA-blocked on GitHub (2026-03-19). Dead end; mirrors unverified. |
| Kanso-Project/service.kanso.megacloud | 0 | GPL-3.0 | Megacloud/Rabbitstream decryptor service; patterns only. (FlixCloud still needs its WASM-KDF — unchanged blocker.) |
| 93bx/bytewatch-stremio-addon | — | — | Headful-Chrome scraper (vidcore/vidfast) needing a server + display; not embeddable on-device. |

### M3U8 harvester projects (complete pipelines/data)

| Project | Stars | License | Notes |
|---|---|---|---|
| iptv-org/iptv (+ iptv-org/database) | 147k / 1.8k | Unlicense | Canonical public playlist collection: per-country/category/index .m3u at iptv-org.github.io, validated upstream daily. Cleanest data source — but it is LIVE TV and Nova's shells are VOD-only (TMDB titles), so it cannot feed the addon pool honestly. Scoped next step: a Channels surface fed from iptv-org index/category playlists with on-device validation (mikhoul/ons96 pipeline shape). |
| mikhoul/Automated-IPTV-M3U-Playlist-Generator | 16 | MIT | Full pipeline: M3U + HTML ingestion (follows pages to find .m3u8 links), HEAD->GET validation with geo-block detection, dedupe + resolution ranking, multi-format export. Method reference. |
| ons96/iptv-aggregator | 0 | MIT | Merge+validate pipeline over iptv-org sources, refreshed via GitHub Actions. |
| Guovin/iptv-api | 26.7k | NOASSERTION | Largest auto-harvester (collect/validate/speed-test -> M3U/TXT/API, Docker/GHA). No license grant — method reference only, nothing ported. |
| hmlendea/iptv-playlist-aggregator | 62 | GPL-3.0 | Patterns only. |
| Free-TV/IPTV | 22.8k | (none) | Playlist data repo, unofficial. |

### What Nova already does (harvester method, VOD-side)

- `WebsiteRules.parseWatch` stage-1 regex harvests .m3u8/.mp4/.mpd URLs from
  raw page HTML (cap 5, SSRF-guard filtered) — mikhoul-style page ingestion.
- `WebEmbedSniffer` captures live media requests in WebView (fetch/XHR hooks
  + DOM poll).
- Verifier + StreamProbe validate and rank candidates (probe + decayed
  health) — the pipelines' validate step, per title.

### Wired this round

- 7 embed hosts from MediaFlow Proxy (MIT): TurboVidPlay (urlPlay hop),
  GUpload (base64 payload), Vidoza (file/res shape, static parser + unit
  test), VidFast (3-hop cookie chain via a minimal cookie jar), VixCloud
  (Inertia version + token/expires page) handshakes in `HostProtocols`;
  Fastream + Supervideo via the packed-page stage.
- MIT license texts added under `nova-tv/android/licenses/`; MoonGetter +
  MediaFlow Proxy pattern references in `THIRD_PARTY_NOTICES.md`. Patterns
  reimplemented in Kotlin; no third-party code copied.

## 16. Stall no-auto-change + detail icon tints + Title finder relocated to Details (2026-12-23)

### Stall: never auto-change source again

The keep-or-change card used to count down (6s) and then switch sources
on its own — including away from a slow source that was the only one
available and might have loaded seconds later. Now: buffering past the
cheap fixes (quality downshift) shows the card, and it stays until the
viewer decides. Keep locks the source for the title; Change source
resumes at the same spot. Nothing abandons a buffering source on a
timer, at any countdown, ever. (TV + mobile cards; NovaPlayer docs
updated to match.)

### Detail-page icons

ButtonContent rendered its icon with no tint, inheriting a dark content
color on transparent secondary buttons (black icons on the black detail
backdrop). Icons now carry explicit tints: primary button uses the
background color on the accent fill; secondary uses textPrimary (accent
when active). Mobile ActionIcon likewise tinted textPrimary.

### Title finder: Sources UI -> Details, finder index + import protocol

Complete-project research for a per-title stream finder index:

| Project | Stars | License | Pattern taken |
|---|---|---|---|
| Viren070/AIOStreams | 3529 | AGPL-3.0 | Query every configured addon for the locked title, dedupe and merge into one ranked list. Patterns only (AGPL). |
| mhdzumair/MediaFusion | 993 | MIT | Multi-provider aggregation/resolution behind one stream endpoint. |
| iceblinker/comet, gpd114/Debritsu | 3 / 5 | GPL-3.0 | Small; reference only. |

Nova implements the aggregation pattern on-device over its own indexes
(no server code copied):

- Sources screens (TV + mobile): Title finder row removed. ZeroPlay and
  Stremio finders remain (they fill the 3000-slot pool).
- Details (TV + mobile): "Find sources" button runs
  `NovaViewModel.runTitleFinder()`, which locks the title name + TMDB id
  + season/episode and sweeps: (1) installed addons, (2) the harvested
  pool verified against this exact title (hits get installed via the
  existing verifyInto), (3) user websites searched by the locked name.
- NEW import protocol: a direct-m3u8 leg synthesizes the VidFast embed
  URL from the TMDB id (`vidfast.pro/movie|tv/...`), runs the existing
  VidFast extractor, and persists results as `DirectSource` records in
  LibraryStore keyed by title/episode. `SourceEngine.resolve` merges
  them as primary-tier streams (`website:direct:<key>` bingeGroup,
  ahead of addons) on every later visit to that title. Addon hits from
  the pool import via installation, as before. The site-discovery
  crawler kick that used to ride the Sources Title run now rides this
  Details action instead.

## 17. Finder fixes: ZeroPlay actually finds, ranked imports, no torrents/debrid, m3U8 servers first (2026-12-23)

Why the ZeroPlay finder "did nothing":

- `MAX_PER_SOURCE` was **8**: each directory leg checked at most eight
  manifests. The top of stremio-addons.net (stars order) is dominated by
  torrent/debrid giants, which then got filtered or died on probe \u2014 so a
  Run visibly installed ~nothing.
- Debrid-backed addons passed the torrent filter (no debrid keywords),
  but their links need a debrid account the device does not have \u2014 dead
  streams and wasted installs.
- `discover()` only pooled candidates; installs happened per title via
  verifyInto, and the toast counted only those \u2014 pool growth was invisible.

Fixes:

- `MAX_PER_SOURCE` 8 -> 48.
- `isRedundantSource` now also excludes the debrid family (debrid,
  torbox, premiumize, seedr, offcloud, magnet) by name+host \u2014 same
  never-description discipline. Applies in `candidateFor`, shared by
  both finders AND the pool harvester, so torrent/debrid addons no
  longer enter the 3000-slot pool and Title-finder rotation spends its
  batches on playable HTTP addons.
- Finder Run (both finders): after discovery the VM calls
  `SourceEngine.importRankedAddons` \u2014 installs the top stream-capable
  candidates by stars (stremio-addons.net ranking), skipping installed
  and torrent/debrid. Toast reports the true installed delta.
- The Stremio finder's sources are unchanged (stremio-addons.net pages
  in stars order + Cinemeta graph); it now feeds ranked installs and
  the clean pool that the Details Title finder rotates through.
- m3U8 priority hardened: (a) website-server search moved OUT of the
  Title-finder toggle gate in `resolve()` \u2014 saved websites (and
  imported direct sources) are searched on every title, always;
  (b) source sheets (TV + mobile) render a "Servers" section
  (website/direct m3U8 streams, PRIMARY tier) ahead of the audio
  lanes \u2014 previously lane grouping could bury servers under
  dual-audio addon lanes. Playback order was already tiered via
  `serverFirstTier`; presentation now matches.

## 18. Native servers hardcoded (not the 694 sites) + health sweep + removable listings (2026-12-23)

FMHY's video page (fmhy.net/video) is a directory of links to streaming
*sites* \u2014 694 unique hosts across its streaming sections, most of them
mirrors/front-ends funneling into the same underlying embed servers.
Hardcoding the sites would be redundant (and search-hostile: every
title would crawl hundreds of front-ends). Instead, Nova hardcodes the
**servers**: the canonical TMDB-id-addressable embed providers those
sites run on, verified against each provider's own embed docs:

| Provider | Movie | TV |
|---|---|---|
| VidFast | vidfast.pro/movie/{tmdb} | /tv/{tmdb}/{s}/{e} |
| VidLink | vidlink.pro/movie/{tmdb} | /tv/{tmdb}/{s}/{e} |
| VidSrc | vidsrc.xyz/embed/movie?tmdb= | /embed/tv?tmdb=&season=&episode= |
| MultiEmbed | multiembed.mov/?video_id=&tmdb=1 | &s=&e= |
| SmashyStream | embed.smashystream.com/playere.php?tmdb= | &season=&episode= |
| 2Embed | 2embed.cc/embed/{tmdb} | /embedtv/{tmdb}&s=&e= |
| PStream | iframe.pstream.org/embed/tmdb-movie- | tmdb-tv-/{s}/{e} |
| MovieSrc | movie-src.xyz/v1/embed/movie/ | /v1/embed/tv/{id}/{s}/{e} |
| Embed.su | embed.su/embed/movie/{id}/1/1 | /embed/tv/{id}/{s}/{e} |
| VidSrc.cc | vidsrc.cc/v2/embed/movie/ | /v2/embed/tv/{id}/{s}/{e} |

Wiring ([NativeServers.kt](../nova-tv/android/app/src/main/java/dev/nova/tv/finder/website/NativeServers.kt)):

- `SourceEngine.importNativeProviders` (Details Title finder leg,
  generalized from the VidFast-only import): per provider, synthesize
  the embed URL from the locked TMDB id and extract m3u8s \u2014 host
  extractors first, then provider protocols, then the full website
  chain under a 20s timeout. Stops after 4 working providers; results
  persist as per-title `DirectSource` records (primary tier).
- **Health sweep** (`NativeServerHealth`, launched from
  NovaApplication): every 3 days each listed provider's home gets one
  guarded GET (any HTTP response = alive). Two consecutive dead sweeps
  auto-remove the provider; one alive answer resurrects it. State
  (tombstones, dead set, strikes, last sweep) persists in LibraryStore.
- **Removable listings** (TV + mobile Sources): "Native servers" rows
  (remove = tombstone by id, like addons) and "Imported servers" rows
  for per-title direct imports (remove = delete record). User websites
  listing unchanged.

Provider discovery credit: FMHY video directory (fmhy.net/video,
markdown in github.com/fmhy/edit) \u2014 link targets only, no prose/code.

## 19. Both layers: 693 native site-servers + 10 native providers (2026-12-23)

Section 18 hardcoded only the 10 canonical TMDB-id providers. The full
FMHY directory (693 deduped streaming-site hosts after mirror/host
dedupe, FMHY quality order) is now hardcoded too as native site-servers
([BuiltInWebsites.kt](../nova-tv/android/app/src/main/java/dev/nova/tv/finder/website/BuiltInWebsites.kt)),
so the app ships with agreed-working server front-ends out of the box:

- **Per-title search stays bounded**: user websites searched fully;
  built-ins swept in FMHY order with semaphore 12, a 25s hard budget,
  and an early stop after 6 productive built-ins. Streams tier as
  PRIMARY (website servers) ahead of addons, as before.
- **Health sweep** (`BuiltInHealth`, app start, at most every 3 days):
  one guarded GET per listed site (16-way concurrency, any HTTP
  response = alive). Two consecutive dead sweeps auto-remove the site;
  an alive answer clears strikes and any dead mark. State persists in
  LibraryStore (tombstones/dead/strikes/last-sweep per host key).
- **Removable listings**: built-in sites appear in the Websites list
  tagged "Built-in"; removing one tombstones its host. Manually
  re-adding a built-in host (paste/add) lifts tombstone+dead marks.
  `discoverSites` no longer re-adds built-in hosts as user sites.
- The 10 TMDB-id providers from §18 remain as the provider layer
  (Details Title-finder import by locked TMDB id, own health sweep).



## 20. Extracted embed servers replace the raw site list (correction, Dec 2026)

The 693 FMHY front-end sites are GONE from the app \u2014 they were redundant:
many sites embed the same handful of hoster servers, and a site list gives
the user nothing to choose between. Instead the underlying servers were
extracted individually from the upstream extractor registries (MoonGetter's
generated \`*Hosts.kt\` domain lists, MIT; MediaFlow Proxy domain lists, MIT)
and deduped by domain: **265 server domains across 14 families** \u2014 notably
VOE 69 mirrors, Mixdrop 34, Streamtape 34, Doodstream 30, StreamWish 26,
Filemoon 24, VidHide 21, Abyss 5, LuluStream 8, RPMStream 4, TurboVidPlay 6,
plus Mp4Upload/GUpload/Vidoza.

- \`finder/website/ServerRegistry.kt\`: \`ServerEntry(domain, family)\` + \`ALL\`
  (family order = popularity), \`familyOf(host)\` with parent-suffix matching
  for random-label mirror subdomains, and \`ServerHealth\` (the 3-day
  disposal sweep: guarded GET, any HTTP response = alive).
- \`HosterExtractors.hostOf\` consults the registry after its substring
  table, so every listed mirror routes to its family extractor even when no
  substring matches \u2014 this is what makes an embed URL on any of the 265
  domains resolvable the moment a user pastes or a site links it.
- \`LibraryStore\` embed-server state mirrors the provider lifecycle exactly:
  tombstones (\`KEY_SERVER_REMOVED\`), auto-dead set (\`KEY_SERVER_DEAD\`),
  strikes (\`KEY_SERVER_HEALTH\`, 2 dead sweeps = removed), \`effectiveServers()\`,
  \`embedServerSweepTargets()\`, \`recordServerSweep()\`.
- Sources UI (TV + mobile) lists the effective servers under "Embed
  servers" with a Remove action, same as addons/websites. Dead servers
  disappear from the list automatically after two failed sweeps.


## 21. Servers wired into the catalogue (correction, Dec 2026)

Reported: catalogue sources were effectively addon-only for servers \u2014 the
10 native TMDB-id providers imported ONLY on a manual Title-finder run, and
catalogue search never consulted the user's websites. Both legs are now
automatic:

- `TitleRequest.autoImportNative` (set by `NovaViewModel.resolve()`, off for
  internal finder-probe resolves): `resolve()` launches a budget-capped
  (30 s) `importNativeProviders()` inside its scope when no directs exist
  yet for the title/episode; persisted directs are emitted by the existing
  direct tier as primary-tier streams. Catalogue titles opened from any
  shelf now get native-server sources with zero manual steps.
- `SourceEngine.searchWebsites()`: catalogue search (`setQuery`) appends
  playable hits from the user's saved websites after the addon results
  (12-site cap, 12 s budget, concurrent). Rows carry `website:<n>` ids;
  `openTitle` special-cases them and plays the underlying stream directly.
- Shelves remain addon catalogues: websites/providers expose no browsable
  catalogue API, so servers attach per-title and at search time \u2014 which is
  where they can actually be playable.


## 22. Sources UI cleanup, activity narrator, catalogueId fix (correction, Dec 2026)

Reported from the player: "Black Clover S2 E12" played a live-action film.
Root cause in our code: `FinderRules.catalogueId` took everything before
the first colon as the base id, so `kitsu:43805` -> `kitsu:2:12` and
`tmdb:95479` -> `tmdb:2:12` \u2014 mangled stream ids the addon resolved to
whatever it liked. Fixed to strip only a trailing episode suffix
(`tt0903747:9:9` still re-numbers correctly); unit tests cover
kitsu/tmdb/mal prefixes now.

Sources screens (TV + mobile) restructured so nobody scrolls 265 embed
servers to reach anything:

- Collapsible dropdown sections everywhere (rememberSaveable state):
  Activity, Paste a link (always visible, moved up), Native servers,
  Embed servers (closed by default, 25-row cap + Show all), Added by you
  (Websites + Imported for titles), Finders, Server pool, Addons.
  Native vs added are now strictly separate, with count badges.
- `FinderNarrator` (finder/FinderNarrator.kt): a local rotating
  template bank \u2014 no API, no model. Extraction legs (site discovery,
  native imports, website search, paste) emit live lines via
  `SourceEngine.activityListener`; the ViewModel narrates Title-finder
  phases and paste runs into `NovaState.finderLog`, shown in the
  Activity section (latest line first, plain counts in every summary).
- Title finder feedback: Details button shows the live phase line
  (`DetailState.findStatus`) while sweeping and the closing summary
  after \u2014 success/failure is visible without opening Sources.


## 23. Sources sheet category chooser (correction, Dec 2026)

Reported: the Details Sources sheet flooded with addon streams, burying
the server (m3u8) sources. All four source lists now open with a
**Servers \u00b7 n / Addons \u00b7 n** chooser and show only the picked category:

- `NovaDetail.SourceSheet` (TV) and `MobileDetail.SourcesSheet`:
  sections are built for the chosen category only (servers flat; addons
  keep their DualAudio lanes). Default: Servers when any exist, Addons
  when opened from Dual Audio. Entries keep global ranked indexes for
  `play(i)`; the choice is `rememberSaveable` and survives re-snapshots.
- Player panels (`PlayerSurface.Panel`, `MobilePlayer.Panel`): same
  chooser above the options; default follows the currently playing
  source's category; `selectSource(i)` indexes are unchanged.
- The chooser renders only when both categories are non-empty; with a
  single category the list simply shows it. Empty-category fallbacks
  keep a stale pick from blanking the sheet.


## 24. Assistant presence + sheet-open fix (correction, Dec 2026)

The narrator now has a designed home instead of plain text rows:

- `AssistantCard` (NovaComponents.kt for TV, MobileCards.kt for mobile):
  accent avatar, "Nova Assistant" label, live line \u2014 same surfaces/type
  as the rest of the app. The Sources Activity section leads with the
  card (latest line) over the recent-history lines.
- Player popup: `NovaState.assistantLine` (set by every `narrate()`,
  auto-clears after 6.5 s) renders the card bottom-left in both player
  surfaces, suppressed while a panel or the stall card owns the screen.
- The brain stays `FinderNarrator` \u2014 a local rotating template bank,
  deliberately not a downloaded LLM: TV sticks lack the RAM for one,
  the model file alone is 1 GB+, and a native inference stack is a
  build risk this project can't verify blind. The swap point is one
  file (`FinderNarrator`) behind the existing `activityListener`.

Mobile Sources sheet "stuck at peek" fixed: `ModalBottomSheet` now
starts `SheetValue.Expanded` with `skipPartiallyExpanded = true`
instead of settling at the partially-expanded anchor with the list
below the fold.


## 25. Chooser fallback + seek-restart ownership (correction, Dec 2026)

Two player bugs reported from device:

- **Sources panel "None available" while playing.** The category
  chooser's empty-category fallback pointed the wrong way:
  `showServers = if (wanted) serverCount > 0 else addonCount > 0` \u2014
  picking Addons when only servers exist filtered to an empty addon
  list. Fixed in all four sheets/panels: an empty wanted category
  falls back to the other side (`else addonCount == 0`).
- **Some sources restart on skip.** Hosts that ignore HTTP Range
  (answer 200 to a Range request) restart the playhead on seek. The
  probe now records `rangeHonoured` (206 or not) and seeds cross-title
  seek memory in `HostHealth`; `ServerEngine.seekable` consults it, so
  the skip ladder (buffered-only seek / source switch at target /
  double-speed hop) engages on the FIRST skip. The in-player seek
  learner also changed from one check at 1.5 s (which silently skipped
  judgement whenever the seek was still buffering, so nothing was ever
  learned) to polling until ready+playing within a 9 s window, with
  recovery: a detected restart switches at the target instead of
  stranding the viewer at zero.


## 26. SeekEngine + continuous probing (correction, Dec 2026)

- **SeekEngine** (`player/engine/SeekEngine.kt`): seek decisions split
  out of NovaPlayer/ServerEngine into a dedicated pure engine \u2014
  per-host seekability memory (session verdicts, then probe-seeded
  HostHealth), the skipping ladder as a sealed `Decision` (SeekTo /
  SwitchTo / FastForward / Notice), seek adjudication and restart
  recovery. NovaPlayer executes decisions; ServerEngine no longer
  owns seekability. Unit-tested in SeekEngineTest.
- **Details showing "1 server + 9 addons":** probing ran only twice
  per resolve (after addons, at the end), so late-arriving server
  streams (websites/native directs are the slow producers) stayed
  unprobed and the working-set filter hid them. `publish()` now kicks
  a capped continuous probing loop (3 rounds \u00d7 16) as sources land,
  and the sheet cap rose 24 \u2192 48. Per-title server counts remain
  bounded by what actually serves that title (\u22644 native provider
  successes + website hits + directs) \u2014 the 265-domain registry is
  the routing table those streams are extracted through, not 265
  sources per title.


## 27. Dropdown-player sites (wlext.is/series/consuelo) (correction, Dec 2026)

Reported: pasting a wlext.is series page extracted zero servers. The
page itself confirms servers exist \u2014 its own text describes a server
dropdown ("Select Value in the drop down menu with no player... use the
red button to request re-upload", i.e. multiple backup players). The
extraction chain missed them because Dooplay-style selectors only
materialise the player iframe after a `change` event: no iframe in
static HTML for parseWatch to find, and the WebView click script never
touched <select> elements.

Fixes:

- Static sweep stage in `WebsiteFinder.resolveMedia`:
  `sweepEmbedUrls` scans the whole document for absolute URLs the
  hoster table/registry supports (option values, JS config objects,
  data-* attributes) and enqueues them as embeds. Pure and
  unit-tested (WebsiteSweepTest) with a Dooplay-style fixture.
- WebView sniffer CLICK_SCRIPT now drives <select> dropdowns (pick
  first valued option, dispatch input+change, call onchange) and
  harvests option values into the embed list directly, so ajax-loaded
  players surface on the next poll.

## 28. Servers always listed + assistant reads every process (Dec 2026)

Correction round after "back to full addons" and the wlext.is sweep
shipping with a mangled regex line (run 51236062865 failed nova-tests
compile only; assembles were green):

- ABS_URL in WebsiteFinder rewritten by construction (the compile
  blocker): `Regex("https?://[^\\s\"'<>]+")` verified char-by-char.
- `SourceEngine.shownStreams`: server-tier streams are now ALWAYS in
  the shown list, probed or not — probing ranks, the viewer chooses.
  Working addons fill remaining room; probe-failed addons stay hidden
  (dead addons are noise). New tier test pins this.
- Player panels (TV + mobile) default to the Servers category whenever
  servers exist; detail sheets already did.
- Assistant upgraded from narrator to Q&A:
  - `AssistantMemory` (finder/): bounded 200-event ring of every
    process/action — ACTIVITY (narrator lines), RESOLVE, PLAY, SWITCH,
    FAIL, STALL, LOCK, REMOVE, ASK. Recorded by SourceEngine activity,
    NovaPlayer (switch/fail/stall/lock), ViewModel (resolve/play/
    removals/questions).
  - `AssistantBrain`: pure local answers from memory + live board —
    diagnostics (counts, last resolve, recent failures), missing-server
    explanation, suggestions, plot (catalogue overview), wiring
    explainer, buffering recap. Same honesty rule as FinderNarrator;
    swap point for a future on-device model is `answer()`/`greeting()`.
  - UI: AssistantCard gains an "Ask Nova" affordance (clickable Surface
    on TV, clickable row on mobile) in Sources Activity; new
    AssistantSheet (TV centred panel, mobile ModalBottomSheet) with
    history, quick-question chips, and a text field. BACK closes the
    sheet first on both flavours. Unit-tested (AssistantBrainTest).

## 29. Crash capture + diagnostics, chooser latch fix (Dec 2026)

- `CrashLog` (data/repo): NovaApplication installs an uncaught-exception
  handler FIRST in onCreate. Every crash is written to
  filesDir/crashes/crash_<ts>.txt (newest 5 kept) before the previous
  handler runs, so traces survive restarts. Format/parse/fullText are
  pure and unit-tested (CrashLogTest).
- Sources -> Diagnostics (TV + mobile, after Activity): crash count,
  latest summary + time + thread, stack trace excerpt, older crash
  lines, "Copy crash log" button (clipboard). Loaded via
  `NovaViewModel.refreshCrashes()` into `NovaState.crashes`.
- AssistantBrain diagnostics now quotes the last persisted crash
  (AssistantContext.lastCrash, fed from state.crashes).
- Chooser latch fix (the "addons took over again" root cause):
  `pickedCategory` was `rememberSaveable` UNKEYED in all four lists, so
  picking Addons once latched for every later title/session. Now keyed:
  detail sheets by `streamId`, player panels by the queue-head source
  URL. Every title/playback opens on Servers when servers exist;
  switching inside the sheet still works. Dual Audio entry still opens
  on the addon lanes by design.

## 30. Servers arrive late fix: early native emission (Dec 2026)

Screenshot diagnosis (mobile sheet, Dual Audio entry, mid-sweep): a
wall of one addon's files, no chooser, resolving spinner still on.
Root cause in SourceEngine: the native auto-import launch ran in
parallel but only PERSISTED directs; the streams entered the snapshot
via the direct tier AFTER the whole producer scope joined on the
slowest producer (website searches / finders, up to ~30s). Addons
publish in <1s, so the sheet spent its first seconds looking like
"full addons" and the chooser (needs serverCount > 0) didn't exist yet.

- `importNativeProviders(request, onImported)`: each provider's
  directs are handed out the moment they land. The auto-import launch
  maps them via directStream into state and publishes immediately.
  The post-scope direct tier re-emits the same streams; state.add
  dedupes by url|headers, so no duplicates.
- Detail sheets (TV + mobile): the Servers/Addons chooser now renders
  while resolving too (empty side disabled with its live count), so
  servers are visibly coming and the sheet flips to them on arrival.
  When a sweep finishes with zero servers, an honest note says so
  ("No server sources for this title - addons only...") instead of
  silence that reads as hiding.

## 31. Callable servers: parallel import, cap removed, 22 providers (Dec 2026)

Clarification the user keeps (rightly) pushing on: the 265-domain
ServerRegistry entries are embed FILE HOSTS (VOE, Streamtape, ...).
A file host cannot be "called" for a title - its files have opaque
upload IDs, no TMDB lookup exists. The registry is the routing table
the extractor uses when a page points at one of those hosts. The
servers that CAN be called per title are the TMDB-id-addressable
embed providers whose URL is synthesized from the TMDB id.

Two real defects kept that callable set small in practice:
- importNativeProviders ran SEQUENTIALLY with a 4-success cap: one
  slow provider (20s WebView-sniff fallback) burned the 30s budget
  before later providers were even tried; titles often ended with
  0-1 native servers.
- The provider list had only the original 10.

Fixes:
- Parallel import: all offered providers extract concurrently
  (Semaphore(4) permits; WebView-sniff fallbacks bounded), results
  consumed from a Channel in COMPLETION order and handed out via
  onImported as they land. Success cap removed - every provider
  that answers becomes a source. Narrator summary unchanged.
- 12 more verified TMDB-id providers (formats from the
  tmdb-embed-providers registry + vidfun provider table, Dec 2026):
  VidSrc.pm, VidSrc.to, 2Embed.skin, Videasy, VidCore, VidSrcMe,
  VidFast.vc, Nontongo, AutoEmbed.co, MoviesAPI, Frembed,
  AutoEmbed.cc. NativeServers.ALL is now 22; the existing health
  sweep (homepage GET; any HTTP response incl. 403 counts alive;
  two dead sweeps remove) disposes of any that die.
- Per-title server ceiling is now bounded by how many of the 22
  actually answer + extract (plus website/findings tier), not by a
  hardcoded 4.

## 32. "Sweep servers" on-demand re-check (Dec 2026)

Answering "aren't you adding a sweeper to check the 200+ embeds when
I click Sources?": a sweep over the 265 registry hosts per title is
not possible - file hosts have no title lookup (opaque upload IDs);
they only enter via extraction routing when a page points at their
file. What CAN be swept per title is the callable set: the 22
TMDB-addressable providers + saved websites. That sweep already runs
automatically at resolve; new in this section: a "Sweep servers"
button in the detail Sources sheet (TV + mobile, shown when not
resolving) that re-runs it on demand via TitleRequest.refreshNative,
which bypasses the already-imported skip so providers that were down
(or newly added) get retried, streaming results back in through the
usual publish path.

## 33. Instant catalogue-ID -> server linking (Dec 2026)

User ask: "link catalogue IDs with the servers so they instantly
show up as sources." The link already existed as persisted directs
keyed by title, but three defects kept it from feeling instant:

- Emission waited for the whole producer scope to join (post-scope
  directs tier): even fully-linked titles showed servers only after
  the slowest finder/website producer finished. FIX: step-0 launch
  inside the scope publishes persisted directs FIRST, before any
  network producer; post-scope tier removed (auto-import callback +
  step 0 cover both fresh and cached directs).
- directKey used raw meta.id when moviedbId was null, so "tmdb:95479"
  and 95479 (same title, different addon rows) missed each other's
  cache. FIX: TMDB-first keying (moviedbId, else id minus "tmdb:" ·
  prefix). One-time re-import for titles cached under the old form.
- Missing TMDB id returned 0 silently (kitsu/imdb-only catalogue
  rows): the sheet showed addons with no explanation. FIX: narrates
  the reason into Activity (and thus the assistant's diagnostics).

First-ever link for a title still takes extraction time (seconds,
parallel across 22 providers, streamed in completion order); every
revisit is instant from the persisted link. True first-open
zero-latency would require synthetic embed-URL entries + extract-on-
play in the player - a larger refactor, not taken here.

## 34. Research: how existing projects link TMDB ids to streams (Dec 2026)

Reviewed: hiwa1do/movies (MIT, Bun server scraping ~15 embed
providers per TMDB id), vidfun (parallel scrape + 10min cache +
iframe fallback), Astralchemist/tmdb-embed-providers (provider
registry/probe), MediaFusion (MIT - debrid/torrent aggregation,
different problem; Nova excludes torrents by design), AIOStreams
(AGPL - dedupe/sort patterns only), MoonGetter/MediaFlow (extractor
registries, already adopted in sections 15/20).

hiwa1do/movies scrapeAll() is the closest working model of Nova's
import leg: all providers in parallel, per-provider timeout 15s,
hard deadline 18s, 6s grace after first live stream (stragglers
settle into cache), and - key pattern - every extracted URL is
liveness-checked (master -> media playlist -> first segment
>=1024 bytes, HTML/1x1-PNG swaps rejected) BEFORE it is returned or
cached (20min in-memory cache in their route). vidfun independently
uses the same shape (parallel scrape, TTL cache).

Adopted into Nova this round:
- Verify-before-persist: importNativeProviders probes each
  extracted stream (StreamProbe.probeAll - 200 + media flow, HTML
  rejected) and only verified links are persisted/emitted. Dead
  hosts no longer poison a title's cache forever.
- DirectSource.createdAt (epoch ms, 0 on legacy entries) +
  restamping on re-import; links older than LINK_REFRESH_MS (7d,
  legacy 0 counts stale) auto-refresh during resolve
  (stale-while-revalidate; manual Sweep button still forces).
- NATIVE_PARALLEL 4 -> 8 (hiwa1do starts all providers at once;
  Nova's WebView-sniff fallbacks justify a bound, and the website
  tier already fans out wider).

Deferred protocol candidates from hiwa1do's registry: VidPrime
(/api/vidora/v1/... with x-player-key header - easy protocol add),
VidZee (WASM-encrypted responses - same hard class as FlixCloud
WASM-KDF), VidNest (rotating secret discovery), XPass (AES-GCM +
rotating build id). Their embed-page URL forms can be added as
NativeProvider entries only once a matching on-device extractor
exists; entries alone would extract empty.

## 35. Crash diagnostics wired into the UI surface (Dec 2026)

The section-29 Diagnostics section existed but was buried in
Sources and only refreshed when Sources opened. Now:
- Startup: NovaViewModel.init calls refreshCrashes(); state carries
  crashBanner (newest crash newer than the persisted
  "crash_seen_at" marker in nova_diag prefs).
- Crash banner (TV top-center card, mobile top card): "Nova crashed
  last time" + summary/time, [View crash report] [Dismiss]. TV
  requests D-pad focus on the button. Dismiss stamps the seen
  marker; the banner returns only on the NEXT crash.
- View jumps to Sources with focusDiagnostics set; both Sources
  screens auto-expand the Diagnostics section and consume the flag.
- Settings gains a "Crash reports" row (TV row 10 of 10, mobile)
  showing None / "N kept", jumping to the same expanded section.
  Mobile wrappers clear the local More/downloads overlays so the
  route change actually lands on Sources.

---

## 34. Existing-project adoption: verify-before-persist, timestamped links, 7-day refresh (§34)

Adopted from patterns in maintained TMDB-ID→m3u8 provider projects (hiwa1do/movies
MIT and peers), audited against Nova's own architecture:

- **Verify extracted links before persisting.** Nova used to save native-import
  directs straight from extraction. Now `importNativeProviders` probes results
  and only `ProbeResult.ok` links are persisted/emitted as servers (same liveness
  gate as website extraction). Tune: extracted JSON/HTML/1x1-segment swaps are
  rejected by the probe gate already in place.
- **Timestamped links + stale refresh.** `DirectSource.createdAt` (restamped on
  every `addDirectSources`), `LINK_REFRESH_MS = 7 days`: the auto-import re-runs
  when a title has no links or every link is older than the window (legacy
  `createdAt = 0` counts stale, so upgraded titles refresh once).
- **Parallel extraction budget.** `NATIVE_PARALLEL` 4→8: same cap, twice as fast
  against slower resolvers; probes then filter the dead.
- Adopted: verify-before-persist, 7-day link freshness, higher parallelism.
  Explicitly NOT adopted: hiwa1do's per-provider scraping implementations
  (VidZee WASM-decrypt, VidNest rotating secrets, XPass AES-GCM) — harder classes;
  their VidPrime simple-API protocol is a candidate add. Nova's 22 callable
  providers + 265-domain registry stay the only callable surface.

## 35. Crash diagnostics wired into the UI (§35)

The crash logger used to be invisible unless you opened Sources → Diagnostics
(or asked the assistant): persisted crashes never announced themselves. Wired:

- `NovaViewModel` loads persisted crashes at init (`refreshCrashes`); the
  newest crash newer than the last-seen marker (`nova_diag` prefs,
  `crash_seen_at`) raises `crashBanner`.
- TV: top-centre banner card (580dp, focus-requested) with **View** (jumps to
  Sources → Diagnostics, auto-expanded) and **Dismiss** (stamps the marker —
  the banner returns only on the NEXT crash). Mobile: top card with the same
  actions (Material3).
- Settings entry both flavours: "Crash reports" row with the kept count
  (TV row 10/10; mobile beside the existing rows).

## 36. Crash triage: obfuscated NPE during cancellation; mapping retention + breadcrumbs (§36)

User pasted a report: three identical `NullPointerException` —
`Attempt to invoke virtual method 'Object b9.n.getValue()' on a null object
reference` — on DefaultDispatcher IO workers, each suppressed under a
`[t1{Cancelling}@…, Dispatchers.IO]` cancellation. The receiver `b9.n` is a
Kotlin `getValue()` holder (delegated property / StateFlow read) in an
R8-obfuscated release build with no retained mapping, so the frames
(`r8.o3.o → h9.a.p → aa.m0.run → g8.p.run → ha.j.run → ha.a.run`) did not
resolve.

Ruled out as already thread-safe: `StreamProbe.cache` (`ConcurrentHashMap`),
`HostHealth` (synchronized, CHM seekable hosts), `ServerPool` data (lock),
`EngineState.probe()` (synchronized snapshot). The pattern that matches —
background loops on `Dispatchers.IO` reading `pool.state.value` and
`runCatching` swallowing cancellation — was hardened:

- Publish probe loop and pool-fill loop now rethrow `CancellationException`
  promptly instead of swallowing it via `runCatching` and doing further work
  on a cancelled coroutine.
- Crashes now append **breadcrumb context**: the last 20 assistant actions at
  crash time (`CrashLog.contextSupplier`, wired in `NovaApplication`), so the
  next report names what the app was doing when it died.
- CI uploads the release **R8 mapping files** (`nova-tv-release-mapping`,
  `nova-mobile-release-mapping` artifacts) so future obfuscated stacks
  deobfuscate exactly.

If the crash recurs with the mapping + breadcrumbs, it can be pinpointed to
the line and fixed precisely instead of by hardening guesses.

## 37. Title-check linking: light gate, all-provider parallel import (§37)

User report: "server probing/keying still taking too long... even after 60-120
seconds VidLink is still the only source." Three compounding causes found in
`importNativeProviders`, all fixed:

1. **The heavy probe gated emission (§34's verify-before-persist, mis-tuned).**
   Every extracted link had to pass the full 256 kB bandwidth probe (4 s
   first-byte budget) before it could appear or persist. Any CDN slower than
   four seconds to first byte — common on mobile links — silently vanished, and
   the consume loop blocked on each probe before looking at the next provider.
   → Replaced with `StreamProbe.lightCheck`: one short ranged read (≤4 kB,
   2.5 s timeout) whose only job is "does this serve media" — the hiwa1do
   pattern as actually implemented upstream. Only a clearly-not-media answer
   (HTML/JSON-error swap, 404/410) drops a link; timeouts/403/5xx ship anyway
   (the provider minted the URL for this exact TMDB id — that IS the title
   check) and playback failover + HostHealth sort out the dead ones. Checks run
   per-provider in parallel, outside the receive loop; drops are narrated.
2. **Gate starvation.** 22 providers behind an 8-wide semaphore, no timeout on
   the host-extractor/provider-protocol paths, and a 30 s overall budget: one
   hung extractor held its slot until the budget cancelled everything —
   providers 9-22 often never started. → `NATIVE_PARALLEL` 8→16, per-provider
   15 s deadline on every extraction path, overall budget 30 s→60 s (safety
   net only; normal completion is bounded by the per-provider cap).
3. **Dead-mark exclusion.** `effectiveNativeProviders()` silently dropped
   providers the 3-day homepage health sweep had marked dead (two failed 6 s
   homepage GETs). Homepages are the most bot-defended page a provider has; the
   mark said nothing about its embed endpoint. → Import now asks every
   non-removed provider (alive ones first), and a provider that serves a real
   stream is revived (`reviveNativeProvider` clears the mark + strikes).

Net effect: first servers land in ~1-3 s (extraction-bound, as they should
be), the full set within ~15-20 s worst case, and nothing the providers
hand over is hidden by a benchmark.

## 38. Startup crash root-caused (init-order lazy race); emit-on-extraction title check (§38)

**The recurring obfuscated NPE is root-caused.** `b9.n.getValue()` on a null
receiver, on DefaultDispatcher IO workers, suppressed under
`[t1{Cancelling}@..., Dispatchers.IO]`, intermittent, and gone after a few
launches. `NovaViewModel.diagPrefs` was declared at line 785 — over 500 lines
*after* the `init` block (line 249). Kotlin runs property initializers and
init blocks in textual order, so `init` executed (and launched
`refreshCrashes()` on `Dispatchers.IO`, which reads `diagPrefs`) while the
lazy delegate field was still null. When the IO coroutine won the race to
its first `diagPrefs` read, the generated `delegate.getValue()` dereferenced
null. Cold starts widen the window (class loading + disk); warm starts lose
it — hence "crashes, then stops after the 3rd click". The empty Settings
path was the same story: crashes fired during startup, before the assistant
memory (crash breadcrumbs, §36) had recorded anything. Fix: `diagPrefs`
moved above the init block, with a comment pinning the ordering constraint.
Full audit of the same pattern elsewhere: DownloadManager, Discovery, Pool
and RoundLog all declare their fields before their init blocks; NovaDns's
lazy delegates are only read post-clinit through functions; the VM's
`refresh()` touches constructor params and `_state` (line 229, before init).

**Title check = extraction success, emitted immediately.** §37 still made a
provider's servers wait for its light check. Now `onImported` fires the
moment extraction lands — the provider minted that URL for this exact TMDB
id, which is the confirmation the viewer asked for. The light check runs
alongside and only *retracts* a source whose answer is clearly not media
(HTML/JSON swap, 404) via the new `onRetracted` callback +
`EngineState.retract`; persistence still requires a non-DEAD verdict, so the
step-0 cache stays clean. `NATIVE_PARALLEL` 16->22 (every provider at once).

**The 265 "servers" are embed hosts, and the UI now says so.** The registry
domains (VOE, StreamWish, Doodstream, ...) are file hosts identified by
opaque upload IDs — there is no query like "do you have TMDB 12345?" to
send them, which is why they can never be per-title sources. They are the
routing table `HosterExtractors` uses when a *website page* embeds one.
Sources sections renamed "Embed servers" -> "Embed hosts" (TV + mobile)
with an explanatory caption, so the count stops promising 265 usable
per-title servers. Per-title server sources = the 22 TMDB-addressable
providers + the user's own saved websites, as before.

**Mappings now commit to the repo.** Artifact zip downloads are unreachable
from some environments (blob storage EOF), so the bot log step also copies
`mapping-tv.txt` / `mapping-mobile.txt` into `artifacts/nova-build/`. Any
future release stack retraces exactly from the branch tip.

## 39. Embed hosts hidden; FMHY built-in sites wired as real sources (§39)

Per viewer direction, reversing the §20 decision to surface the 265-domain
registry as "servers":

- **Embed hosts section removed** from Sources (TV + mobile). The registry
  still routes extraction internally (`HosterExtractors.hostOf`) and its
  health/disposal state still lives in LibraryStore — it is simply no
  longer presented as a list of usable sources, because file hosts with
  opaque upload IDs cannot be queried per title.
- **FMHY built-in sites restored, curated.** `BuiltInWebsites` (deleted in
  §20 along with its 693-entry raw FMHY dump) returns as a top-25 selection
  in FMHY quality order, mirrors deduped: BingeBox, Vumeto, 7Movies,
  Catflix, PopcornMovies, Atlantic, fprime, ShuttleTV, SweetFox, 111flix,
  FlyStream, CineLite, Vivarium, Sinya, ArrowTV, Cinezo, Flikhub, Cinejoy,
  Movy, Cuebox, Rivestream, CorsFlix, Flixer, RIVO, HDToday. These are
  real index sites: the engine searches them by title on every resolve
  (templates derived at search time, as for saved sites) and extracts
  media from matched watch pages.
- **Lifecycle** (the proven pre-§20 design, current plumbing): LibraryStore
  keeps user sites (`_userWebsites`, persisted as before) separate from
  built-ins; the engine-facing `websites` flow is their merge, minus
  tombstoned built-ins (`KEY_BUILTIN_REMOVED`, by host key) and minus any
  built-in the viewer added themselves (shadowing). Sources gains a
  "Built-in sites" section with per-site Remove (TV + mobile). Resolves
  search user sites plus up to `MAX_BUILTIN_SEARCH = 20` built-ins
  (`searchableWebsites()`), so fan-out stays bounded; catalogue search
  keeps its own 12-site cap on the same list.

## 40. Full FMHY built-in list (678 sites) + health sweep + selection/player caps raised (§40)

Viewer direction: maximise sources/servers; 25 built-ins insufficient, and
source selection/player must be adjusted to match.

- **Full FMHY list restored** (the pre-§20 catalogue, regenerated from git
  history): 678 sites after dropping status-page links and same-host
  duplicates, FMHY quality order preserved. `BuiltInWebsites` carries them;
  `BuiltInHealth` (also restored) sweeps homepages every 3 days
  (16-way parallel, 6 s/host): any HTTP response = alive, two consecutive
  dead sweeps = dead-marked and excluded from search/UI until a later sweep
  or a successful serve revives it (`reviveBuiltinSite`, called by the
  engine whenever a built-in yields streams for a title — same pattern as
  native-provider revival in §37).
- **Searchable slice raised and rotated.** `searchableWebsites(titleKey)`:
  user sites + up to 60 alive built-ins per title — the FMHY top 24 always,
  plus a 36-site window rotating by title-key hash through the long tail,
  so different titles sweep different parts of the catalogue instead of
  only the head. Catalogue free-text search keeps its 12-site cap (head
  slice). Per-site work stays bounded by `SITE_BUDGET_MS` (25 s) and sites
  stream results in as they land.
- **Selection/player caps adjusted to match.** `MAX_SHOWN` 48 -> 144: the
  chooser sheet and the playback queue both feed from the snapshot's
  `shownStreams` (servers always first), so website/built-in servers now
  actually reach the picker and the failover queue instead of being
  truncated behind addons. Late-arriving website servers already jump
  directly behind the playing source (`NovaPlayer.appendSources`,
  server-first insert with tried-index remap) — unchanged, now with far
  more arrivals to work with. Assistant site counts include built-ins.
- **Sources UI** lists active built-ins with the 25-row peek + "Show all"
  pattern (TV + mobile) and notes the auto-expiry of dead sites.

## 41. Dedicated built-in-site engine (10 at a time); addon-count latch; faster probes (§41)

Viewer direction: the 678 FMHY sites must land in the server category and
appear fast; addons keep fluctuating in number; import a dedicated
multithreaded engine for the sites and wire it through the UI.

- **`BuiltinSiteEngine`** (`finder/website/BuiltinSiteEngine.kt`): searches
  the built-in sites (user sites ride the same path) with a site-level
  semaphore of 10 — ten site searches in flight, the rest queued in list
  order (user sites, then the FMHY top 24, then the rotating tail slice).
  Bounding concurrency at the site level, not the shared OkHttp dispatcher,
  keeps each site's internal page fetches predictable. Results emit per
  site the moment it finishes; the resolve leg is now one producer tracked
  as "Websites" instead of up to 60 per-site labels churning the running
  list. Classification verified: WebsiteFinder tags every website-found
  stream `bingeGroup = "website:<host>"`, and `Stream.isWebsiteServer` is
  exactly that prefix — built-in hits are server-tier in the chooser,
  ranking and playback queue with no special-casing.
- **Addon counts no longer fluctuate.** Root cause: the working-set filter
  hid probe-failed addons as soon as any probe landed, so addons vanished
  (and reappeared on later arrivals) while probing settled. `EngineState`
  now latches shown membership (`everShown`): once a source is listed in a
  resolve it stays listed for that resolve — counts only grow. Servers were
  already always-listed; this extends the same stability to addons. Rank
  order can still settle as probes land; membership cannot shrink.
- **Probes faster:** StreamProbe concurrency 6 -> 10, so the top-candidate
  probe rounds that feed ranking (and, pre-latch, addon visibility) settle
  sooner.

## 42. Servers-only edition (2.0.0-servers) - forked from 26ea5db (section 41)

A completely separate flavour: **no addon-based sources anywhere** - internals
or UI. Sources are servers only: linked/pasted directs, the 22 native
providers, and user + FMHY built-in websites via BuiltinSiteEngine.

- Removed from SourceEngine.resolve(): the installed-addon leg
  (CatalogRepository.loadStreams), the ZeroPlay/Stremio finder legs
  (discover/verifyInto), the Title-finder pool leg and the scramble fallback.
  warmUp/syncPoolFill/fillPool machinery deleted; the 3000-slot ServerPool is
  no longer constructed in NovaApplication.
- CatalogRepository.installDefaults: saved addon URLs are never loaded
  (the Cinemeta/OpenSubtitles metadata defaults still install for catalogue).
- ViewModel: toggleFinder/runFinder/removeAddon and the pool
  scramble/fill/revert actions (plus pool seeding/collect) removed.
- UI: Finders, Server pool and Addons sections removed from TV + mobile
  Sources; the Servers/Addons category logic removed from NovaDetail,
  MobileDetail and PlayerSurface - one server list, always.
- Speed: BuiltinSiteEngine SITE_PARALLELISM 10 -> 50; searchable website
  slice 60 -> 120 per title (head 24 -> 32); OkHttp Dispatcher raised to
  256 requests / 20 per host so parallel search is not queued behind the
  default 64-request cap. Target: ~50 site searches per 4-5s round.
- Identity: app_name "Nova Servers", versionName 2.0.0-servers,
  versionCode 200, red launcher icons + TV banner.
- Fork point: the pre-edition tree is commit 26ea5db (section 41); branch
  the full edition from there.

## 43. Website-server audit: why servers never appeared (fix on the servers-only edition)

Traced the full chain for the 678 built-in sites (screenshot evidence: one
native server, zero website servers). Display/probe/health were innocent:
shownStreams always lists the server tier, classifyStream passes
extensionless CDN links, BuiltInHealth counts any HTTP answer as alive, and
searchableWebsites really returns its slice. Servers died upstream in
WebsiteFinder:

1. Embed-extraction gate: an embed page was fetched first with no Referer;
   a 403 discarded the embed without ever calling its extractor. Fix:
   extractor-first for embeds with the watch page as referer, and
   fetchDocument now sends Referer on embed fetches.
2. Static-only search: bot-walled or JS-search sites never produced a
   match; the WebView sniffer was wired only to watch pages. Fix: the
   homepage fetch now runs in parallel with the common-template search
   wave, and a sub-80 static result triggers one WebView visit to the
   standard search URL whose rendered links are scored like static ones.
3. Budget starvation: one 25s timeout wrapped search + episode hunt +
   extraction + sniff, cancelling slow-but-working sites. Fix: 50s site
   budget, 6s per-document timeout, up to 8 BFS pages.
4. Episode landing: when the episode hunt missed, extraction ran on the
   series page only. Fix: guessed episode URLs now go through extraction
   directly as a fallback. Failure points now log to NovaFinder logcat.

## 44. Speed-to-first-source: web-search discovery, parallel embed racing (servers-only edition)

Problem (device evidence: Black Clover sheet stuck on "Searching"): nothing
emits until a full site pipeline completes, the 120-site slice is searched
blind, embeds crack one at a time, and the episode hunt burned sequential
6s fetches probing guesses. Browsers and existing projects (CloudStream,
AIOStreams/Comet, Sora/Elm modules) instead stream per-source answers and
let a search engine find candidate pages first.

- WebsiteFinder.searchWebForTitle: DuckDuckGo Lite (uddg unwrap), Bing
  fallback; raw result URLs returned for scoring/host-matching.
- SourceEngine websites leg: discovery capped at 4s; sites matching result
  hosts jump the queue; exact title-page hits (score >= 80 on a known site)
  extract directly via findOnDirectLink in parallel with the slice search.
  Whole leg capped at 45s - partial results stay, late sites drop.
- resolveMedia races embed extraction (extractors + providers) across the
  watch page's embeds with first-result-wins; queue path remains fallback.
- resolveEpisode no longer probe-fetches guessed episode URLs; guesses go
  straight through extraction. Native budgets tightened (10s/provider,
  30s sweep) so resolves finish sooner.

## 45. Compile fix for section 44

HosterExtractors.extract and ProviderExtractors.extract return different
result types (both expose url+referer); the parallel embed race now maps
both into ResolvedMedia explicitly instead of concatenating the lists.

## 46. Zero-servers hardening: exception-proof legs, sniff promotion, WP-JSON search, intact-page WebView sources

Device evidence: FROM resolved to zero sources on the section 44 build.
Audit found the discovery leg could be poisoned by a single throwing
direct-link extraction (launch child cancelling the shared scope), and
several extractor calls in resolveMedia could throw whole-page results
away. Outside patterns adopted (CloudStream extractor discipline, Sora
host WebView networking, generic HTML -> WebView-sniff chains):

- Every extractor/provider call in resolveMedia and every direct-link
  launch in the websites leg is failure-isolated (runCatching/fold); the
  parallel embed race always sends a result per candidate.
- Leg diagnostics narrate into Activity: sites searched, web hits,
  servers linked - a silent zero is now impossible to miss.
- Sniff promotion: when static stages extract nothing from a watch page,
  the WebView sniffer (with server clicks) runs immediately and its
  embeds go through the extractors, instead of waiting for BFS burnout.
- WP-JSON search wave: WordPress/Dooplay sites answer
  /wp-json/wp/v2/search even when their HTML search is JS-driven.
- Intact-page fallback: a matched title whose media cannot be extracted
  is still listed as a webpage:<host> source and plays the site's own
  player in WebPlayerActivity (WebView), instead of vanishing.
- Native provider timeout restored to 15s (10s cut slow-but-working
  providers such as VidLink-class chains).

## 47. Site-catalogue rules landed (engine prerequisite)

- Server `<option>` dropdown values are now recognised as embeds in
  `WebsiteRules.parseWatch` (embedScore >= 40), so select-only server
  lists (the wlext.is shape) yield their hosts without a browser.
- POST search forms are included in the learnt search templates
  (previously GET forms only), so CSRF/form-post search pages are in
  reach of the template wave.
- New structured parsers: `EpisodeLink` + `parseEpisodeLinks`
  (explicit season/episode labels; bare-number lists need >= 3 items)
  and `parseSeasonLinks`, ready for the structured episode traversal
  in WebsiteFinder. The Finder-side traversal itself (site episode
  list first, guessed URLs only as a last resort) is the next step;
  today `resolveEpisode` + extraction guesses remain the behaviour.

## 48. Plugin Engine: the whole fleet as parallel projects

Research direction (Dec 2026): instead of five hand-fixed legs, every
source project Nova knows is one plugin, and one engine runs them all
in parallel — the pattern proven by the ecosystems that already work
this way: Nuvio (QuickJS `getStreams(tmdbId, type, s, e)` plugins,
one manifest repo installing 66 providers at once), AIOStreams
(meta-addon fan-out with a Dynamic exit condition), Kodi (scraper
packs updated apart from their hosts, ResolveURL as the separate
extractor layer), CloudStream (repo manifests of `.cs3` extensions,
global search across every installed provider) and SkyStream
(one host loading several plugin formats side by side). Sora/Luna
was rejected as an engine model: 148 modules install in one tap but
search still picks a single module at a time — install-many without
parallel results. AniYomi passes the test (global search across all
installed extension sources) but is anime-only.

Built in `finder/plugin/PluginEngine.kt`:

- Contract: `NovaPlugin.getStreams(PluginRequest) -> List<Stream>`
  (TMDB id + title/year/season/episode + the site `Query`), never
  throws, `[]` on failure. The engine isolates failures again, so
  one bad project can never sink a run.
- Runner: bounded semaphore gate (50 sites / 22 natives / 12 search
  sites), per-plugin timeout that starts when the plugin's turn on
  the gate begins (queued plugins are never pre-timed-out), hits
  emitted in completion order the moment each plugin answers.
- Dynamic exit (AIOStreams-style): `dynamicExit(streams, elapsed)`
  stops the wait early once enough has landed. The Details legs pass
  no exit condition — maximum servers still wins there; first-server
  latency is handled by emission order, not by stopping early.
- Registry: `site:<host>` plugins for every active built-in/user
  site (678 FMHY entries pre-installed at once), `native:<id>`
  plugins for all 22 TMDB-addressable servers, and ad-hoc
  `direct:<host>:<hash>` plugins for exact title pages surfaced by
  web search. Fleet exports as a CloudStream-style `repo.json`
  manifest (`PluginRegistry.manifestJson`, `SourceEngine.pluginManifestJson()`).
- Toggles: `LibraryStore.isPluginDisabled/setPluginEnabled` persisted
  by plugin id; every leg filters disabled plugins. Site/native
  *removal* keeps its existing tombstones underneath.

Wiring (sources for the Details tab, TV + mobile):

- `SourceEngine.resolve` websites leg now builds SitePlugins for the
  searched slice (web-search hits boosted to the front as before)
  plus DirectLinkPlugins for exact hits, runs them through the
  engine, and publishes each hit into the same `SourceSnapshot`
  flow the Details sheet already renders — live, in arrival order,
  under the existing 45s leg budget. Activity narrates the installed
  fleet size and how many plugins are running.
- `importNativeProviders` is rebuilt on the engine: each native
  server is a `NativeStreamPlugin` (TMDB embed synthesis inside,
  `extractNativeUrl` extractor chain behind it). The §46/§38
  contract is preserved verbatim: emit on extraction, light-check
  alongside, retract only clearly-not-media, persist survivors.
  One improvement: streams the direct-stream classifier rejects are
  filtered before emit instead of after.
- `searchWebsites` (free-text catalogue search) runs its site
  plugins through the same engine under its 12s budget.
- `BuiltinSiteEngine` is superseded by the engine for these legs
  (kept in tree; no longer called from SourceEngine).

Not yet: loading external `.js`/`.cs3` plugin files at runtime (the
registry is Kotlin-native today; the manifest format is the seam a
JS loader would plug into), a settings screen for the 700 toggles
(per-plugin state already persists), and the §47 structured Finder
traversal noted above. Unit coverage: `PluginEngineTest`
(arrival order, failure isolation, per-plugin timeout, Dynamic
exit, registry/manifest).

## 49. Automatic source options (12-server failover) + live engine proof

**The ask (2026-12-23):** "make the 12 servers automatic options a user can use,
switching from source to source if the title doesn't exist on it" + "run a test on
your own engine using GitHub actions to see if it does what you wired it to do."

**§49 failover (NovaPlayer.kt + SourceFailoverPolicy.kt):** hard failures (player
error / startup timeout — the title is not on this server, its link is dead, it
never answers) now move to the next untried source AUTOMATICALLY, up to
`MAX_AUTO_FAILOVER_OPTIONS = 12`, each switch announced ("Source N doesn't have
this title — trying source M of K (auto n/12)"), resuming at the same position.
Past 12 the failure surfaces with "12 automatic servers tried — pick another
source" and every remaining source stays one tap away in the panel, instead of
burning an 8s startup timeout on every dead mirror in a 100-server list.
Boundaries kept exactly as specified earlier: STALLS never auto-change (the
keep/change prompt stays manual — this budget only applies to hard failures in
`fail()`, never to `switchForStall()`), a LOCKED source is never abandoned
automatically, manual `selectSource()` resets the budget, and the walk reuses
`nextFailoverIndex` (skips tried + same-request mirrors). Budgeted in
`Session.autoFailovers`; unit-proved in ServerEngineTest (budget = 12,
wrap-to-top failover order).

**Live engine proof (`tools/plugin-engine-live/` + `.github/workflows/
plugin-engine-live-test.yml`, manual dispatch):** a plain JVM harness whose
`prepare.sh` copies the REAL app sources verbatim (PluginEngine, WebsiteFinder
chain, extractors, LibraryStore, failover policy) — no reimplementation, no
drift — with only Android stubs (Log, SharedPreferences) and a SniffResult
mirror (WebView sniffer excluded; the finder is constructed exactly as on a
sniffer-less device). Main.kt wires the site leg and native leg exactly as
SourceEngine does (4s web discovery → DirectLinkPlugins scoring ≥80 +
SitePlugins at SITE_CONCURRENCY under a leg cap; NativeStreamPlugins with the
§46 extractNativeUrl ladder + directStream shaping), proves the §48 contracts
(arrival order, throwing-plugin isolation, per-plugin timeout, Dynamic exit,
700-plugin registry/manifest, plugin ids) and the §49 budget, then reports live
hit counts honestly. Defaults to the device-reported zero-source case (FROM
S1E1, TMDB 93405). Contract checks drive the exit code; live counts are
reported, not asserted (sites rot).

**Live proof results (2026-12-23, runs 51387347554 / 51387832322 / 51388142820):**
11/11 contract checks PASS against the verbatim app sources — completion-order
emission, throwing-plugin isolation, Dynamic exit, per-plugin timeout, 22-server
fleet + installedCount + repo manifest + plugin ids, §49 budget = 12, both legs
complete within budget never-throw. Live outcome for FROM S1E1 (the
device-reported zero-source case): siteHits=2, nativeHits=0 — 7movies.mn and
7shows.st each resolved sources for the title (the site leg carries it, as §48
designed; native providers vary run to run). Verdicts are mirrored into step
summary + annotations by the workflow (raw logs/artifacts are unreachable from
some networks). App build for the same app code: Nova Android Build 51387290463
SUCCESS (unit tests incl. §49 failover cases, TV+mobile debug/release).

## 50. All-22 presence + check-on-click + imported MoonGetter playback engine

**The correction (2026-12-23):** the user clarified the §49 "12" meant the **22
existing native servers**: click a title and all 22 are present in Sources, then
the title is checked when you click one. Plus: the player had no engine for
server playback (only finished addon/website media) — import an engine and wire
it in.

**Presence (§50, SourceEngine):** the native leg now lists every active native
server as an unchecked entry the moment a catalogue title opens
(`nativeServerEntry`: embed URL minted from the TMDB id, server name, referer
headers, bingeGroup `website:native:<id>` — the `website:` prefix keeps it in
the primary server tier, and `FinderRules.classifyStream` treats the tag as
playable-through-the-resolver, mirroring the §46 `webpage:` precedent).
Background parallel extraction is unchanged and still upgrades entries as
servers answer; `EngineState.snapshot` hides an unchecked entry once a resolved
direct for the same server exists (one row per server), and probing skips
entries (embed pages are not media to probe).

**Imported engine (`player/engine/ServerPlaybackEngine.kt` + MoonGetter
2.0.0-beta02, MIT, Maven Central):** `resolve(entry)` runs a 4-stage ladder —
MoonGetter (33 host modules, Ktor/OkHttp client as in moongetter-harness) →
Nova tier-1 host extractors → tier-2 provider protocols → website resolution
chain — under a 30s overall budget, returning the entry reshaped onto the
resolved media (checked tag, referer+UA) or null when no stage found media.
App wiring: catalog deps (+ktor-client-okhttp 3.6.0 alignment),
`-Xskip-metadata-version-check` (MoonGetter metadata is Kotlin 2.4.0 vs app
2.0.21, harness precedent), R8 keeps in proguard-rules.pro, one lazy instance in
NovaApplication sharing the app's finder instances.

**Player wiring (NovaPlayer, shared by TV + mobile):** `load`/`selectSource`
detect `isNativeServerEntry` and run `resolveAndPlay` instead of preparing the
embed page: "Checking <server>…" buffering notice, engine resolve, swap the
resolved stream into the queue at the same position and play; empty result =
server doesn't carry the title → the §49 failure ladder (automatic options now
budget **22**, the full fleet — user correction superseding the §49 twelve).
Resolved links persist via onServerResolved → LibraryStore directs (NovaPlayerHost),
so a checked server is instant next time. Stalls still never auto-change; locked
sources still never auto-abandoned. Live harness gained a §50 section
(ServerPlaybackEngine copied verbatim, MoonGetter deps) proving the engine
end-to-end in CI.

**§50 results (2026-12-23, runs 51453863388 + 51453863345):** Nova Android Build
SUCCESS — unit tests (incl. new §50 classify + budget-22 cases), TV+mobile
debug AND release assembled (MoonGetter passes R8 with the Rhino keep/dontwarn
rules), all artifacts uploaded. Live harness 12/12 PASS including the new
"server check completed within budget (never-throw)" — ServerPlaybackEngine ran
the full ladder live (MoonGetter stage included, OkHttp pinned 4.12 to match
the app) for FROM. Live outcome: siteHits=4 (web-discovery direct link to
watch.plex.tv + 7movies.mn + 7shows.st + Plex site plugin), nativeHits=0 and
the §50 vidfast check not-available that run — the engine contract holds; yield
is provider/egress dependent (CI IPs). Build fixes en route: Ktor 3.6 pulls
OkHttp 5.5 (compileSdk 37 > AGP 8.13's 36) -> pinned/substituted to the app's
OkHttp 4.12.0; R8 missing java.beans from MoonGetter's Rhino -> keep+dontwarn;
Maven Central 429s -> Gradle repository retry/backoff in gradle.properties.
On-device MoonGetter runtime remains the one unproven link (stage-isolated by
a Throwable catch; Nova's own ladders run behind it regardless).
