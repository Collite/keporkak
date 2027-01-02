"""KP/P5/S5.9 — the phase, its fast checks (contracts.md §4 "For S5.9", Amendment 136; architecture.md §10.12, §10.13).

T2 `handover-check` — seam: `scripts/handover-check.py` on a hand-over the test writes beside a plan, against `HEAD`'s rules: the
template passes; a `done` without an id, a stage that is not in the plan, a budget without a number, a gauge and a position that
are not built are each refused with the file, the line and the words, as `kp-facts`' `handover.passes` words them
(`kp-facts:HandOverFactsSpec`); a file of no front matter cannot be read. It writes nothing.

T12, T13 `list-check` — seam: `scripts/list-check.py` on lists the test writes, against `HEAD`'s rules: a test the list names with no
level is a line of advice in a phase never handed over and a failure in one handed over (its folder holds `phase-p<n>.md`); a
list whose every test carries its level says so; the head's `gate:` line is read; a testing stage's forty tasks pass the caps a
building stage's fail. The lists of this wave, which carry no levels, pass as they did.
"""
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
TEMPLATE = (ROOT / "docs/templates/phase-handover.md").read_text()
PLAN = "# TOY — plan\n| stage | after | goal |\n|---|---|---|\n| **S1.1 Parse** | — | text |\n| **S2.1 Format** | P1 | text |\n| **S2.2 The demo** | S2.1 | a service |\n"


def status():
    return subprocess.run(["git", "status", "--porcelain=v1", "--untracked-files=all"], cwd=ROOT, capture_output=True, text=True).stdout


