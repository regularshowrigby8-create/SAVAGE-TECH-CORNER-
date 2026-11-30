#!/usr/bin/env python3
"""Fail-closed Nova evidence runner. Uses only the Python standard library.

Offline checks are not Android compilation or live discovery evidence. See
../docs/VERIFICATION.md for the coverage boundary and required release checks.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[2]
NOVA = ROOT / "nova-tv"


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def capture_command(command: list[str], cwd: Path, log: Path, timeout: float) -> tuple[int, str]:
    """Capture a real exit code; terminate the process group on timeout/interruption."""
    with log.open("w", encoding="utf-8") as output:
        process = subprocess.Popen(
            command, cwd=cwd, stdout=output, stderr=subprocess.STDOUT,
            start_new_session=True,
        )
        try:
            code = process.wait(timeout=timeout)
        except BaseException:
            # Includes interrupts: never leave Gradle/test children silently running.
            try:
                os.killpg(process.pid, signal.SIGTERM)
                process.wait(timeout=3)
            except subprocess.TimeoutExpired:
                os.killpg(process.pid, signal.SIGKILL)
                process.wait()
            except ProcessLookupError:
                process.wait()
            raise
    text = log.read_text(encoding="utf-8", errors="replace")
    return code, text


def run_command(command: list[str], cwd: Path, log: Path, timeout: float) -> str:
    """A normal gate must succeed and produce evidence; never accept silent exits."""
    code, text = capture_command(command, cwd, log, timeout)
    require(code == 0, f"command exited {code}; see {log}")
    require(bool(text.strip()), f"command produced no evidence; see {log}")
    return text


def validate_unittest(text: str) -> None:
    counts = re.findall(r"^Ran (\d+) tests? in ", text, re.MULTILINE)
    require(len(counts) == 1 and int(counts[0]) > 0, "missing or zero unittest count")
    require(re.search(r"^OK\s*$", text, re.MULTILINE) is not None,
            "tests did not finish with an unqualified OK (skips are not success)")


def validate_audit(text: str) -> None:
    data = json.loads(text)["result"]
    checks = data["checks"]
    require(data["ok"] is True, "translated audit reports failure")
    require(len(checks) >= 193 and data["total"] == len(checks),
            "translated coverage missing or below the existing 193-check floor")
    require(all(c["verdict"] == "proven" for c in checks), "unproven audit checks")
    require(data["counts"] == {"proven": len(checks), "contradicted": 0, "unverified": 0},
            "audit counters do not balance")


def validate_junit(directory: Path) -> int:
    reports = list(directory.glob("TEST-*.xml"))
    require(bool(reports), f"no JUnit reports in {directory}")
    count = 0
    for report in reports:
        suite = ET.parse(report).getroot()
        cases = suite.findall(".//testcase")
        require(int(suite.attrib["tests"]) == len(cases), f"test count mismatch: {report}")
        require(all(int(suite.attrib.get(k, 0)) == 0 for k in ("failures", "errors", "skipped")),
                f"failed/skipped tests: {report}")
        require(not any(c.find(tag) is not None for c in cases
                        for tag in ("failure", "error", "skipped")), f"bad testcase: {report}")
        count += len(cases)
    require(count > 0, f"zero executed tests in {directory}")
    return count


def inspect_apk(path: Path) -> dict:
    require(path.is_file(), f"APK missing: {path}")
    with zipfile.ZipFile(path) as apk:
        require(apk.testzip() is None, f"corrupt APK: {path}")
        names = set(apk.namelist())
        require({"AndroidManifest.xml", "resources.arsc", "classes.dex"} <= names,
                f"not a complete Android APK: {path}")
        dex = [n for n in names if re.fullmatch(r"classes\d*\.dex", n)]
        require(any(b"documentElement.outerHTML" in apk.read(n) for n in dex),
                f"WebView renderer marker absent: {path}")
    return {"path": str(path.relative_to(ROOT)), "bytes": path.stat().st_size,
            "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}


def source_checks(servers: Path | None = None) -> None:
    if servers is None:
        servers = NOVA / "android/app/src/main/java/dev/nova/tv/finder/servers"
    for name in ("Types", "Net", "RoundLog", "RoundScheduler", "Admission", "Verifier", "Similarity",
                 "FreshSearch", "Pool", "Discovery", "ServerFinder"):
        path = servers / f"{name}.kt"
        require(path.is_file() and path.stat().st_size > 0, f"missing implementation: {path}")
        text = path.read_text()
        require(re.search(r"\b(TODO|FIXME|NotImplementedError)\b", text) is None,
                f"unfinished implementation marker: {path}")
    for name in ("Funnel", "Lanes", "RenderPool", "Looker"):
        require(not (servers / f"{name}.kt").exists(), f"superseded finder remains: {name}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scope", choices=("offline", "build"), default="offline")
    args = parser.parse_args()
    evidence = NOVA / "reports" / (time.strftime("verify-%Y%m%dT%H%M%S-") + uuid.uuid4().hex[:8])
    evidence.mkdir(parents=True)
    required_checks = ["source-completeness", "harness-tests", "kotlin-structure",
                       "kotlin-logic-tests", "python-tests", "translated-audit"]
    if args.scope == "build":
        required_checks += ["android-build"]
        for flavor in ("tv", "mobile"):
            required_checks += [f"{flavor}-junit", f"{flavor}-debug-apk", f"{flavor}-release-apk"]
    report = {
        "status": "RUNNING", "scope": args.scope, "checks": [],
        "required_checks": required_checks,
        "unverified": ["live device discovery round", "playback", "production signing identity"],
    }
    if args.scope == "offline":
        report["unverified"] += ["Android compilation, unit tests and lint", "APK artifacts"]

    def save() -> None:
        completed = {entry["name"] for entry in report["checks"] if entry["status"] == "PASS"}
        report["incomplete_checks"] = [name for name in required_checks if name not in completed]
        temporary = evidence / "report.tmp"
        temporary.write_text(json.dumps(report, indent=2) + "\n")
        temporary.replace(evidence / "report.json")

    def check(name, action) -> None:
        entry = {"name": name, "status": "RUNNING"}
        report["checks"].append(entry)
        save()
        print(f"RUN {name}", flush=True)
        try:
            result = action()
            entry.update(status="PASS", evidence=result)
        except BaseException as error:
            entry.update(status="FAIL", error=f"{type(error).__name__}: {error}")
            save()
            raise
        save()

    def command(name, argv, cwd=NOVA, timeout=300, validator=None):
        def action():
            log = evidence / f"{name}.log"
            text = run_command(argv, cwd, log, timeout)
            if validator is not None:
                validator(text)
            return {"command": argv, "cwd": str(cwd), "log": str(log)}
        check(name, action)

    save()  # A kill leaves RUNNING, never a previously saved PASS.
    try:
        report["commit"] = subprocess.check_output(
            ["git", "rev-parse", "HEAD"], cwd=ROOT, text=True, timeout=10).strip()
        report["working_tree"] = subprocess.check_output(
            ["git", "status", "--porcelain"], cwd=ROOT, text=True, timeout=10)
        check("source-completeness", source_checks)
        command("harness-tests", [sys.executable, "-m", "unittest", "discover", "-s", "ops/tests", "-v"],
                validator=validate_unittest)
        command("kotlin-structure", [sys.executable, "ops/kotlin_lint.py"])
        command("kotlin-logic-tests", [sys.executable, "ops/test_finder_logic.py", "-v"],
                validator=validate_unittest)
        command("python-tests", [sys.executable, "-m", "unittest", "discover", "-s", "tests", "-t", ".", "-v"],
                cwd=NOVA / "python", validator=validate_unittest)
        command("translated-audit", [sys.executable, "scripts/qa_translated.py", "--json"],
                cwd=NOVA / "python", validator=validate_audit)
        if args.scope == "build":
            android = NOVA / "android"
            command("android-build", ["sh", "gradlew", "clean", ":app:testTvDebugUnitTest",
                    ":app:testMobileDebugUnitTest", ":app:lintTvDebug", ":app:lintMobileDebug",
                    ":app:assembleTvDebug", ":app:assembleMobileDebug", ":app:assembleTvRelease",
                    ":app:assembleMobileRelease", "--no-daemon", "--console=plain"],
                    cwd=android, timeout=2400)
            for flavor in ("tv", "mobile"):
                check(f"{flavor}-junit", lambda f=flavor: validate_junit(
                    android / f"app/build/test-results/test{f.title()}DebugUnitTest"))
                for variant in ("debug", "release"):
                    def apk_check(f=flavor, v=variant):
                        paths = list((android / f"app/build/outputs/apk/{f}/{v}").glob("*.apk"))
                        require(len(paths) == 1, f"expected exactly one {f}/{v} APK, found {len(paths)}")
                        return inspect_apk(paths[0])
                    check(f"{flavor}-{variant}-apk", apk_check)
        passed = {entry["name"] for entry in report["checks"] if entry["status"] == "PASS"}
        require(passed == set(required_checks), "required checks did not all execute")
        report["status"] = "PASS"
    except BaseException as error:
        report.update(status="FAIL", error=f"{type(error).__name__}: {error}")
    finally:
        save()
    print(f"{report['status']} ({args.scope} only): {evidence / 'report.json'}")
    print("UNVERIFIED: " + "; ".join(report["unverified"]))
    return 0 if report["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
