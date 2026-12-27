# Core-10 Server Lab — round-3

Timestamp: `2026-12-27T00:12:24Z`

## Supabase `nova-sources` Backend
- `/health`: HTTP `200` (1832ms) — `{"ok":true,"service":"nova-sources","version":2,"coreCount":10,"reserveCount":126,"healthyReserveCount":28,"titleCacheCount":0}`
- `/config`: HTTP `200` (749ms) — core servers: `10`
- `/probe-fallback` (Inception): HTTP `200` (6803ms) — probed `20`, found **`3`** (`wco, snugtv, vidlink`)
- `/probe-fallback` (La Reina del Sur): HTTP `200` (3654ms) — probed `16`, found **`3`** (`snugtv, vidlink, vidsrc-su`)

## Per-Title Coverage (Strict Title Match — Goal: ≥2 live servers per title)
| Title | Type | Live / Applicable | Winners |
|---|---|---|---|
| Inception | movie | ✅ 4/6 | vidrock, multiembed, vidzee, 2embed-online |
| Interstellar | movie | ✅ 4/6 | vidrock, multiembed, vidzee, 2embed-online |
| Breaking Bad | series | ✅ 4/6 | vidrock, multiembed, vidzee, 2embed-online |
| Silo | series | ✅ 4/6 | vidrock, multiembed, vidzee, 2embed-online |
| Re:ZERO | anime | ✅ 2/5 | vidrock, megaplay |
| Attack on Titan | anime | ✅ 2/5 | vidrock, megaplay |
| La Reina del Sur | telenovela | ✅ 4/7 | vidrock, multiembed, 2embed-online, wlext |
| Dragnet | classic | ✅ 4/7 | vidrock, multiembed, 2embed-online, internet-archive |
| Squid Game | drama | ✅ 5/7 | vidrock, multiembed, vidzee, 2embed-online, wlext |
| Crash Landing on You | drama | ✅ 3/7 | vidrock, multiembed, 2embed-online |

## Per-Server Reliability (Strict Match)
| Server | Pass / Tested | Rate |
|---|---|---|
| `vidrock` | 10/10 | 100% |
| `vidnest` | 0/10 | 0% |
| `multiembed` | 8/8 | 100% |
| `vidzee` | 5/8 | 62% |
| `vixsrc` | 0/10 | 0% |
| `2embed-online` | 8/8 | 100% |
| `megaplay` | 2/2 | 100% |
| `vidplus` | 0/2 | 0% |
| `wlext` | 2/3 | 66% |
| `internet-archive` | 1/1 | 100% |
