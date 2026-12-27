"""KP/P4/S4.16 T1, T4 — the checks: the loop. A stage's share of a seat's cost, and the run's folder (D-188, D-201;
contracts.md §2.2 "For S4.16", §12, Amendment 79).

Seam: `scripts/kp-times.py` and `scripts/kp-grab.py` run on logs and transcripts of the test's own making. A figure of
`seat.cost` is its session's whole life (Amendment 78): a seat whose session began before the stage's first record is
given its last figure less its last before that record — failing one, less its first after it — and a seat whose session
began in the stage its last figure. A stage's figures run to the next stage's first record.

T8 — the checks run to their end: `just check`'s own recipe, its steps stubbed, runs every step after the lint whatever one
before it did, and names each that failed; `just mutant` takes a test of the Python suite and shows it red. S5.1 T5 (D-362):
the lint runs first, and a red lint ends the check before the build, the tests and the hero.
"""
import difflib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
STAGE = "TOY/P0/S0.9"


def fact(seq, at, name, subject, value, stage=None, evidence=None):
    line = {"v": 1, "seq": seq, "at": at, "event": "fact", "fact": name, "subject": subject, "value": value}
    if stage:
        line["stage"] = stage
    if evidence:
        line["evidence"] = evidence
    return line


def started(seq, at, seat, role, cause):
    return {"v": 1, "seq": seq, "at": at, "event": "op", "op": "seat.start", "phase": "requested", "cause": cause, "with": {"seat": seat, "role": role}}


STAGE_LOG = [
    {"v": 1, "seq": 10, "at": "2026-12-06T09:00:00Z", "id": "m-dsk-000010", "thread": "m-dsk-000010", "from": "teamlead-1", "to": "coder-1",
     "kind": "assign", "stage": STAGE, "subject": "assign " + STAGE, "args": {"seat": "coder-1"}, "by": "seat:teamlead-1"},
    started(11, "2026-12-06T09:00:01Z", "coder-1", "coder", "m-dsk-000010"),
    fact(13, "2026-12-06T09:30:00Z", "seat.cost", "coder-1", 1.3, STAGE, "the agent's own reckoning"),
    fact(14, "2026-12-06T09:30:00Z", "seat.usage", "coder-1, turn", 1000, STAGE),
    fact(18, "2026-12-06T10:00:00Z", "seat.cost", "coder-1", 2.4, STAGE, "the agent's own reckoning"),
    {"v": 1, "seq": 19, "at": "2026-12-06T10:02:00Z", "event": "transition", "machine": "stage", "subject": STAGE, "from": "merged", "to": "exited", "rule": "T-45"},
]
OFFICE_LOG = [
    started(5, "2026-12-05T08:00:00Z", "teamlead-1", "teamlead", "m-dsk-000004"),
    fact(6, "2026-12-05T08:10:00Z", "seat.cost", "teamlead-1", 27.1, None, "the agent's own reckoning"),
    fact(12, "2026-12-06T09:10:00Z", "seat.cost", "teamlead-1", 27.5, None, "the agent's own reckoning"),
    fact(20, "2026-12-06T10:03:00Z", "seat.cost", "teamlead-1", 28.3, None, "the agent's own reckoning"),
    fact(21, "2026-12-06T10:03:30Z", "seat.cost", "coder-1", 2.75, STAGE, "the agent's own reckoning; the session ended"),
    fact(31, "2026-12-07T09:00:00Z", "seat.cost", "teamlead-1", 29.4, None, "the agent's own reckoning"),
]
NEXT_LOG = [
    {"v": 1, "seq": 30, "at": "2026-12-07T08:59:00Z", "id": "m-dsk-000030", "thread": "m-dsk-000030", "from": "teamlead-1", "to": "bora",
     "kind": "assignment-proposal", "stage": "TOY/P0/S0.10", "subject": "assignment-proposal TOY/P0/S0.10", "args": {}, "by": "seat:teamlead-1"},
]


