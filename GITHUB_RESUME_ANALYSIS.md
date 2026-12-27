# GitHub Portfolio Analysis — Resume-Ready Write-Up

**Account:** [@regularshowrigby8-create](https://github.com/regularshowrigby8-create)  
**Audited:** 27 December 2026 · via the GitHub API (`gh`, authenticated as regularshowrigby8-create) — every repo, every branch, commits, PRs and releases  
**Profile as-is on GitHub:** no display name, bio, company, location or website set · account created 23 Feb 2026 · 0 followers / following 1 · 0 stars and 0 forks received across all repos · 0 gists · no organisations

> **How to use this file:** §1 is copy-paste resume text. §2 is the evidence — direct links an employer can click to verify every claim. §3 is the full branch-by-branch audit appendix. §4 tells you honestly what *not* to headline and what to fix before you send applications.

---

## 1) RESUME TEXT — COPY & PASTE

### Header line (fill the brackets — your GitHub profile has no name/location set)

```
[YOUR FULL NAME] — Software Developer (Android · Python · Full-Stack Web)
[City, Country] · [your email] · [phone]
GitHub: https://github.com/regularshowrigby8-create
```

### Summary (2 lines)

> Developer building Android apps, developer tooling and AI-assisted
> production pipelines, with 7 public GitHub repositories, 86 branches and 133
> commits on default branches alone. Flagship work: a hardened Android browser
> (`com.savage.soulbrowser`, releases to v2.0.4) and a Kotlin TV/mobile streaming
> platform (Nova/ZeroPlay) released for Android TV devices.

### Projects

#### Savage Tech Corner & Savage Browser / Nova TV — Flagship Android platform
`Python · Kotlin · Java · Android/Gradle · GitHub Actions · Vercel`
[github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-)

- Built a **multi-agent software-engineering “factory” platform** (spec → implement →
  verify → triage gates, agent roles and CI quality conveyor) that produces and
  audits the apps below; 121 commits and sole contributor on `main`.
- Shipped **Savage Browser**, a security-hardened Android WebView browser on a
  low-overhead “Soul Browser Shell” architecture (API 26–35 / Android 8–15),
  released to **v2.0.4** (16 tagged releases incl. numbered builds).
- Developed **Nova TV & Mobile / ZeroPlay**, a Kotlin streaming platform with
  source-finder server pools, catalogue discovery, anti-buffering player and
  multi-host routing (v3.2.0 → 3.7.0-multi-host); ZeroPlay TV released
  v1.0.0–v1.0.3 for Xiaomi TV Box S (ARMv7). Work lives on feature branches /
  open PRs linked in §2 — browse the branch, not just `main`.
- Live preview listed on the repo: https://zeroplay-first-finder-temp.vercel.app

#### SEARCHHH / GradLink — Opportunity-discovery Android app
`Kotlin · Jetpack Compose · Python/FastAPI · Room · GitHub Actions`
[github.com/regularshowrigby8-create/SEARCHHH](https://github.com/regularshowrigby8-create/SEARCHHH)

- Built **SEARCHHH**, a privacy-forward Android app (inside an EinkBro base) that
  searches configured public opportunity portals on-device, de-duplicates and
  follows bounded same-host links, with durable offline Room storage and an
  authenticated local MCP endpoint for external AI clients.
- Variant branch **GradLink** targets South African graduates (FNB App Academy
  brief): jobs without experience requirements plus funding/entrepreneurship
  paths, demoable offline with no cloud account.
- Published **8 releases (v0.1.0–v0.4.0) with downloadable debug APKs and
  SHA256SUMS**, each gated by sequential GitHub Actions build/test runs.

#### perplexity-connector — MCP tooling, search engine & AI manhwa pipeline
`TypeScript/Node · Python · MCP · Vercel · Docker · GitHub Actions`
[github.com/regularshowrigby8-create/perplexity-connector](https://github.com/regularshowrigby8-create/perplexity-connector)

- Built a **free self-hosted MCP connector letting Perplexity work directly with
  a GitHub account** (code search, file/commit, branches, PRs/issues) via the
  GitHub REST API with a server-side token — no Perplexity API key or Sonar
  billing; deployable on Vercel's free tier. Includes Windows/macOS/Linux
  autostart, token-safety and self-check tooling.
- Built **Nighthawk**, a fusion crawler/search engine (119 remote engines +
  86-engine crawl arsenal + local full-text vault) returning hosted files,
  open calls and datasets with funder/amount/closing-date metadata; shipped
  with Docker, Fly.io, Render, Netlify and Railway configs and a no-build
  single-file launcher.
- Built the **“Duality” AI manhwa production system**: a Markdown “story law”
  bible (19-chapter arc, locked character canon), prompt/consistency verifiers,
  ComfyUI/Kaggle GPU and CPU practice tooling, and a GitHub-hosted live-GPU
  endpoint scout merged to `main` (PR #2). Live site listed on repo:
  https://perplexity-connector.vercel.app

#### LinkHive (repo: linc) — South Africa-first marketplace prototype
`React · TypeScript · Vite · Tailwind-style CSS`
[Branch `arena/9f751416-linc`](https://github.com/regularshowrigby8-create/linc/tree/arena/9f751416-linc)

- Designed and prototyped **LinkHive**, a responsive marketplace connecting
  people/businesses who need work done with people/businesses who provide it:
  consumer product surface, workspace profiles with per-profile accents,
  marketing landing page and get-started funnel, iterated to v0.4.0 with
  recorded live-deployment checks.
- Wrote the full build specification (data contracts, state machines,
  implementation order, QA checklist) before prototyping. Prototype uses mock
  data/client-side state — described as a prototype, not a live product.

#### STA1610 Exam-Prep Workspace (repo: random-projects)
`JavaScript/Node · HTML/CSS · Docker & PaaS configs`
[Branch `arena/4ec62dab-random-projects`](https://github.com/regularshowrigby8-create/random-projects/tree/arena/4ec62dab-random-projects)

- Built a **statistics exam-prep site**: 23 topic guides, past-paper solutions,
  calculators and a formula sheet, redesigned with a motion shell and
  truthful (non-animated) stat counters.
- Delivered as standalone HTML, a **print-optimised PDF edition**, and a
  dependency-free Node static host with ready configs for Docker, Coolify,
  Dokploy, Dokku, CapRover, Kamal, Netlify, Cloudflare Pages, Render and Surge.
  Site listed on repo: https://sta1610.vercel.app

### Technical skills (derived from the repos above)

- **Languages:** Python · Kotlin · Java · TypeScript · JavaScript · SQL/Room · Shell · HTML/CSS
- **Mobile:** Android (Gradle/Kotlin, Jetpack Compose, WebView, Room), Android TV, GitHub-hosted APK builds & signing checks
- **Backend & tooling:** FastAPI, MCP servers/connectors, REST APIs, crawlers/search fusion, local full-text indexes
- **Web:** React + Vite, Vercel/Netlify deployments, single-file/no-build deployments, GitHub Pages
- **CI/CD & quality:** GitHub Actions, CodeQL, Dependabot, Android lint/JUnit gates, pytest/system test suites, secret scanning (gitleaks), commitlint
- **DevOps:** Docker/docker-compose, Render/Fly.io blueprints, self-hosted deploy layers (Coolify/Dokploy/Dokku)
- **AI-assisted development:** multi-agent spec/verify factory workflows, prompt-consistency systems, BYO-key MCP plumbing
- **Creative tech (branch prototype):** Blender/MakeHuman 3D portrait pipeline, offline 360° viewers

---


## 2) EVIDENCE MAP — every resume claim ↔ the link that proves it

### Account totals (audited 27 Dec 2026)

| Metric | Value |
|---|---|
| Public repositories | **7** (all public, none archived, none forks) |
| Branches across account | **86** (SAVAGE-TECH-CORNER- 63 · perplexity-connector 6 · linc 6 · SEARCHHH 5 · tv 3 · random-projects 2 · microsft-git 1) |
| Commits on default branches | **133** (SAVAGE 121 · perplexity-connector 4 · tv 2 · microsft-git 3 · SEARCHHH 1 · linc 1 · random-projects 1) |
| Author-search commit hits (`author:regularshowrigby8-create`) | 130 |
| Longest branch histories | SAVAGE `arena/d8921aa9…` **393 commits** reachable from tip (272 ahead of `main`) · SEARCHHH longest **74** (73 ahead) · perplexity Nighthawk **64** (63 ahead) · LinkHive **19** (18 ahead) · tv sculpture **16** (15 ahead) |
| Pull requests | SAVAGE 25 (all open) · SEARCHHH 3 (open) · perplexity-connector 2 (1 merged, 1 open) · linc 1 (open) |
| Releases | SAVAGE **16** · SEARCHHH **8** · all other repos 0 |
| Gists / organisations | 0 / none |

⚠️ **Do not add branch commits together** — claims like “272 + 208 + 195 … commits” would double-count, because the 63 SAVAGE branches share most of their history. The honest headline numbers are the ones in the table above.

### Flagship evidence links

- **SAVAGE-TECH-CORNER-** — [Repo](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-) · [All 16 releases](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/releases) · [Nova 3.7.0 PR #25](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/pull/25) · [Seedless finder lanes PR #24](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/pull/24) · [ZeroPlay/ DebridStream PR #18](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/pull/18) · [Android browser deliverable PR #17](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/pull/17) · Homepage https://zeroplay-first-finder-temp.vercel.app *(as listed in repo settings)*
- **SEARCHHH** — [Repo](https://github.com/regularshowrigby8-create/SEARCHHH) · [Longest branch (74 commits, 1,362 files)](https://github.com/regularshowrigby8-create/SEARCHHH/tree/arena/132b2d0f-searchhh) · [GradLink branch](https://github.com/regularshowrigby8-create/SEARCHHH/tree/arena/01ba5df7-searchhh) · [All 8 releases (v0.1.0–v0.4.0 APKs)](https://github.com/regularshowrigby8-create/SEARCHHH/releases)
- **perplexity-connector** — [Repo](https://github.com/regularshowrigby8-create/perplexity-connector) · Homepage https://perplexity-connector.vercel.app *(as listed in repo settings)*
- **linc / LinkHive** — [Repo](https://github.com/regularshowrigby8-create/linc) · [Prototype branch](https://github.com/regularshowrigby8-create/linc/tree/arena/9f751416-linc) · [Spec branch `The-plan`](https://github.com/regularshowrigby8-create/linc/tree/The-plan) · Homepage https://linkhive-chi.vercel.app *(as listed in repo settings)*
- **random-projects / STA1610** — [Repo](https://github.com/regularshowrigby8-create/random-projects) · [STA1610 branch](https://github.com/regularshowrigby8-create/random-projects/tree/arena/4ec62dab-random-projects) · Homepage https://sta1610.vercel.app *(as listed in repo settings)*
- **tv (3D sculpture R&D)** — [Repo](https://github.com/regularshowrigby8-create/tv) · [Sculpture pipeline branch](https://github.com/regularshowrigby8-create/tv/tree/arena/077e9775-tv)
- **microsft-git (training exercise)** — [Repo](https://github.com/regularshowrigby8-create/microsft-git) · [Exercise issue #1](https://github.com/regularshowrigby8-create/microsft-git/issues/1)

---

## 3) FULL AUDIT — repo by repo, branch by branch

### 3.1 SAVAGE-TECH-CORNER- — “The ultimate tech hub” ⭐ FLAGSHIP — lead with this
- **Link:** https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER- · **Created:** 10 Oct 2026 · **Last push (any branch):** 27 Dec 2026 · **Size:** 202,687 KB · **License:** MIT · **Homepage listed:** https://zeroplay-first-finder-temp.vercel.app
- **GitHub languages (`main`):** Python 578,703 bytes · Java 46,677 · JavaScript 15,260 · Shell 11,336 · HTML 10,069 · TypeScript 2,394 · Makefile 759. Sole contributor (121/121 commits on `main`).
- **`main` (121 commits, 419 files, last commit 13 Oct 2026 — “Factory rework 2”):** the multi-agent factory platform + **Savage Browser** (`com.savage.soulbrowser`, Soul Browser Shell, Android API 26–35). Layout: `tools/` (108 files), `factories/` (75), `factory-2/` (45), `docs/` (42), `shell/` (31), `frontend/`, `backend/`, `.claude/` agent/skill definitions, GitHub workflows (Android build, dual code review, quality conveyor, model discovery). Contains zips/APKs — explains the ~200 MB size.
- **The Nov–Dec work is NOT on `main`:** 62 other branches carry the Nova TV/mobile Kotlin apps (230–280 `.kt` files per branch), finder/server-pool engines (Python→Kotlin translations), CI build-log diagnostics and ZeroPlay TV. Longest: `arena/d8921aa9-savage-tech-corner` — **393 commits reachable, 858 files, 272 ahead of `main`** ([branch](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/d8921aa9-savage-tech-corner) · [compare](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/compare/main...arena/d8921aa9-savage-tech-corner)). `sealed-factory` is an **orphan branch** (no common ancestor with `main`, 9 commits, 15 Oct 2026, self-verifying published component: “171 factories, 201/201 checks passed” per its commit message).
- **Releases (16, all tagged):** Savage Browser v1.0.0 → v2.0.4 (+ builds 113–116), ZeroPlay TV v1.0.0–v1.0.3 for Xiaomi TV Box S (ARMv7), ZeroPlay TV codebase-Markdown download — https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/releases
- **PRs (25, all still open — 0 merged):** feature PRs #17 Android browser deliverable, #18 ZeroPlay DebridStream single-file Netlify/Vercel site, #20–#22 Nova TV/finders/responsive cards, #23 discovery fix, #24 seedless finder lanes, #25 Nova 3.7.0-multi-host (26 Dec 2026); PR #1 audit fixes; PRs #2–#16 are Dependabot bumps. **Resume wording must say “open PR / feature branch”, not “merged”, for Nova work.**

**Every branch (regularshowrigby8-create/SAVAGE-TECH-CORNER-)** — ahead/behind vs `main` (GitHub compare; `arena/*` = AI-agent session branches):

| Branch | Ahead | Behind | Head commit |
|---|---:|---:|---|
| [arena/d8921aa9-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/d8921aa9-savage-tech-corner) | 272 | 0 | CI build log (auto) - nova-build run 51607132944 |
| [fix/finder-rewrite](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/fix/finder-rewrite) | 208 | 0 | feat(nova): add copyable finder diagnostics tile |
| [arena/e433ee9a-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/e433ee9a-savage-tech-corner) | 195 | 0 | fix(nova): use range file channel for positional writes |
| [arena/52163894-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/52163894-savage-tech-corner) | 187 | 0 | ci(nova): record build diagnostics for run 49945164997 |
| [arena/2d05fa02-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/2d05fa02-savage-tech-corner) | 145 | 0 | CI build log (auto) - nova-build run 52030877142 |
| [arena/5223ef6f-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/5223ef6f-savage-tech-corner) | 111 | 0 | docs(sealed): the emulator leg passed on the next run, which is what makes it a flake |
| [arena/nova-savage-changes](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/nova-savage-changes) | 96 | 0 | test(nova): close pool coverage gaps |
| [arena/nova-finder](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/nova-finder) | 92 | 0 | fix(nova): repair the escaped quotes in the shared delay formatter |
| [arena/nova-responsive-cards](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/nova-responsive-cards) | 85 | 0 | nova: remove the Debug section entirely (screens, diagnostics engine, route, settings entries) |
| [nova/responsive-cards-and-imports](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/nova/responsive-cards-and-imports) | 83 | 0 | nova: responsive card scaling, both-app theme retune, on-device diagnostics, five imported finder features |
| [nova-work](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/nova-work) | 82 | 0 | lint: opt in to UnstableApi for CueGroup.presentationTimeUs in SubtitleOffset |
| [arena/736b6270-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/736b6270-savage-tech-corner) | 81 | 0 | ci(nova): guard reports for run 44508215017 |
| [arena/nova-final-debug](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/nova-final-debug) | 77 | 0 | fix(sources): make the website adder work, and add an addon adder |
| [arena/nova-servers-20261125](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/nova-servers-20261125) | 75 | 0 | nova(finder): two-nature, precision-governed server discovery |
| [nova-tv-v2](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/nova-tv-v2) | 74 | 0 | docs(nova): record the green CI run and APK digests for c7c8042 |
| [arena/nova-mobile-downloads](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/nova-mobile-downloads) | 71 | 0 | ci(nova): record build diagnostics for run 44653228981 |
| [nova-tv-finder-arvio](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/nova-tv-finder-arvio) | 57 | 0 | nova-tv: TV UI pass, Source Finder, ARVIO single player |
| [arena/f7071fc1-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/f7071fc1-savage-tech-corner) | 55 | 0 | docs(nova): the build is finalised -- both APKs, signed and verified |
| [arena/adfe5265-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/adfe5265-savage-tech-corner) | 46 | 0 | fix(nova): retry incomplete discovery and catalogue pages |
| [tv-bugfixes](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/tv-bugfixes) | 40 | 0 | Fix ZeroPlay TV shell Back race, renderer crash, offline recovery and CI version drift |
| [arena/6cd374b4-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/6cd374b4-savage-tech-corner) | 39 | 0 | Document ZeroPlay TV audit deployment |
| [nova-fix](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/nova-fix) | 32 | 0 | Qualify MAX_SHELL_RENDERS from the harvester |
| [arena/ae20c772-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/ae20c772-savage-tech-corner) | 30 | 0 | Add dedicated TV nav engine, spotlight and FastStream surface |
| [tv](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/tv) | 30 | 0 | Make FastStream the default direct server player |
| [arena/30d8446e-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/30d8446e-savage-tech-corner) | 28 | 0 | tools: anti-hallucination and anti-padding audits, both wired into the gates |
| [arena/acbde91b-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/acbde91b-savage-tech-corner) | 28 | 0 | Add direct TV codebase download asset workflow |
| [arena/d7793b18-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/d7793b18-savage-tech-corner) | 25 | 2 | feat(build): delete all tracked APK binaries, keep the architecture (fail-closed) |
| [arena/c0f46565-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/c0f46565-savage-tech-corner) | 20 | 0 | Fix use-before-declaration in the page-candidate trace |
| [arena/cd0a682a-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/cd0a682a-savage-tech-corner) | 20 | 0 | fix(nova): verify website evidence and configured addon endpoints independently |
| [finder/two-lane-discovery](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/finder/two-lane-discovery) | 18 | 0 | Fix the server test against the renamed engine and its bad byte copy |
| [arena/1f43b954-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/1f43b954-savage-tech-corner) | 12 | 0 | Replace the hand-rolled D-pad math with a real spatial-navigation engine |
| [arena/5c5ab31b-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/5c5ab31b-savage-tech-corner) | 12 | 0 | chore: relaunch zexxplay temporary preview |
| [arena/2a9687aa-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/2a9687aa-savage-tech-corner) | 9 | 0 | ci(nova): support build-only Android runs [build-only] |
| [Agent-to-implement-these-changes-to-factories](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/Agent-to-implement-these-changes-to-factories) | 1 | 120 | Add files via upload |
| [arena/3d39128b-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/3d39128b-savage-tech-corner) | 1 | 0 | feat(tv): apply corrected premium Home and navigation redesign |
| [arena/56818369-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/56818369-savage-tech-corner) | 1 | 0 | docs: audit the sealed-factory branch, deliver the hardening as a patch |
| [claude/repo-audit-fixes](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/claude/repo-audit-fixes) | 1 | 73 | Audit fixes: ignore secrets, harden manifest, correct maturity claims |
| [dependabot/github_actions/actions/checkout-7](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/github_actions/actions/checkout-7) | 1 | 47 | Bump actions/checkout from 4 to 7 |
| [dependabot/github_actions/actions/setup-node-7](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/github_actions/actions/setup-node-7) | 1 | 48 | Bump actions/setup-node from 4 to 7 |
| [dependabot/github_actions/actions/setup-python-7](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/github_actions/actions/setup-python-7) | 1 | 10 | build(deps): bump actions/setup-python from 5 to 7 |
| [dependabot/github_actions/actions/upload-artifact-7](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/github_actions/actions/upload-artifact-7) | 1 | 3 | build(deps): bump actions/upload-artifact from 4 to 7 |
| [dependabot/github_actions/gitleaks/gitleaks-action-3](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/github_actions/gitleaks/gitleaks-action-3) | 1 | 15 | build(deps): bump gitleaks/gitleaks-action from 2 to 3 |
| [dependabot/npm_and_yarn/commitlint/config-conventional-21.2.3](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/npm_and_yarn/commitlint/config-conventional-21.2.3) | 1 | 46 | Bump @commitlint/config-conventional from 19.8.1 to 21.2.3 |
| [dependabot/npm_and_yarn/eslint-10.12.0](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/npm_and_yarn/eslint-10.12.0) | 1 | 46 | Bump eslint from 9.39.5 to 10.12.0 |
| [dependabot/npm_and_yarn/knip-6.40.0](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/npm_and_yarn/knip-6.40.0) | 1 | 46 | Bump knip from 5.88.1 to 6.40.0 |
| [dependabot/npm_and_yarn/size-limit-14.2.0](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/npm_and_yarn/size-limit-14.2.0) | 1 | 46 | Bump size-limit from 11.2.0 to 14.2.0 |
| [dependabot/npm_and_yarn/testing-library/jest-dom-7.0.1](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/npm_and_yarn/testing-library/jest-dom-7.0.1) | 1 | 46 | Bump @testing-library/jest-dom from 6.9.1 to 7.0.1 |
| [dependabot/pip/androguard-gte-4.1.4](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/pip/androguard-gte-4.1.4) | 1 | 2 | build(deps): update androguard requirement from >=3.4.0a1 to >=4.1.4 |
| [dependabot/pip/coverage-gte-7.16.2](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/pip/coverage-gte-7.16.2) | 1 | 2 | build(deps): update coverage requirement from >=7.6.0 to >=7.16.2 |
| [dependabot/pip/cryptography-gte-50.0.2](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/pip/cryptography-gte-50.0.2) | 1 | 2 | build(deps): update cryptography requirement from >=43.0.0 to >=50.0.2 |
| [dependabot/pip/jsonschema-gte-4.26.0](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/pip/jsonschema-gte-4.26.0) | 1 | 2 | build(deps): update jsonschema requirement from >=4.23.0 to >=4.26.0 |
| [dependabot/pip/pyopenssl-gte-26.4.0](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/dependabot/pip/pyopenssl-gte-26.4.0) | 1 | 2 | build(deps): update pyopenssl requirement from >=24.2.1 to >=26.4.0 |
| [arena/880c7a8f-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/880c7a8f-savage-tech-corner) | 0 | 2 | fix(launcher): add BrowserActivity alias class and manifest declaration to fix cached launcher intent crash |
| [arena/ac306e97-savage-tech-corner](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/arena/ac306e97-savage-tech-corner) | 0 | 119 | Initial factory setup: charter, contract, gates, skills, agents, workflows |
| [backend](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/backend) | 0 | 47 | fix(ci): add python dependencies step to factory-2-debug workflow |
| [factory-1](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/factory-1) | 0 | 116 | Apply Factory 1 scanner patch |
| [factory-2](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/factory-2) | 0 | 97 | Apply Factory 2 fail-closed pipeline patch |
| [frontend](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/frontend) | 0 | 47 | fix(ci): add python dependencies step to factory-2-debug workflow |
| [main](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/main) | 0 | 0 | Factory rework  2 |
| [pipeline](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/pipeline) | 0 | 47 | fix(ci): add python dependencies step to factory-2-debug workflow |
| [production](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/production) | 0 | 47 | fix(ci): add python dependencies step to factory-2-debug workflow |
| [sealed-factory](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/sealed-factory) | — | — | chore(sealed-factory): publish the sealed component |
| [shell](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/tree/shell) | 0 | 47 | fix(ci): add python dependencies step to factory-2-debug workflow |

### 3.2 SEARCHHH — “Search app” ⭐ STRONG SECOND PROJECT
- **Link:** https://github.com/regularshowrigby8-create/SEARCHHH · **Created:** 28 Sep 2026 · **Size:** 11,663 KB
- **`main` is a trap:** 1 commit (“Initial commit”), 1 file (README). All real work is on 4 `arena/*` branches. Never link a recruiter to plain `main` for this repo.
- **Longest branch `arena/132b2d0f-searchhh`:** 74 commits reachable, **73 ahead of `main`, 1,362 files** (Kotlin 428, Python 70, JS 58, XML 151…). README: privacy-forward opportunity-discovery workspace inside EinkBro — on-device portal search, bounded same-host following, de-duplication, durable Room session, authenticated local MCP endpoint, no bundled AI keys. CI includes Android verification, CodeQL, debug-APK milestones, factory workflow.
- **GradLink branch `arena/01ba5df7-searchhh`:** 15 commits, 145 files (Kotlin/Compose Android + FastAPI backend). FNB App Academy brief for South African graduates; 10 original UI concepts published via GitHub Pages.
- **Releases (8):** v0.1.0 tested APK → v0.2.0 backend+MCP → v0.3.0 global portals → v0.4.0 codebase catalogue (110 portal sources + 100-codebase catalogue), each with APK + screenshot + `SHA256SUMS`; plus 2 hosted debug-APK milestones (arm64/armv7/x86/x86_64). https://github.com/regularshowrigby8-create/SEARCHHH/releases
- **PRs (3, open):** #1 hosted debug APK verification · #2 Searchhh WebView/crawler integration · #3 one-verification-chain CI. Branch contributor on `main` is a bot (initial commit); branch work is under your account/AI-agent branches — describe as AI-assisted if asked. 

**Every branch (regularshowrigby8-create/SEARCHHH)** — ahead/behind vs `main` (GitHub compare; `arena/*` = AI-agent session branches):

| Branch | Ahead | Behind | Head commit |
|---|---:|---:|---|
| [arena/132b2d0f-searchhh](https://github.com/regularshowrigby8-create/SEARCHHH/tree/arena/132b2d0f-searchhh) | 73 | 0 | docs(ci-plan): link the restore finding to SAV-49 (High) |
| [arena/3674d801-searchhh](https://github.com/regularshowrigby8-create/SEARCHHH/tree/arena/3674d801-searchhh) | 41 | 0 | docs: identify formatted verification tip |
| [arena/01a0ea36-searchhh](https://github.com/regularshowrigby8-create/SEARCHHH/tree/arena/01a0ea36-searchhh) | 26 | 0 | Add hosted external relay for debug bundle |
| [arena/01ba5df7-searchhh](https://github.com/regularshowrigby8-create/SEARCHHH/tree/arena/01ba5df7-searchhh) | 14 | 0 | ci(pages): publish the docs folder as a static site |
| [main](https://github.com/regularshowrigby8-create/SEARCHHH/tree/main) | 0 | 0 | Initial commit |

### 3.3 perplexity-connector — “mcp connector for perplexity” ⭐ THREE PROJECTS, ONE REPO
- **Link:** https://github.com/regularshowrigby8-create/perplexity-connector · **Created:** 3 Nov 2026 · **Last push:** 19 Dec 2026 · **Homepage listed:** https://perplexity-connector.vercel.app · **Languages (`main`):** Python only (34,809 bytes)
- **⚠️ `main` ≠ the MCP connector.** `main` (4 commits, 6 files) is merged PR #2 (the only merged PR on the account): a GitHub-hosted **live-GPU endpoint scout** (`tools/live_gpu_scouter.py`, `selfhosted_gpu_scout.py` + tests, scheduled workflow) plus the Manhwa README. The connector itself is on `arena/13ca0619-perplexity-connector`.
- **Branch `arena/13ca0619-perplexity-connector` — the actual MCP connector:** 30 commits, 28 files, TypeScript (`src/github.ts`, `tools.ts`, `server.ts`, `api/mcp.ts`, Vercel config). Free self-hosted Perplexity↔GitHub MCP bridge using your own PAT server-side; `superassistant/` kit (Windows `.bat/.ps1`, macOS/Linux autostart, doctor self-check, clipboard token helpers).
- **Branch `arena/4736f488-perplexity-connector` — “Nighthawk”:** 64 commits, 142 files (Python 61, TSX/TS 17). Fusion crawler: 119 remote engines, 86-engine arsenal, local vault, Docker/Fly/Render/Netlify/Railway configs, single-file `index.html` launcher.
- **Branch `regularshowrigby8-create-patch-1` (open PR #1 “Manhwa story”) + `arena/a2f59a50…`:** “MANHWA PROJECT: DUALITY” — story/character law (WORLD_BIBLE v3.0, 19 chapters, Manar & Usher canon), 26 license files for the pinned tool stack, ComfyUI/Kaggle/CPU practice logs, 41-frame Chapter-1 list, compute16 GPU-readiness toolbench (16 scripts) and render-tool comparisons (SVG/Paper/Konva/p5…). 64 + 39 files.
- **Resume verdict:** lead with the MCP connector + Nighthawk for software roles; mention Manhwa as AI-pipeline/creative-tech experience. Always link the branch, and note the one merged PR honestly.

**Every branch (regularshowrigby8-create/perplexity-connector)** — ahead/behind vs `main` (GitHub compare; `arena/*` = AI-agent session branches):

| Branch | Ahead | Behind | Head commit |
|---|---:|---:|---|
| [arena/4736f488-perplexity-connector](https://github.com/regularshowrigby8-create/perplexity-connector/tree/arena/4736f488-perplexity-connector) | 63 | 3 | live search: the suite (one query per mode) |
| [arena/13ca0619-perplexity-connector](https://github.com/regularshowrigby8-create/perplexity-connector/tree/arena/13ca0619-perplexity-connector) | 29 | 3 | superassistant README: verbatim forced-xml tool-call test to isolate extension->proxy->GitHub chain from model |
| [regularshowrigby8-create-patch-1](https://github.com/regularshowrigby8-create/perplexity-connector/tree/regularshowrigby8-create-patch-1) | 9 | 3 | Add the Chapter 1 frame list (41 frames) for the GPU render stage |
| [arena/a2f59a50-perplexity-connector](https://github.com/regularshowrigby8-create/perplexity-connector/tree/arena/a2f59a50-perplexity-connector) | 7 | 0 | Add source-based Chapter 1 comic page render |
| [arena/25673a13-perplexity-connector](https://github.com/regularshowrigby8-create/perplexity-connector/tree/arena/25673a13-perplexity-connector) | 0 | 1 | Run GPU scout automatically after merge |
| [main](https://github.com/regularshowrigby8-create/perplexity-connector/tree/main) | 0 | 0 | Merge pull request #2 from regularshowrigby8-create/arena/25673a13-perplexity-connector |

### 3.4 linc — “a business app for individual” — LinkHive prototype
- **Link:** https://github.com/regularshowrigby8-create/linc · **Created:** 22 Oct 2026 · **Homepage listed:** https://linkhive-chi.vercel.app
- **`main`:** 1 commit, 3 files (README “a business app for individual”, LICENSE, .gitignore). **Real work:** branch `arena/9f751416-linc` — 19 commits, **18 ahead**, 136 files (TSX 63, TS 21, CSS 6): **LinkHive**, a responsive clickable prototype of a South-Africa-first connection marketplace (React/TypeScript/Vite, mock data, client-side state). Commit history shows v0.3.0/v0.4.0 deployments with live verification, marketing landing/funnel, GitHub Pages demo (later removed), and a final design revert (“warm paper, Meridian only on workspace profiles”).
- **Branch `The-plan`** (2 ahead): the complete LinkHive website specification + idea file (also open PR #1 “Add files via upload”). Branches `The-app`, `The-website` and the long `Tools-imported-…` branch are identical to `main` (initial commit only) — empty placeholders.
- **Resume verdict:** good “product design + prototyping” story. Its README explicitly says **“not a live product… no payment/wallet/verification connected”** — keep the word *prototype*.

**Every branch (regularshowrigby8-create/linc)** — ahead/behind vs `main` (GitHub compare; `arena/*` = AI-agent session branches):

| Branch | Ahead | Behind | Head commit |
|---|---:|---:|---|
| [arena/9f751416-linc](https://github.com/regularshowrigby8-create/linc/tree/arena/9f751416-linc) | 18 | 0 | revert marketing to warm paper, keep Meridian only on workspace profiles |
| [The-plan](https://github.com/regularshowrigby8-create/linc/tree/The-plan) | 2 | 0 | Implementations and extra clarification  |
| [The-app](https://github.com/regularshowrigby8-create/linc/tree/The-app) | 0 | 0 | Initial commit |
| [The-website](https://github.com/regularshowrigby8-create/linc/tree/The-website) | 0 | 0 | Initial commit |
| [Tools-imported-from-different-GitHub-projects-to-compile-and-assist-with-website-building--import-only-ready-to-use-tools-that-can-be-used-immediately-with-no-configuration](https://github.com/regularshowrigby8-create/linc/tree/Tools-imported-from-different-GitHub-projects-to-compile-and-assist-with-website-building--import-only-ready-to-use-tools-that-can-be-used-immediately-with-no-configuration) | 0 | 0 | Initial commit |
| [main](https://github.com/regularshowrigby8-create/linc/tree/main) | 0 | 0 | Initial commit |

### 3.5 random-projects — “a building station for websites and applications” — STA1610 site
- **Link:** https://github.com/regularshowrigby8-create/random-projects · **Created:** 25 Oct 2026 · **Homepage listed:** https://sta1610.vercel.app
- **`main`:** 1 commit, README only. **Branch `arena/4ec62dab-random-projects`:** 10 commits, 9 ahead, 26 files — a **STA1610 statistics exam-prep workspace** (23 topic guides, past-paper solutions, calculators, formula sheet) with redesigned shell/motion, a dependency-free Node static host, standalone HTML download, print-optimised PDF, and deploy configs for Coolify/Dokploy/Dokku/CapRover/Kamal/Docker/Netlify/Cloudflare/Render/Surge plus `docs/DEPLOY-ALTERNATIVES.md` (Vercel-alternative research; includes the noted “stop relying on Vercel / self-hosted deploy layer” commits).
- **Resume verdict:** small but complete, deployed, user-facing — a safe supporting bullet for web/deploy skills.

**Every branch (regularshowrigby8-create/random-projects)** — ahead/behind vs `main` (GitHub compare; `arena/*` = AI-agent session branches):

| Branch | Ahead | Behind | Head commit |
|---|---:|---:|---|
| [arena/4ec62dab-random-projects](https://github.com/regularshowrigby8-create/random-projects/tree/arena/4ec62dab-random-projects) | 9 | 0 | Add a print-optimised PDF edition of the guide |
| [main](https://github.com/regularshowrigby8-create/random-projects/tree/main) | 0 | 0 | Initial commit |

### 3.6 tv — “building a valid streaming app” — ⚠️ repo name vs content mismatch
- **Link:** https://github.com/regularshowrigby8-create/tv · **Created:** 20 Oct 2026 · **Size:** 163,581 KB · **Last push:** 18 Dec 2026
- **`main`:** 2 commits, 39 files = **37 WhatsApp reference JPGs** + README (no streaming code). The image set is the subject/reference material for the branch work.
- **Branch `arena/077e9775-tv`:** 16 commits, 15 ahead, **diverged** (1 behind), 166 files (Python 20, HTML/JS viewers, GLB/OBJ meshes, NPZ data): a **multi-engine 3D portrait-sculpture pipeline** — head-scan import → fit/correspondence → bust form → hair → repaint/subdiv/4096 atlas → Cycles QA renders, turntable + Hero renders, quality-inspection sheets, a GitHub Actions workflow publishing a 360° artifact bundle. Branch `arena/12662799-tv` adds a standalone offline sculpture viewer (single HTML file).
- **Resume verdict:** do **not** present `tv` as a streaming-app project — no streaming code exists in this repo (the streaming apps are in SAVAGE-TECH-CORNER-). List it only as creative-tech/3D prototyping if relevant to the role, with the branch link.

**Every branch (regularshowrigby8-create/tv)** — ahead/behind vs `main` (GitHub compare; `arena/*` = AI-agent session branches):

| Branch | Ahead | Behind | Head commit |
|---|---:|---:|---|
| [arena/077e9775-tv](https://github.com/regularshowrigby8-create/tv/tree/arena/077e9775-tv) | 15 | 1 | Correspondence: the stage that was missing between base and scan |
| [arena/12662799-tv](https://github.com/regularshowrigby8-create/tv/tree/arena/12662799-tv) | 1 | 1 | Add standalone offline sculpture viewer |
| [main](https://github.com/regularshowrigby8-create/tv/tree/main) | 0 | 0 | Subject  |

### 3.7 microsft-git — “Exercise: Introduction to Git” — training, not a project
- **Link:** https://github.com/regularshowrigby8-create/microsft-git · **Created:** 27 Jun 2026 · 1 branch (`main`), 3 commits (2 by `github-actions[bot]`, 1 by you), 32 files.
- GitHub Skills “Introduction to Git” exercise repo (devcontainer exercise-monitor hooks, step workflows, small HTML/CSS/JS site in `src/`). Tracker issue: [#1](https://github.com/regularshowrigby8-create/microsft-git/issues/1).
- **Resume verdict:** at most a one-line “Git/GitHub coursework (GitHub Skills)” under training — never as a built product.

**Every branch (regularshowrigby8-create/microsft-git)** — ahead/behind vs `main` (GitHub compare; `arena/*` = AI-agent session branches):

| Branch | Ahead | Behind | Head commit |
|---|---:|---:|---|
| [main](https://github.com/regularshowrigby8-create/microsft-git/tree/main) | 0 | 0 | Set repository name |

---

## 4) HONESTY CHECKS & FIXES BEFORE YOU APPLY

**What will impress:** real releases with downloadable APKs + checksums (SAVAGE v2.0.4, ZeroPlay TV, SEARCHHH v0.4.0); CI-gated builds; 86 branches of genuine iteration; deployed sites; a merged PR (#2 GPU scout).

**What an employer will notice if they click through:**
1. **Four repos look empty on `main`** (SEARCHHH, linc, random-projects = initial commit; tv = photos). Link branches/PRs from your resume (done in §1–§2), and ideally merge your best arena branch into `main` per repo — or at minimum update each `main` README to point at the real branch.
2. **Almost no PRs are merged** (1 merged account-wide). Either merge the flagship PRs you want to claim, or keep resume wording as “on feature branch / open PR #__” (already worded that way in §1). Don't write “developed and merged” for Nova/SEARCHHH/LinkHive.
3. **Profile is blank** (no name, bio, location, website). Set them — recruiters check the profile before the repos. Also add repo **topics** (currently empty on all 7) and pin SAVAGE-TECH-CORNER-, SEARCHHH and perplexity-connector.
4. **Date reality:** `main` of SAVAGE hasn't changed since 13 Oct 2026 while branches ran to 27 Dec — that's fine *if* you explain the branch workflow; unexplained, it looks inactive. A short “active development on branches” note in the SAVAGE README fixes this.
5. **AI-assisted work:** many branches are `arena/*` agent sessions and the sole contributor is your account. If asked, describe accurately: “I direct AI coding agents with spec/verify gates that I built (the factory system) and review/merge the output.” That is a legitimate, modern workflow — claiming 393 hand-written commits would not survive an interview.
6. **Stars/forks = 0 everywhere** and followers = 0: normal for a new account (created Feb 2026); don't claim “open-source adoption”. Claim *releases shipped*, which is verifiable.

**Suggested 30-minute fix order:** ① fill profile name/bio/location/website ② pin the 3 flagship repos + add topics ③ merge (or fast-forward) the best branch in SEARCHHH + linc + random-projects into `main`, or add a one-line “start here → branch link” to each main README ④ re-check the 3 homepage URLs are live, then keep them on the resume.

---

## 5) METHOD & CAVEATS

- Source: authenticated GitHub API via `gh` (`/user/repos`, `/branches`, `/commits?sha=…`, `/compare/main...branch`, `/pulls`, `/releases`, `/languages`, git trees, READMEs per branch). The Arena GitHub *connector* returned “unsupported” for this session, so the equivalent authenticated GitHub API was used instead.
- Branch “ahead” = GitHub compare `ahead_by` vs default branch. The compare *commit list* is capped at 250 entries by GitHub, so `ahead_by` (count) is reported, not list length. “Commits reachable from tip” was counted directly via `/commits?sha=` for the longest branches. Branches share history — never sum across branches.
- Language byte-counts are GitHub Linguist figures for each repo's default branch; per-branch language mixes were inferred from file extensions in the git tree.
- Homepage URLs are reproduced exactly as stored in each repo's settings; verify they still resolve before printing them on a resume.
- Audited 27 Dec 2026. Branches/PRs move — re-run before a major application round if months have passed.
