#!/usr/bin/env python3
"""Coordinate planned regression-first fixes; never edit production code automatically."""
from __future__ import annotations

import argparse
from contextlib import contextmanager
import fcntl
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import uuid
import xml.etree.ElementTree as ET

import verify_work as verifier

ROOT = verifier.ROOT
NOVA = verifier.NOVA
PLAN = Path(__file__).with_name("fix_sequence.json")
STATE = NOVA / "reports/fix-sequence/state.json"


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fingerprint() -> str:
    """Include uncommitted implementation/tests/tools; exclude reports and build output."""
    result = hashlib.sha256()
    paths = subprocess.check_output(
        ["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z", "--", "nova-tv", ".github/workflows"],
        cwd=ROOT, timeout=30,
    ).decode().split("\0")
    for name in sorted(set(paths) - {""}):
        path = ROOT / name
        result.update(name.encode())
        result.update(bytes.fromhex(digest(path)) if path.is_file() else b"DELETED")
    return result.hexdigest()


def require_predecessors(stages: list[dict], state: dict, stage_id: str) -> None:
    verifier.require(stage_id in {s["id"] for s in stages}, f"unknown stage: {stage_id}")
    for stage in stages:
        if stage["id"] == stage_id:
            return
        verifier.require(state.get(stage["id"], {}).get("status") == "VERIFIED",
                         f"blocked by unfinished stage: {stage['id']}")


def validate_regression(text: str, code: int, phase: str, marker: str,
                        junit_dir: Path | None) -> None:
    if phase == "after":
        verifier.require(code == 0, f"regression exited {code}")
        if junit_dir is not None:
            verifier.validate_junit(junit_dir)
        else:
            verifier.validate_unittest(text)
        return
    verifier.require(code > 0, "before-fix regression must fail, not pass or die by signal")
    verifier.require(bool(marker.strip()) and marker in text, "expected failure marker absent")
    if junit_dir is not None:
        reports = list(junit_dir.glob("TEST-*.xml"))
        verifier.require(bool(reports), "no regression JUnit report")
        cases = [case for path in reports for case in ET.parse(path).getroot().findall(".//testcase")]
        failures = [failure for case in cases for failure in case.findall("failure")]
        verifier.require(bool(cases) and bool(failures), "no executed assertion failure")
        verifier.require(not any(case.find(tag) is not None for case in cases
                                 for tag in ("error", "skipped")), "regression has errors/skips")
        verifier.require(any(marker in ET.tostring(failure, encoding="unicode") for failure in failures),
                         "expected marker is not in a JUnit assertion failure")
    else:
        counts = re.findall(r"^Ran (\d+) tests? in ", text, re.MULTILINE)
        verifier.require(len(counts) == 1 and int(counts[0]) > 0, "no executed regression tests")
        verifier.require(re.search(r"^FAILED \(failures=[1-9]\d*\)\s*$", text, re.MULTILINE) is not None,
                         "expected assertion failures only; errors/skips are not reproductions")
        verifier.require("AssertionError" in text, "missing assertion failure evidence")


def validate_verifier(report: dict, scope: str) -> None:
    verifier.require(report["status"] == "PASS" and report["scope"] == scope,
                     "verifier failed or used the wrong scope")
    verifier.require(not report["incomplete_checks"], "verifier checks incomplete")
    required = set(report["required_checks"])
    passed = {c["name"] for c in report["checks"] if c["status"] == "PASS"}
    verifier.require(bool(required) and required == passed, "verifier evidence missing")


def write_json(path: Path, payload: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(payload, indent=2) + "\n")
    temporary.replace(path)