def project_of_our_making(folder, office_log=OFFICE_LOG):
    (folder / "project/mail/TOY").mkdir(parents=True)
    (folder / "project/mail/_office").mkdir(parents=True)
    (folder / "project/mail/TOY/p0-s0.9.jsonl").write_text("".join(json.dumps(r) + "\n" for r in STAGE_LOG))
    (folder / "project/mail/TOY/p0-s0.10.jsonl").write_text("".join(json.dumps(r) + "\n" for r in NEXT_LOG))
    (folder / "project/mail/_office/dsk.jsonl").write_text("".join(json.dumps(r) + "\n" for r in office_log))
    transcripts = folder / "transcripts"
    transcripts.mkdir()
    (transcripts / "coder-1.log").write_text("2026-12-06T09:00:05Z coder-1 prompt: Mail m-dsk-000010\n2026-12-06T09:20:00Z coder-1 tool t1 updated: completed\n")
    cli = folder / "cli"
    cli.write_text("#!/bin/sh\necho \"kp $*: as Bora sees it\"\n")
    cli.chmod(0o755)
    return {**os.environ, "KP_PROJECT": str(folder / "project"), "KP_TRANSCRIPTS": str(transcripts), "KP_CLI": str(cli), "KP_GRAB": str(folder / "grab"), "KP_OFFICE": "dsk"}


def run(script, *args, env):
    return subprocess.run([sys.executable, str(ROOT / "scripts" / script), *args], text=True, capture_output=True, env=env)


def section_six(said):
    return said.split("== 6.", 1)[1].split("\n== ", 1)[0].splitlines()


