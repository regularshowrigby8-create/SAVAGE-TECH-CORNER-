# ZeroPlay — first finder, temporary Node sandbox

Historical UI and API files are copied **unchanged** from commit
`686dc8afa8b8857a25076c442246839deec65f99` (20 October 2026).
The additional Node HTTP adapter makes its original Vercel API handlers usable
without Vercel. No dependencies or installation step are required.

## Hosting target

[CodeSandbox](https://github.com/codesandbox/codesandbox-client) is an existing
GitHub project with GitHub import support. Its Node/VM environment is the target,
not a static/browser-only sandbox. Import this directory, run `npm start`, and
open port 3000. Account sign-in, available VM quota, and platform policies may
apply. `.codesandbox/tasks.json` supplies the startup task.

## Run

Requires Node 22+:

```sh
npm start
npm test
```

The server binds to `0.0.0.0:$PORT` (default 3000). UI and `/api/*` share an origin.
Optional environment variables: `TMDB_API_KEY` or `TMDB_ACCESS_TOKEN`.
The historical keyless catalog fallback is preserved.

## Internet verification after import

Open `/api/extract?mode=json&url=https%3A%2F%2Fv3-cinemeta.strem.io%2Fmanifest.json`
on the sandbox's port-3000 preview origin. It must return a successful JSON
response, not a connection error. Then use Sources → Discover addons now and a
title's Find streams action. Public provider outages and antibot restrictions
can still prevent results.

The Arena environment used to prepare this folder restricts outbound traffic;
it is not a substitute for testing external provider access on the final host.
The external CodeSandbox import and outbound request have NOT been completed or
verified by the agent. An import link is not an already-running hosted instance.

This is an archived prototype, not hardened production hosting. Do not expose
credentials or use it as an unrestricted public proxy; shut the sandbox down
after testing. No automatic expiry has been configured here.
