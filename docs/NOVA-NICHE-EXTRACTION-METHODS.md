# Niche server-extraction methods Nova doesn't have yet

> Date: 2026-12-22 · Scope: server extraction only.
> Nova's current chain (see `NOVA-SERVER-EXTRACTION-TOOLS.md` §7): **1 static → 2 packer-unpack+config → 3 per-host extractors → 4 Byse API (PoW+AES-GCM) → 5 WebView sniff**.
> This doc catalogs additional methods found in niche GitHub projects, ranked by (value ÷ effort), each mapped to the chain slot it would occupy.

## Tier 1 — More hosts via handshake/token protocols (cheap, slot: Stage 3)

Nova's `HosterExtractors` covers Filemoon/StreamWish/VidHide/Voe/Mp4Upload/Vidmoly/ok.ru.
MoonGetter (MIT) ships 33 server modules; the unported ones use distinct *handshake* protocols, not just config regexes:

| Host | Method (from MoonGetter/yt-dlp source) | Why regexes fail today |
|---|---|---|
| **Doodstream** | Page carries `/pass_md5/…` endpoint + token; GET it (Referer=embed) → response is the media base URL; final link = base + 10 random chars + `?token=…&expiry=<now_ms>` (yt-dlp doodstream.py; MoonGetter `moongetter-doodstream`) | The playable URL is *assembled* from a second request — never present in page text |
| **Streamtape** | `robotlink` div's `innerHTML` is built by JS from two string literals (`'part1' + 'part2'`); join, drop the 3-char offset (`substring(3)`), prepend `https://<host>` (sora-modules; MoonGetter `moongetter-streamtape`) | URL is split across JS string concatenation on purpose |
| **Mixdrop / Uqload / Lulustream / Vimeos** | p.a.c.k.e.r-packed JW configs with per-host field names (MoonGetter modules use `JsUnpacker.unpackAndCombine` + bespoke regexes) | Nova's generic unpack+regex catches some; per-host field order/keys differ |
| **Abyss** | Page JSON gives `user_id`, `slug`, `md5_id`; AES key = MD5 hex of `"user_id:slug:md5_id"`; decrypt payload (MoonGetter `moongetter-abyss`) | Media URL is AES-encrypted with a page-derived key |
| **RPMStream** | Provider's native HLS endpoint whose child URLs already carry playback tokens (MoonGetter) | Endpoint pattern, not in-page config |

Remaining MoonGetter modules as a ready-made roadmap (patterns documented, MIT):
Fireload, Hexload, Sendvid, Savefiles, Vihide, LaMovie, 1CloudFile, YourUpload, GoFile*, 1fichier* (*experimental upstream).
**Effort: low** — each is one `Host` enum entry + one function, same shape as existing extractors.
Caveat: MoonGetter flags Doodstream itself as "verification can block extraction" — treat as best-effort failsafe, never a single point of failure.

## Tier 2 — Provider-protocol decryptors (slot: Stage 4 siblings)

Whole *providers* (not just hosters) encrypt their source lists. Niche projects have reversed each protocol:

| Protocol | Method | Reference impl |
|---|---|---|
| **VidPlay** | Fetch embed → decode ID + fetch `fuToken` key → build `mediainfo` URL → HLS playlist. Subtitles ride along. | sussy-code/providers (movie-web) |
| **VidSrc.to** | Embed page `data-id` → sources API → each source URL is base64url → **RC4** (key `WXrUARXb1aDLaZjI`) → double URL-decode | sussy-code/providers |
| **VidCloud / dokicloud** (`/ajax/embed-4/getSources?id=…`) | `sources` comes back as an AES-CBC (CryptoJS) ciphertext string; key is fetched from a **GitHub-hosted key file** (`enimax-anime/key`) that rotates independently of the site | consumet.ts `vidcloud.ts` |
| **Miruro secure pipe** | Frontend wraps every API call in base64+gzip+encryption through `/api/secure/pipe`; the extractor reimplements the pipe and pulls m3u8s for zoro/arc/pahe/kiwi directly — no browser. Pipe is Cloudflare-fronted: works via **curl_cffi chrome110 TLS impersonation** (JA3/JA4) + full `sec-fetch-*`/`sec-ch-ua` header stack. Datacenter IPs get 403 — residential/mobile IPs pass | walterwhite-69/Miruro-API (no license — method reference only) |
| **VidCloud-class hidden inputs** | Page hides `#enc_video_url` (base64 AES-128-CBC, hardcoded key/IV in site JS); key recovery trick: wrap `CryptoJS.AES.decrypt` in a headless page *before* site scripts load and read the args | Jatintanwar999/vidcloud-extractor |