class AStagesShareOfASeatsCost(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.env = project_of_our_making(Path(self.temp.name))

    def tearDown(self):
        self.temp.cleanup()

    def test_a_seat_whose_session_began_before_the_stage_is_given_the_difference_and_one_started_in_it_its_last_figure(self):
        said = run("kp-times.py", STAGE, env=self.env)
        self.assertEqual(said.returncode, 0, said.stderr)
        six = section_six(said.stdout)
        self.assertIn("coder-1             1,000  in 1 turns  · 2.75 USD", six)
        self.assertIn("teamlead-1              0  in 0 turns  · 1.20 USD", six)

    def test_failing_a_figure_before_the_stage_the_first_after_its_first_record_is_taken(self):
        temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(temp.cleanup)
        env = project_of_our_making(Path(temp.name), [r for r in OFFICE_LOG if r["seq"] != 6])
        six = section_six(run("kp-times.py", STAGE, env=env).stdout)
        self.assertIn("teamlead-1              0  in 0 turns  · 0.80 USD", six)

    def test_where_the_share_is_printed_it_says_it_is_right_within_a_dollar_at_each_end(self):
        six = section_six(run("kp-times.py", STAGE, env=self.env).stdout)
        self.assertTrue(any("within a dollar at each end" in line for line in six), six)


class TheRunsFolder(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.env = project_of_our_making(Path(self.temp.name))

    def tearDown(self):
        self.temp.cleanup()

    def test_keep_writes_kp_status_and_names_the_stages_seats_to_just_times(self):
        said = run("kp-grab.py", STAGE, "--keep", env=self.env)
        self.assertEqual(said.returncode, 0, said.stderr)
        folder = Path(self.env["KP_PROJECT"]) / "rehearsals/s0.9-run"
        self.assertEqual((folder / "kp-status.txt").read_text(), "kp status --full: as Bora sees it\n")
        times = (folder / "kp-times.txt").read_text()
        self.assertIn("== 7. coder-1: quiet for over 2 minutes (no line in its transcript)", times)


# ---- T8: `just check` runs to its end; `just mutant` takes a Python test

# S5.1 T5: the lint is the check's first step — `rules`, `changelog` and `schema-check` are its parts, not run again.
# KT S2.2 T11: the step `cast` follows it, the recipe `cast-check`.
STEPS = ("lint", "cast-check", "build", "test", "hero")
LINT_PARTS = ("rules", "changelog", "schema-check")


def check_recipe():
    """The `check` recipe of the checkout's justfile, as written: its line and its indented body."""
    lines = (ROOT / "justfile").read_text().splitlines()
    at = lines.index("check:")
    body = []
    for line in lines[at + 1:]:
        if line and not line.startswith(" "):
            break
        body.append(line)
    while body and not body[-1].strip():
        body.pop()
    return "\n".join(["check:"] + body) + "\n"


class TheCheckRunsToItsEnd(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.folder = Path(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()

    def check(self, failing):
        """The recipe run on a justfile of its own, each step a stub that says it ran and fails when [failing] names it."""
        stubs = "".join(f"\n{step}:\n    @echo '{step} ran'{'; exit 3' if step in failing else ''}\n" for step in STEPS + LINT_PARTS)
        (self.folder / "justfile").write_text(check_recipe() + stubs)
        just = shutil.which("just")
        self.assertIsNotNone(just, "just is not on PATH")
        return subprocess.run([just, "--justfile", str(self.folder / "justfile"), "--working-directory", str(self.folder), "check"],
                              text=True, capture_output=True)

    def test_after_a_green_lint_every_step_runs_whatever_one_before_it_did_naming_each_that_failed(self):
        said = self.check(failing={"build", "test"})
        ran = [line.split(" ")[0] for line in said.stdout.splitlines() if line.endswith(" ran")]
        self.assertEqual(ran, list(STEPS), said.stdout + said.stderr)
        self.assertEqual(said.returncode, 1)
        last = said.stdout.strip().splitlines()[-1]
        self.assertTrue(last.startswith("== just check failed: build test — "), last)
        self.assertIn("== just build failed after ", said.stdout)
        self.assertIn("== just test failed after ", said.stdout)

    def test_the_lint_runs_first_and_a_red_lint_ends_the_check_without_the_build_the_tests_and_the_hero(self):
        said = self.check(failing={"lint"})
        ran = [line.split(" ")[0] for line in said.stdout.splitlines() if line.endswith(" ran")]
        self.assertEqual(ran, ["lint"], said.stdout + said.stderr)
        self.assertEqual(said.returncode, 1)
        self.assertIn("== just lint failed after ", said.stdout)
        last = said.stdout.strip().splitlines()[-1]
        self.assertTrue(last.startswith("== just check failed: lint — "), last)

    def test_the_lints_parts_are_not_run_a_second_time_in_the_check(self):
        said = self.check(failing=set())
        self.assertEqual(said.returncode, 0, said.stdout + said.stderr)
        ran = [line.split(" ")[0] for line in said.stdout.splitlines() if line.endswith(" ran")]
        for part in LINT_PARTS:
            self.assertNotIn(part, ran, said.stdout)


def patch_of(file, old, new):
    """A patch of the checkout's [file] — its first [old] made [new] — as `git apply` takes it."""
    text = (ROOT / file).read_text()
    assert old in text, f"{file} holds no {old!r}"
    changed = text.replace(old, new, 1)
    return "".join(difflib.unified_diff(text.splitlines(True), changed.splitlines(True), f"a/{file}", f"b/{file}"))


class JustMutantTakesAPythonTest(unittest.TestCase):
    def mutant(self, patch_text, wanted):
        with tempfile.NamedTemporaryFile("w", suffix=".patch", dir=ROOT / "build", delete=False) as patch:
            patch.write(patch_text)
        try:
            return subprocess.run([sys.executable, str(ROOT / "build-support/mutant.py"), patch.name, wanted], cwd=ROOT, capture_output=True, text=True)
        finally:
            Path(patch.name).unlink()

    def test_a_python_case_is_shown_red_by_a_mutant_of_what_it_tests(self):
        # m-times: a session begun in the stage is given its last figure less its first, as if it had begun before.
        broken = patch_of("scripts/kp-times.py", "if began is not None and began>=frm: total+=inside[-1]", "if False: total+=inside[-1]")
        said = self.mutant(broken, "python:test_s4_16_the_checks_the_loop.AStagesShareOfASeatsCost")
        self.assertEqual(said.returncode, 0, said.stdout + said.stderr)
        self.assertIn("red — the tests that failed:", said.stdout)
        self.assertIn("test_a_seat_whose_session_began_before_the_stage_is_given_the_difference_and_one_started_in_it_its_last_figure", said.stdout)

    def test_a_patch_that_changes_nothing_it_tests_is_green(self):
        harmless = patch_of("scripts/kp-times.py", "def shares():", "def shares():  # a comment")
        said = self.mutant(harmless, "python:test_s4_16_the_checks_the_loop.AStagesShareOfASeatsCost")
        self.assertEqual(said.returncode, 1, said.stdout + said.stderr)
        self.assertIn("green — 3 tests ran and passed", said.stdout)

    def test_a_python_filter_that_names_no_file_runs_nothing(self):
        said = self.mutant(patch_of("scripts/kp-times.py", "def shares():", "def shares():  # a comment"), "python:test_no_such_file.A.b")
        self.assertEqual(said.returncode, 3, said.stdout + said.stderr)


if __name__ == "__main__":
    unittest.main()
