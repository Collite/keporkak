"""KP/P5/S5.1 T4, T6 — first things first (D-362, D-364; contracts.md §12 "For S5.1", Amendment 123).

T4 — `just lint`: the seam is the checkout's own `lint` recipe, as written, on a justfile of its own whose other recipes are
stubs that say they ran, and whose Python and Gradle are fakes that say what they were asked to run: every part runs, each ends with its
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
        specs' part a fake Python that says what it was asked and fails when [failing] names `specs`; Gradle a fake that notes what
        it was asked and when, and fails when [failing] names `kp-rules`."""
        stubs = "".join(f"\n{part}:\n    @echo '{part} ran'{'; exit 3' if part in failing else ''}\n" for part in PARTS)
        (self.folder / "justfile").write_text("set positional-arguments\n\n_python-env:\n    @true\n\n" + recipe("lint") + stubs)
        python = self.folder / "build/python/bin/python"
        python.parent.mkdir(parents=True)
        python.write_text("#!/bin/sh\necho \"specs ran: $*\"\n" + ("exit 1\n" if "specs" in failing else ""))
        python.chmod(0o755)
        gradle = self.folder / "gradlew"
        gradle.write_text("#!/bin/sh\necho \"$* | $(ls build/lint/*.status 2>/dev/null | wc -l | tr -d ' ')\" >> gradle-ran\n" + ("exit 1\n" if "kp-rules" in failing else ""))
        gradle.chmod(0o755)
        just = shutil.which("just")
        self.assertIsNotNone(just, "just is not on PATH")
        return subprocess.run([just, "--justfile", str(self.folder / "justfile"), "--working-directory", str(self.folder), "lint"],
                              text=True, capture_output=True)

    def test_every_part_runs_with_its_seconds_and_a_green_lint_ends_0(self):
        said = self.lint(failing=set())
        self.assertEqual(said.returncode, 0, said.stdout + said.stderr)
        ran = [line.split(" ")[0] for line in said.stdout.splitlines() if line.endswith(" ran")]
        self.assertEqual(ran, list(PARTS), said.stdout)
        # S6.3 T3: the lint's specs are left to Gradle's up-to-date check, `--cached`; their inputs are declared.
        self.assertIn("specs ran: build-support/spec.py --cached kp-rules:DecidesNothingSpec kp-engine:WalksCoveredSpec kp-mailroom:EveryRobotRuleSpec", said.stdout)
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

    def test_kp_rules_is_built_once_and_before_any_part(self):
        self.lint(failing=set())
        self.assertEqual((self.folder / "gradle-ran").read_text(), "--console=plain -q :kp-rules:jar | 0\n")

    def test_kp_rules_that_does_not_build_is_named_and_every_part_still_runs(self):
        said = self.lint(failing={"kp-rules"})
        self.assertEqual(said.returncode, 1, said.stdout + said.stderr)
        self.assertRegex(said.stdout, r"(?m)^== lint kp-rules failed: ")
        for part in PARTS + ("specs",):
            self.assertRegex(said.stdout, rf"(?m)^== lint {part}: [0-9]+ s$")
        self.assertRegex(said.stdout.strip().splitlines()[-1], r"^== just lint failed: kp-rules — [0-9]+ s$")

    def test_the_lint_builds_nothing_of_the_daemon(self):
        self.assertEqual([line.split(" > ")[0].strip() for line in recipe("lint").splitlines() if "gradlew" in line],
                         ["if ! ./gradlew --console=plain -q :kp-rules:jar"])
        self.assertNotIn("kp-daemon", recipe("lint"))


# ---- T6: a filter that names nothing is red; a filter can name a case

class Run:
    """spec.py's main, its Gradle run faked: the command and environment it was given, and the cases it reports [cases]."""

    def __init__(self, cases):
        self.reported, self.command, self.environment = cases, None, None

    def __call__(self, arguments):
        def gradle(command, environment=None):
            self.command, self.environment = command, environment
            return subprocess.CompletedProcess(command, 0, "")
        out = io.StringIO()
        with mock.patch.object(spec, "run_gradle", gradle), mock.patch.object(spec, "cases", lambda tasks: self.reported), \
                mock.patch.object(spec.shutil, "rmtree"), redirect_stdout(out):
            code = spec.main(arguments)
        return code, out.getvalue()


