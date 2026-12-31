"""KP/P5/S5.6 — holds, and what the Admin reads (contracts.md §2.2, §4, §6 "For S5.6", Amendment 130): the fast cases.

Seams: the rule files and their walks as `scripts/check-rules.py --trace` plays them — the walker before S5.6 beside this branch's, at
the commit it names (S6.5 T1) — the renders `scripts/render-agents.py` writes, and the manual and the rulebook as the Admin reads them.
"""
from pathlib import Path
import json
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
BEFORE_S5_6 = "22858dc9da47298cf21b7bebf243ac0916bce829"  # master's head before S5.6's merge (828fbf38)
WALKS = ("a-swap-waits-while-an-operation-is-in-flight", "a-swap-whose-performer-waits-is-tried-again")


def walker(*arguments, root=ROOT):
    """The walker of the checkout [root] on [arguments]: its output."""
    return subprocess.run([sys.executable, str(root / "scripts/check-rules.py"), *arguments], cwd=root, text=True, capture_output=True).stdout


def traces(name):
    return [json.loads(line.removeprefix("TRACE ")) for line in walker("--trace", name).splitlines() if line.startswith("TRACE ")]


class TheWalksOfAHold(unittest.TestCase):
    def test_the_swap_held_while_the_keep_is_in_flight_and_let_go_at_its_end(self):
        steps = traces(WALKS[0])
        self.assertEqual([(step["held"], step["released"], step["fired"]) for step in steps[5:]],
                         [(["T-106"], [], []), ([], ["T-106"], ["T-104", "T-106"]), ([], [], ["T-108"])])

    def test_a_performer_that_waits_is_held_and_let_go_by_its_result(self):
        steps = traces(WALKS[1])
        self.assertEqual([(step["held"], step["released"]) for step in steps[-2:]], [(["office.swap"], []), ([], ["office.swap"])])

    def test_both_walks_are_red_on_the_walker_before_s5_6(self):
        # The commit before S5.6's merge, by its name (S6.5 T1): the branch's base is S5.6 itself on every branch cut after it,
        # where both walks pass. CI checks out the whole history (fetch-depth 0), so only a shallow clone skips.
        before = BEFORE_S5_6
        held = subprocess.run(["git", "cat-file", "-e", f"{before}^{{commit}}"], cwd=ROOT, capture_output=True).returncode == 0
        if not held:
            self.skipTest(f"this clone does not hold {before}, the commit before S5.6 (a shallow clone)")
        with tempfile.TemporaryDirectory(dir=ROOT / "build") as folder:
            master = Path(folder)
            # the walker and rule files as git holds them before S5.6: no build beside them, as a copy's.
            archive = subprocess.run(["git", "archive", before,"scripts", "rules", "robots", "pool", "agents"], cwd=ROOT, check=True, capture_output=True).stdout
            subprocess.run(["tar", "-x", "-C", str(master)], input=archive, check=True, capture_output=True)
            for name in WALKS:
                with self.subTest(walk=name):
                    self.assertIn(f"FAIL walk {name}", walker("--trace", str(ROOT / "rules/walks" / f"{name}.yaml"), root=master))


class WhatTheAdminReads(unittest.TestCase):
    def test_the_three_managers_renders_say_a_report_only_tells_with_an_example(self):
        for role in ("principal", "teamlead", "pool"):
            with self.subTest(role=role):
                render = (ROOT / "renders" / f"{role}.md").read_text()
                self.assertIn("**A `status-report` only tells (S5.6).**", render)
                self.assertIn("Example — not ", render)
                self.assertIn("| `status-report` | bora | doing_now · after_approval", render)

    def test_no_other_render_is_told(self):
        for role in ("coder", "reviewer", "qa", "deputy", "retro", "reaper"):
            with self.subTest(role=role):
                self.assertNotIn("only tells (S5.6)", (ROOT / "renders" / f"{role}.md").read_text())

    def test_the_rulebook_and_the_manual_say_it(self):
        self.assertIn("**ST-5 A status report only tells (S5.6):**", (ROOT / "docs/wow/60-status-and-register.md").read_text())
        manual = (ROOT / "office/README.md").read_text()
        self.assertIn("**Holds: what waits on what (S5.6, Amendment 130).**", manual)
        self.assertNotIn("Bora now:", manual)


if __name__ == "__main__":
    unittest.main()
