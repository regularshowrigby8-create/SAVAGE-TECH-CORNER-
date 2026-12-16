# Nova branch and release history

## Consolidation layout

`nova-tv/` is the single active Nova source tree and is at **versionCode 4 / versionName 1.3.0**. Older code is retained in Git history as source snapshots or side-line merge ancestry, not copied into `archive/` directories. This avoids multiple editable copies of the same Android app.

The active source was merged from `origin/arena/cd0a682a-savage-tech-corner` at `bf08404002dc0063e21f0f434e0f89913be22fcc` (2026-12-01), in merge `ab25f340ddd2dce84ea3096882b12b8b07edb128`. The v1.1.0 checkpoint `747df029` is already an ancestor of that source line, so it has no duplicate snapshot.

## Historical source lines

| Line / checkpoint | Original ref and tip | How it is retained here |
|---|---|---|
| v1.3.0 active | `origin/arena/cd0a682a-savage-tech-corner` · `bf08404002dc0063e21f0f434e0f89913be22fcc` · 2026-12-01 | Active tree at `nova-tv/`; merge `ab25f340ddd2dce84ea3096882b12b8b07edb128`. |
| v1.1.0 two-lane discovery | `origin/finder/two-lane-discovery` · `747df029` · 2026-11-27 | Ancestor of v1.3.0; reachable in its history, no second tree. |
| v1.0.0 server-discovery / release | `origin/arena/nova-servers-20261125` · `94a3bcb1fd33e9c484f457c7870beaa2e28cd50e` · 2026-11-25 | Source-only snapshot `b6fa7809686e254ce2676331d3f64608b35aa37f`; retained by merge `08e3a566476900f0038f7a7215ea117e7e9c5842`. |
| v1.0.0 diagnostic build / finder probe | `origin/arena/2a9687aa-savage-tech-corner` · `ab8f901b126e8977da9d4a168ddb3ca67514d432` · 2026-11-24 | Original non-APK history retained by history-only merge `24f4a62db3f6be314a906b10da9b1627c042647a`. |
| v1.0.0 finder-fix / flight-recorder work | `origin/arena/nova-fix` · `a1c5e3dbcf20c05a03a0d82699e9199fd5a61d11` · 2026-11-24 | Original non-APK history retained by history-only merge `d411c4dfd11c7f624c68f4adbaaa272af9457968`. `origin/nova-fix` was the same tip. |
| v1.0.0 pool / test follow-up | `origin/arena/nova-savage-changes` · `241b7d9cf281387921aa649434b163d01797bd6e` · 2026-11-23 | Source-only snapshot `8c0e5396c285958b850acd43294764e202563793`; retained by merge `f2aa4bf8be61d33727321e2aaa73bdcb6123bed7`. |
| v1.0.0 responsive-cards line | `origin/arena/nova-responsive-cards` · `0aba61a0bb77325c4c2dbf12821f0f51e3e79786` · 2026-11-20 | Source-only snapshot `c3c4ebb3ae16c94fedcfa90ce25e69db727bacef`; retained by merge `4ba2ae985b847aa29524c19265574d505338ca3c`. |
| Finder patch / crawl diagnostics | `origin/arena/adfe5265-savage-tech-corner` · `6425556832253671e229db44e6238965d594b4c1` · 2026-11-21 | Original non-APK history (including the patch-verification tools and reports) retained by history-only merge `a73a78a99b0cdeaa7d3a55dd7c4b02e11950d56e`. |
| Build and quality guards | `origin/arena/736b6270-savage-tech-corner` · `5a8efde2ed164623fccffe472aaa06deb266492e` · 2026-11-19 | Original non-APK history retained by history-only merge `ecf8d3c8dc3c068544388cba7e8eb60f78417b4f`. |

The history-only merges deliberately keep the v1.3.0 tree authoritative; they do not copy older, competing implementations into the active app. To inspect a retained snapshot, use, for example:

```sh
git show b6fa7809686e254ce2676331d3f64608b35aa37f:nova-tv/android/app/build.gradle.kts
git show c3c4ebb3ae16c94fedcfa90ce25e69db727bacef:nova-tv/android/app/src/main/java/dev/nova/tv/ui/screens/NovaHome.kt
git show ab8f901b126e8977da9d4a168ddb3ca67514d432:nova-tv/android/app/src/debug/java/dev/nova/tv/finder/diag/FinderProbeActivity.kt
```

## APK policy and metadata

The three source-only snapshots above were created from the original branch trees, carrying `nova-tv/` and its Nova-specific Android/Python workflows only. Nova release-artifact directories and Nova `.apk` paths were excluded. The original APK-bearing branch commits were **not** made ancestors of this task branch. The hashes below identify those historical artifacts without storing the binaries in the consolidated history.

Historical v1.0.0 release APKs on `94a3bcb1` (sizes and SHA-256 checked against the original Git blobs):

| Artifact | Size | SHA-256 |
|---|---:|---|
| Nova TV release APK | 8,557,684 bytes | `e5241b87b4d4e2651de2851b156d570efc81a41c3397da780f4efbd4be599694` |
| Nova mobile release APK | 8,885,347 bytes | `49fb94385a12ddacc0a679825dbcfcad3095eda05cf992140983ecb8536d7eaa` |

For comparison, GitHub Actions run [46543261084](https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/actions/runs/46543261084) built from `bf084040` and uploaded these **artifact archives** (not APK file digests): TV archive ID `15439140151`, 5,381,972 bytes, SHA-256 `58f8bb863ed6e1f91f4bee7e9f84750b4c9bc454cb00a284e5481b24a8e1ef7a`; mobile archive ID `15438032507`, 5,688,124 bytes, SHA-256 `eb5e2fede722499e79fa58443c64467368f9efc5710e52e2c5eca5a1865aa287`. The sandbox could not download those archives, so these archive values come from Actions artifact metadata; they must not be mistaken for APK sizes or hashes.

## Verification scope

- The v1.3.0 Android workflow run `46543261084` passed its build, unit-test, lint, release-build, APK-verification, renderer-marker, and artifact-upload steps. It was not an emulator or live finder test.
- The pinned standalone Kotlin finder harness ran against the exact `bf084040` source export and passed **30/30** deterministic tests. It is not an Android-device test.
- Diagnostic run `45445642553` passed its build and crawl checks but failed emulator smoke. Its evidence artifact could not be downloaded, so the runtime cause remains unknown.
- A local Android SDK/emulator was unavailable during this consolidation. No claim is made here that older snapshots or live discovery were re-tested.

The consolidated task branch can be checked for Nova release APK paths with:

```sh
git rev-list --objects HEAD | awk '$2 ~ /^artifacts\/nova-(tv|mobile)\/.*\.apk$/ || $2 ~ /^nova-tv\/.*\.apk$/'
```

No matching Nova APK path should be returned.
