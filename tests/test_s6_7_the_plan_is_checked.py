"""KP/P6/S6.7 T3 — the plan is checked where it is written (contracts.md §12 "For S6.7", Amendment 138).

`just list-check <list>` reads, beside the list, its stage's row and the whole plan of its effort as the office reads them
(kp-facts `Plan.kt`): the `after` cells, two rows for one stage, a predecessor with no row, two lists for one stage — each fault with
its line, in the words the office's refusal says them. Seam: `scripts/list-check.py` on a folder the test writes, and its
`plan_faults` on a plan's text; the project's own plans pass (the last case, skipped where the project checkout is not there).
"""
import importlib.util
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("list_check", ROOT / "scripts/list-check.py")
LIST_CHECK = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(LIST_CHECK)

PLAN = """# KP — plan

## 2 · Stages

| stage | after | goal |
|---|---|---|
| **S3.1 Facts** | — | the facts |
| **S3.2 More** | S3.1 | more |
| **S4.1 Next** | P3 | next |
"""


def faults(plan, lists=(), stage=None):
    return LIST_CHECK.plan_faults(("plan.md", plan), list(lists), stage)[1]


class ThePlan(unittest.TestCase):
    def test_a_sound_plan_has_no_fault(self):
        self.assertEqual(faults(PLAN, ["tasks-p3-s3.2-more.md"], "S3.2"), [])

    def test_a_remark_in_an_after_cell_is_named_with_its_line_and_words_as_the_office_refuses_it(self):
        said = faults(PLAN.replace("| S3.1 | more |", "| S3.1 (after its review) | more |"))
        self.assertEqual(said, ["plan.md#L8: the cell 'after' of S3.2 holds 'S3.1 (after its review)', not stage and phase ids"])

    def test_two_rows_for_one_stage_are_named_with_both_lines(self):
        said = faults(PLAN + "| **S3.2 Again** | S3.1 | again |\n")
        self.assertEqual(said, ["plan.md#L8,L10: plan.md has 2 rows for S3.2"])

    def test_a_predecessor_with_no_row_and_a_phase_with_no_stage_are_named(self):
        self.assertEqual(faults(PLAN.replace("| S3.1 | more |", "| S3.9 | more |")), ["plan.md#L8: S3.2's predecessor S3.9 has no row"])
        self.assertEqual(faults(PLAN.replace("| P3 | next |", "| P2 | next |")), ["plan.md#L9: S4.1's predecessor P2 has no stage row"])

    def test_two_lists_for_one_stage_are_named(self):
        said = faults(PLAN, ["tasks-p3-s3.2-more.md", "tasks-p3-s3.2-more-again.md"])
        self.assertEqual(said, ["two list files for S3.2: tasks-p3-s3.2-more-again.md, tasks-p3-s3.2-more.md"])

    def test_the_lists_own_stage_with_no_row_is_named(self):
        self.assertEqual(faults(PLAN, stage="S3.3"), ["plan.md has no row for S3.3"])

    def test_an_older_table_with_no_after_column_is_read_only_for_the_lists_own_stage(self):
        older = "| stage | goal |\n|---|---|\n| **S1.1 Old** | old |\n\n" + PLAN
        self.assertEqual(faults(older, stage="S3.2"), [])
        self.assertEqual(faults(older, stage="S1.1"), ["plan.md#L3: the table of S1.1 has no column 'after'"])


class TheCommand(unittest.TestCase):
    """The script on a list beside a plan: the fault printed as a failure of the list, and the exit 1."""

    def ran(self, plan):
        with tempfile.TemporaryDirectory(dir=ROOT / "build") as name:
            folder = Path(name)
            (folder / "plan.md").write_text(plan)
            (folder / "tasks-p3-s3.2-more.md").write_text("# a list\n")
            result = subprocess.run([sys.executable, str(ROOT / "scripts/list-check.py"), "tasks-p3-s3.2-more.md", "--from", str(folder), "--on", "HEAD"],
                                    cwd=ROOT, capture_output=True, text=True)
        return result.returncode, result.stdout

    def test_the_remark_fails_the_list_with_the_same_words(self):
        code, said = self.ran(PLAN.replace("| S3.1 | more |", "| S3.1 (after its review) | more |"))
        self.assertEqual(code, 1, said)
        self.assertIn("FAIL plan: plan.md#L8: the cell 'after' of S3.2 holds 'S3.1 (after its review)', not stage and phase ids\n", said)

    def test_a_sound_plan_is_said_to_pass_its_part(self):
        code, said = self.ran(PLAN)
        self.assertIn("ok   plan: plan.md, 3 stage rows — S3.2's row,", said)


PROJECT = Path(os.environ.get("KP_PROJECT", Path.home() / "Dev/keporkak/project"))


@unittest.skipUnless((PROJECT / "plan.md").is_file(), "the project checkout is not on this machine")
class TheProjectsPlans(unittest.TestCase):
    def test_every_plan_of_the_project_passes(self):
        for folder in [PROJECT] + [path.parent for path in sorted(PROJECT.glob("*/plan.md"))]:
            with self.subTest(str(folder)):
                self.assertEqual(faults((folder / "plan.md").read_text(encoding="utf-8"), [path.name for path in folder.glob("tasks-p*-s*.md")]), [])


if __name__ == "__main__":
    unittest.main()
