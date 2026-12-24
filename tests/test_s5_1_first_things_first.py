"""KP/P5/S5.1 T4, T6 — first things first (D-362, D-364; contracts.md §12 "For S5.1", Amendment 123).

T4 — `just lint`: the seam is the checkout's own `lint` recipe, as written, on a justfile of its own whose other recipes are
stubs that say they ran, and whose Python is a fake that says what it was asked to run: every part runs, each ends with its
seconds, and a red part ends it 1, named on its last line.

T6 — a filter that names nothing is red, and a filter can name a case: the seam is `build-support/spec.py` and `tasks_for` of
`build-support/mutant.py`, read on the checkout's own specs; what Gradle would run is read from the command spec.py builds,
never run here, but for the one case whose run is the subject — a filter that reached a task and ran nothing — where Gradle is
a fake that reports no case.
"""
from contextlib import redirect_stdout
import io
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "build-support"))
import mutant  # noqa: E402
import spec  # noqa: E402


def recipe(name):
    """The recipe [name] of the checkout's justfile, as written: its line and its indented body."""
    lines = (ROOT / "justfile").read_text().splitlines()
    at = next(index for index, line in enumerate(lines) if line == f"{name}:" or line.startswith(f"{name}: "))
    body = []
    for line in lines[at + 1:]:
        if line and not line.startswith(" "):
            break
        body.append(line)
    while body and not body[-1].strip():
        body.pop()
    return "\n".join([lines[at]] + body) + "\n"


# ---- T4: just lint

PARTS = ("rules", "changelog", "schema-check")


class JustLint(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.folder = Path(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()

    def lint(self, failing):
        """The recipe run on a justfile of its own: each part a stub that says it ran and fails when [failing] names it; the
        specs' part a fake Python that says what it was asked and fails when [failing] names `specs`."""
        stubs = "".join(f"\n{part}:\n    @echo '{part} ran'{'; exit 3' if part in failing else ''}\n" for part in PARTS)
        (self.folder / "justfile").write_text("set positional-arguments\n\n_python-env:\n    @true\n\n" + recipe("lint") + stubs)
        python = self.folder / "build/python/bin/python"
        python.parent.mkdir(parents=True)
        python.write_text("#!/bin/sh\necho \"specs ran: $*\"\n" + ("exit 1\n" if "specs" in failing else ""))
        python.chmod(0o755)
        just = shutil.which("just")
        self.assertIsNotNone(just, "just is not on PATH")
        return subprocess.run([just, "--justfile", str(self.folder / "justfile"), "--working-directory", str(self.folder), "lint"],
                              text=True, capture_output=True)

    def test_every_part_runs_with_its_seconds_and_a_green_lint_ends_0(self):
        said = self.lint(failing=set())
        self.assertEqual(said.returncode, 0, said.stdout + said.stderr)
        ran = [line.split(" ")[0] for line in said.stdout.splitlines() if line.endswith(" ran")]
        self.assertEqual(ran, list(PARTS), said.stdout)
        self.assertIn("specs ran: build-support/spec.py kp-rules:DecidesNothingSpec kp-engine:WalksCoveredSpec kp-mailroom:EveryRobotRuleSpec", said.stdout)
        for part in PARTS + ("specs",):
            self.assertRegex(said.stdout, rf"(?m)^== lint {part}: [0-9]+ s$")
        self.assertRegex(said.stdout.strip().splitlines()[-1], r"^== just lint: [0-9]+ s$")

    def test_a_red_part_ends_it_1_and_is_named_and_every_part_still_runs(self):
        said = self.lint(failing={"changelog", "specs"})
        self.assertEqual(said.returncode, 1, said.stdout + said.stderr)
        ran = [line.split(" ")[0] for line in said.stdout.splitlines() if line.endswith(" ran")]
        self.assertEqual(ran, list(PARTS), said.stdout)
        self.assertIn("specs ran: ", said.stdout)
        self.assertRegex(said.stdout, r"(?m)^== lint changelog failed after [0-9]+ s$")
        self.assertRegex(said.stdout, r"(?m)^== lint specs failed after [0-9]+ s$")
        self.assertRegex(said.stdout.strip().splitlines()[-1], r"^== just lint failed: changelog specs — [0-9]+ s$")

    def test_the_lint_builds_nothing_of_the_daemon(self):
        self.assertNotIn("gradlew", recipe("lint"))
        self.assertNotIn("kp-daemon", recipe("lint"))


if __name__ == "__main__":
    unittest.main()
