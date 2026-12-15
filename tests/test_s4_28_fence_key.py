"""KP/P4/S4.28 T1 — the pool's `fence` key (contracts.md §9, §7 "For S4.28", Amendment 108; D-281): what a recipe the daemon
runs for a repository may reach — `{reads: […], writes: […]}`, each a list of paths, absolute or `~/…`, none holding ':';
either may be left out; nothing else beside them. What passes the daemon's loader passes `scripts/check-rules.py`; anything
else is refused by it and is a `to do` line of `just office-check`, in the words of the daemon's loader (FenceKeySpec). An
office that leaves the key out reads as before."""
import importlib.util
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
_spec = importlib.util.spec_from_file_location("office_specs", Path(__file__).with_name("test_s0_3_the_office.py"))
_specs = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_specs)
FakeMachine, PandaPool = _specs.FakeMachine, _specs.PandaPool

QA = "    qa: {vendor: claude}\n    listen: {mcp: \"127.0.0.1:7711\""
PASSED = ["{reads: [/opt/tools, ~/.config/tool.toml], writes: [~/.cache]}", "{reads: [~/.local/share/mise]}", "{writes: [~/.gradle]}", "{}"]
# Each value of panda's `fence` that is refused, and the loader's words for it (FenceKeySpec says the same).
REFUSED = {
    "{reads: [.local/share/mise]}": ["fence.reads: '.local/share/mise' is neither absolute nor ~/…"],
    "{writes: ['~user/.gradle']}": ["fence.writes: '~user/.gradle' is neither absolute nor ~/…"],
    "{reads: ['/opt/a:/opt/b']}": ["fence.reads: '/opt/a:/opt/b' holds ':'"],
    "{writes: ~/.gradle}": ["fence.writes must be a list of paths"],
    "{reads: [~/.config, 3]}": ["fence.reads must be a list of paths"],
    "{reads: ['']}": ["fence.reads must be a list of paths"],
    "{reads: [/opt], hides: [~/.ssh], shows: []}": ["fence: unknown field 'hides'", "fence: unknown field 'shows'"],
    "[~/.gradle]": ["fence must be {reads, writes}"],
    "true": ["fence must be {reads, writes}"],
}


def with_fence(text, value):
    """panda's entry of offices.yaml with `fence: <value>` after its `qa:`."""
    assert QA in text
    return text.replace(QA, f"    qa: {{vendor: claude}}\n    fence: {value}\n    listen: {{mcp: \"127.0.0.1:7711\"", 1)


class TheFenceKey(unittest.TestCase):
    def test_check_rules_passes_what_the_loader_reads_and_refuses_the_rest_in_its_words(self):
        pool = PandaPool(self)
        offices = pool.dir / "offices.yaml"
        master = offices.read_text()
        for value in PASSED:
            offices.write_text(with_fence(master, value))
            passed = pool.check()
            self.assertEqual(passed.returncode, 0, f"{value}\n{passed.stdout}")
        for value, problems in REFUSED.items():
            offices.write_text(with_fence(master, value))
            result = pool.check()
            self.assertEqual(result.returncode, 1, value)
            lines = [line for line in result.stdout.splitlines() if line.startswith("FAIL pool/offices.yaml: panda: fence")]
            self.assertEqual(lines, [f"FAIL pool/offices.yaml: panda: {problem}" for problem in problems], value)

    def test_office_check_says_each_problem_as_to_do_in_the_loaders_words(self):
        machine = FakeMachine(self, roots=["worktrees", "scratch", "seats", "secrets"], linger="yes")
        offices = machine.pool / "offices.yaml"
        master = offices.read_text()
        for value, problems in REFUSED.items():
            offices.write_text(with_fence(master, value))
            lines = [line for line in machine.office_check().stdout.splitlines() if line.startswith("to do  fence of panda:")]
            self.assertEqual(lines, [f"to do  fence of panda: {problem}: mend it in pool/offices.yaml (contracts.md §9, Amendment 108)" for problem in problems], value)

    def test_an_office_without_the_key_reads_as_before(self):
        machine = FakeMachine(self, roots=["worktrees", "scratch", "seats", "secrets"], linger="yes")
        self.assertEqual([line for line in machine.office_check().stdout.splitlines() if "fence" in line], [])


if __name__ == "__main__":
    unittest.main()
