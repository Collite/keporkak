"""KB S0.1, S1.1 — `kp-tui`, the linked program of this machine, from outside (project kb/contracts.md §8).

It links nothing itself: it runs the program that `just tui`, or a build before it, has linked, and where there is none it is
skipped by name. No case needs an office; the two on a terminal make a pseudo-terminal of their own.
"""
import os
from pathlib import Path
import platform
import pty
import select
import signal
import subprocess
import termios
import time
import unittest

ROOT = Path(__file__).resolve().parents[1]
TARGET = {("Linux", "x86_64"): "linuxX64", ("Darwin", "arm64"): "macosArm64"}.get((platform.system(), platform.machine()))
PROGRAM = ROOT / f"kp-tui/build/bin/{TARGET}/releaseExecutable/kp-tui.kexe"
FORMS = "usage: kp-tui [<office>…]\n       kp-tui --print <view> [<word>…] [<office>…]\n       kp-tui --version\n"
LINE = b"kp-tui 1: no screen is built yet; Enter or Ctrl-C leaves"


def setUpModule():
    if TARGET is None or not PROGRAM.is_file():
        raise unittest.SkipTest(f"skipped: no linked program — {PROGRAM.relative_to(ROOT)} is not there; `just tui` links it")


class TheProgramWithoutATerminal(unittest.TestCase):
    def ran(self, *words):
        result = subprocess.run([PROGRAM, *words], stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30)
        return result.returncode, result.stdout, result.stderr

    def test_version_prints_its_line_with_this_machines_target(self):
        self.assertEqual(self.ran("--version"), (0, f"kp-tui 1 {TARGET}\n", ""))

    def test_a_form_that_is_none_prints_the_three_forms_and_exits_2(self):
        self.assertEqual(self.ran("--bogus"), (2, "", FORMS))

    def test_with_no_terminal_it_says_so_and_exits_2(self):
        self.assertEqual(self.ran("dsk"), (2, "", "kp-tui: no terminal here: its input and its output must both be one\n"))


class PrintFromFrames(unittest.TestCase):
    """`--print <view> [<word>…] -`: the frames of a feed on the input, a screen on the output (S1.1)."""

    FRAMES = (ROOT / "kp-tui/fixtures/first-screen.frames").read_bytes()
    FIRST_SCREEN = """\
office dsk · rules 278b46af6c93 · log at seq 48211 · as of 14:02:07        Bora: present · not signed in

inbox · 2
> #4127 · B · ruling-request · KP/P5/S5.9 · from principal
  m-0512 · status-report · KP/P5/S5.9 · from teamlead-1

holds · 1
  reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04

stages · 1
  KP/P5/S5.9 · re_review · 0:12 · coder-9 idle, reviewer-5 ready · 5.84 USD · #100
"""

    def printed(self, *words, frames=FRAMES, zone="UTC-1"):
        result = subprocess.run([PROGRAM, "--print", *words], input=frames, capture_output=True, timeout=30, env={**os.environ, "TZ": zone})
        return result.returncode, result.stdout.decode(), result.stderr.decode()

    def test_the_fixture_s_inbox_is_the_first_screen_of_the_design(self):
        self.assertEqual(self.printed("inbox", "-"), (0, self.FIRST_SCREEN, ""))

    def test_the_time_is_this_machine_s_clock(self):
        self.assertIn(" · as of 08:02:07 ", self.printed("inbox", "-", zone="EST5")[1])

    def test_a_view_the_frames_do_not_hold_exits_1(self):
        self.assertEqual(self.printed("whales", "-"), (1, "", "kp-tui: the frames hold no view whales\n"))

    def test_an_input_longer_than_one_read_with_a_line_that_is_no_frame(self):
        frames = b"no frame \xff\n" * 20_000 + self.FRAMES
        self.assertEqual(self.printed("inbox", "-", frames=frames), (0, self.FIRST_SCREEN, ""))

    def test_an_office_named_is_not_built_yet(self):
        code, out, err = self.printed("inbox")
        self.assertEqual((code, out), (2, ""))
        self.assertIn("not built yet", err)


class TheProgramOnATerminal(unittest.TestCase):
    """Each case has a terminal of its own, which the program must leave as it found it."""

    def setUp(self):
        self.ours, self.its = pty.openpty()
        self.addCleanup(os.close, self.ours)
        self.addCleanup(os.close, self.its)
        self.before = termios.tcgetattr(self.its)
        self.program = subprocess.Popen([PROGRAM, "dsk"], stdin=self.its, stdout=self.its, stderr=self.its, start_new_session=True)
        self.addCleanup(self.program.wait)
        self.addCleanup(self.program.kill)
        self.assertEqual(self.read_line(), LINE)

    def read_line(self):
        read, end = b"", time.monotonic() + 20
        while b"\n" not in read and time.monotonic() < end:
            if select.select([self.ours], [], [], 0.2)[0]:
                read += os.read(self.ours, 1024)
        return read.rstrip(b"\r\n")

    def leaves_with(self, code):
        self.assertEqual(self.program.wait(timeout=20), code)
        self.assertEqual(termios.tcgetattr(self.its), self.before)

    def test_it_prints_one_line_and_sigint_ends_it_with_130(self):
        self.assertIsNone(self.program.poll())
        self.program.send_signal(signal.SIGINT)
        self.leaves_with(130)

    def test_sigterm_ends_it_with_0(self):
        self.program.send_signal(signal.SIGTERM)
        self.leaves_with(0)

    def test_enter_ends_it_with_0_and_other_keys_do_not(self):
        os.write(self.ours, b"jk")
        time.sleep(0.3)
        self.assertIsNone(self.program.poll())
        os.write(self.ours, b"\n")
        self.leaves_with(0)

    def test_the_end_of_the_input_ends_it_with_0(self):
        os.write(self.ours, b"\x04")
        self.leaves_with(0)


class CtrlCAsAByte(unittest.TestCase):
    def test_from_a_terminal_that_sends_no_signal_it_is_130_too(self):
        ours, its = pty.openpty()
        self.addCleanup(os.close, ours)
        self.addCleanup(os.close, its)
        raw = termios.tcgetattr(its)
        raw[3] &= ~(termios.ISIG | termios.ICANON)
        termios.tcsetattr(its, termios.TCSANOW, raw)
        program = subprocess.Popen([PROGRAM], stdin=its, stdout=its, stderr=its, start_new_session=True)
        self.addCleanup(program.wait)
        self.addCleanup(program.kill)
        os.write(ours, b"\x03")
        self.assertEqual(program.wait(timeout=20), 130)


if __name__ == "__main__":
    unittest.main()
