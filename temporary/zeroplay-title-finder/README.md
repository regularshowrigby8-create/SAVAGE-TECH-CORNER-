# ZeroPlay title-specific server finder — temporary live demo

Historical UI, API handlers, configuration fixture and tests copied unchanged
from `9873596aa5cfa36fb8a489b179b2a1241ef7c689` (20 October 2026, 23:02 UTC).
The Node adapter serves the original app and APIs on one origin without Vercel.
Run `npm start` with Node 22+; run `npm test` for adapter and historical tests.

Open a movie/episode and use **Servers with this title**. This version provides
progressive title-specific results, grouping by server and quality, identity
verification, title-aware failover and three-minute result caching.
Continuous discovery remains available under Discover; cycles are deferred
while the player is open. Closing/suspending the browser stops its crawler.

The GitHub Actions workflow `zeroplay-title-preview.yml` runs a temporary live
preview through cloudflare/cloudflared, verifies backend and public Cinemeta
requests, and shuts down after a 30-minute interactive test window.
Provider availability, CORS and rate limits can still prevent matches.
This archived prototype is not hardened production hosting. Do not enter
sensitive credentials. No TMDB credentials are configured.
