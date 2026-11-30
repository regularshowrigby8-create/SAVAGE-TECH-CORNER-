#!/usr/bin/env python3
"""Compile and execute actual platform-independent Kotlin finder logic.

Bootstrap the ignored toolchain with the commands in docs/VERIFICATION.md.
Missing Java/compiler dependencies are errors, never skipped tests. Android
integration still requires Gradle tests and both APK builds.
"""
from pathlib import Path
import os
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
NOVA = ROOT / "nova-tv"


class FinderLogicTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.workspace = tempfile.TemporaryDirectory(prefix="nova-kotlin-logic-")
        cls.addClassCleanup(cls.workspace.cleanup)
        cls.jar = Path(cls.workspace.name) / "finder-logic.jar"
        toolchain = NOVA / "reports/toolchain"
        cls.java = Path(os.environ.get("NOVA_TEST_JAVA", str(
            toolchain / "python/jdk4py/java-runtime/bin/java")))
        compiler = Path(os.environ.get("NOVA_KOTLIN_HOME", str(
            toolchain / "npm/node_modules/kotlin-compiler")))
        if not cls.java.is_file() or not (compiler / "lib/kotlin-compiler.jar").is_file():
            raise RuntimeError("Java 17 and Kotlin 2.0.21 test toolchain required; see docs/VERIFICATION.md")
        source = NOVA / "android/app/src/main/java/dev/nova/tv/finder/servers"
        cls.coroutines = compiler / "lib/kotlinx-coroutines-core-jvm.jar"
        command = [str(cls.java), "-cp", str(compiler / "lib/*"),
                   "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-kotlin-home", str(compiler),
                   "-jvm-target", "17", "-include-runtime", "-classpath", str(cls.coroutines), "-d", str(cls.jar),
                   str(source / "Types.kt"), str(source / "RoundLog.kt"), str(source / "RoundScheduler.kt"),
                   str(source.parent / "FinderAttempt.kt"),
                   str(source / "Admission.kt"), str(source / "UrlIdentity.kt"),
                   str(source.parents[1] / "data/remote/UrlSafety.kt"),
                   str(NOVA / "ops/regressions/AdmissionScenarios.kt"),
                   str(NOVA / "ops/regressions/RoundLogScenarios.kt")]
        result = subprocess.run(command, cwd=ROOT, text=True, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, timeout=120, check=False)
        if result.returncode != 0:
            raise RuntimeError(f"Kotlin compilation failed (not behavioral evidence):\n{result.stdout}")

    def scenario(self, name):
        result = subprocess.run([str(self.java), "-cp", os.pathsep.join((str(self.jar), str(self.coroutines))),
                                 "dev.nova.tv.finder.regressions.RoundLogScenariosKt", name], cwd=ROOT,
                                text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                timeout=15, check=False)
        self.assertEqual(result.returncode, 0, f"finder ledger {name} regression:\n{result.stdout}")
        self.assertIn(f"scenario passed: {name}", result.stdout)

    def test_clean_install_creates_round_directory(self):
        self.scenario("clean-start")

    def test_resumed_round_keeps_counts_and_sequence(self):
        self.scenario("resume")

    def test_ledger_details_cannot_inject_rows_or_columns(self):
        self.scenario("escape-detail")

    def test_unresolved_outcome_fails_audit(self):
        self.scenario("unresolved")

    def test_ticket_settles_exactly_once(self):
        self.scenario("exactly-once")

    def test_invalid_flush_interval_fails_before_io(self):
        self.scenario("invalid-config")

    def test_empty_frontier_stops_without_spinning(self):
        self.scenario("scheduler-dry")

    def test_round_budget_bounds_pending_work(self):
        self.scenario("scheduler-budget")

    def test_overlapping_rounds_are_serialized(self):
        self.scenario("scheduler-ownership")

    def test_expired_round_releases_ownership(self):
        self.scenario("scheduler-recovery")

    def test_cancellation_is_not_an_empty_success(self):
        self.scenario("cancellation-propagates")

    def test_fatal_errors_are_not_recoverable_results(self):
        self.scenario("fatal-propagates")

    def test_ordinary_failure_remains_explicit_result(self):
        self.scenario("recoverable-result")

    def test_corporate_hosts_are_rejected_without_network(self):
        self.scenario("corporate-admission")

    def test_unrelated_domains_and_platform_tenants_remain_distinct(self):
        self.scenario("tenant-identity")

    def test_asset_paths_are_parsed_not_sliced_from_raw_url(self):
        self.scenario("asset-paths")

    def test_unsafe_candidates_never_reach_a_socket(self):
        self.scenario("unsafe-candidates")

    def test_noncanonical_network_literals_are_rejected(self):
        self.scenario("url-literal-safety")

    def test_transport_host_is_not_rewritten(self):
        self.scenario("transport-host")


if __name__ == "__main__":
    unittest.main()
