# ZeroPlay continuous server finder — temporary live demo

Original UI, API handlers and historical tests copied unchanged from `d650d0e1ac5fc15a2218d99609bab27e8f50d5d4`
(20 October 2026, 21:48 UTC). The Node adapter serves the UI and original APIs
on a single origin, without Vercel. Run `npm start` with Node 22+; run `npm test`
for the adapter and historical discovery tests.

Open **Discover → Start continuous search**. The crawler runs while the browser
page remains open; this is not a persistent background service after closing it.

`.github/workflows/zeroplay-continuous-preview.yml` runs the app on an ephemeral
GitHub runner and exposes it through the existing cloudflare/cloudflared project.
The workflow checks outbound Cinemeta access before publishing a deployment URL,
and shuts down after a 30-minute interactive test window. No secrets are needed.
Individual provider outages, CORS and public API rate limits still apply.

This is an archived prototype, not hardened production hosting. Do not enter
sensitive credentials. Optional server-side TMDB credentials are not configured.