class JustSpecReadsItsFilter(unittest.TestCase):
    def test_a_bare_module_exits_3_and_prints_the_modules_spec_classes(self):
        run = Run([])
        code, said = run(["kp-rules"])
        self.assertEqual(code, 3, said)
        self.assertIsNone(run.command, "a bare module ran Gradle")
        self.assertIn("error: 'kp-rules' is a module, not a spec", said)
        self.assertIn("  kp-rules:DecidesNothingSpec", said)

    def test_a_modules_wildcard_runs_that_modules_specs_and_no_other_modules_nor_the_hero(self):
        run = Run([("kp-engine", "WalksCoveredSpec", "a case", None)])
        code, said = run(["kp-engine:*"])
        self.assertEqual(code, 0, said)
        tasks = [part for part in run.command if part.startswith(":")]
        self.assertEqual(tasks, [":kp-engine:test"], run.command)
        self.assertIsNone(run.environment)

    def test_a_filter_names_one_case_as_just_many_reads_it(self):
        run = Run([("kp-engine", "WalksCoveredSpec", "every walk is covered", None)])
        code, said = run(["kp-engine:WalksCoveredSpec/every walk*"])
        self.assertEqual(code, 0, said)
        tasks = [part for part in run.command if part.startswith(":")]
        self.assertEqual(tasks, [":kp-engine:test"], run.command)
        self.assertIn("WalksCoveredSpec", run.command)
        self.assertEqual(run.environment, {"kotest_filter_tests": "*/every walk*"})

    def test_a_filter_that_names_a_case_runs_alone(self):
        run = Run([("kp-engine", "WalksCoveredSpec", "a case", None)])
        code, said = run(["kp-engine:WalksCoveredSpec/a case", "kp-rules:DecidesNothingSpec"])
        self.assertEqual(code, 3, said)
        self.assertIsNone(run.command, "a case filter beside another ran Gradle")
        self.assertIn("names a case: it runs alone", said)

    def test_a_filter_that_reached_a_task_but_ran_no_case_exits_3(self):
        # Two filters: one's cases ran; the other's task ran none of its.
        run = Run([("kp-engine", "WalksCoveredSpec", "a case", None)])
        code, said = run(["kp-engine:WalksCoveredSpec", "kp-rules:DecidesNothingSpec"])
        self.assertEqual(code, 3, said)
        self.assertIn("'kp-rules:DecidesNothingSpec' reached its task but ran no case", said)
        # A case filter whose case matched nothing is the same.
        code, said = Run([])(["kp-engine:WalksCoveredSpec/no such case"])
        self.assertEqual(code, 3, said)

    def test_what_just_mutant_accepted_yesterday_tasks_for_still_accepts_alike(self):
        self.assertEqual(mutant.tasks_for("WalksCoveredSpec"), ([":kp-engine:test"], "WalksCoveredSpec"))
        self.assertEqual(mutant.tasks_for("kp.engine.WalksCoveredSpec"), ([":kp-engine:test"], "kp.engine.WalksCoveredSpec"))
        self.assertEqual(mutant.tasks_for("kp-engine:WalksCovered*"), ([":kp-engine:test"], "WalksCovered*"))
        self.assertEqual(mutant.tasks_for("kp-engine:*")[0], [":kp-engine:test"])
        self.assertEqual(mutant.tasks_for("kp-rules"), ([], "kp-rules"))
        self.assertEqual(mutant.tasks_of(["kp-engine:WalksCoveredSpec", "kp-mailroom:EveryRobotRuleSpec"]),
                         {":kp-engine:test": ["WalksCoveredSpec"], ":kp-mailroom:test": ["EveryRobotRuleSpec"]})


if __name__ == "__main__":
    unittest.main()
