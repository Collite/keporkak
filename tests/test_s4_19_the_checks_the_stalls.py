"""KP/P4/S4.19 T1, T6 — two of the three small ones (S4.17's run, findings 6 and 10).

`just grab` left out the one seat the first stall was about: a seat that has sent nothing appears in no message's `from`
or `to`. It now takes a stage's seats from the log's requests that started them for it too — a `seat.start` names its stage
by its cause, the `session-report` of that stage. `just stop` two minutes after an exit cancelled the Principal's
compaction: it now prints what `kp status` shows in flight and stops only when nothing is; `just stop now` stops whatever
is. The recipe is proven against a faked `systemctl` and `kp`, first on its PATH — never the real ones.
"""
import json
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from test_s4_12_what_stops_a_stall import project_of_our_making, run

ROOT = Path(__file__).resolve().parent.parent


class GrabTakesTheSeatsItStarted(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.folder = Path(self.temp.name)
        self.env = project_of_our_making(self.folder)
        # The Pool Manager's report on reviewer-1 about the stage, and SEAT-01's start of it: reviewer-1 sends nothing after.
        project = Path(self.env["KP_PROJECT"])
        report = {"v": 1, "seq": 20, "at": "2026-12-06T10:03:00Z", "id": "m-dsk-000020", "thread": "m-dsk-000020", "from": "pool-1", "to": "teamlead-1",
                  "kind": "session-report", "stage": "TOY/P0/S0.9", "subject": "reviewer-1 ready", "args": {"seat": "reviewer-1", "role": "reviewer"}, "by": "seat:pool-1"}
        start = {"v": 1, "seq": 21, "at": "2026-12-06T10:03:01Z", "event": "op", "op": "seat.start", "phase": "requested", "cause": "m-dsk-000020",
                 "with": {"seat": "reviewer-1", "role": "reviewer"}}
        other = {"v": 1, "seq": 22, "at": "2026-12-06T10:03:02Z", "event": "op", "op": "seat.start", "phase": "requested", "cause": "m-dsk-000099",
                 "with": {"seat": "coder-7", "role": "coder"}}
        with (project / "mail/TOY/p0-s0.9.jsonl").open("a") as log:
            log.write(json.dumps(report) + "\n")
        with (project / "mail/_office/dsk.jsonl").open("a") as log:
            log.write(json.dumps(start) + "\n" + json.dumps(other) + "\n")
        transcripts = Path(self.env["KP_TRANSCRIPTS"])
        (transcripts / "reviewer-1.log").write_text("2026-12-06T10:04:00Z reviewer-1 prompt: Mail m-dsk-000021\n"
                                                    "2026-12-06T10:05:00Z reviewer-1 tool t1 Write /tmp/body.md: failed\n")
        (transcripts / "coder-7.log").write_text("2026-12-06T10:04:00Z coder-7 prompt: another stage\n")

    def tearDown(self):
        self.temp.cleanup()

    def test_a_seat_started_for_the_stage_that_sent_nothing_is_in_the_file_and_one_started_for_another_is_not(self):
        said = run("kp-grab.py", "TOY/P0/S0.9", env=self.env)
        self.assertEqual(said.returncode, 0, said.stderr)
        text = Path(said.stdout.splitlines()[0]).read_text()
        tail = text.split("## reviewer-1: the last 60 lines of its transcript, without its agent: lines\n", 1)[1].split("\n## ", 1)[0].splitlines()
        self.assertEqual(tail[-1], "2026-12-06T10:05:00Z reviewer-1 tool t1 Write /tmp/body.md: failed")
        self.assertIn("## coder-1: the last 60 lines", text)
        self.assertNotIn("## coder-7:", text)
        self.assertNotIn("## pool-1:", text)


FAKE_KP = """#!/bin/sh
echo "kp $*" >> '{calls}'
[ "$1" = status ] || exit 2
cat '{status}'
exit $(cat '{code}')
"""
FAKE_SYSTEMCTL = """#!/bin/sh
echo "systemctl $*" >> '{calls}'
"""
STATUS = """office dsk · rules 4b5161432869 · log at seq 4526
Bora: present
operations in flight: {flight}
open tickets: none
"""


class StopWaitsForWhatIsInFlight(unittest.TestCase):
    """`just stop` from the checkout's justfile, run with a faked `kp` and a faked `systemctl` first on its PATH."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.folder = Path(self.temp.name)
        self.bin = self.folder / "bin"
        self.bin.mkdir()
        self.calls = self.folder / "calls"
        self.status = self.folder / "status"
        self.code = self.folder / "code"
        self.code.write_text("0")
        for name, text in (("kp", FAKE_KP), ("systemctl", FAKE_SYSTEMCTL)):
            (self.bin / name).write_text(text.format(calls=self.calls, status=self.status, code=self.code))
            (self.bin / name).chmod(0o755)
        self.just = shutil.which("just")
        self.assertIsNotNone(self.just, "just is not on PATH")
        # The fakes stand first on the PATH the recipe runs with: the real systemctl and kp are never reached.
        self.env = {**os.environ, "PATH": f"{self.bin}{os.pathsep}{os.environ.get('PATH', '')}"}
        for name in ("systemctl", "kp"):
            self.assertEqual(shutil.which(name, path=self.env["PATH"]), str(self.bin / name))

    def tearDown(self):
        self.temp.cleanup()

    def stop(self, *args, flight="none"):
        self.status.write_text(STATUS.format(flight=flight))
        said = subprocess.run([self.just, "--justfile", str(ROOT / "justfile"), "--working-directory", str(self.folder), "stop", *args],
                              text=True, capture_output=True, env=self.env)
        calls = self.calls.read_text().splitlines() if self.calls.exists() else []
        return said, calls

    def test_with_nothing_in_flight_it_prints_so_and_stops_the_service(self):
        said, calls = self.stop()
        self.assertEqual(said.returncode, 0, said.stdout + said.stderr)
        self.assertIn("operations in flight: none", said.stdout)
        self.assertEqual(calls, ["kp status", "systemctl --user stop keporkak.service"])

    def test_with_an_operation_in_flight_it_prints_it_and_does_not_stop_naming_just_stop_now(self):
        flight = "seat.compact for m-dsk-004401 since 2026-12-10T05:58:12Z"
        said, calls = self.stop(flight=flight)
        self.assertNotEqual(said.returncode, 0)
        self.assertIn(f"operations in flight: {flight}", said.stdout + said.stderr)
        self.assertIn("just stop now", said.stdout + said.stderr)
        self.assertEqual(calls, ["kp status"])

    def test_just_stop_now_stops_whatever_is_in_flight(self):
        flight = "seat.compact for m-dsk-004401 since 2026-12-10T05:58:12Z"
        said, calls = self.stop("now", flight=flight)
        self.assertEqual(said.returncode, 0, said.stdout + said.stderr)
        self.assertIn(f"operations in flight: {flight}", said.stdout)
        self.assertEqual(calls, ["kp status", "systemctl --user stop keporkak.service"])

    def test_when_kp_status_cannot_say_what_is_in_flight_it_does_not_stop(self):
        self.code.write_text("1")
        said, calls = self.stop()
        self.assertNotEqual(said.returncode, 0)
        self.assertIn("just stop now", said.stdout + said.stderr)
        self.assertEqual(calls, ["kp status"])

    def test_anything_but_now_is_refused_and_nothing_is_asked(self):
        said, calls = self.stop("later")
        self.assertNotEqual(said.returncode, 0)
        self.assertEqual(calls, [])


if __name__ == "__main__":
    unittest.main()
