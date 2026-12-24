# §55 audit — why every native server failed, and the Streamflix wiring gap

Device evidence (§54/§55 builds): every native server row ends
`Failed · Server`; the failover ladder walks source after source.

## How Streamflix is wired (source → player), from the mirror

1. `TmdbProvider.getServers(tmdbId, type)` delegates to **per-service
   Extractor objects**. Each extractor owns: current domain(s)
   (+ runtime provider-cache URL override), the exact embed URL
   format, and the extraction protocol for that one service.
2. `getVideo(server)` → `Extractor.extract(url, server)`: a registry
   matches the extractor by domain/regex, then runs that service's
   protocol — multi-hop HTML (2Embed → uqloads → StreamWish),
   Playerjs script decrypt chains (VidSrc.net), JSON APIs
   (VidRock/Vidzee/PrimeSrc/VixSrc), packed-JS unpacking (Vidora),
   or a WebView fetch-interception (VidLink, VidSrc.ru sniffing).
   Extractors delegate to each other for the final hop.
3. The player just plays `Video.source` with the returned headers.
   Playback was never the difference — extraction was.

## Nova's gap (verified in code)

- Resolve chain was: MoonGetter (file-host modules only — cannot
  parse embed-service pages) → tier-1 host extractors
  (`supports()=false` for vidfast/vidsrc/vidlink/… domains) →
  tier-2 provider protocols (vidcloud/vidplay/miruro + ONE
  vidsrc.to-shaped protocol dispatched for *every* `*vidsrc*` host,
  with a stale unauthenticated flow) → generic website BFS (static
  regexes; Playerjs-encrypted blobs yield nothing; WebView sniffer
  only ran for paste-a-link).
- MoonGetter was allowed **25s of the 30s** overall resolve budget,
  so even the one working protocol often never ran.
- Result: 0 native hits in background import (the live harness had
  been reporting `nativeHits=0` all along) and every pick failing.

## §55 fix (shipped)

- `EmbedServices` (HTTP protocols): Playerjs chain + 11 decrypt
  variants (VidSrc.net/xyz/sh), 2Embed→uqloads hop, VidSrc.to
  token+RC4 flow (keys.json), VixSrc masterPlaylist, Vidflix→Rpmvid
  (AES-hex), VidRock server-map API, Vidzee master-key (AES-GCM) +
  link decrypt (AES-CBC), PrimeSrc key hop, MoviesAPI.club→Vidora
  packed-JS. File-host hops delegate to `HosterExtractors`.
- `EmbedWebProtocols` (WebView): VidLink `/api/b/` fetch capture,
  VidSrc.ru `/file2/*.m3u8` sniff.
- `ServerPlaybackEngine`: embed stages run **first** for covered
  hosts; MoonGetter budget 25s → 8s and skipped on covered hosts;
  one generic hop for intermediate page candidates.
- Tests: `EmbedServicesTest` (decrypt vectors + dispatch matrix).

## Still no verified protocol (generic chain + §54 demotion only)

