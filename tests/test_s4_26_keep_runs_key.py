"""KP/P4/S4.26 T2 — the pool's `keep_runs` key (contracts.md §9, Amendment 104; D-272): whether an office writes a stage's
run at its exit. True or false passes; anything else is refused by `scripts/check-rules.py` and is a `to do` line of `just
office-check`, in the words of the daemon's loader (KeepRunsSpec). An office that leaves the key out reads as before."""
import importlib.util
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
_spec = importlib.util.spec_from_file_location("office_specs", Path(__file__).with_name("test_s0_3_the_office.py"))
_specs = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_specs)
FakeMachine, PandaPool = _specs.FakeMachine, _specs.PandaPool

QA = "    qa: {vendor: claude}\n    listen: {mcp: \"127.0.0.1:7711\""
WORDS = "keep_runs must be true or false"
# Each value of panda's `keep_runs` that is refused: none of them is true or false.
REFUSED = ["yes", "1", "[true]", "''", "on"]


def with_keep_runs(text, value):
    """panda's entry of offices.yaml with `keep_runs: <value>` after its `qa:`."""
    assert QA in text
    return text.replace(QA, f"    qa: {{vendor: claude}}\n    keep_runs: {value}\n    listen: {{mcp: \"127.0.0.1:7711\"", 1)


class TheKeepRunsKey(unittest.TestCase):
    def test_check_rules_passes_true_and_false_and_refuses_each_other_value_in_the_loaders_words(self):
        pool = PandaPool(self)
        offices = pool.dir / "offices.yaml"
        master = offices.read_text()
        for value in ("true", "false"):
            offices.write_text(with_keep_runs(master, value))
            passed = pool.check()
            self.assertEqual(passed.returncode, 0, passed.stdout)
        for value in REFUSED:
            offices.write_text(with_keep_runs(master, value))
            result = pool.check()
            self.assertEqual(result.returncode, 1, value)
            self.assertIn(f"FAIL pool/offices.yaml: panda: {WORDS}", result.stdout.splitlines(), value)

    def test_office_check_says_a_value_that_is_not_true_or_false_as_to_do_and_nothing_otherwise(self):
        machine = FakeMachine(self, roots=["worktrees", "scratch", "seats", "secrets"], linger="yes")
        offices = machine.pool / "offices.yaml"
        master = offices.read_text()
        before = [line for line in machine.office_check().stdout.splitlines() if not line.startswith("RESULT")]
        for value in REFUSED:
            offices.write_text(with_keep_runs(master, value))
            self.assertIn(f"to do  keep_runs of panda: {WORDS}: mend it in pool/offices.yaml (contracts.md §9, Amendment 104)",
                          machine.office_check().stdout.splitlines(), value)
        for value in ("true", "false"):
            offices.write_text(with_keep_runs(master, value))
            self.assertEqual([line for line in machine.office_check().stdout.splitlines() if not line.startswith("RESULT")], before, value)


if __name__ == "__main__":
    unittest.main()