@contextmanager
def exclusive_run():
    """OS-owned lock: released on process death; never forcibly unlock another run."""
    STATE.parent.mkdir(parents=True, exist_ok=True)
    with STATE.with_suffix(".lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


def fallback_diagnostics(directory: Path, error: BaseException) -> None:
    """Independent diagnostic lane. It never approves a stage or changes source."""
    payload = {"status": "DIAGNOSTICS_ONLY", "original_error": str(error), "commands": []}
    for name, argv in (
        ("git-status", ["git", "status", "--short"]),
        ("diff-summary", ["git", "diff", "--stat"]),
        ("structure", [sys.executable, str(NOVA / "ops/kotlin_lint.py")]),
    ):
        try:
            code, _ = verifier.capture_command(argv, ROOT, directory / f"fallback-{name}.log", 30)
            payload["commands"].append({"name": name, "exit_code": code})
        except Exception as diagnostic_error:
            payload["commands"].append({"name": name, "error": str(diagnostic_error)})
    write_json(directory / "fallback.json", payload)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("plan", "status", "before", "after"))
    parser.add_argument("stage", nargs="?")
    parser.add_argument("--command-json", help="JSON argv array for a targeted regression command; no shell")
    parser.add_argument("--failure-marker", help="specific assertion message expected before fixing")
    parser.add_argument("--junit-dir", type=Path, help="fresh TEST-*.xml directory for a Kotlin regression")
    args = parser.parse_args()
    plan = json.loads(PLAN.read_text())
    if args.action == "plan":
        print(json.dumps(plan, indent=2))
        return 0
    if args.action == "status":
        print(STATE.read_text() if STATE.exists() else "No stages verified.")
        return 0
    with exclusive_run():
        state = json.loads(STATE.read_text()) if STATE.exists() else {"plan_sha256": digest(PLAN), "stages": {}}
        verifier.require(state["plan_sha256"] == digest(PLAN), "plan changed; review and archive old state before restarting")
        require_predecessors(plan["stages"], state["stages"], args.stage)
        stage = next(s for s in plan["stages"] if s["id"] == args.stage)
        evidence = STATE.parent / (f"{args.stage}-{args.action}-" + uuid.uuid4().hex[:8])
        evidence.mkdir()
        attempt = {"status": "RUNNING", "stage": stage, "phase": args.action}
        write_json(evidence / "attempt.json", attempt)
        try:
            if args.action == "before":
                argv = json.loads(args.command_json or "null")
                verifier.require(isinstance(argv, list) and bool(argv)
                                 and all(isinstance(a, str) and a for a in argv), "supply a nonempty command argv array")
                verifier.require(bool(args.failure_marker), "supply the expected assertion failure marker")
                config = {"argv": argv, "marker": args.failure_marker,
                          "junit_dir": str(args.junit_dir.resolve()) if args.junit_dir else None}
                state["stages"][args.stage] = {"status": "REPRODUCING", "config": config}
            else:
                entry = state["stages"].get(args.stage, {})
                verifier.require(entry.get("status") in ("REPRODUCED", "BLOCKED"), "record a failing before test first")
                verifier.require("before_fingerprint" in entry, "no successful before-fix reproduction")
                verifier.require(entry["before_fingerprint"] != fingerprint(), "no implementation/test change since reproduction")
                config = entry["config"]
            entry = state["stages"][args.stage]
            # Retesting an earlier stage invalidates every downstream approval.
            index = next(i for i, s in enumerate(plan["stages"]) if s["id"] == args.stage)
            for later in plan["stages"][index + 1:]:
                state["stages"].pop(later["id"], None)
            entry.update(status="RUNNING", evidence=str(evidence))
            write_json(STATE, state)
            initial_fingerprint = fingerprint()
            junit = Path(config["junit_dir"]) if config["junit_dir"] else None
            if junit is not None:
                verifier.require(not list(junit.glob("TEST-*.xml")),
                                 "remove/archive old regression XML before running; stale evidence forbidden")
            code, text = verifier.capture_command(config["argv"], ROOT, evidence / "regression.log", 600)
            validate_regression(text, code, args.action, config["marker"], junit)
            verifier.require(initial_fingerprint == fingerprint(), "source changed during regression execution")
            if args.action == "before":
                entry.update(status="REPRODUCED", before_fingerprint=initial_fingerprint)
            else:
                scope = "build" if args.stage == "dual-flavor-release" else "offline"
                previous = set((NOVA / "reports").glob("verify-*/report.json"))
                verifier.run_command([sys.executable, str(NOVA / "ops/verify_work.py"), "--scope", scope],
                                     ROOT, evidence / "verifier.log", 3000)
                reports = set((NOVA / "reports").glob("verify-*/report.json")) - previous
                verifier.require(len(reports) == 1, "missing or ambiguous verifier report")
                report_path = reports.pop()
                validate_verifier(json.loads(report_path.read_text()), scope)
                verifier.require(initial_fingerprint == fingerprint(), "source changed during verification")
                entry.update(status="VERIFIED", after_fingerprint=initial_fingerprint, verifier_report=str(report_path))
            attempt["status"] = entry["status"]
            print(f"{args.stage}: {entry['status']}")
        except BaseException as error:
            attempt.update(status="BLOCKED", error=f"{type(error).__name__}: {error}")
            entry = state["stages"].setdefault(args.stage, {})
            entry.update(status="BLOCKED", error=attempt["error"])
            try:
                fallback_diagnostics(evidence, error)
            except Exception as fallback_error:
                attempt["fallback_error"] = str(fallback_error)
            print(f"BLOCKED: {error}; evidence: {evidence}", file=sys.stderr)
        finally:
            write_json(evidence / "attempt.json", attempt)
            write_json(STATE, state)
        return 0 if attempt["status"] in ("REPRODUCED", "VERIFIED") else 1


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (ValueError, OSError, KeyError) as error:
        print(f"BLOCKED: {error}", file=sys.stderr)
        raise SystemExit(1)
