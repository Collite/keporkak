"""KP/P4/S4.16 T1, T4 — the checks: the loop. A stage's share of a seat's cost, and the run's folder (D-188, D-201;
contracts.md §2.2 "For S4.16", §12, Amendment 79).

Seam: `scripts/kp-times.py` and `scripts/kp-grab.py` run on logs and transcripts of the test's own making. A figure of
`seat.cost` is its session's whole life (Amendment 78): a seat whose session began before the stage's first record is
given its last figure less its last before that record — failing one, less its first after it — and a seat whose session
began in the stage its last figure. A stage's figures run to the next stage's first record.
"""
import json
import os
from pathlib import Path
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
        self.assertEqual((folder / "kp-status.txt").read_text(), "kp status: as Bora sees it\n")
        times = (folder / "kp-times.txt").read_text()
        self.assertIn("== 7. coder-1: quiet for over 2 minutes (no line in its transcript)", times)


if __name__ == "__main__":
    unittest.main()
