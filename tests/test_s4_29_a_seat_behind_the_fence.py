"""KP/P4/S4.29 T6 — the office check's one line more (contracts.md §12, Amendment 109): on an office with a fence a seat's
session starts behind it — kp-driver's fake agent, behind the office's fence, plays one turn whose shell looks for the
secrets folder and the seats' homes. `ok` when it plays it and sees neither; `to do` when it sees one. Where the real
`bwrap` cannot run, each case is skipped with one printed line — except in CI (`CI=true`), where it runs and fails (T5)."""
import importlib.util
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
_spec = importlib.util.spec_from_file_location("office_specs", Path(__file__).with_name("test_s0_3_the_office.py"))
_specs = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_specs)
FakeMachine = _specs.FakeMachine

QA = "    qa: {vendor: claude}\n    listen: {mcp: \"127.0.0.1:7711\""


def cannot():
    """Why the real bwrap cannot run here, or None — as BehindTheFenceSpec asks it."""
    real = shutil.which("bwrap")
    if real is None:
        return "bwrap is not on this machine"
    probe = subprocess.run([real, "--ro-bind", "/", "/", "--unshare-pid", "true"], capture_output=True, text=True)
    return None if probe.returncode == 0 else f"bwrap --ro-bind / / true exited {probe.returncode}: {probe.stderr.strip()}"


class ASeatBehindTheFence(unittest.TestCase):
    def setUp(self):
        why = cannot()
        if why and os.environ.get("CI") != "true":
            print(f"{self.id()} skipped — {why}")
            self.skipTest(why)
        self.assertIsNone(why, "in CI the real bwrap must run (S4.29 T5)")

    def machine(self, fence):
        """A fake machine whose panda names [fence], with the real bwrap and the real java on its path, Bora's to-dos done."""
        machine = FakeMachine(self, roots=["worktrees", "scratch"], linger="yes")
        machine.bora_does_the_to_dos()
        offices = machine.pool / "offices.yaml"
        text = offices.read_text()
        self.assertIn(QA, text)
        offices.write_text(text.replace(QA, f"    qa: {{vendor: claude}}\n    fence: {fence}\n    listen: {{mcp: \"127.0.0.1:7711\"", 1))
        (machine.bin / "bwrap").symlink_to(shutil.which("bwrap"))
        settings = subprocess.run(["java", "-XshowSettings:properties", "-version"], capture_output=True, text=True).stderr
        java_home = re.search(r"java\.home = (\S+)", settings).group(1)
        (machine.bin / "java").unlink()
        (machine.bin / "java").symlink_to(Path(java_home) / "bin/java")
        return machine

    def lines(self, machine):
        # S4.32 T6: the fence is kp-daemon's, asked of this checkout's built daemon — built here, as the fake agent's classpath is.
        gradle = subprocess.run([str(ROOT / "gradlew"), "--console=plain", "-q", ":kp-driver:fakeClasspath", ":kp-daemon:installDist"], cwd=ROOT, capture_output=True, text=True)
        self.assertEqual(gradle.returncode, 0, gradle.stdout + gradle.stderr)
        environment = {"HOME": str(machine.home), "PATH": str(machine.bin), "LANG": "C.UTF-8"}
        said = subprocess.run([sys.executable, str(ROOT / "scripts/office-check.py"), "--pool", str(machine.pool), "--adapter", str(machine.adapter),
                               "--office", "panda", "--homes", str(machine.homes), "--sudoers", str(machine.sudoers),
                               "--fake-classpath", str(ROOT / "kp-driver/build/fake.classpath"), "--daemon", str(ROOT / "kp-daemon/build/install/kp-daemon")],
                              cwd=ROOT, env=environment, text=True, capture_output=True)
        self.assertTrue(said.stdout.strip().splitlines()[-1].startswith("RESULT: "), said.stdout + said.stderr)
        return [line for line in said.stdout.splitlines() if "a seat of panda behind its fence" in line]

    def test_a_fake_agents_session_starts_behind_the_fence_and_sees_no_secret(self):
        lines = self.lines(self.machine("{writes: [~/.gradle/caches]}"))
        self.assertEqual(len(lines), 1, lines)
        self.assertRegex(lines[0], r"^ok     a seat of panda behind its fence: a fake agent's session started behind the fence and played one turn in [0-9.]+ s; "
                                   r"the secrets folder and the seats' homes not seen$")

    def test_a_fence_that_shows_the_secrets_is_to_do(self):
        machine = self.machine("{reads: [~/.config/keporkak/secrets]}")
        lines = self.lines(machine)
        self.assertEqual(lines, [f"to do  a seat of panda behind its fence: the fake agent's turn ended end_turn: seen {machine.home}/.config/keporkak/secrets"
                                 " — see office/README.md, the seats behind the fence (contracts.md §12, Amendment 109)"])


if __name__ == "__main__":
    unittest.main()
