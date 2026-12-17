"""Failure-path tests for sequential fix coordination."""
import copy
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).parents[1]))
import fix_sequence as sequence


class SequenceTests(unittest.TestCase):
    def test_order_cannot_skip_unfinished_stage(self):
        stages = [{"id": "first"}, {"id": "second"}]
        with self.assertRaisesRegex(ValueError, "first"):
            sequence.require_predecessors(stages, {}, "second")
        sequence.require_predecessors(stages, {"first": {"status": "VERIFIED"}}, "second")

    def test_infrastructure_failure_is_not_reproduction(self):
        for text in ("ModuleNotFoundError: missing", "Ran 0 tests in 0.1s\nFAILED (failures=1)",
                     "Ran 1 test in 0.1s\nFAILED (errors=1)"):
            with self.subTest(text=text), self.assertRaises(ValueError):
                sequence.validate_regression(text, 1, "before", "missing", None)

    def test_red_requires_expected_assertion_and_nonzero_exit(self):
        text = "AssertionError: duplicate ownership\nRan 1 test in 0.1s\nFAILED (failures=1)\n"
        sequence.validate_regression(text, 1, "before", "duplicate ownership", None)
        with self.assertRaises(ValueError):
            sequence.validate_regression(text, 0, "before", "duplicate ownership", None)
        with self.assertRaises(ValueError):
            sequence.validate_regression(text, 1, "before", "different failure", None)

    def test_green_rejects_skip_or_failure(self):
        for text, code in (("Ran 1 test in 0.1s\nOK (skipped=1)\n", 0),
                           ("Ran 1 test in 0.1s\nFAILED (failures=1)\n", 1)):
            with self.assertRaises(ValueError):
                sequence.validate_regression(text, code, "after", "assertion", None)
        sequence.validate_regression("Ran 1 test in 0.1s\nOK\n", 0, "after", "assertion", None)

    def test_verifier_report_must_match_scope_and_be_complete(self):
        report = {"status": "PASS", "scope": "offline", "incomplete_checks": [],
                  "required_checks": ["test"], "checks": [{"name": "test", "status": "PASS"}]}
        sequence.validate_verifier(report, "offline")
        for field, value in (("status", "RUNNING"), ("incomplete_checks", ["test"]),
                             ("checks", []), ("scope", "build")):
            bad = copy.deepcopy(report)
            bad[field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                sequence.validate_verifier(bad, "offline")


class CoordinatorIntegrationTests(unittest.TestCase):
    def exercise_sequence(self, verifier_passes):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            nova = root / "nova-tv"
            nova.mkdir()
            plan = root / "plan.json"
            plan.write_text(json.dumps({"stages": [{"id": "baseline"}, {"id": "next"}]}))
            state = nova / "reports/fix-sequence/state.json"
            flag = root / "implementation-fixed"
            script = (
                "import unittest\nfrom pathlib import Path\n"
                "class Regression(unittest.TestCase):\n"
                " def test_behavior(self):\n"
                "  self.assertTrue(Path('implementation-fixed').exists(), 'ownership regression')\n"
                "unittest.main()\n"
            )
            argv = [sys.executable, "-c", script]

            def fake_verifier(*args, **kwargs):
                if not verifier_passes:
                    raise ValueError("verifier rejected baseline")
                report = nova / "reports/verify-fixture/report.json"
                report.parent.mkdir()
                report.write_text(json.dumps({
                    "status": "PASS", "scope": "offline", "incomplete_checks": [],
                    "required_checks": ["test"], "checks": [{"name": "test", "status": "PASS"}],
                }))
                return "PASS"

            with patch.multiple(sequence, ROOT=root, NOVA=nova, PLAN=plan, STATE=state), \
                    patch.object(sequence, "fingerprint", side_effect=lambda: "fixed" if flag.exists() else "broken"):
                with patch.object(sys, "argv", ["fix_sequence.py", "before", "baseline",
                                  "--command-json", json.dumps(argv), "--failure-marker", "ownership regression"]):
                    self.assertEqual(sequence.main(), 0)
                self.assertEqual(json.loads(state.read_text())["stages"]["baseline"]["status"], "REPRODUCED")
                flag.write_text("implementation changed")
                with patch.object(sequence.verifier, "run_command", side_effect=fake_verifier), \
                        patch.object(sys, "argv", ["fix_sequence.py", "after", "baseline"]):
                    self.assertEqual(sequence.main(), 0 if verifier_passes else 1)
                entry = json.loads(state.read_text())["stages"]["baseline"]
                self.assertEqual(entry["status"], "VERIFIED" if verifier_passes else "BLOCKED")
                if not verifier_passes:
                    diagnostics = list(state.parent.glob("*/fallback.json"))
                    self.assertEqual(len(diagnostics), 1)
                    self.assertIn("verifier rejected baseline", json.loads(diagnostics[0].read_text())["original_error"])
                    with self.assertRaises(ValueError):
                        sequence.require_predecessors(json.loads(plan.read_text())["stages"],
                                                      json.loads(state.read_text())["stages"], "next")

    def test_real_red_green_commands_require_verifier_approval(self):
        self.exercise_sequence(verifier_passes=True)

    def test_verifier_failure_stays_blocked_despite_diagnostic_fallback(self):
        self.exercise_sequence(verifier_passes=False)


if __name__ == "__main__":
    unittest.main()
