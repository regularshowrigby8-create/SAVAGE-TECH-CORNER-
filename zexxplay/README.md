# zexxplay 0.1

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
  `TMDB_API_KEY`. TMDB is a metadata source, **not** a playable-video source.
- **Web search:** optional `BRAVE_SEARCH_API_KEY` enables Brave search. Without
  it, the app attempts DuckDuckGo's public HTML results, subject to robots rules,
  challenges and provider availability. No results are fabricated if it fails.
- **Website seeds:** public page URLs, iframe/player pages, JSON with HLS URLs,
  or known public HLS URLs. Use the Source hunter or save website seeds in Settings.
- **Public test source:** explicitly selected Mux test stream, not associated with
  the selected movie. It tests the pipeline, not title availability.

Without TMDB credentials the homepage explicitly shows a **layout preview** with
sample metadata/artwork. This is not passed off as live TMDB data or discovered
streams. All hunt results come from actual network validation.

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
8. Continuous mode repeats every 90 seconds in the Python server, independent
   of the browser tab. Stop it explicitly in the hunter. Jobs become interrupted
   after a process restart; they do not secretly auto-restart.

Two hunts maximum; four page workers/pass; five total network operations; per-host
pacing; 40 HLS candidates/pass; configurable bounded page/depth budgets; 2 MB
crawl bodies; 64 KiB sample reads. Repeated candidates have a five-minute TTL.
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
Settings to authorize start/stop/play requests. Do not expose a long-lived
unprotected crawler to the internet. This prototype's default unauthenticated
mode is intended for local or short-lived previews. Jobs/results are not private
multi-user resources. Never enter credentials for streaming sites.

TMDB and Brave credentials are only sent to their fixed API origins and never to
crawl destinations. Private/reserved destinations (including DNS/redirect forms),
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
API validation and honest missing-TMDB behavior. Fixtures are not claimed as
live-web proof. `scripts/live_smoke.py` performs a separate real network check.

`.github/workflows/zexxplay-preview.yml` installs the Python/Chromium runtime,
runs tests and the real public test-stream check, then exposes an expiring
cloudflared URL for a 30-minute interactive test window. No TMDB key is bundled.
