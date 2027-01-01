# Headless Chromium + Full FMHY Website Engine Lab Report

- **Generated**: 2026-12-26 11:23 UTC
- **Browser targets sniffed**: **22** · **Live `.m3u8`/`.mp4` sniffed in real Chromium**: **`8`**
- **Full FMHY streaming sites probed**: **400**

## Phase A — Real Chromium Sniff Results (Playwright)
- **PLAYABLE_MEDIA_SNIFFED (8)**: VidRock (Movie), VidRock (Silo S1E1), VixSrc (Movie), VidSrc.su (Movie), Flixer (Movie), Mapple (Movie), VidNest (Movie), WLEXT (Lola Volcan)
- **CF_CHALLENGE (2)**: VidQueen (Movie), Afterdusk (Movie)

| Target | Verdict | HTTP | Media | API JSON | Iframe Hosts | Latency |
|---|---|---:|---:|---:|---|---:|
| **VidRock (Movie)** | `PLAYABLE_MEDIA_SNIFFED` | 200 | 5 | 6 | - | 9054ms |
| **VidRock (Silo S1E1)** | `PLAYABLE_MEDIA_SNIFFED` | 200 | 4 | 6 | - | 8083ms |
| **VixSrc (Movie)** | `PLAYABLE_MEDIA_SNIFFED` | 200 | 4 | 2 | vixsrc.to | 6860ms |
| **VidLink (Movie)** | `API_JSON_ONLY` | 200 | 0 | 5 | - | 7192ms |
| **111Flix (Movie)** | `API_JSON_ONLY` | 200 | 0 | 4 | player.vidqueen.st, challenges.cloudflare.com | 6712ms |
| **VidQueen (Movie)** | `CF_CHALLENGE` | 200 | 0 | 1 | player.vidqueen.st, challenges.cloudflare.com | 7239ms |
| **VidFast (Movie)** | `HTTP_403` | 403 | 0 | 1 | - | 6738ms |
| **XPrime (Movie)** | `API_JSON_ONLY` | 200 | 0 | 6 | headlinelogic.com, eus.rubiconproject.com, cs-server-s2s.yellowblue.io | 6716ms |
| **Afterdusk (Movie)** | `CF_CHALLENGE` | 200 | 0 | 6 | challenges.cloudflare.com | 9166ms |
| **Embed.su (Movie)** | `API_JSON_ONLY` | 200 | 0 | 6 | headlinelogic.com, cs-server-s2s.yellowblue.io, eus.rubiconproject.com | 6805ms |
| **VidSrc.me (Movie)** | `API_JSON_ONLY` | 200 | 0 | 3 | - | 6967ms |
| **VidSrc.su (Movie)** | `PLAYABLE_MEDIA_SNIFFED` | 200 | 1 | 4 | - | 7144ms |
| **VidSrc.to (Movie)** | `API_JSON_ONLY` | 200 | 0 | 3 | vidsrc.sh, stellarconductornexus.com | 7056ms |
| **VidSrc.sh (Movie)** | `API_JSON_ONLY` | 200 | 0 | 3 | - | 6835ms |
| **VsEmbed (Movie)** | `API_JSON_ONLY` | 200 | 0 | 3 | - | 6957ms |
| **2Embed.online (Movie)** | `API_JSON_ONLY` | 200 | 0 | 1 | - | 7442ms |
| **Flixer (Movie)** | `PLAYABLE_MEDIA_SNIFFED` | 200 | 1 | 6 | - | 7473ms |
| **Mapple (Movie)** | `PLAYABLE_MEDIA_SNIFFED` | 200 | 2 | 6 | - | 7080ms |
| **Catflix (Movie)** | `API_JSON_ONLY` | 200 | 0 | 4 | - | 6998ms |
| **VidNest (Movie)** | `PLAYABLE_MEDIA_SNIFFED` | 200 | 3 | 3 | - | 6832ms |
| **WLEXT (Lola Volcan)** | `PLAYABLE_MEDIA_SNIFFED` | 200 | 1 | 0 | abyssplayer.com | 7543ms |
| **AniSuge (Filter Re:Zero)** | `API_JSON_ONLY` | 200 | 0 | 2 | - | 7270ms |

## Phase B — Full FMHY Catalog Breakdown (Universal Website Engine)
| Outcome Cluster | Count | % |
|---|---:|---:|
| `SPA_NO_TMDB_ROUTE` | 135 | 33.8% |
| `SPA_CATCHALL_NEEDS_WEBVIEW` | 64 | 16.0% |
| `SEARCH_ECHO_OR_MISS` | 50 | 12.5% |
| `SPA_REAL_SSR_ROUTE` | 43 | 10.8% |
| `HTTP_403` | 41 | 10.2% |
| `CF_CHALLENGE` | 23 | 5.8% |
| `SEARCH_OK` | 16 | 4.0% |
| `SPA_REAL_SSR_EMBED` | 12 | 3.0% |
| `UNREACHABLE` | 8 | 2.0% |
| `HTTP_451` | 3 | 0.8% |
| `HTTP_429` | 2 | 0.5% |
| `HTTP_503` | 1 | 0.2% |
| `DNS_DEAD` | 1 | 0.2% |
| `HTTP_404` | 1 | 0.2% |

## Top Live SSR-Embed FMHY Sites (Instant TMDB-Route Compatible)
| Site | URL | Section |
|---|---|---|
| **ArrowTV** | https://arrowtv.net/ | Stream Aggregators |
| **wolftv** | https://wolftv.st/ | Stream Aggregators |
| **Reelix** | https://reelix.ac/ | Stream Aggregators |
| **SnugTV** | https://snugtv.one/ | Stream Aggregators |
| **PressPlay** | https://pressplayz.top/ | Dedicated-Server |
| **⁠YOW.tv** | https://yow.tv/ | Free w/ Ads |
| **Cineverse** | https://streaming.cineverse.com/ | Free w/ Ads |
| **Short of the Week** | https://www.shortoftheweek.com/ | Specialty Streaming |
| **⁠YumeZone** | https://yumezone.live/ | Anime Streaming |
| **Yenime** | https://yenime.net/ | Anime Streaming |
| **AsianCrush** | https://www.asiancrush.com/ | Drama Streaming |
| **RetroFlix** | https://retroflix.org/ | Classics / Public Domain |
