# Nova 3.12.0 Dynamic Engine — Live Verification Report (AFTER Fixes)

- **Generated**: 2026-12-26 11:04 UTC
- **Active roster**: **38** servers (replaced 6 dead domains with 8 live-verified ones)
- **DNS-dead servers in active roster**: **`0`** (was **5** before 3.12.0!)
- **100%-timeout servers in active roster**: **`0`** (was **1** before 3.12.0!)
- **Servers flagged `QUARANTINE` by DynamicServerPoolEngine (403/CF)**: `cinemaos, rivestream, vidqueen, vidsrc-cc`

## UniversalProbingEngine Shape Breakdown (Active 38 × 4 = 152 probes)
| Detected Shape | Count |
|---|---:|
| `SPA_JS_SHELL` | 61 |
| `HTML_UNKNOWN` | 31 |
| `HTTP_403_BLOCKED` | 12 |
| `HTTP_404_TITLE_ABSENT` | 10 |
| `ORIGIN_5XX` | 8 |
| `CONN_RESET` | 8 |
| `DIRECT_MEDIA_OK` | 7 |
| `IFRAME_REDIRECT_SHELL` | 4 |
| `CF_TURNSTILE` | 4 |
| `MULTI_BACKEND_ENCRYPTED_JSON` | 3 |
| `JSON_DATA_OK` | 2 |
| `MULTI_BACKEND_TITLE_ABSENT` | 1 |
| `EMPTY_200` | 1 |

## Recommended Action Breakdown
| Action | Count |
|---|---:|
| `WEBVIEW_SNIFF` | 96 |
| `RETRY_LATER` | 17 |
| `QUARANTINE` | 16 |
| `SKIP_TITLE_ABSENT` | 11 |
| `EXTRACT_DIRECT` | 9 |
| `DECRYPT_JSON` | 3 |

## Highlight: Newly Replaced Servers + VidRock Diagnosis
| Server | Inception | Silo S1E1 | Lola Volcán S1E1 | Re:Zero S1E1 |
|---|---|---|---|---|
| **VixSrc** | `JSON_DATA_OK` (200/250ms) | `JSON_DATA_OK` (200/237ms) | `HTTP_404_TITLE_ABSENT` (404/238ms) | `HTTP_404_TITLE_ABSENT` (404/239ms) |
| **VidRock** | `MULTI_BACKEND_ENCRYPTED_JSON` (200/411ms) | `MULTI_BACKEND_ENCRYPTED_JSON` (200/402ms) | `MULTI_BACKEND_TITLE_ABSENT` (200/1978ms) | `MULTI_BACKEND_ENCRYPTED_JSON` (200/405ms) |
| **111Flix** | `IFRAME_REDIRECT_SHELL` (200/196ms) | `IFRAME_REDIRECT_SHELL` (200/254ms) | `IFRAME_REDIRECT_SHELL` (200/247ms) | `IFRAME_REDIRECT_SHELL` (200/221ms) |
| **VidQueen** | `CF_TURNSTILE` (200/1009ms) | `CF_TURNSTILE` (200/932ms) | `CF_TURNSTILE` (200/964ms) | `CF_TURNSTILE` (200/953ms) |
| **VidFast** | `SPA_JS_SHELL` (200/635ms) | `SPA_JS_SHELL` (200/626ms) | `SPA_JS_SHELL` (200/636ms) | `SPA_JS_SHELL` (200/600ms) |
| **XPrime** | `CONN_RESET` (0/268ms) | `HTML_UNKNOWN` (200/226ms) | `CONN_RESET` (0/243ms) | `HTML_UNKNOWN` (200/219ms) |
| **Afterdusk** | `SPA_JS_SHELL` (200/475ms) | `SPA_JS_SHELL` (200/441ms) | `SPA_JS_SHELL` (200/448ms) | `SPA_JS_SHELL` (200/435ms) |
| **Embed.su** | `HTML_UNKNOWN` (200/270ms) | `CONN_RESET` (0/274ms) | `HTML_UNKNOWN` (200/109ms) | `CONN_RESET` (0/108ms) |
| **VidSrc.me** | `SPA_JS_SHELL` (200/399ms) | `SPA_JS_SHELL` (200/386ms) | `SPA_JS_SHELL` (200/434ms) | `SPA_JS_SHELL` (200/428ms) |
| **VidSrc.su** | `SPA_JS_SHELL` (200/579ms) | `SPA_JS_SHELL` (200/496ms) | `SPA_JS_SHELL` (200/429ms) | `SPA_JS_SHELL` (200/380ms) |
| **VidSrc.to** | `IFRAME_REDIRECT_SHELL` (200/380ms) | `IFRAME_REDIRECT_SHELL` (200/357ms) | `IFRAME_REDIRECT_SHELL` (200/364ms) | `IFRAME_REDIRECT_SHELL` (200/344ms) |
| **ArrowTV** | `IFRAME_REDIRECT_SHELL` (200/449ms) | `HTTP_404_TITLE_ABSENT` (404/417ms) | `HTTP_404_TITLE_ABSENT` (404/403ms) | `HTTP_404_TITLE_ABSENT` (404/405ms) |
