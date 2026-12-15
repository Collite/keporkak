"""KP/P4/S4.28 T6 (a) — one check runs a Kotlin spec once (contracts.md §7, §12 "For S4.28", Amendment 108). In `just check` the
`build` step runs every module's specs; the `test` step after it ran the Gradle half again, and a module whose specs failed
in `build` ran them all a second time — 2008 s against 626 s in S4.27's second check, and CI's run 49430650617 held to the
job's sixty minutes. The seam: the checkout's own `check` and `test` recipes, as written, on a justfile of their own whose
other steps are stubs and whose `./gradlew` and Python are fakes that say they ran."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
STUBS = ("_python-env", "rules", "changelog", "schema-check", "build", "hero")


def recipe(name):
    """The recipe [name] of the checkout's justfile, as written: its comment lines, its line and its indented body."""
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


class OneCheckRunsASpecOnce(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.folder = Path(self.temp.name)
        stubs = "".join(f"\n{step}:\n    @echo '{step} ran'\n" for step in STUBS)
        (self.folder / "justfile").write_text("set positional-arguments\n\n" + recipe("check") + "\n" + recipe("test") + stubs)
        for path, text in (("gradlew", "#!/bin/sh\necho \"gradle ran: $*\"\n"), ("build/python/bin/python", "#!/bin/sh\necho 'the Python suite ran'\n")):
            (self.folder / path).parent.mkdir(parents=True, exist_ok=True)
            (self.folder / path).write_text(text)
            (self.folder / path).chmod(0o755)

    def tearDown(self):
        self.temp.cleanup()

    def just(self, *args, environment=None):
        just = shutil.which("just")
        self.assertIsNotNone(just, "just is not on PATH")
        import os
        return subprocess.run([just, "--justfile", str(self.folder / "justfile"), "--working-directory", str(self.folder), *args],
                              text=True, capture_output=True, env={**os.environ, **(environment or {})})

    def test_in_the_check_the_test_step_runs_the_python_suite_and_not_the_kotlin_specs_again(self):
        said = self.just("check", environment={"KP_CHECK_BUILT": ""})
        self.assertEqual(said.returncode, 0, said.stdout + said.stderr)
        self.assertIn("the Python suite ran", said.stdout)
        self.assertIn("test: the Kotlin specs ran in the check's build step — not run again", said.stdout)
        self.assertNotIn("gradle ran", said.stdout)

    def test_just_test_alone_runs_both_halves(self):
        said = self.just("test", environment={"KP_CHECK_BUILT": ""})
        self.assertEqual(said.returncode, 0, said.stdout + said.stderr)
        self.assertIn("the Python suite ran", said.stdout)
        self.assertIn("gradle ran: --console=plain --continue test", said.stdout)


if __name__ == "__main__":
    unittest.main()
