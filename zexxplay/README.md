# zexxplay 0.2

A separate Python-backed public-web HLS hunter. **No addons, Stremio integration,
torrents, CAPTCHA-solving service or fabricated fallback results.** Existing
ZeroPlay snapshots are not modified.

The UI follows the supplied 7Movies reference's cinema-homepage structure:
full-bleed backdrop hero, navigation, title metadata, ranked landscape rail,
poster grid and title details, with original zexxplay branding and hunter panels.
It is an independent implementation, not a claim of pixel-identical reproduction.
No reference-site scripts, logos, media streams or authentication are imported.

## Run

Python 3.11+:

```sh
cd zexxplay
python -m venv .venv
. .venv/bin/activate
pip install -r requirements.txt
python -m playwright install --with-deps chromium
export ZEXXPLAY_BROWSER=1
# Set a TMDB read-access token in your hosting environment for the live catalog:
# export TMDB_ACCESS_TOKEN=...
uvicorn app.main:app --host 0.0.0.0 --port 8000
```

Open port 8000. No Node build is needed. hls.js 1.6.15 is vendored with its license.
The optional JavaScript renderer requires the Chromium installation above. Static
page and HLS extraction work without enabling it. `.env.example` lists settings;
`.env` is not automatically loaded. Use your process environment or hosting UI.

Or build this directory as a Docker image. Mount `/data` to retain the SQLite DB.
Use a single server worker: job ownership and signing keys are in-process.

## TMDB versus web search

- **TMDB:** server-side catalog/search adapter; set `TMDB_ACCESS_TOKEN` or
  `TMDB_API_KEY`, or enter your own credential once in Settings. The server validates
  it with TMDB and saves it in SQLite; it is never included in frontend code or
  returned by the API. Environment credentials take precedence. TMDB is a
  metadata source, **not** a playable-video source.
- **Web search:** optional `BRAVE_SEARCH_API_KEY` enables Brave search. Without
  it, the app attempts DuckDuckGo's public HTML results, subject to robots rules,
  challenges and provider availability. No results are fabricated if it fails.
- **Website seeds:** public page URLs, iframe/player pages, JSON with HLS URLs,
  or known public HLS URLs. Use the Source hunter or save website seeds in Settings.
- **Public test source:** explicitly selected Mux test stream, not associated with
  the selected movie. It tests the pipeline, not title availability.

Without TMDB credentials the catalog is empty and shows a configuration message.
There are **no hardcoded titles or sample artwork fallbacks**. A valid credential
is required; this repository does not contain one. Set a hosting secret to have
live cards immediately at startup. Saved server settings survive restarts only
when the database volume persists; a temporary preview loses them on expiration.

**One-click Hunt sources:** hero and title-detail buttons immediately submit a
continuous hunt for the selected title with a 1,000 verified-URL target. Without
a selected title or seeds, the hero starts explicitly labeled public live-TV
HLS discovery from the iptv-org public web directory. No addon API is involved.
The directory is never included in a title-specific hunt: unrelated live channels
must not be presented as movie matches. The Source hunter tab remains available
for manual queries/seeds.

The target is **not a promise of 1,000 working sources for every title**. The web
may contain no publicly reachable match at all. Counts represent distinct verified
URLs, not necessarily independent servers, distinct channels, or title matches.
No duplicates, unverified candidates, or synthetic results pad the counter.

## What the Python worker actually does

1. Queries the selected search provider and/or begins at supplied public URLs.
2. Applies robots policy, public-address validation and DNS-pinned HTTP requests.
3. Bounded concurrent crawling follows ranked page links and nested iframe pages.
4. Extracts HLS candidates from HTML source/video tags, relative/escaped script
   literals, explicit extensionless HLS fields, JSON and raw playlist links.
5. Optional Chromium rendering observes public JS-generated requests, with HTTP
   traffic routed through the same guarded client and websockets blocked.
