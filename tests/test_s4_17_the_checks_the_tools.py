"""KP/P4/S4.17 T4, T6 — the checks: the tools (contracts.md §2.2 "For S4.17", Amendment 81).

T4 — the walker refuses a cap that is no whole number, as the daemon's loader does (`Doc.whole`: a number, not negative,
with no fraction). Seam: `scripts/check-rules.py` on a copy of the checkout's rules whose `session-report` caps at another
value; the copy is the test's.

T6 — `just spec` and `just mutant` take several filters: `build-support/mutant.py`'s reading of them, which `spec.py`
shares.
"""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "build-support"))

import mutant  # noqa: E402


class TheWalkerRefusesACapThatIsNoWholeNumber(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(self.temp.cleanup)
        self.copy = Path(self.temp.name)
        for folder in ("scripts", "rules", "robots", "pool", "agents", "docs", "skills"):
            shutil.copytree(ROOT / folder, self.copy / folder)
        (self.copy / "gradle").mkdir()
        shutil.copy(ROOT / "gradle/libs.versions.toml", self.copy / "gradle")

    def walked_with_cap(self, cap):
        """The walker's FAIL lines on the copy, `session-report`'s `max_fires: 12` written as [cap]."""
        kinds = self.copy / "rules/message-kinds.yaml"
        text = kinds.read_text()
        start = text.index("\n  session-report:\n")
        at = text.index("    max_fires: 12\n", start)
        kinds.write_text(text[:at] + f"    max_fires: {cap}\n" + text[at + len("    max_fires: 12\n"):])
        result = subprocess.run([sys.executable, str(self.copy / "scripts/check-rules.py")], text=True, capture_output=True)
        return [line for line in result.stdout.splitlines() if line.startswith("FAIL")]

    def test_a_fraction_a_negative_a_quoted_number_and_a_boolean_are_refused_naming_the_kind(self):
        for cap in ("2.5", "-1", '"3"', "true"):
            with self.subTest(cap=cap):
                self.assertIn("FAIL session-report: max_fires must be a whole number", self.walked_with_cap(cap))

    def test_a_whole_number_and_null_are_taken(self):
        for cap in ("3", "null"):
            with self.subTest(cap=cap):
                self.assertEqual([line for line in self.walked_with_cap(cap) if "max_fires" in line], [])


class SpecAndMutantTakeSeveralFilters(unittest.TestCase):
    def test_two_filters_of_one_task_are_one_run_with_both_patterns(self):
        tasks = mutant.tasks_of(["WhatIsLiveSpec", "AFollowUpIsFiledOnceSpec"])
        self.assertEqual(tasks, {":kp-daemon:test": ["WhatIsLiveSpec", "AFollowUpIsFiledOnceSpec"]})

    def test_filters_of_two_tasks_and_a_module_prefix_each_go_to_their_task(self):
        tasks = mutant.tasks_of(["kp-rules:DecidesNothingSpec", "TheWorkedEditOfS417Spec", "WhatIsLiveSpec"])
        self.assertEqual(tasks, {":kp-rules:test": ["DecidesNothingSpec"], ":kp-daemon:hero": ["TheWorkedEditOfS417Spec"],
                                 ":kp-daemon:test": ["WhatIsLiveSpec"]})

    def test_a_filter_that_names_no_spec_is_named_and_nothing_runs(self):
        with self.assertRaises(mutant.NamesNoSpec) as raised:
            mutant.tasks_of(["WhatIsLiveSpec", "NoSuchSpecAtAll"])
        self.assertEqual(str(raised.exception), "NoSuchSpecAtAll")

    def test_the_narrowing_includes_each_filters_classes(self):
        script = mutant.narrowed(["WhatIsLiveSpec", "TheWorkedEditOfS417Spec"])
        self.assertIn("'**/WhatIsLiveSpec.class', '**/TheWorkedEditOfS417Spec.class'", script)
        self.assertIn("'kp/daemon/hero/**/WhatIsLiveSpec.class', 'kp/daemon/hero/**/TheWorkedEditOfS417Spec.class'", script)

    def test_just_spec_and_just_mutant_pass_every_filter(self):
        justfile = (ROOT / "justfile").read_text()
        self.assertRegex(justfile, r"(?m)^spec \+filters: _python-env\n.*spec\.py \"\$@\"")
        self.assertRegex(justfile, r"(?m)^mutant patch \+filters: _python-env\n.*mutant\.py --from \"\{\{invocation_directory\(\)\}\}\" \"\$@\"")


class JustMutantSeesAFailedSubTest(unittest.TestCase):
    """`just mutant python:…` read a test whose subTest failed as nothing at all — unittest calls neither addFailure nor
    addSuccess for it — so a mutant that broke only a subTest came back green (S4.17, its own mutant of the walker's cap)."""

    def test_a_test_whose_only_failure_is_in_a_subtest_is_reported_failed(self):
        with tempfile.TemporaryDirectory(dir=ROOT / "build") as folder:
            Path(folder, "probe_subtests.py").write_text(
                "import unittest\n"
                "class Probe(unittest.TestCase):\n"
                "    def test_two(self):\n"
                "        for value in (1, 2):\n"
                "            with self.subTest(value=value):\n"
                "                self.assertEqual(value, 1)\n")
            ran = subprocess.run([sys.executable, "-c", mutant.PYTHON_RUN, "probe_subtests.Probe"], cwd=folder, text=True, capture_output=True)
        lines = [line for line in ran.stdout.splitlines() if line.startswith("MUTANT ")]
        self.assertEqual(lines, ["MUTANT probe_subtests.Probe.test_two(value=2) failed 2 != 1"])


if __name__ == "__main__":
    unittest.main()
