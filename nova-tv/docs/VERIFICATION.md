# Nova fail-closed verification

## Run it

From the repository root (Python 3.10+; standard library only for the runner):

```sh
python3 -m unittest discover -s nova-tv/ops/tests -v
python3 nova-tv/ops/verify_work.py --scope offline
# On a machine with Java, Android SDK and Gradle dependency access:
python3 nova-tv/ops/verify_work.py --scope build
```

`offline` runs source completeness checks, the runner's negative controls,
Kotlin structural lint, executable Kotlin finder-logic regressions, the Python
tests, and the existing translated audit. Offline means no live target probes;
the first toolchain installation below does require package-registry access.
`build` additionally performs a clean Gradle build, both flavors' debug unit
tests and lint, and both flavors' debug and release assembly. It requires
nonempty, passing JUnit reports for each flavor and all four APKs. There is no
skip/ignore-failure option. Resolve a missing prerequisite rather than lowering
a gate to obtain PASS.

Each invocation creates a unique ignored `nova-tv/reports/verify-*/` directory.
`report.json` records commit, working-tree status, required and incomplete
checks, commands, logs, artifact hashes and explicit unverified areas. It is
written before work begins and after each check. An interrupted/killed runner
leaves RUNNING or FAIL, never a newly issued PASS. SIGKILL/power loss cannot be
caught: a stale RUNNING report is incomplete, not success. Reports are not
cryptographically authenticated and must not be accepted from untrusted jobs.

Commands run without a shell, with a deadline, and their real exit status is
checked. A timeout/interrupt terminates the process group, including child
processes. A zero exit with empty output is rejected. Python tests must report
a positive count and unqualified OK: skipped tests do not silently pass. The
translated audit must contain at least the existing 193 individually proven
checks with consistent totals. The runner fails fast, listing remaining checks
as incomplete; it never claims they executed.

The APK check verifies ZIP integrity, manifest/resources/DEX presence and the
existing renderer marker, and records SHA-256. It is **not** signature,
installation, package-identity or playback verification. Clean Gradle output
prevents old local artifacts and JUnit reports from satisfying this run.

## Standalone Kotlin regression toolchain

The focused logic tests compile production Types, RoundLog, RoundScheduler,
FinderAttempt, Admission, URL safety, WebsiteRules and Verifier with Kotlin 2.0.21. They use the compiler distribution's coroutine
runtime for isolated logic tests, not a new APK dependency. Gradle/Android tests
still use the application's declared coroutine dependency and remain required.

For JSON DOM tests, `prepare_test_runtime.py` extracts two checksum-pinned
serialization 1.6.3 jars from the official Kotlin Jupyter distribution on PyPI;
it does not install or execute the kernel. This is a test-only runtime using
the same stable JSON DOM APIs; Gradle tests remain required against the app's
actual serialization 1.7.3 dependency. No test jar is shipped in an APK.

Install into ignored, snapshot-excluded cache storage from the repository root:

```sh
python3 -m pip install --target .cache/nova-finder-tools/python jdk4py==17.0.9.2
npm install --prefix .cache/nova-finder-tools/npm --no-package-lock --ignore-scripts kotlin-compiler@2.0.21
python3 nova-tv/ops/prepare_test_runtime.py
python3 nova-tv/ops/test_finder_logic.py -v
```

On a machine with an existing Java runtime, set `NOVA_TEST_JAVA` to its `java`
executable instead. `NOVA_KOTLIN_HOME` may point to the pinned Kotlin compiler
distribution. Missing prerequisites fail rather than silently skip tests. This
sandbox now has the focused Java/compiler toolchain; it still has no Android SDK.

## Before each production fix

1. Record the actual source path, observed symptom, hypothesis, intended change,
   and acceptance criterion in a fix plan. Do not assume paths or diagnoses
   copied from an older report are current.
2. Add a behavioral regression test. Run it against the unfixed implementation
   and preserve the failing output. If it passes, investigate before editing.
3. Implement the narrow fix, reusing suitable complete, license-compatible
   project code with attribution when appropriate. No minification, weakened
   assertions, disabled checks, fake return values or swallowed exceptions to
   achieve green.
4. Rerun the regression, the runner, and relevant Android tests. Inspect the
   diff. Run the build scope in CI when local Android prerequisites are absent.
5. Confirm Actions uses the pushed commit and both flavor artifacts exist.
   Signature/package/version checks, install checks and live device rounds are
   additional evidence, not inferred from the existence of a ZIP or a green job.

This runner is a tool used in that process, not a proof that every behavior is
correct. Filename/unfinished-marker checks catch obvious omissions, not arbitrary
semantic stubs. The existing mutation-tested translated audit provides additional
source assertions; actual Kotlin behavior still needs regression tests. No
script here proves the absence of all bugs or verifies natural-language claims.

## Live discovery acceptance (not automated by this runner)

Keep the branch off main until a full device/emulator round has been inspected.
Record device/app version and commit; preserve the round log and compare admitted
candidates with terminal outcomes. Investigate UNRECORDED, unexpected cancellations,
stale harvest ownership, empty extraction, repeated redirects and budget overrun.
Separate surfaced candidates, accepted SITE/ADDON records, extracted servers and
playable streams. Record per-source precision and parked adapters. Do not require
a predetermined histogram or fabricate a successful discovery distribution.

## Baseline established on 2026-11-30

- Source: `finder/two-lane-discovery`, commit
  `747df0290bcb09b3b72058fb07d0d988b056aac1`, imported onto the session branch
  `arena/cd0a682a-savage-tech-corner`. Includes `14b3f8d`.
- Successful Actions run: https://github.com/regularshowrigby8-create/SAVAGE-TECH-CORNER-/actions/runs/46065233733
- GitHub API lists unexpired artifacts:
  - `nova-tv-release-apk`: 5,372,460 bytes; artifact ID `15230369513`.
  - `nova-mobile-release-apk`: 5,679,610 bytes; artifact ID `15230299824`.
  - `nova-tv-debug-apk`: 39,493,015 bytes; artifact ID `15231380478`.
- The sandbox cannot download the APKs: the GitHub artifact endpoint redirects
  to Azure Blob Storage outside its permitted network hosts. Remote listing is
  confirmed; local APK readability/signature/install checks are **not** confirmed.
- Local Java and Android SDK are absent. Build scope cannot pass here without
  prerequisites; Android compilation and live rounds remain unverified.
- The runner's baseline offline invocation rejected the Python suite result:
  145 tests, one skip (`test_real_player_core_constants`: `player-core.js not
  present`). This is deliberately FAIL, not a full-suite pass. The dependency
  must be investigated; it has not been fixed or waived.
- The existing translated audit separately reports 193/193 proven checks.
- No finder behavior or release workflow has been changed by this script-only
  step, and no new build has been pushed.
