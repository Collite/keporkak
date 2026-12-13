"""KP/P4/S4.2 T2 — the pool's `gitops` key (contracts.md §9, §7 "For S4.2", Amendment 99): per live target, its GitOps
repository and branch. A target not of `live_targets`, a repo not under `repos`, an empty branch — each refused by
`scripts/check-rules.py` and a `to do` line of `just office-check`, in the words of the daemon's loader (GitOpsKeySpec). An
office that names none — dsk's and panda's, as master's pool is — reads as before."""
import importlib.util
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
_spec = importlib.util.spec_from_file_location("office_specs", Path(__file__).with_name("test_s0_3_the_office.py"))
_specs = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_specs)
FakeMachine, PandaPool = _specs.FakeMachine, _specs.PandaPool

QA = "    qa: {vendor: claude}\n    listen: {mcp: \"127.0.0.1:7711\""
# Each value of panda's `gitops` that is refused, and the loader's words for it.
REFUSED = {
    "{bp-prod: {repo: kp-toy, branch: main}}": "gitops: 'bp-prod' is not one of the office's live_targets",
    "{bp-dsk: {repo: olymp, branch: main}}": "gitops.bp-dsk: repo 'olymp' is not one of the office's repos",
    "{bp-dsk: {repo: kp-toy, branch: ''}}": "gitops.bp-dsk: branch must not be empty",
    "{bp-dsk: {repo: kp-toy, branch: main, path: clusters}}": "gitops.bp-dsk: unknown field 'path'",
    "[bp-dsk]": "gitops must map live targets to {repo, branch}",
}


def with_gitops(text, value):
    """panda's entry of offices.yaml with `gitops: <value>` after its `qa:`."""
    assert QA in text
    return text.replace(QA, f"    qa: {{vendor: claude}}\n    gitops: {value}\n    listen: {{mcp: \"127.0.0.1:7711\"", 1)


class TheGitOpsKey(unittest.TestCase):
    def test_check_rules_passes_a_whole_entry_and_refuses_each_other_in_the_loaders_words(self):
        pool = PandaPool(self)
        offices = pool.dir / "offices.yaml"
        master = offices.read_text()
        offices.write_text(with_gitops(master, "{bp-dsk: {repo: kp-toy, branch: deploy/bp-dsk}}"))
        passed = pool.check()
        self.assertEqual(passed.returncode, 0, passed.stdout)
        for value, words in REFUSED.items():
            offices.write_text(with_gitops(master, value))
            result = pool.check()
            self.assertEqual(result.returncode, 1, value)
            self.assertIn(f"FAIL pool/offices.yaml: panda: {words}", result.stdout.splitlines(), value)

    def test_office_check_says_each_problem_as_to_do_a_whole_entry_ok_and_nothing_for_an_office_that_names_none(self):
        machine = FakeMachine(self, roots=["worktrees", "scratch", "seats", "secrets"], linger="yes")
        offices = machine.pool / "offices.yaml"
        master = offices.read_text()
        before = [line for line in machine.office_check().stdout.splitlines() if not line.startswith("RESULT")]
        self.assertFalse([line for line in before if "gitops" in line])
        for value, words in REFUSED.items():
            offices.write_text(with_gitops(master, value))
            self.assertIn(f"to do  gitops of panda: {words}: mend it in pool/offices.yaml (contracts.md §9, Amendment 99)", machine.office_check().stdout.splitlines(), value)
        offices.write_text(with_gitops(master, "{bp-dsk: {repo: kp-toy, branch: deploy/bp-dsk}}"))
        lines = machine.office_check().stdout.splitlines()
        self.assertIn("ok     gitops bp-dsk: kp-toy on deploy/bp-dsk", lines)
        self.assertFalse([line for line in lines if line.startswith("to do  gitops")])
        offices.write_text(master)
        self.assertEqual([line for line in machine.office_check().stdout.splitlines() if not line.startswith("RESULT")], before)


if __name__ == "__main__":
    unittest.main()
