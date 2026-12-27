# Core-10 Server Lab — round-1

Timestamp: `2026-12-26T23:55:14Z`

## Supabase `nova-sources` Backend
- `/health`: HTTP `503` (551ms) — `{"code":"BOOT_ERROR","message":"Function failed to start (please check logs)"}`
- `/config`: HTTP `503` (80ms) — core servers returned: `0`
- `/probe-fallback` (Inception): HTTP `503` (92ms) — probed `0`, found **`0`** live backup(s)

## Per-Title Coverage (Goal: ≥2 live servers per title)
| Title | Type | Live / Applicable | Winners |
|---|---|---|---|
| Inception | movie | ✅ 3/5 | vidnest, vidrock, vidzee |
| Interstellar | movie | ✅ 3/5 | vidnest, vidrock, vidzee |
| Breaking Bad | series | ✅ 4/5 | vidnest, vidrock, vidzee, vidlink |
| Silo | series | ✅ 4/5 | vidnest, vidrock, vidzee, vidlink |
| Re:ZERO | anime | ✅ 4/7 | vidrock, megaplay, flixcloud, kisskh |
| Attack on Titan | anime | ✅ 5/7 | vidnest, vidrock, megaplay, flixcloud, kisskh |
| Queen of the South | telenovela | ✅ 3/8 | vidrock, kisskh, internet-archive |
| Dragnet | classic | ⚠️ 1/2 | internet-archive |
| Squid Game | drama | ✅ 3/7 | vidzee, vidlink, kisskh |

## Per-Server Reliability
| Server | Pass / Tested | Rate |
|---|---|---|
| `vidnest` | 5/8 | 62% |
| `vidrock` | 7/8 | 87% |
| `rivestream` | 0/8 | 0% |
| `vidzee` | 5/6 | 83% |
| `vidlink` | 3/8 | 37% |
| `megaplay` | 2/2 | 100% |
| `flixcloud` | 2/2 | 100% |
| `kisskh` | 4/4 | 100% |
| `okru` | 0/3 | 0% |
| `internet-archive` | 2/2 | 100% |