VidFast(.vc), Vidy, Vidora.ac (vs .stream), VidNest, CineSrc,
Vidrift, MultiEmbed, SmashyStream/AnyEmbed, PStream, MovieSrc,
Embed.su, VidCore, Nontongo, AutoEmbed.co/.cc, MoviesAPI.to,
Frembed (.icu templates), VidSrc.cc/.pm/.me mirrors, Videasy
(player page; the API variant needs title/year/IMDB the entry
doesn't carry). These need live probing from a network that can
reach them (device or CI with egress) — the sandbox cannot verify
any embed domain. Roster entries without protocols stay listed
until §54 health retires them; they are not claimed usable.

## Liveness note

Whether a given mirror domain is alive today cannot be checked from
the build sandbox (egress blocked). tmdb-embed-providers' probe
results (core alive at release: vidfast, vidlink, vidsrc.pm,
2embed.skin, vidsrc.to, vidsrc.cc, 2embed.cc; removed as dead:
autoembed.cc, moviesapi.club, vidsrc.icu, smashy.stream, embed.su)
are the last independent evidence — and now Nova has protocols for
vidlink, 2embed(.cc/.skin), vidsrc.to, and vidsrc.cc routes into
the generic chain.

## §56 parity restructure (byte-identical wiring shape)

Source wiring was restructured to Streamflix's exact contracts; the
player was not touched.

| Streamflix | Nova (§56) |
|---|---|
| `Extractor` (name/mainUrl/aliasUrls/rotatingDomain/extract) | `EmbedExtractor` (same fields, same semantics) |
| `Extractor` companion registry + 4-step dispatch (host prefix → domain stem → rotating regex → server name) + mysync bridge | `EmbedExtractorRegistry` — same steps, same order |
| `TmdbProvider.getServers` delegates URL-building to extractors | `NativeServers` templates (38) + registry extractors per service |
| `getVideo(server)` = `server.video ?: Extractor.extract(url, server)` | `ServerPlaybackEngine.resolve` = embed stage (registry) → WebView stage → existing ladders; resolved link persisted on the entry (§50) |
| Extractor-to-extractor delegation (2Embed→StreamWish, Vidflix→Rpmvid, MoviesAPI→Vidora) | Same delegations inside the Nova extractors |
| `Video(source, headers{Referer}, subtitles)` | `ResolvedMedia(url, referer)` → engine shapes Referer+UA headers (subtitles from embed services are not carried — Nova subtitles come from addons, §53) |

Domain rotation parity: Streamflix extractors survive rotated TLDs
via stem dispatch (step 3) — now replicated. The portal-URL cache
(`ProviderConfigUrl.onChangeUrl`) in the mirror is used by the
*site* providers Frembed/AfterDark (portal → first href → cached
base URL in prefs), not by the tmdb embed extractors; Nova's Frembed
entry uses the frembed.icu php templates, so no portal override is
wired for it. Nova's extra sources beyond Streamflix: 266 embed
hosts (tier-1 registry), 1166 FMHY sites (generic finder), 38
native servers (vs their 11-service English roster).

Remaining known gap: Videasy's API protocol
(`api.videasy.net/sources-with-title` + enc-dec decrypt) needs
title/year/IMDB the native entry doesn't carry; the
player.videasy.net page entry relies on the generic chain.

### §56 addendum: PlayerjsDecrypt literal port

Comparing Nova's §55 `PlayerjsDecrypt` against Streamflix's
`VidsrcNetExtractor` decrypt set found 7 of 11 variants diverging
(the §55 test vectors had been written against Nova's own code, so
they passed while the transforms were wrong):

- `o2VSUnjnZl` — Nova shifted lowercase only, no wraparound.
  Streamflix: letter-only −3 in both cases with wraparound.
- `IhWrImMIGL` — Nova dropped the final base64 decode.
  Streamflix: reverse → rot13 → reverse → base64.
- `xTyBxQyGTA` — Nova took even chars without reversing first.
  Streamflix: reverse → even-index filter → base64.
- `ux8qjPHC66` — Nova added a −3 shift after the xor.
  Streamflix: reverse → hex pairs → xor, nothing else.
- `Oi3v1dAlaM` / `TsA2KGDGux` / `JoAHUMCLXV` — Nova used three
  unrelated transforms. Streamflix: all three share one shape —
  reverse → urlsafe-fix (−→+, _→/) → base64 → shift −5/−7/−3.

`PlayerjsDecrypt` is now a function-for-function port (same ids,
same transforms, same keys); test vectors were regenerated by
encoding known plaintexts through the inverse of Streamflix's
algorithms. One adaptation: decoding uses java.util.Base64
MimeDecoder (JVM harness) with a leading-'=' trim retry, matching
android.util.Base64's leniency where the strict decode throws.

Registry order now puts the Playerjs mirrors (vidsrc.xyz/sh)
before Vidsrc.to so the domain-stem pass routes unknown vidsrc.*
rotations to the Playerjs family; exact-host matching is
unaffected. The facade also gates the two WebView hosts
(vidlink.pro, vidsrc.ru) out of the HTTP registry — EmbedWebProtocols
claims them by exact host, as before — so the vidsrc stem can no
longer steal vidsrc.ru into the token protocol. An invented
vidora.ac alias was dropped; Streamflix's Vidora carries
vidora.stream only.

### §56 addendum 2: Videasy ported; two documented deviations

Videasy was the last EN-roster service without its Streamflix
protocol: Nova seeded the player.videasy.net page and left it to
the generic chain. It now matches Streamflix end to end:

- `NativeProvider` gained optional `movieMetaUrl`/`tvMetaUrl`
  metadata builders (tmdbId + title/year/imdb). Seeding
  (`nativeServerEntry`, full identity incl. imdb) and the sweep
  (`NativeStreamPlugin`, PluginRequest has no imdb — passes empty,
  which the API accepts just like Streamflix's `imdbId ?: ""`) use
  them when present; the page templates stay as fallback.
- The videasy entry builds the Neon endpoint URL
  (`api.videasy.net/mb-flix/sources-with-title?...`), same shape as
  Streamflix's `VideasyExtractor.servers()`.
- `VideasyExtractor` (registry): GET the API URL (Chrome/137 UA) →
  POST `{text, id: tmdbId}` to `enc-dec.app/api/dec-videasy` →
  `sources[0].url` with Referer `player.videasy.net/`. Needs a
  POST, so `HttpClient.post` was added mirroring `get`'s safety
  rules and retry shape; `EmbedServiceContext.postText` is its
  protocol-level wrapper.

Deviation 1 — one Videasy endpoint, not six. Streamflix lists six
sub-servers (Neon/Yoru/Cypher/Sage/Breach/Vyse). Nova seeds one
entry per provider id (health, §54 strikes and §52 refIds are
keyed by provider), so only the first endpoint (Neon) is wired;
cross-provider failover covers an outage. Extending to all six is
a roster-shape change, not a protocol change.

Deviation 2 — VixSrc playlist rewrite not ported. Streamflix
fetches the playlist, absolutizes URIs, flags DEFAULT/AUTOSELECT
audio and forced subtitles by provider language, and returns a
`data:` base64 playlist. Nova returns the raw playlist URL and
lets ExoPlayer resolve relative URIs (standard HLS behavior);
track defaulting is handled by Nova's own subtitle ranking and
dual-audio selection (§53). Porting the rewrite would force a
`data:` source through `FinderRules.classifyStream`, which
rejects non-http(s) schemes — i.e. it would breach the "player
untouched" rule for a presentation-layer concern Nova already
solves better.

Registry-order note: Streamflix's full registry interleaves ~50
file-host extractors (Nova's tier-1 `HosterExtractors` covers that
family in its own stage). For the embed-service subset the
relative dispatch behavior is equivalent: exact-host pass runs
over the whole list first, stems/names are unique per service,
and the one real collision Nova adds (vidsrc.* stem shared by the
Playerjs mirrors and Vidsrc.to) is resolved mirrors-first.

## §57 post-mortem: the seven "Failed · Server" entries

Device report on the §56 build (run 51487542901): VidFast, VidLink,
MultiEmbed, SmashyStream, 2Embed, PStream, MovieSrc all still
failed. Trace per server:

| Server | Root cause | Fix |
|---|---|---|
| 2Embed | hopToHost returned the uqloads *page* as a candidate when extraction found nothing; the classifier accepts extensionless URLs, so the page was handed to the player, playback failed, server marked failed — and later stages never ran. Also: uqloads was routed to UQLOAD→packedPage, which lacks the StreamWish `links:{hls}` parser Streamflix uses (UqloadsXyz extends StreamWishExtractor). | hopToHost passes only media-looking URLs through unextracted; UQLOAD rerouted to packedPlayer (superset parser). |
| VidLink | WebView fetch hook installed only in onPageFinished — the player fetches /api/b/ during load, so the hook missed it every time; plus a finally-destroy killed the WebView on the first blob. | Pure-HTTP AES protocol ported to the registry (fixed key, /api/b/movie|tv/, qualities/playlist shapes cross-checked in luffy/flashback/StreamX); WebView kept as fallback with onPageStarted injection + XHR hook + destroy-only-on-success. Facade gate updated (vidlink.pro no longer excluded). |
| VidFast | Tier-1 extractor hardcoded ythd.org/cloudnestra.com front doors; rotations killed it. | Registry VidFastExtractor follows the page's own cloudnestra /rcp/ iframe → /prorcp/ → file: (plain or Playerjs blob, {v1}..{v4} placeholders). Tier-1 chain remains as a later-stage fallback. |
| MultiEmbed | No extractor anywhere. | Registry MultiEmbedExtractor: Hunter obfuscation decoder (ported) → file: m3u8, raw-regex fallbacks. |
| SmashyStream | No extractor anywhere. | Registry SmashyExtractor: embed php answers JSON {sourceUrls}; strip 2-char prefix + five junk markers, base64-decode. |
| PStream | No extractor; MoonGetter has no module. | Stage-0b WebView media-sniff (+play click) in EmbedWebProtocols — standard JS HLS player, no stable HTTP protocol found in any public implementation. |
| MovieSrc | No extractor found in any public codebase. | Same stage-0b sniff. If the player proves click-gated beyond the generic click, it needs its own protocol investigation. |

Player untouched: all changes are finder/website + tier-1 dispatch
+ HttpClient-adjacent plumbing from §56. New unit vectors:
VidLink AES decrypt (openssl-generated), Hunter decode, Smashy
marker-strip — all generated by inverting the reference algorithms,
not by running Nova's code.
