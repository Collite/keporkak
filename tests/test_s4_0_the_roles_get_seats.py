"""S4.0 T1 — what a kind must carry, in every render (contracts.md §10, Amendment 56), for the next developer.

Seam: `scripts/render-agents.py` run on a copy of the checkout's rules, robots, pool, personas and profiles; the renders it
writes there, read as a seat reads its own: the table "Messages you may send" and the column that says what each kind
must carry in `args`. A seat is told what the mailroom will ask of its message before it is refused for it — the stop of
1 December was a `review-request` without `attest: done_lines_hold`.
"""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
CARRY = "must carry in args"


class WhatAKindMustCarry(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        copy = Path(cls.temp.name)
        for folder in ("scripts", "rules", "robots", "pool", "agents", "docs", "skills"):
            shutil.copytree(ROOT / folder, copy / folder)
        result = subprocess.run([sys.executable, str(copy / "scripts/render-agents.py")], text=True, capture_output=True)
        cls.result = result
        cls.renders = copy / "renders"

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def table(self, role):
        """The render's table of the kinds [role] may send: each kind's row, by its column's header."""
        lines = (self.renders / f"{role}.md").read_text().splitlines()
        start = lines.index("## Messages you may send (generated from rules/message-kinds.yaml)")
        rows = [line for line in lines[start:] if line.startswith("|")]
        rows = rows[: next((at for at, line in enumerate(rows) if at > 1 and not line.startswith("| `")), len(rows))]
        header = [cell.strip() for cell in rows[0].strip("|").split(" | ")]
        table = {}
        for row in rows[2:]:
            cells = [cell.strip() for cell in row.strip().removeprefix("|").removesuffix("|").split(" | ")]
            table[cells[0].strip("`")] = dict(zip(header, cells))
        return table

    def test_the_generator_passes(self):
        self.assertEqual(self.result.returncode, 0, self.result.stdout + self.result.stderr)

    def test_every_render_names_for_each_kind_what_it_must_carry(self):
        roles = sorted(path.stem for path in self.renders.glob("*.md"))
        self.assertIn("coder", roles)
        for role in roles:
            table = self.table(role)
            self.assertTrue(table, role)
            for kind, row in table.items():
                self.assertIn(CARRY, row, f"{role}: {kind}")
                self.assertTrue(row[CARRY], f"{role}: {kind} says nothing of what it must carry")

    def test_a_kind_that_requires_an_attestation_names_it(self):
        # review-request requires nothing but what the coder attests (T-17, T-73: `attest: done_lines_hold`).
        # S4.12 T3: then what it may carry and need not, after `optional:`.
        self.assertEqual(self.table("coder")["review-request"][CARRY], "attest: done_lines_hold · optional: found (a list)")

    def test_a_kind_that_requires_arguments_names_each_with_its_values(self):
        # verdict: its verdict, one of the three the rules allow, and the head it was given on.
        self.assertEqual(self.table("reviewer")["verdict"][CARRY],
                         "verdict: PASS, PASS-FU or FIX FIRST · sha · optional: blockers (a list of objects, each with id), follow_ups (a list)")
        # session-request: the action, one of two; triage: the outcome, one of five.
        self.assertEqual(self.table("teamlead")["session-request"][CARRY], "action: add or remove · optional: seat, role, level")
        self.assertEqual(self.table("principal")["triage"][CARRY], "outcome: resume, recut, issue, stage or drop · optional: found, since")

    def test_a_kind_that_requires_a_list_or_an_object_says_so(self):
        # re-verdict: its blockers and what it reviewed are lists — S4.12 T3: of what; it attests introduced_by_fix only with new findings.
        self.assertEqual(self.table("reviewer")["re-verdict"][CARRY],
                         "verdict: PASS, PASS-FU or FIX FIRST · sha · blockers (a list of objects, each with id) · reviewed (a list of strings) · "
                         "attest: introduced_by_fix, when it gives new_findings · optional: new_findings (a list), follow_ups (a list)")
        self.assertEqual(self.table("qa")["qa-report"][CARRY], "outcome: pass or fail · fixture · command · counts (an object) · sha")

    def test_a_kind_that_requires_nothing_says_so(self):
        self.assertEqual(self.table("coder")["started"][CARRY], "nothing")
        self.assertEqual(self.table("teamlead")["merge"][CARRY], "nothing")

    def test_the_table_says_where_the_arguments_go(self):
        text = (self.renders / "coder.md").read_text()
        self.assertTrue("each kind's `args`" in text, "renders/coder.md does not say where a kind's arguments go")


if __name__ == "__main__":
    unittest.main()


# S4.0 T4 — a kind's `window: stage` for a message about no stage (contracts.md §4.2, Amendment 58), as the walker reads it.
# Seam: `scripts/check-rules.py` on a copy of the checkout's rules with one walk more, whose messages are about no stage
# (`stage: null`). The walker has no clock: it keeps one day.
ABOUT_NO_STAGE = """\
name: rulings-about-no-stage
stage: S9.9
initial: planned
final: planned
facts: {}
steps:
""" + "".join(f"""\
- who: {who}
  kind: ruling-request
  stage: null
  args: {{happened: a question, work: fine, type: [a line], default: reseat, citation: T-81}}
{expect}""" for who, expect in [
    ("principal", ""), ("principal", ""), ("principal", ""),
    ("principal", "  expect:\n    refused: true\n    refusal_contains: cap exhausted\n    refused_by: ruling-request\n"),
    ("teamlead", ""),
])


class AKindsWindowAboutNoStage(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(self.temp.cleanup)
        self.copy = Path(self.temp.name)
        for folder in ("scripts", "rules", "robots", "pool", "agents", "docs", "skills"):
            shutil.copytree(ROOT / folder, self.copy / folder)
        (self.copy / "gradle").mkdir()
        shutil.copy(ROOT / "gradle/libs.versions.toml", self.copy / "gradle")
        (self.copy / "rules/walks/rulings-about-no-stage.yaml").write_text(ABOUT_NO_STAGE)

    def walker(self):
        result = subprocess.run([sys.executable, str(self.copy / "scripts/check-rules.py")], text=True, capture_output=True)
        return [line for line in result.stdout.splitlines() if "rulings-about-no-stage" in line or line.startswith("FAIL")]

    def test_about_no_stage_a_kind_with_a_stages_window_is_counted_by_its_sender_the_principals_fourth_refused_the_teamleads_first_delivered(self):
        self.assertEqual(self.walker(), ["ok   walk rulings-about-no-stage reached planned"])


# S4.0 T8 — Collite/keporkak#83, item 1: the walker reads `expect: {result: …}` on an operation's step, the form the
# player reads on the office, and plays that result where the step names none. Seam: `scripts/check-rules.py` on a copy.
class TheWalkerReadsAnOperationsResult(unittest.TestCase):
    REGISTERED = "- id: registered\n  operation: register.rebuild\n  request: exit\n"

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(self.temp.cleanup)
        self.copy = Path(self.temp.name)
        for folder in ("scripts", "rules", "robots", "pool", "agents", "docs", "skills"):
            shutil.copytree(ROOT / folder, self.copy / folder)
        (self.copy / "gradle").mkdir()
        shutil.copy(ROOT / "gradle/libs.versions.toml", self.copy / "gradle")

    def walk(self, registered):
        path = self.copy / "rules/walks/first-carried-stage.yaml"
        text = path.read_text()
        self.assertEqual(text.count(self.REGISTERED), 1)
        path.write_text(text.replace(self.REGISTERED, registered))
        result = subprocess.run([sys.executable, str(self.copy / "scripts/check-rules.py")], text=True, capture_output=True)
        return [line for line in result.stdout.splitlines() if "walk first-carried-stage" in line]

    def test_a_step_that_expects_its_operation_ok_passes(self):
        self.assertEqual(self.walk(self.REGISTERED + "  expect:\n    result: ok\n"), ["ok   walk first-carried-stage reached exited"])

    def test_a_step_whose_operation_ends_otherwise_than_it_expects_is_named(self):
        self.assertEqual(self.walk(self.REGISTERED + "  result: failed\n  expect:\n    result: ok\n"),
                         ["FAIL walk first-carried-stage step 25: expected result 'ok', observed 'failed'"])