**Slot-in:** a `ProtocolExtractors` set beside `HosterExtractors`, tried after Stage 3 when the *page* (not embed) matches a known provider URL shape.
**Effort: medium.** Risks: keys rotate (mitigated by the remote-key pattern, Tier 3f), protocols are undocumented and break without notice — exactly why they must sit inside the failsafe chain, never replace it.

## Tier 3 — Platform methods (upgrades to existing stages)

### 3a. CDP packet capture instead of `shouldInterceptRequest` (upgrades Stage 5)
HaizhuBrowser (Android) captures browser traffic via the **Chrome DevTools Protocol** (Network domain): full request/response headers, POST bodies, WebSocket frames, plus fingerprint spoofing. Nova's Stage-5 WebView already enables JS; `WebView.setWebContentsDebuggingEnabled(true)` + a local CDP websocket would capture strictly more (e.g. token POSTs, `mediainfo` responses) with less per-page JS. **Effort: medium.**

### 3b. JS-hook capture inside the WebView (upgrades Stage 5)
Inject wrappers *before* page scripts run (`evaluateJavascriptOnNewDocument` equivalent via `WebViewAssetLoader`/early `loadUrl` hooks): wrap `CryptoJS.AES.decrypt` (key harvesting, above), `jwplayer().setup()` (dump the config object directly), `fetch`/`XHR` (record every JSON response). VidSave's `FastExtractors` does the fetch/XHR-hook variant for X/Twitter GraphQL (auto-learns rotated `queryId`s); the vidcloud-extractor uses the CryptoJS-hook variant for key recovery. **Effort: low-medium** — small JS snippets + a bridge interface; strictly more powerful than request sniffing alone.

### 3c. Embedded JS engine — run player JS without a browser (new Stage 2.5)
HLahwani/yt-dlp-android runs a YouTube extractor on Android with **QuickJS via JNI, no WebView**; KiteJS is a Kotlin-multiplatform JS engine (two selectable sub-engines). Method: execute packed/setup scripts in QuickJS with stubbed `window`/`document`/`jwplayer`, capture the `setup()` config or outgoing m3u8 fetch. Faster and quieter than WebView, deterministic, no rendering. Duktape-era bindings (DuktapeJava, jsvm) exist but are stale (2020-22). **Effort: medium-high** (native lib packaging), **value: high** for obfuscated setups that aren't p.a.c.k.e.r.

### 3d. Cookie bridge — FlareSolverr, on-device edition (feeds Stages 1–3)
FlareSolverr (16.5k★) solves Cloudflare challenges in a real browser and hands back `cf_clearance` cookies for reuse by plain HTTP clients. On Android the browser is already in the app: Stage 5's WebView visit earns the clearance cookie; copy `CookieManager` cookies for the host into OkHttp's jar, then re-run Stages 1–3 against CF-fronted embed pages that previously 403'd. Trawl (1.3k★, has an Android app) is a reference for productizing this pattern. **Effort: low** — Nova already has both halves.

### 3e. obfuscator.io string-array deobfuscation (new Stage 2b)
p.a.c.k.e.r is only the oldest packing scheme. Modern player scripts use **javascript-obfuscator**: string-array + rotation IIFE + decoder functions (base64/RC4/custom), control-flow flattening, dead-code injection. webcrack (3.1k★, MIT) handles obfuscator.io + webpack/browserify unpacking in Node/Babel; synchrony (1.3k★, GPL) targets the same patterns; `jd` is a Go port proving a subset is feasible. On-device subset worth porting to Kotlin: *extract the string array, evaluate the rotation offset, inline the decoder functions* (base64/RC4), then regex the result — no full AST needed. **Effort: medium** for the subset; full webcrack on-device is out of reach (Babel-sized).

