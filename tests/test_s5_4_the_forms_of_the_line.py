"""KP/P5/S5.4 T7 — the personas' rendering of the line (D-350; contracts.md §10 "For S5.4", Amendment 129).

Seam: `scripts/render-agents.py` run on a copy of the checkout's rules, robots, pool, personas and skills; the render it writes
there, read as the seat reads its own. A role that names what lies `outside` its rights, and whom it reports to, is told that
what lies outside is its manager's, asked by `stuck`; a role that names no `outside` keeps today's "You never" line — so the
renders of master's personas do not change by a byte. A kind addressed `{manager: from}` is "your manager" in the sender's table
and one the manager receives.
"""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
FOLDERS = ("scripts", "rules", "robots", "pool", "agents", "docs", "skills")
CODER_NEVER = "    never: add tasks"


def render(edit=None):
    """The renders of a copy of the checkout — [edit] applied to its rules first — and the script's run."""
    temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
    copy = Path(temp.name)
    for folder in FOLDERS:
        shutil.copytree(ROOT / folder, copy / folder)
    if edit:
        edit(copy)
    result = subprocess.run([sys.executable, str(copy / "scripts/render-agents.py")], text=True, capture_output=True)
    return temp, copy / "renders", result


def replaced(path, old, new):
    text = path.read_text()
    assert old in text, f"{old!r} is not in {path}"
    path.write_text(text.replace(old, new, 1))


class TheLineIsRendered(unittest.TestCase):
    def test_master_renders_do_not_change_by_a_byte(self):
        temp, renders, result = render()
        with temp:
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            for path in sorted((ROOT / "renders").glob("*.md")):
                self.assertEqual((renders / path.name).read_bytes(), path.read_bytes(), path.name)

    def test_a_role_that_names_outside_is_told_whose_it_is_and_how_to_ask(self):
        def outside(copy):
            engagement = copy / "rules/engagement.yaml"
            # The coder reports to the TeamLead (T9); a copy whose coder does not yet is given it.
            line = "" if "  coder:\n    reports_to: teamlead\n" in engagement.read_text() else "    reports_to: teamlead\n"
            replaced(engagement, CODER_NEVER, line + "    outside: add tasks · cross the fence\n" + CODER_NEVER)
        temp, renders, result = render(outside)
        with temp:
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            text = (renders / "coder.md").read_text()
            self.assertIn("- **Outside your rights:** teamlead's; ask it by `stuck` — add tasks · cross the fence\n", text)
            self.assertNotIn("- **You never:**", text)
            # Another role, which names no outside, keeps its line.
            self.assertIn("- **You never:**", (renders / "reviewer.md").read_text())

    def test_a_kind_addressed_to_the_manager_is_your_manager_and_the_manager_receives_it(self):
        def upward(copy):
            replaced(copy / "rules/message-kinds.yaml", "  status-report:\n    from: principal | teamlead | pool\n    to: bora\n",
                     "  status-report:\n    from: principal | teamlead | pool\n    to: {manager: from}\n")
        temp, renders, result = render(upward)
        with temp:
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            row = next(line for line in (renders / "pool.md").read_text().splitlines() if line.startswith("| `status-report` |"))
            self.assertEqual(row.split(" | ")[1], "your manager")
            self.assertIn("ok   teamlead", result.stdout)


class OneJudgeOfTheNewForms(unittest.TestCase):
    """T8 (architecture.md §10.10): for every form of T1 to T5, `check-rules.py` asks kp-rules' loader and keeps no copy of its
    checks — a problem of one of them is reported once, in the loader's words, and nothing else fails. The seam: the checkout's
    script run with `--root` on a copy of the rules, robots, pool and personas, one edit made."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(self.temp.cleanup)
        self.copy = Path(self.temp.name)
        for folder in ("rules", "robots", "pool", "agents"):
            shutil.copytree(ROOT / folder, self.copy / folder)

    def failures(self, name, old, new):
        replaced(self.copy / name, old, new)
        result = subprocess.run([sys.executable, str(ROOT / "scripts/check-rules.py"), "--root", str(self.copy)], text=True, capture_output=True)
        return [line.removeprefix("FAIL ") for line in result.stdout.splitlines() if line.startswith("FAIL ")]

    def test_the_line(self):
        self.assertEqual(self.failures("rules/engagement.yaml", "  daemon:\n", "  daemon:\n    reports_to: nobody\n    asks_first: nobody\n"),
                         ["rules/engagement.yaml: daemon: reports_to names unknown role 'nobody'", "rules/engagement.yaml: daemon: asks_first names unknown role 'nobody'"])

    def test_the_circle(self):
        self.assertEqual(self.failures("rules/engagement.yaml", "  daemon:\n", "  daemon:\n    reports_to: daemon\n"),
                         ["rules/engagement.yaml: daemon: reports_to goes round in a circle: daemon → daemon"])

    def test_budgets_and_refusals(self):
        # KP S5.5 T1: the budgets are by name since — a budget's field is checked in the block as it stands.
        self.assertEqual(self.failures("rules/engagement.yaml", "presence:  #", "refusals:\n  ask: teamlead\npresence:  #"),
                         ["rules/engagement.yaml: refusals: only ask: reports_to"])
        self.assertEqual(self.failures("rules/engagement.yaml", "budgets:\n  fix_rounds:", "budgets:\n  extra: {per: office, owner: bora, window: day, tops_up: [nobody]}\n  fix_rounds:"),
                         ["rules/engagement.yaml: budgets.extra: tops_up names unknown role 'nobody'", "rules/engagement.yaml: refusals: only ask: reports_to"])

    def test_the_address(self):
        failures = self.failures("rules/message-kinds.yaml", "  attack-plan:\n    from: reaper\n    to: bora\n", "  attack-plan:\n    from: reaper\n    to: {manager: you}\n")
        # The loader reads the kind no further, and says what then names it: the one problem of its form is said once.
        self.assertEqual([line for line in failures if line.startswith("rules/")], ["rules/message-kinds.yaml: attack-plan: to must be roles, {re: from}, {manager: from} or 'a seat'"])

    def test_the_hold(self):
        t08 = "  id: T-08\n  'on': message\n  require:\n  - fact: git.branch_exists\n  effects: []\n"
        self.assertEqual(self.failures("rules/stage-lifecycle.yaml", t08, t08.replace("  effects: []\n", "  effects:\n  - hold: {msg: from}\n    release: nobody\n    until: {fact: ci.state, eq: green}\n")),
                         ["rules/stage-lifecycle.yaml: T-08: a hold's release names unknown role 'nobody'"])


if __name__ == "__main__":
    unittest.main()
