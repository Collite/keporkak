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


if __name__ == "__main__":
    unittest.main()
