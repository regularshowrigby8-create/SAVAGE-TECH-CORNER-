"""Negative controls: a green verifier must reject deliberately broken evidence."""
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

SPEC = importlib.util.spec_from_file_location("verify_work", Path(__file__).parents[1] / "verify_work.py")
VERIFY = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(VERIFY)


class VerificationTests(unittest.TestCase):
    def test_nonzero_exit_cannot_hide_behind_success_text(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            with self.assertRaisesRegex(ValueError, "exited 7"):
                VERIFY.run_command([sys.executable, "-c", "print('OK'); raise SystemExit(7)"],
                                   path, path / "log", 5)

    def test_silent_exit_is_failure(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            with self.assertRaisesRegex(ValueError, "no evidence"):
                VERIFY.run_command([sys.executable, "-c", "pass"], path, path / "log", 5)

    def test_timeout_is_failure(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            with self.assertRaises(subprocess.TimeoutExpired):
                VERIFY.run_command([sys.executable, "-c", "import time; time.sleep(60)"],
                                   path, path / "log", 0.1)

    def test_nonempty_successful_command(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            self.assertIn("done", VERIFY.run_command(
                [sys.executable, "-c", "print('done')"], path, path / "log", 5))

    def test_zero_skipped_or_incomplete_tests_fail(self):
        for text in ("Ran 0 tests in 0.1s\nOK\n", "Ran 3 tests in 0.1s\nOK (skipped=1)\n",
                     "OK\n", "Ran 2 tests in 0.1s\nFAILED\n"):
            with self.subTest(text=text), self.assertRaises(ValueError):
                VERIFY.validate_unittest(text)
        VERIFY.validate_unittest("Ran 3 tests in 0.1s\n\nOK\n")

    def test_translated_payload_cannot_lie_about_checks(self):
        data = {"ok": True, "total": 193,
                "counts": {"proven": 193, "contradicted": 0, "unverified": 0},
                "checks": [{"verdict": "proven"} for _ in range(193)]}
        VERIFY.validate_audit(json.dumps({"result": data}))
        data["checks"][0]["verdict"] = "contradicted"
        with self.assertRaises(ValueError):
            VERIFY.validate_audit(json.dumps({"result": data}))
        data["checks"] = []
        with self.assertRaises(ValueError):
            VERIFY.validate_audit(json.dumps({"result": data}))

    def test_missing_and_skipped_junit_fail(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            with self.assertRaises(ValueError):
                VERIFY.validate_junit(path)
            xml = path / "TEST-example.xml"
            xml.write_text('<testsuite tests="1"><testcase><skipped/></testcase></testsuite>')
            with self.assertRaises(ValueError):
                VERIFY.validate_junit(path)
            xml.write_text('<testsuite tests="1"><testcase name="real"/></testsuite>')
            self.assertEqual(VERIFY.validate_junit(path), 1)

    def test_empty_or_fake_apk_is_not_an_artifact(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "fake.apk"
            with self.assertRaises(ValueError):
                VERIFY.inspect_apk(path)
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("README", "not bytecode")
            with self.assertRaisesRegex(ValueError, "complete Android APK"):
                VERIFY.inspect_apk(path)

    def test_missing_stubbed_and_superseded_sources_fail(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            with self.assertRaisesRegex(ValueError, "missing implementation"):
                VERIFY.source_checks(path)
            for name in ("Types", "Net", "RoundLog", "RoundScheduler", "Admission", "Verifier", "Similarity",
                         "FreshSearch", "Pool", "Discovery", "ServerFinder"):
                (path / f"{name}.kt").write_text("package example\nclass Example\n")
            VERIFY.source_checks(path)
            (path / "Verifier.kt").write_text("fun verify() = TODO()")
            with self.assertRaisesRegex(ValueError, "unfinished implementation"):
                VERIFY.source_checks(path)
            (path / "Verifier.kt").write_text("class Verifier")
            (path / "Funnel.kt").write_text("enum class Outcome")
            with self.assertRaisesRegex(ValueError, "superseded finder"):
                VERIFY.source_checks(path)

    def test_missing_renderer_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "stub.apk"
            with zipfile.ZipFile(path, "w") as archive:
                for name in ("AndroidManifest.xml", "resources.arsc", "classes.dex"):
                    archive.writestr(name, "placeholder")
            with self.assertRaisesRegex(ValueError, "renderer marker absent"):
                VERIFY.inspect_apk(path)


if __name__ == "__main__":
    unittest.main()
