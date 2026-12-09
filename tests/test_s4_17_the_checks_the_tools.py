"""KP/P4/S4.17 T4, T6 — the checks: the tools (contracts.md §2.2 "For S4.17", Amendment 81).

T4 — the walker refuses a cap that is no whole number, as the daemon's loader does (`Doc.whole`: a number, not negative,
with no fraction). Seam: `scripts/check-rules.py` on a copy of the checkout's rules whose `session-report` caps at another
value; the copy is the test's.
"""
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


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


if __name__ == "__main__":
    unittest.main()
