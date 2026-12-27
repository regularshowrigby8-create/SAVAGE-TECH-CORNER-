# Core-10 Server Lab — round-1

Timestamp: `2026-12-27T00:03:36Z`

## Supabase `nova-sources` Backend
- `/health`: HTTP `200` (1475ms) — `{"ok":true,"service":"nova-sources","version":2,"coreCount":10,"reserveCount":126,"healthyReserveCount":43,"titleCacheCount":0}`
- `/config`: HTTP `200` (555ms) — core servers: `10`
- `/probe-fallback` (Inception): HTTP `200` (6524ms) — probed `20`, found **`3`** (`vidzee-v4-en, wco, vidsrc-su`)
- `/probe-fallback` (La Reina del Sur): HTTP `200` (4672ms) — probed `16`, found **`3`** (`vidsrc-su, snugtv, hexa`)

## Per-Title Coverage (Strict Title Match — Goal: ≥2 live servers per title)
| Title | Type | Live / Applicable | Winners |
|---|---|---|---|
| Inception | movie | ✅ 6/7 | vidnest, vidrock, vixsrc, vidzee, 2embed-online, multiembed |
| Interstellar | movie | ✅ 6/7 | vidnest, vidrock, vixsrc, vidzee, 2embed-online, multiembed |
| Breaking Bad | series | ✅ 6/7 | vidrock, vixsrc, vidzee, vidlink, 2embed-online, multiembed |
| Silo | series | ✅ 7/7 | vidnest, vidrock, vixsrc, vidzee, vidlink, 2embed-online, multiembed |
| Re:ZERO | anime | ✅ 2/7 | vidrock, megaplay |
| Attack on Titan | anime | ✅ 2/7 | vidrock, megaplay |
| La Reina del Sur | telenovela | ✅ 4/10 | vidrock, 2embed-online, multiembed, wlext |
| Dragnet | classic | ✅ 4/9 | vidrock, 2embed-online, multiembed, internet-archive |
| Squid Game | drama | ✅ 7/10 | vidrock, vixsrc, vidzee, vidlink, 2embed-online, multiembed, wlext |

## Per-Server Reliability (Strict Match)
| Server | Pass / Tested | Rate |
|---|---|---|
| `vidnest` | 3/9 | 33% |
| `vidrock` | 9/9 | 100% |
| `vixsrc` | 5/9 | 55% |
| `vidzee` | 5/7 | 71% |
| `vidlink` | 3/9 | 33% |
| `2embed-online` | 7/7 | 100% |
| `multiembed` | 7/7 | 100% |
| `megaplay` | 2/2 | 100% |
| `flixcloud` | 0/2 | 0% |
| `kisskh` | 0/4 | 0% |
| `wlext` | 2/2 | 100% |
| `okru` | 0/3 | 0% |
| `internet-archive` | 1/1 | 100% |
