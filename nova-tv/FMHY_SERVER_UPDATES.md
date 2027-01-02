# FMHY Server Update Check (2027-01-02)

Sources checked (live via GitHub):
- `fmhy/edit` `docs/video.md` @ `33348eb` (2027-01-02, "chore: rotate streaming aggregators (FIFO)")
- `fmhy/FMHY.wiki` `Streaming.md` + `Stream-Site-Grading.md` @ `6696033` (2027-01-01, "Updated Streaming")

## Key finding: 7Movies mirrors rotated
FMHY's current 7Movies entry (18/18 graded, the play-first logic reference) no
longer lists `7movies.ws`. Current starred mirrors:
`https://7movies.la/`, `https://7shows.st/`, `https://7movies.mn/`
(mirrors index: `https://7movies.fyi/`).

## Applied to Nova
Added 37 new FMHY-starred / 18/18-graded English movie & TV hosts to
`FmhySniffHosts.DOMAINS` (`FmhyEmbedSniffExtractor.kt`) and regenerated
`nova_mega_servers.json` via `scripts/build_mega_servers.py`:
**208 → 282 unique non-torrent server/mirror templates** (+74).

New hosts: `7movies.la`, `7shows.st`, `7movies.mn`, `arrowtv.st`, `cinezo.st`,
`flikhub.net`, `movy.sc`, `racz.to`, `vumeto.live`, `popcornmovies.st`,
`bingebox.st`, `ghostflix.st`, `redflix.ac`, `shuttletv.pk`, `way2movies.vip`,
`moana.st`, `moanatv.live`, `coreflix.tv`, `rivestream.st`, `rivestream.pro`,
`bingr.st`, `4movie.sbs`, `daoban.lol`, `nexa.mov`, `aether.cx`, `vivarium.cx`,
`cno.to`, `fli.cx`, `moovie.fun`, `nepu.io`, `media.tung.download`,
`lemovie.site`, `arc018.stream`, `zetmoon.live`, `histream.dpdns.org`,
`aurorascreen.mov`, `netshows.xyz`.

These expand the **fallback / background-fill** candidate pool. Play-first's
top-6 seed is unchanged (`NativeServers.ALL`), so time-to-first-frame is not
degraded by unverified hosts. `FmhySourcesTest` now asserts the FMHY updates
are registered.

## Continued checking in GitHub Actions
- `.github/workflows/fmhy-server-check.yml` — `workflow_dispatch`, weekly cron,
  and on roster edits. Clones `fmhy/edit` + `fmhy/FMHY.wiki`, diffs against the
  app's roster, probes new hosts for HTTP status / Cloudflare, prints a table
  to the job summary and uploads `fmhy-server-check` (report.md + candidates.json).
  Offline CI check only — play-first never probes before first play at runtime.
- `.github/workflows/nova-build.yml` — compiles both flavours (`tv` + `mobile`),
  runs `:app:testTvDebugUnitTest`, and uploads debug/release APK artifacts.
