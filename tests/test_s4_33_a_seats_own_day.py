"""S4.33 T3 — a seat's day count is its own, as the walker reads it (contracts.md §4.2 after Amendment 58, §9 "For S4.33",
Amendment 120; #198).

Seam: `scripts/check-rules.py` on a copy of the checkout's rules with one walk more, whose messages are about no stage
(`stage: null`). For a message about no stage whose `seat` argument names a seat, a kind's `window: stage` counts the
sender's deliveries of the kind about no stage that name the same seat; one that names no seat counts them all, as before.
The walker has no clock: it keeps one day. `ruling-request` is the kind whose `seat` is optional — the engine's cases
(`ASeatsOwnDaySpec`) hold `session-report` and `retire`, which always name one.
"""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
REFUSED = "  expect:\n    refused: true\n    refusal_contains: cap exhausted\n    refused_by: ruling-request\n"


def walk(steps):
    """A walk of rulings the Principal asks about no stage: each step its `seat` argument — None for none — and whether refused."""
    return """\
name: a-seats-own-day
stage: S9.9
initial: planned
final: planned
facts: {}
steps:
""" + "".join(f"""\
- who: principal
  kind: ruling-request
  stage: null
  args: {{happened: a question, work: fine, type: [a line], default: reseat, citation: T-81{f", seat: {seat}" if seat else ""}}}
{REFUSED if refused else ""}""" for seat, refused in steps)


class ASeatsOwnDay(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(self.temp.cleanup)
        self.copy = Path(self.temp.name)
        for folder in ("scripts", "rules", "robots", "pool", "agents", "docs", "skills"):
            shutil.copytree(ROOT / folder, self.copy / folder)
        (self.copy / "gradle").mkdir()
        shutil.copy(ROOT / "gradle/libs.versions.toml", self.copy / "gradle")

    def walker(self, steps):
        (self.copy / "rules/walks/a-seats-own-day.yaml").write_text(walk(steps))
        result = subprocess.run([sys.executable, str(self.copy / "scripts/check-rules.py")], text=True, capture_output=True)
        return [line for line in result.stdout.splitlines() if "a-seats-own-day" in line or line.startswith("FAIL")]

    def test_three_naming_coder_1_spend_its_day_and_leave_coder_2_its_first(self):
        steps = [("coder-1", False)] * 3 + [("coder-1", True), ("coder-2", False)]
        self.assertEqual(self.walker(steps), ["ok   walk a-seats-own-day reached planned"])

    def test_one_that_names_no_seat_counts_every_one_about_no_stage_as_before(self):
        steps = [("coder-1", False), ("coder-2", False), (None, False), (None, True)]
        self.assertEqual(self.walker(steps), ["ok   walk a-seats-own-day reached planned"])

    def test_the_fourth_naming_coder_1_is_not_delivered(self):
        steps = [("coder-1", False)] * 4
        self.assertEqual(self.walker(steps), ["FAIL walk a-seats-own-day step 4: kind ruling-request cap exhausted"])


if __name__ == "__main__":
    unittest.main()
