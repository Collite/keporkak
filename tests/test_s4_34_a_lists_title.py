"""KP/P4/S4.34 T6 — a list may begin with front matter (contracts.md §2.2 "For S4.34", Amendment 121; KT's lists). The title is
the first line of the head that begins `# `; `scripts/list-check.py` reads it and the two lines after it, and counts every line,
the front matter too. A head with no title line fails, naming the file. Seam: `scripts/list-check.py` on lists the test writes,
against `HEAD`, as S4.20's tests run it.
"""
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]

FRONT = """---
effort: KT
cut: 2026-12-21
---
"""

LIST = """# KT-keporkak-P0 · S0.1 — a list with front matter        (PR: feat/kt-keporkak-p0-s0.1-a-test)
Realizes: D-1 · Contract: none
rolls: none  ·  live: none  ·  touches: none

## Scope fence
- Stop conditions: SC-1 another repo must change

## Tasks
- [ ] T1 — a task
- [ ] T2 — a task
- [ ] T3 — a task
- [ ] T4 — a task
- [ ] T5 — a task
- [ ] T6 — a task

## DONE (observable, all required)
- the list passes

## Found while doing

## Retro notes
"""


class AListsTitle(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(self.temp.cleanup)

    def checked(self, text):
        listed = Path(self.temp.name) / "tasks-p0-s0.1-a-test.md"
        listed.write_text(text)
        empty = Path(self.temp.name) / "project"
        empty.mkdir(exist_ok=True)
        result = subprocess.run([sys.executable, str(ROOT / "scripts/list-check.py"), str(listed), "--on", "HEAD", "--project", str(empty)],
                                cwd=ROOT, capture_output=True, text=True)
        return result.returncode, result.stdout

    def test_a_list_that_opens_with_front_matter_passes_its_title_read_after_it_and_every_line_counted(self):
        code, out = self.checked(FRONT + LIST)
        self.assertEqual(code, 0, out)
        self.assertIn("ok   title: line 5, # KT-keporkak-P0 · S0.1 — a list with front matter        (PR: feat/kt-keporkak-p0-s0.1-a-test)"
                      " (after 4 line(s) of front matter); then: Realizes: D-1 · Contract: none | rolls: none  ·  live: none  ·  touches: none", out)
        lines = len((FRONT + LIST).removesuffix("\n").split("\n"))
        self.assertIn(f"list.lines = {lines} —", out)

    def test_a_list_without_front_matter_as_before(self):
        code, out = self.checked(LIST)
        self.assertEqual(code, 0, out)
        self.assertIn("ok   title: line 1, # KT-keporkak-P0 · S0.1", out)
        self.assertNotIn("line(s) of front matter", out)

    def test_a_head_with_no_title_line_fails_naming_the_file(self):
        code, out = self.checked(FRONT + LIST.replace("# KT-keporkak-P0", "KT-keporkak-P0", 1))
        self.assertEqual(code, 1, out)
        self.assertIn("FAIL title: tasks-p0-s0.1-a-test.md has no title — no line of its head begins '# '", out)
        # A `# ` line past the first section is no title.
        code, out = self.checked(LIST.replace("# KT-keporkak-P0", "KT-keporkak-P0", 1) + "# a heading under the last section\n")
        self.assertEqual(code, 1, out)
        self.assertIn("FAIL title:", out)


if __name__ == "__main__":
    unittest.main()