class HandOverCheck(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.folder = Path(self.temp.name) / "toy"
        self.folder.mkdir()
        (self.folder / "plan.md").write_text(PLAN)
        self.before = status()

    def checked(self, text, name="phase-p2.md"):
        (self.folder / name).write_text(text)
        result = subprocess.run([sys.executable, str(ROOT / "scripts/handover-check.py"), "--from", self.temp.name, f"toy/{name}", "--on", "HEAD"],
                                cwd=ROOT, capture_output=True, text=True)
        self.assertEqual(status(), self.before, "handover-check changed the checkout")
        return result.returncode, result.stdout

    def test_the_template_passes(self):
        code, out = self.checked(TEMPLATE)
        self.assertEqual(code, 0, out)
        self.assertEqual(out, "handover-check: toy/phase-p2.md passes its check\n")

    def test_each_refusal_names_the_file_the_line_and_the_words_as_the_office_does(self):
        text = (TEMPLATE.replace("  - D2: the demo", "  - the demo").replace("  - S2.2", "  - S2.3").replace("  days: 6\n", "")
                .replace("  stops: careful", "  stops: reckless\n  speed: high"))
        code, out = self.checked(text)
        self.assertEqual(code, 1, out)
        self.assertEqual(out.splitlines(), [
            "refused: toy/phase-p2.md#L8: '- the demo answers a duration on bp-dsk, QA's fixture saved' — a 'done' sentence without an id '- <id>: <sentence>'",
            "refused: toy/phase-p2.md#L17: 'budget:  # stages: proposals · reserve: stages the testing stage may cost · tokens: of the phase's turns · days: company days' — the budget has no number for 'days'",
            "refused: toy/phase-p2.md#L9-L11: S2.3 is not in toy/plan.md's rows of P2",
            "refused: toy/phase-p2.md#L21-L23: the gauge stops builds no position 'reckless' — it builds bora, careful",
            "refused: toy/phase-p2.md#L21-L23: the rules have no gauge 'speed'",
            "handover-check: toy/phase-p2.md does not pass — 5 problems",
        ])

    def test_a_budget_number_that_is_no_number_and_a_key_the_office_does_not_read_are_refused(self):
        code, out = self.checked(TEMPLATE.replace("  days: 6", "  days: six").replace("border:", "aim: x\nborder:"))
        self.assertEqual(code, 2, out)
        self.assertEqual(out, "handover-check: toy/phase-p2.md#L12: 'aim: x' — the office reads no key 'aim' — it reads goal, done, stages, border, checks, budget, positions, planned_under\n")
        code, out = self.checked(TEMPLATE.replace("  days: 6", "  days: six"))
        self.assertEqual(code, 1, out)
        self.assertIn("refused: toy/phase-p2.md#L21: 'days: six' — the budget's days is no number: a whole number, at least 0", out)

    def test_a_file_of_no_front_matter_or_no_hand_overs_name_cannot_be_read(self):
        code, out = self.checked("# TOY P2\n")
        self.assertEqual((code, out), (2, "handover-check: toy/phase-p2.md has no front matter: its first line is not '---'\n"))
        code, out = self.checked(TEMPLATE, name="p2.md")
        self.assertEqual((code, out), (2, "handover-check: toy/p2.md is no hand-over's file: its name is phase-p<n>.md\n"))


LIST = """# KP-keporkak-P9 · S9.1 — a list the test writes        (PR: feat/kp-keporkak-p9-s9.1-a-test)
Realizes: D-1 · Contract: none
rolls: none  ·  live: none  ·  touches: none{kind}
{gate}
## Scope fence
- In scope: the levels.
- Stop conditions: SC-1 another repo must change · SC-2 the contract must change

## Tasks
{tasks}
## DONE (observable, all required)
- `kp-facts:HandOverFactsSpec`{level} is green, and `python:test_s5_9_the_phase` [L1]

## Found while doing

## Retro notes
"""


def tasks(n):
    return "".join(f"- [ ] T{i} — a task\n" for i in range(1, n + 1))


class ListCheckLevels(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.folder = Path(self.temp.name)

    def checked(self, kind="", gate="", level="", n=6):
        listed = self.folder / "tasks-p9-s9.1-a-test.md"
        listed.write_text(LIST.format(kind=kind, gate=gate, level=level, tasks=tasks(n)))
        result = subprocess.run([sys.executable, str(ROOT / "scripts/list-check.py"), str(listed), "--on", "HEAD", "--project", str(self.folder)],
                                cwd=ROOT, capture_output=True, text=True)
        return result.returncode, result.stdout

    def test_a_test_with_no_level_is_advice_in_a_phase_never_handed_over(self):
        code, out = self.checked()
        self.assertEqual(code, 0, out)
        self.assertIn("--   advice: line 13: kp-facts:HandOverFactsSpec carries no level [L1], [L2] or [L3] — a phase handed over would refuse it", out)

    def test_a_test_with_no_level_fails_in_a_phase_handed_over(self):
        (self.folder / "phase-p9.md").write_text("---\n---\n")
        code, out = self.checked()
        self.assertEqual(code, 1, out)
        self.assertIn("FAIL level: line 13: kp-facts:HandOverFactsSpec carries no level [L1], [L2] or [L3] — its phase was handed over", out)

    def test_every_test_with_its_level_and_the_gate_read(self):
        (self.folder / "phase-p9.md").write_text("---\n---\n")
        code, out = self.checked(level=" [L1]", gate="gate: `kp-facts:HandOverFactsSpec` [L1] · `python:test_s5_9_the_phase` [L1]\n")
        self.assertEqual(code, 0, out)
        self.assertIn("ok   levels: each of the 4 tests named carries its level", out)
        self.assertIn("ok   gate: line 4, kp-facts:HandOverFactsSpec, python:test_s5_9_the_phase", out)

    def test_a_testing_stage_has_no_cap_of_tasks(self):
        code, out = self.checked(n=40)
        self.assertEqual(code, 1, out)
        code, out = self.checked(kind="  ·  kind: testing", n=40)
        self.assertEqual(code, 0, out)

    def test_the_lists_of_this_wave_carry_no_levels_and_pass_as_they_did(self):
        project = Path.home() / "Dev/keporkak/project"
        for name in ("tasks-p5-s5.10-the-deputy-by-delegation.md", "tasks-p6-s6.7-a-refusal-says-what-to-mend.md"):
            listed = project / name
            if not listed.is_file():
                continue
            result = subprocess.run([sys.executable, str(ROOT / "scripts/list-check.py"), str(listed), "--on", "HEAD"], cwd=ROOT, capture_output=True, text=True)
            self.assertNotIn("FAIL level", result.stdout, name)


if __name__ == "__main__":
    unittest.main()
