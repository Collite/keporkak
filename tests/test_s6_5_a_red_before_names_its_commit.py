"""KP/P6/S6.5 T5 — a "red before" case names its commit (D-470): the lint of build-support/check_specs.py, on fixture trees.

A case that read the merge base with master to show two walks red "on master" went stale by its own merge (S5.6, run
52945775566): the lint fails such a line with its file and line — the old text of that case is red here — and lets a
line pass that names the commit, or that reads the master of a fixture repository the spec made itself.
"""
from contextlib import redirect_stdout
import io
from pathlib import Path
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "build-support"))
import check_specs  # noqa: E402

# The lines of test_s5_6_holds.py's case as master held it before S6.5 (828fbf38): what T1 replaces.
THE_OLD_CASE = '''    def test_both_walks_are_red_on_masters_walker(self):
        base = subprocess.run(["git", "merge-base", "HEAD", "origin/master"], cwd=ROOT, text=True, capture_output=True).stdout.strip()
        if not base:
            self.skipTest("no origin/master to read")
'''
# The same case as T1 writes it: the commit by its name.
THE_NEW_CASE = '''    def test_both_walks_are_red_on_the_walker_before_s5_6(self):
        held = subprocess.run(["git", "cat-file", "-e", "22858dc9da47298cf21b7bebf243ac0916bce829^{commit}"], cwd=ROOT, capture_output=True)
'''
KT = "kp-fix/src/test/kotlin/kp/fix/TheSpec.kt"


class ARedBeforeCaseNamesItsCommit(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.write(check_specs.LIST, "# the list\n")

    def write(self, name, text):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)

    def python(self, body):
        self.write("tests/test_fix.py", "import subprocess\nimport unittest\n\n\nclass Fix(unittest.TestCase):\n" + body)

    def failures(self):
        out = io.StringIO()
        with redirect_stdout(out):
            code = check_specs.main(["--root", str(self.root)])
        return code, [line for line in out.getvalue().splitlines() if not line.startswith("specs: ")]

    def test_the_old_text_of_s5_6s_case_is_red_with_its_file_and_line(self):
        self.python(THE_OLD_CASE)
        code, failures = self.failures()
        self.assertEqual(code, 1)
        self.assertEqual([failure.split(" — ")[0] for failure in failures],
                         ["tests/test_fix.py:7: reads master's base or head to show what fails there"])

    def test_the_case_as_t1_writes_it_is_green(self):
        self.python(THE_NEW_CASE)
        self.assertEqual(self.failures(), (0, []))

    def test_a_line_that_reads_master_beside_a_commit_it_names_is_green(self):
        self.python('    def test_it(self):\n        subprocess.run(["git", "merge-base", "22858dc9da47298cf21b7bebf243ac0916bce829", "origin/master"], cwd=ROOT)\n')
        self.assertEqual(self.failures(), (0, []))

    def test_master_s_head_on_the_checkout_is_red(self):
        self.python('    def test_it(self):\n        subprocess.run(["git", "archive", "origin/master", "scripts"], cwd=ROOT, check=True)\n')
        self.assertEqual([failure.split(":")[1] for failure in self.failures()[1]], ["7"])

    def test_a_kotlin_spec_that_reads_the_merge_base_with_master_is_red_wherever_it_runs(self):
        # no word of the checkout on the line: the merge base with master is read whatever the folder (S6.5 T5).
        self.write(KT, 'package kp.fix\n\nval base = git(checkout, "merge-base", "HEAD", "master")\n')
        self.assertEqual([failure.split(": ")[0] for failure in self.failures()[1]], [f"{KT}:3"])

    def test_the_master_of_a_fixture_repository_the_spec_made_is_green(self):
        self.write(KT, 'package kp.fix\n\nval head = git(office.projectRemote.dir, "rev-parse", "master")\n')
        self.python('    def test_it(self):\n        self.git("checkout", "--quiet", "master")\n')
        self.assertEqual(self.failures(), (0, []))

    def test_a_line_that_only_says_master_in_a_comment_or_a_string_is_green(self):
        self.python('    def test_it(self):\n        # the merge-base with origin/master, run(…) of old\n'
                    '        self.assertIn("no master to compare with (origin/master or master)", "")\n')
        self.assertEqual(self.failures(), (0, []))


if __name__ == "__main__":
    unittest.main()
