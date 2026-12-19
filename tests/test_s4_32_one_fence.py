"""KP/P4/S4.32 T6 — #169: one source for a seat's fence (contracts.md §12, Amendment 115). The office check's line "a seat behind
its fence" starts its fake agent behind the arguments kp-daemon gives — `SeatFence.ofTheCheck`, asked of the daemon and not built
in Python — so S4.31's binds of a stage's repository are in the check too. The case: the real `bwrap`, wrapped to note what it was
given; what the check ran is, to the byte, what kp-daemon gives for the check's folder. Skipped where the real `bwrap` cannot run,
except in CI, as S4.29's."""
import importlib.util
import os
import shutil
import subprocess
import sys
from pathlib import Path
import unittest

import yaml

ROOT = Path(__file__).resolve().parents[1]
_spec = importlib.util.spec_from_file_location("s4_29", Path(__file__).with_name("test_s4_29_a_seat_behind_the_fence.py"))
_s4_29 = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_s4_29)


class OneFence(unittest.TestCase):
    def setUp(self):
        why = _s4_29.cannot()
        if why and os.environ.get("CI") != "true":
            print(f"{self.id()} skipped — {why}")
            self.skipTest(why)
        self.assertIsNone(why, "in CI the real bwrap must run (S4.29 T5)")

    def lines(self, machine, *more):
        """The check's lines of the seat behind the fence, the fake agent's classpath Gradle's and [more] given."""
        gradle = subprocess.run([str(ROOT / "gradlew"), "--console=plain", "-q", ":kp-driver:fakeClasspath"], cwd=ROOT, capture_output=True, text=True)
        self.assertEqual(gradle.returncode, 0, gradle.stdout + gradle.stderr)
        environment = {"HOME": str(machine.home), "PATH": str(machine.bin), "LANG": "C.UTF-8"}
        said = subprocess.run([sys.executable, str(ROOT / "scripts/office-check.py"), "--pool", str(machine.pool), "--adapter", str(machine.adapter),
                               "--office", "panda", "--homes", str(machine.homes), "--sudoers", str(machine.sudoers),
                               "--fake-classpath", str(ROOT / "kp-driver/build/fake.classpath")] + list(more), cwd=ROOT, env=environment, text=True, capture_output=True)
        self.assertTrue(said.stdout.strip().splitlines()[-1].startswith("RESULT: "), said.stdout + said.stderr)
        return [line for line in said.stdout.splitlines() if "a seat of panda behind its fence" in line]

    def test_the_check_runs_the_fence_kp_daemon_gives_with_s4_31s_binds(self):
        machine = _s4_29.ASeatBehindTheFence.machine(self, "{writes: [~/.gradle/caches]}")
        real = os.path.realpath(shutil.which("bwrap"))
        calls = machine.base / "bwrap.calls"
        (machine.bin / "bwrap").unlink()
        (machine.bin / "bwrap").write_text(f"#!/bin/sh\nprintf '%s\\0' \"$@\" >> '{calls}'\nprintf '\\n' >> '{calls}'\nexec '{real}' \"$@\"\n")
        (machine.bin / "bwrap").chmod(0o755)
        gradle = subprocess.run([str(ROOT / "gradlew"), "--console=plain", "-q", ":kp-daemon:installDist"], cwd=ROOT, capture_output=True, text=True)
        self.assertEqual(gradle.returncode, 0, gradle.stdout + gradle.stderr)

        lines = self.lines(machine, "--daemon", str(ROOT / "kp-daemon/build/install/kp-daemon"))

        self.assertEqual(len(lines), 1, lines)
        self.assertTrue(lines[0].startswith("ok     a seat of panda behind its fence: "), lines)
        session = [call for call in calls.read_text().split("\0\n") if "kp.driver.fake.FakeAgentKt" in call]
        self.assertEqual(len(session), 1, session)
        given = session[0].split("\0")
        arguments = given[:given.index("--") + 1]
        folder = Path(arguments[arguments.index("--chdir") + 1]).parent
        git = (folder / "repository/.git").resolve()
        for kept in ("config", "info", "hooks", "worktrees"):
            self.assertIn(["--ro-bind", str(git / kept), str(git / kept)], [arguments[i:i + 3] for i in range(len(arguments))], kept)
        self.assertIn(["--bind", str(git / "worktrees/worktree"), str(git / "worktrees/worktree")], [arguments[i:i + 3] for i in range(len(arguments))])
        # What kp-daemon gives for the same folder, asked again as the check asks it: the same, to the byte.
        office = self.office(machine)
        asked = ["--home", str(machine.home), "--folder", str(folder), "--project", office["project"]["checkout"], "--keporkak", str(ROOT)]
        for path in office["fence"].get("writes") or []: asked += ["--writes", path]
        for path in office.get("seat_path") or []: asked += ["--seat-path", path]
        for path in (office.get("repos") or {}).values(): asked += ["--repo", path]
        environment = {"HOME": str(machine.home), "PATH": str(machine.bin), "LANG": "C.UTF-8"}
        again = subprocess.run(["java", "-cp", str(ROOT / "kp-daemon/build/install/kp-daemon/lib/*"), "kp.daemon.seats.SeatFenceKt"] + asked,
                               env=environment, capture_output=True, text=True)
        try:
            self.assertEqual(again.returncode, 0, again.stderr)
            self.assertEqual(arguments, again.stdout.split("\0"))
        finally:
            shutil.rmtree(folder, ignore_errors=True)

    def office(self, machine):
        """panda's entry of the fake machine's pool."""
        return yaml.safe_load((machine.pool / "offices.yaml").read_text())["offices"]["panda"]


if __name__ == "__main__":
    unittest.main()