6. Fetches `#EXTM3U`, resolves a master rendition, checks HLS structure, fetches
   a bounded media/init sample and recognizes TS/fMP4/AAC bytes.
7. Stores evidence in SQLite and distinguishes errors, challenges and candidates
   from `segment_verified` results. A server-verified sample **does not prove an
   entire film plays or that it matches a TMDB title/episode**.
8. Continuous mode drains a persistent SQLite frontier, with bounded retries and
   new search rounds when needed. It runs independently of the browser tab.
   Stop it explicitly, or it stops at its target. After a process restart jobs
   are interrupted; use **Resume saved queue** to continue, not a hidden restart.

Two hunts maximum; eight task workers; five total network operations; per-host
pacing. Each hunt can queue up to 50,000 unique URLs and target up to 10,000
verified URLs (UI default 1,000). Up to 500 tasks per cycle; continuous hunts
keep draining the queue instead of resetting it. A transient failure is retried
up to three times with backoff. Page/depth budgets remain bounded. HTML bodies
are 2 MB, public `.m3u` directories 16 MB, media samples 64 KiB. Results are
paginated in groups of 100 in the UI; API maximum 200 per request, with total
counts and offsets. Verified URLs are deduplicated within a job; availability
can expire after verification. Resume retains previous evidence, not a fresh
validation of old results.
Public HLS playback uses short-lived signed same-origin media URLs to avoid
browser CORS problems. Those URLs can only initially be issued for a stored,
verified hunt result. Playlists are rewritten to signed child requests. All
requests/redirects use public-only networking; non-media bodies are refused.
Playback bodies are bounded at 16 MB. This is not a universal streaming proxy.

## Bot, CAPTCHA and access restrictions

No guaranteed workaround is promised or installed. The app detects challenge
markers, 401/403/429 responses, respects numeric Retry-After values and cools
hosts down. It does not rotate identities, solve CAPTCHAs, import login cookies,
or bypass DRM/paywalls. Browser rendering handles ordinary public JavaScript
only. A protected site must be accessed through an authorized feed/API or another
source. Diagnostics explain why it was skipped.

Encrypted playlists and byte-range HLS playback are not supported. Media sample
verification is not an end-to-end playback test. URL expiry, geographic licensing,
host-specific authentication and unsupported codecs can still prevent playback.

## Security / deployment

For a publicly accessible service, set `ZEXXPLAY_ADMIN_TOKEN` and enter it in
Settings to authorize writes, including TMDB setup and start/stop/play requests. Do not expose a long-lived
unprotected crawler to the internet. This prototype's default unauthenticated
mode is intended for local or short-lived previews. Jobs/results are not private
multi-user resources. Never enter credentials for streaming sites.

TMDB and Brave credentials are only sent to their fixed API origins and never to
crawl destinations. Saved TMDB credentials are plaintext in the server database;
protect the database volume and backups. Never put a real key in Git. Private/reserved destinations (including DNS/redirect forms),
URL credentials and nonstandard ports are blocked. Robots outages fail closed;
a missing robots.txt allows crawling. Original media is never stored permanently.
Use only sources you are legally authorized to access.

## Test

```sh
pip install -r requirements-dev.txt
python -m unittest discover -s tests -v
```

Tests cover previously missed URL forms, nested iframe discovery, full fixture
master→rendition→segment verification, fake media rejection, challenge reporting,
DNS rebinding/private addresses, continuous worker cancellation, signed sessions,
API validation, honest missing-TMDB behavior, 1,001 fixture HLS validations,
1,205 persistent/paginated results, retry/resume, and one-click UI behavior. Fixtures are not claimed as
live-web proof. `scripts/live_smoke.py` performs a separate real network check.

`.github/workflows/zexxplay-preview.yml` installs the Python/Chromium runtime,
runs tests and the real public test-stream check, then exposes an expiring
cloudflared URL for a 30-minute interactive test window. No TMDB key is bundled.