### 3f. Remote extractor bundle — keys & domain aliases fetched at runtime
Two niche patterns converge here: Consumet's AES key lives in a GitHub file that rotates without app updates; MoonGetter's *server bundle* carries host/domain routing that drifts (`DomainDriftLiveTest`). For Nova: a versioned JSON (embed-host aliases → extractor kind, protocol keys, mirror domains) fetched like `ServerPool` harvests, cached on device, applied by Stages 2–4. Fits Nova's existing discovery ethos (the 3,000-slot pool already treats server knowledge as data, not code). **Effort: low-medium**, needs signing/versioning discipline and a hard fallback to the bundled copy.

## Tier 4 — Frontier / heavy (reference only for now)

| Method | Niche reference | Why not yet |
|---|---|---|
| **WASM key-derivation execution** — FlixCloud derives field names from a page seed, fetches a token, runs the page's **no-import WebAssembly module** to derive the key, then PBKDF2 + AES-256-CBC decrypts the master URL; playlists are XOR-encrypted so playback needs a decrypting proxy (`decryptPlaylist`/`decodeSegment`) | consumet.ts ReAnime/FlixCloud provider (PR #6) | Needs an Android WASM runtime + playlist proxying; segment decoding unverified live even upstream |
| **Bundled yt-dlp on Android** — ship Python+yt-dlp+ffmpeg (youtubedl-android), import cookies, get 1,800+ site extractors for free | VidSave, gabi (both GPL-3.0) | APK size, GPL payload, Python runtime fragility — patterns (cookie flows, JS hooks) are portable, the bundle isn't attractive |
| **NewPipeExtractor as dependency** — mature Java extractor library (2.1k★) with generic webpage + site extractors | TeamNewPipe/NewPipeExtractor | **GPL-3.0** — license-incompatible with a non-GPL Nova unless the whole app goes GPL; evaluate deliberately, don't drift into it |
| **TLS/JA3 impersonation stack** — curl_cffi-style Chrome fingerprinting at the socket level | Miruro-API (method); KatHttp3 (native HTTP/3 client for Android, no Cronet) | OkHttp can't fake ClientHello; Cronet/native stacks fork the whole HTTP layer every other stage depends on. Cookie bridge (3d) gets most of the value cheaper |
| **Full JS deobfuscator on-device** (webcrack-class AST passes) | webcrack (MIT), Wakaru, JSDecloak engines | Babel-scale dependency tree; the string-array subset (3e) captures most of the extraction value |

## Small add-on: master-playlist variant expansion
Once any stage returns a master `.m3u8`, the variants inside it are free extra "servers" (per-quality streams with labels). Media3's HLS parser (already in the player stack) can enumerate them; the finder could surface each variant as its own stream entry instead of one opaque playlist URL. Cheap, no new projects needed — listed here because none of the surveyed Kotlin extractors do it either.

## Recommended adoption order

1. **Tier 1 hosts** (Doodstream handshake, Streamtape robotlink, Abyss MD5→AES, Mixdrop/Uqload/Lulustream/Vimeos patterns, RPMStream) — Stage 3 grows; all MIT-documented protocols.
2. **Stage-5 upgrades** (3b JS hooks + 3d cookie bridge, then 3a CDP if hooks prove insufficient) — biggest robustness win for JS/CF sites like BingeBox.
3. **Tier 2 protocols** (VidPlay fuToken, VidSrc RC4, VidCloud AES-CBC) — as Stage-4 `ProtocolExtractors` behind provider-shaped URLs.
4. **Remote bundle (3f)** once 1–3 land, so keys/aliases rotate without APK releases.
5. **Stage 2b string-array decoder (3e)**, then **QuickJS (3c)** if obfuscated setups still leak through.
6. Tier 4 stays reference-only unless a specific site class forces the issue (WASM, TLS impersonation).

Every addition keeps the failsafe contract: a method that stops matching returns empty and the next stage runs — niche protocols rot fast, the chain is what makes them safe to add.
