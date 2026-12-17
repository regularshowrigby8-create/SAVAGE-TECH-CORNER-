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
        toolchain = ROOT / ".cache/nova-finder-tools"
        cls.java = Path(os.environ.get("NOVA_TEST_JAVA", str(
            toolchain / "python/jdk4py/java-runtime/bin/java")))
        compiler = Path(os.environ.get("NOVA_KOTLIN_HOME", str(
            toolchain / "npm/node_modules/kotlin-compiler")))
        if not cls.java.is_file() or not (compiler / "lib/kotlin-compiler.jar").is_file():
            raise RuntimeError("Java 17 and Kotlin 2.0.21 test toolchain required; see docs/VERIFICATION.md")
        source = NOVA / "android/app/src/main/java/dev/nova/tv/finder/servers"
        cls.coroutines = compiler / "lib/kotlinx-coroutines-core-jvm.jar"
        json_runtime = toolchain / "json"
        required_json = [json_runtime / "serialization-core.jar", json_runtime / "serialization-json.jar"]
        if not all(path.is_file() for path in required_json):
            raise RuntimeError("pinned JSON test runtime required: python3 nova-tv/ops/prepare_test_runtime.py")
        cls.classpath = os.pathsep.join(str(path) for path in [cls.coroutines, *required_json])
        command = [str(cls.java), "-cp", str(compiler / "lib/*"),
                   "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-kotlin-home", str(compiler),
                   "-jvm-target", "17", "-include-runtime", "-classpath", cls.classpath, "-d", str(cls.jar),
                   str(source / "Types.kt"), str(source / "RoundLog.kt"), str(source / "RoundScheduler.kt"),
                   str(source.parent / "FinderAttempt.kt"),
                   str(NOVA / "android/app/src/main/java/dev/nova/tv/finder/AccessPolicy.kt"),
                   str(source / "Admission.kt"), str(source / "UrlIdentity.kt"), str(source / "Verifier.kt"),
                   str(source.parents[1] / "data/remote/UrlSafety.kt"),
                   str(source.parent / "website/WebsiteRules.kt"),
                   str(source.parent / "StreamRules.kt"), str(source.parent / "RedundantNameRules.kt"),
                   str(source.parent / "FilterTally.kt"), str(source.parent / "ScoreRules.kt"),
                   str(source.parent / "CuratedHttpSources.kt"), str(source.parent / "SeedRules.kt"),
                   str(source.parent / "StreamSignals.kt"), str(source.parent / "FinderLog.kt"),
                   str(NOVA / "android/app/src/test/java/dev/nova/tv/finder/regressions/AdmissionScenarios.kt"),
                   str(NOVA / "android/app/src/test/java/dev/nova/tv/finder/regressions/VerifierScenarios.kt"),
                   str(NOVA / "android/app/src/test/java/dev/nova/tv/finder/regressions/EffectivenessScenarios.kt"),
                   str(NOVA / "android/app/src/test/java/dev/nova/tv/finder/regressions/RoundLogScenarios.kt")]
        result = subprocess.run(command, cwd=ROOT, text=True, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, timeout=120, check=False)
        if result.returncode != 0:
            raise RuntimeError(f"Kotlin compilation failed (not behavioral evidence):\n{result.stdout}")

    def scenario(self, name):
        result = subprocess.run([str(self.java), "-cp", os.pathsep.join((str(self.jar), self.classpath)),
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

    def test_configured_addon_manifest_path_is_preserved(self):
        self.scenario("configured-addon")

    def test_root_manifest_is_not_relocated(self):
        self.scenario("root-manifest")

    def test_duplicate_pages_do_not_inflate_catalogue(self):
        self.scenario("duplicate-catalogue")

    def test_only_stream_entries_count_as_streams(self):
        self.scenario("structured-streams")

    def test_resource_names_are_exact(self):
        self.scenario("exact-resources")

    def test_forbidden_media_is_not_working(self):
        self.scenario("live-media")

    def test_video_mime_alone_does_not_prove_media(self):
        self.scenario("fake-video-type")

    def test_manifest_identity_fields_must_be_strings(self):
        self.scenario("manifest-field-types")

    def test_site_can_have_embeds_on_detail_pages(self):
        self.scenario("site-detail-embed")

    def test_existing_browser_renders_only_detected_spa_shells(self):
        self.scenario("spa-render-fallback")
        self.scenario("server-rendered-skips-browser")

    def test_human_challenges_are_parked_before_or_after_render(self):
        self.scenario("challenge-header-blocked")
        self.scenario("challenge-200-blocked")
        self.scenario("rendered-challenge-blocked")
        self.scenario("blocked-candidate-cooldown")

    def test_blocked_addon_endpoints_stop_the_probe_round(self):
        self.scenario("blocked-addon-catalog")

    def test_shared_access_policy_parses_and_classifies_expected_cases(self):
        self.scenario("retry-after-seconds")
        self.scenario("retry-after-date")
        self.scenario("retry-after-invalid")
        self.scenario("access-policy-markers")

    def test_overlapping_site_pages_are_not_rejected(self):
        self.scenario("site-pagination")

    def test_relative_redirect_preserves_path(self):
        self.scenario("relative-redirect")

    # -- finder effectiveness / backup-routes rules (EffectivenessScenarios) --

    def test_stream_classification_is_shared_with_the_finder(self):
        self.scenario("stream-classification-parity")

    def test_redundant_name_tokens_do_not_hit_real_addons(self):
        self.scenario("redundant-name-token-precision")

    def test_filter_tally_has_the_ui_summary_shape(self):
        self.scenario("filter-tally-summary")

    def test_route_status_line_lists_all_four_routes(self):
        self.scenario("route-status-line")

    def test_candidates_are_scored_before_verify(self):
        self.scenario("candidate-score-order")

    def test_curated_http_allowlist_stays_strict(self):
        self.scenario("curated-http-sources")

    def test_seed_file_retires_dead_mirrors(self):
        self.scenario("seed-file-and-health-gate")

    def test_content_type_beats_extension_at_merge(self):
        self.scenario("stream-signals-content-type")

    def test_structured_log_line_per_title(self):
        self.scenario("structured-log-line")


if __name__ == "__main__":
    unittest.main()
