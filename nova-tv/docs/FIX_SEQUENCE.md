# Sequential Nova fix coordinator

`ops/fix_sequence.py` reconciles the two finder requests and the attached MD
findings through the ordered plan in `ops/fix_sequence.json`. It coordinates
work; it does not rewrite Kotlin, download third-party code, prove performance
improvements or silently resolve contradictory recommendations.

## Ordered work

1. Restore the baseline test prerequisite (currently `player-core.js` missing).
2. Harvest ownership, cancellation and round deadlines.
3. Corporate/static admission, safe networking and tenant identity.
4. SITE/ADDON verification and real extraction.
5. Priority frontier, agreement and measured adapter precision.
6. Persistence, ranking, rechecks and outcome accounting.
7. Bounded discovery fallback with revalidation, including the setup-free
   browser/challenge-handling requirements in [CHALLENGE_FALLBACK.md](CHALLENGE_FALLBACK.md).
   Reuse Android WebView; do not bake in an unhosted localhost solver API or
   classify unresolved CAPTCHA pages as accepted sources.
8. TV/mobile diagnostics integration.
9. Confirmed MD findings with compatibility tests.
10. Version/signing/CI and both flavor artifacts.

Each stage records its target and acceptance criteria. Multiple defects inside a
stage still need separate focused reproductions/reviews; one test does not prove
every acceptance criterion. A VERIFIED stage means the recorded regression and
required verifier scope passed, not that a live device or every listed property
has been checked. Release approval must additionally inspect the acceptance
criteria, signature/package/version, CI commit/artifacts and device-round proof.

## Commands

Run from the repository root:

```sh
python3 nova-tv/ops/fix_sequence.py plan
python3 nova-tv/ops/fix_sequence.py status
```

After adding a targeted behavioral test, record its expected assertion failure:

```text
python3 nova-tv/ops/fix_sequence.py before STAGE_ID \
  --command-json '["python3", "-m", "unittest", "FULL_TEST_MODULE.TEST_CLASS.TEST_METHOD", "-v"]' \
  --failure-marker 'specific assertion message'
```

The example uses placeholders deliberately: bind it to an actual regression,
not an invented test. Commands run from the repository root with no shell.
Only unittest-format output or JUnit XML is supported, not arbitrary printed
success strings or pytest output. Errors importing a module, skipped/zero tests,
timeouts or missing expected assertions are not accepted as reproductions.

For Kotlin use a Gradle command argv with a targeted `--tests` selector and
`--junit-dir` pointing at its test-results directory. Archive/remove that
specific directory's old `TEST-*.xml` files **before each invocation**, and use
`--rerun-tasks` so Gradle produces actual regression results. The coordinator
refuses pre-existing XML rather than accept stale proof. Supply the assertion
message that should appear in both the log and XML. Java/SDK prerequisites are
required; unavailable tooling is a blocker, not a failing behavioral test.

After implementing the planned fix:

```text
python3 nova-tv/ops/fix_sequence.py after STAGE_ID
```

This reruns the **same recorded regression command**, then invokes
`verify_work.py --scope offline`. The final release stage requires `--scope
build` instead. It inspects the newly created verifier report as well as its
exit code. Every required check must have passed; skipped checks cannot approve
the stage. No later stage can run until earlier stages are VERIFIED. Retesting
an earlier stage invalidates downstream approvals. A changed plan hash blocks
continuation until the old state is reviewed and archived, not silently reused.

The coordinator records fingerprints of Git-visible Nova files and workflows,
including uncommitted files. It refuses unchanged before/after source snapshots
and concurrent source edits during testing. This detects stale evidence, not
semantic test weakening: human diff review and regression mutation tests remain
necessary. It does not require a clean checkout or make commits/pushes.

## Two fallback boundaries

**Implemented diagnostic fallback:** if a reproduction, regression or verifier
fails, the coordinator stores the original error plus Git status, diff summary
and an independent structural check. It keeps the stage BLOCKED even if the
fallback check succeeds. It never retries indefinitely, rolls back user changes,
force-unlocks another process, substitutes old artifacts or bypasses the gate.
An OS-owned nonblocking lock prevents overlapping coordinator runs and releases
on process death. Interrupted state remains RUNNING/BLOCKED, not VERIFIED.

**Planned application fallback:** the `discovery-fallback` stage requires
accepted-page expansion and bounded age-limited last-known-good candidates when
adapters are unavailable. Cached records must be reverified before fresh
acceptance; expired records cannot silently count as working. A genuinely cold
start without adapters/cache must report degraded/empty. This Kotlin behavior
is **not implemented by the coordinator**; its regression and integration work
must happen in that stage.

Evidence/state live under ignored `nova-tv/reports/fix-sequence/`. They are local
workflow records, not tamper-proof attestations. For CI transfer archive the
reports with their source commit; don't confuse two machines' state. No stage is
currently approved merely because these scripts were added.
