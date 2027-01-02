"""KB S0.1, S1.1, S1.2 — `kp-tui`, the linked program of this machine, from outside (project kb/contracts.md §8).

It links nothing itself: it runs the program that `just tui`, or a build before it, has linked, and where there is none it is
skipped by name. No case needs an office: the cases on a terminal make a pseudo-terminal of their own, and what the program
finds as `ssh` on the path is a small one of the test's, which runs the test's `kp` in a shell, as an office does.
"""
import fcntl
import json
import os
from pathlib import Path
import platform
import pty
import re
import select
import shutil
import signal
import struct
import subprocess
import tempfile
import termios
import time
import unittest

ROOT = Path(__file__).resolve().parents[1]
TARGET = {("Linux", "x86_64"): "linuxX64", ("Darwin", "arm64"): "macosArm64"}.get((platform.system(), platform.machine()))
PROGRAM = ROOT / f"kp-tui/build/bin/{TARGET}/releaseExecutable/kp-tui.kexe"
FORMS = "usage: kp-tui [<office>…]\n       kp-tui --print <view> [<word>…] [-- <office>…]\n       kp-tui --version\n"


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


# ssh as the program calls it: its options and the host are dropped, and a shell reads the rest as one line.
SSH = """\
#!/bin/sh
while :; do case "$1" in -T) shift ;; -o) shift 2 ;; *) break ;; esac; done
export OFFICE="$1"; shift
exec sh -c "$*"
"""
HELLO = {"hello": {"feed": 1, "office": "dsk", "beat": "1s", "kinds": ["inbox", "seats"], "first": ["inbox"], "goes": {"inbox": "first"}}}
HEAD = {"head": {"seq": 7, "at": "2026-12-25T13:02:07Z", "line": "office dsk · log at seq 7", "presence": "Bora: present", "counts": "1 ticket"}}


def inbox(*lines):
    rows = [{"key": f"#{at}", "line": line, "enter": ["view", "item", f"#{at}"]} for at, line in enumerate(lines)]
    return {"view": {"name": "inbox", "seq": 7, "title": f"inbox · {len(rows)}", "empty": "nothing waits", "rows": rows}}


def office(folder, kp):
    """An `ssh` and a `kp` in this folder, and the environment that has them first on the path. This `kp` writes its number down first."""
    for name, text in (("ssh", SSH), ("kp", f'#!/bin/sh\necho $$ >> "{folder}/children"\n{kp}')):
        (folder / name).write_text(text)
        (folder / name).chmod(0o755)
    return {**os.environ, "PATH": f"{folder}:{os.environ['PATH']}", "TZ": "UTC-1"}


def writes(folder, name, *frames):
    """The words of a script that write these frames, a line each."""
    (folder / name).write_text("".join((f if isinstance(f, str) else json.dumps(f, ensure_ascii=False)) + "\n" for f in frames))
    return f'cat "{folder}/{name}"'


class Screen:
    """What a terminal shows of the bytes the program writes: the few sequences it uses, and any other fails the case."""

    WRITTEN = re.compile(r"\x1b\[(\??)([0-9;]*)([A-Za-z])|([^\x1b]+)")

    def __init__(self):
        self.lines, self.row, self.modes, self.reversed, self.all = {}, 1, {}, set(), b""

    def takes(self, more):
        self.all += more
        # What is cut in the middle of a character or of a sequence waits for its rest.
        text = self.all.decode(errors="ignore")
        self.lines, self.row, self.modes, self.reversed, back = {}, 1, {}, set(), False
        for private, number, final, words in self.WRITTEN.findall(text):
            if words:
                self.lines[self.row] = self.lines.get(self.row, "") + words
                if back:
                    self.reversed.add(self.row)
            elif private:
                self.modes[number] = final == "h"
            elif final == "H":
                self.row = int(number.split(";")[0])
            elif final == "K":
                self.lines[self.row] = ""
                self.reversed.discard(self.row)
            elif final == "J":
                self.lines, self.reversed = {}, set()
            elif final == "m":
                back = number == "7"
            else:
                raise AssertionError(f"a sequence this terminal does not know: {private}{number}{final}")

    def __str__(self):
        return "\n".join(self.lines.get(row, "") for row in range(1, max(self.lines, default=0) + 1))


class OnATerminal(unittest.TestCase):
    """Each case has a terminal of its own, which the program must leave as it found it, and an `ssh` and a `kp` of its own."""

    SIZE = (24, 100)

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        self.ours, self.its = pty.openpty()
        self.addCleanup(self.shut)
        self.sized(*self.SIZE)
        self.before = settings(self.its)
        self.screen = Screen()

    def shut(self):
        for end in (self.ours, self.its):
            if end is not None:
                os.close(end)

    def sized(self, height, width):
        fcntl.ioctl(self.its, termios.TIOCSWINSZ, struct.pack("HHHH", height, width, 0, 0))

    def starts(self, kp, *offices):
        """The program with these offices, whose `kp` is this script."""
        self.program = subprocess.Popen(
            [PROGRAM, *(offices or ["dsk"])], stdin=self.its, stdout=self.its, stderr=self.its, start_new_session=True, env=office(self.folder, kp))
        self.addCleanup(self.program.wait)
        self.addCleanup(self.program.kill)

    def feeds(self, *frames, then="exec cat > /dev/null"):
        """A `kp` that writes these frames, a line each, and then does this: by itself it waits until its input ends, as `kp feed` does."""
        return f"{writes(self.folder, 'frames', *frames)}\n{then}\n"

    def types(self, keys):
        os.write(self.ours, keys if isinstance(keys, bytes) else keys.encode())

    def reads(self, seconds=0.05):
        while select.select([self.ours], [], [], seconds)[0]:
            try:
                more = os.read(self.ours, 65536)
            except OSError:
                return
            if not more:
                return
            self.screen.takes(more)

    def until(self, holds, seconds=10.0):
        """Reads the terminal until this holds of the screen."""
        end = time.monotonic() + seconds
        while True:
            self.reads()
            if holds(str(self.screen)):
                return
            self.assertLess(time.monotonic(), end, f"the screen after {seconds} s:\n{self.screen}")
            self.assertIsNone(self.program.poll(), f"it has ended; the screen:\n{self.screen}")

    def children(self):
        """The numbers of every `kp` it has started, those that have ended too."""
        file = self.folder / "children"
        return [int(line) for line in file.read_text().split()] if file.exists() else []

    def no_child_is_left(self, seconds=2.0):
        numbers, end = self.children(), time.monotonic() + seconds
        self.assertTrue(numbers, "no kp was started at all")
        while left := [number for number in numbers if alive(number)]:
            if time.monotonic() > end:
                for number in left:
                    os.kill(number, signal.SIGKILL)
                self.fail(f"{len(left)} of {len(numbers)} still ran after {seconds} s")
            select.select([], [], [], 0.02)

    def ends_with(self, code):
        """A program ends only once its terminal has taken what it wrote: this goes on reading."""
        end = time.monotonic() + 10
        while self.program.poll() is None and time.monotonic() < end:
            self.reads()
        self.assertEqual(self.program.wait(timeout=1), code)
        self.reads()

    def leaves_with(self, code):
        """It ends with this exit, the terminal is what it was, on its first screen and with its cursor, and no child is left."""
        self.ends_with(code)
        self.assertEqual(settings(self.its), self.before)
        self.assertEqual(self.screen.modes, {"1049": False, "25": True, "7": True})
        self.no_child_is_left()


def settings(terminal):
    """The terminal's settings. PENDIN is none: macOS sets it by itself when the raw mode ends, until the next read."""
    was = termios.tcgetattr(terminal)
    was[3] &= ~termios.PENDIN
    return was


def alive(number):
    try:
        os.kill(number, 0)
        return True
    except ProcessLookupError:
        return False


class WithHalfATerminal(OnATerminal):
    """Its input and its output must both be a terminal: one of them is not enough (Collite/keporkak#279)."""

    def ran(self, **streams):
        # The ssh is the test's: a program that did open would ask no office.
        result = subprocess.run([PROGRAM, "dsk"], stderr=subprocess.PIPE, timeout=10, env=office(self.folder, "exit 9"), **streams)
        return result.returncode, result.stderr.decode(), (self.folder / "children").exists()

    NONE = (2, "kp-tui: no terminal here: its input and its output must both be one\n", False)

    def test_its_input_alone(self):
        self.assertEqual(self.ran(stdin=self.its, stdout=subprocess.DEVNULL), self.NONE)

    def test_its_output_alone(self):
        self.assertEqual(self.ran(stdin=subprocess.DEVNULL, stdout=self.its), self.NONE)
        self.reads()
        self.assertEqual(self.screen.all, b"")


class WhatOthersMaySeeOfIt(OnATerminal):
    """Its first act (contracts §8): no other process of the same user reads its memory or its environment (Collite/keporkak#279)."""

    @unittest.skipUnless(platform.system() == "Linux", "skipped: only Linux has /proc, and a program that can ask for this")
    @unittest.skipIf(os.geteuid() == 0, "skipped: root reads every process")
    def test_its_environment_cannot_be_read(self):
        self.starts(self.feeds(HELLO, HEAD, inbox("a")))
        self.until(lambda screen: "> a" in screen)
        # Of a child of this test that did not ask for it, it can: so it is not the machine that forbids it.
        other = subprocess.Popen(["cat"], stdin=subprocess.PIPE, stdout=subprocess.DEVNULL)
        with other:
            self.assertIn(b"PATH=", Path(f"/proc/{other.pid}/environ").read_bytes())
        with self.assertRaises(PermissionError):
            Path(f"/proc/{self.program.pid}/environ").read_bytes()
        self.types(b"\x03")
        self.leaves_with(130)


class TheRecipes(unittest.TestCase):
    """`just tui` and `just tui-install` on a machine with no target: they say so and link nothing (Collite/keporkak#279)."""

    def test_on_linux_on_arm64_they_say_there_is_no_target_and_exit_2(self):
        with tempfile.TemporaryDirectory() as name:
            folder = Path(name)
            (folder / "uname").write_text('#!/bin/sh\ncase "$1" in -s) echo Linux;; -m) echo aarch64;; esac\n')
            (folder / "uname").chmod(0o755)
            for recipe in ("tui", "tui-install"):
                with self.subTest(recipe):
                    ran = subprocess.run([shutil.which("just"), recipe], cwd=ROOT, stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=60,
                                         env={**os.environ, "HOME": name, "PATH": f"{folder}:{os.environ['PATH']}"})
                    self.assertEqual((ran.returncode, ran.stdout), (2, ""))
                    self.assertIn("tui: no target builds here — Linux on aarch64", ran.stderr)
            self.assertFalse((folder / ".local").exists(), "a program was put there")


class TheScreen(OnATerminal):
    def test_the_first_screen_comes_and_q_leaves_the_terminal_as_it_was(self):
        self.starts(self.feeds(HELLO, HEAD, inbox("#4127 · B", "m-0512 · status")))
        self.until(lambda screen: "m-0512" in screen)
        self.assertEqual(self.screen.modes, {"1049": True, "25": False, "7": False})
        self.assertEqual(self.screen.lines[1], "office dsk · log at seq 7 · as of 14:02:07        Bora: present · not signed in")
        self.assertEqual([self.screen.lines[row] for row in sorted(self.screen.reversed)], ["> #4127 · B"])
        self.types(":q\r")
        self.leaves_with(0)

    def test_ctrl_c_leaves_with_130(self):
        self.starts(self.feeds(HELLO, HEAD, inbox("a")))
        self.until(lambda screen: "> a" in screen)
        self.types(b"\x03")
        self.leaves_with(130)

    def test_a_signal_leaves_too(self):
        for number, code in ((signal.SIGTERM, 0), (signal.SIGHUP, 0), (signal.SIGINT, 130)):
            with self.subTest(number):
                self.screen = Screen()
                self.starts(self.feeds(HELLO, HEAD, inbox("a")))
                self.until(lambda screen: "> a" in screen)
                self.program.send_signal(number)
                self.leaves_with(code)

    def test_the_keys_of_a_terminal(self):
        self.starts(self.feeds(HELLO, HEAD, inbox("a", "b", "c", "d")))
        self.until(lambda screen: "> a" in screen)
        for keys, line in ((b"\x1b[B", "> b"), (b"\x1bOB", "> c"), (b"\x1b[A", "> b"), (b"\x1b[6~", "> d"), (b"\x1b[5~", "> a"), (b"j", "> b"), (b"\xffj", "> c")):
            with self.subTest(keys):
                self.types(keys)
                self.until(lambda screen: line in screen)
        self.types("/cx")
        self.until(lambda screen: screen.endswith("/cx") and "\n  a" not in screen)
        self.types(b"\x7f")
        self.until(lambda screen: "> c" in screen and screen.endswith("/c"))
        # Alt and a key is Esc, which ends the narrowing, and then the key.
        self.types(b"\x1bj")
        self.until(lambda screen: "> d" in screen and "  a" in screen)
        self.types("xyz\t")
        time.sleep(0.3)
        self.assertIsNone(self.program.poll())
        self.types(b"\x03")
        self.leaves_with(130)

    def test_a_new_size_draws_the_same_state_again(self):
        self.starts(self.feeds(HELLO, HEAD, inbox(*(f"row {n} " + "x" * 60 for n in range(30)))))
        self.until(lambda screen: "  row 17 " in screen)
        self.types("j")
        self.until(lambda screen: "> row 1 " in screen)
        self.sized(10, 30)
        self.program.send_signal(signal.SIGWINCH)
        self.until(lambda screen: "> row 1 " in screen and "row 17" not in screen)
        self.assertEqual(max(map(len, self.screen.lines.values())), 30)
        self.assertEqual(max(self.screen.lines), 10)
        self.types(b"\x03")
        self.leaves_with(130)

    def test_a_line_is_cut_by_its_cells(self):
        # 38 cells are left beside the mark. A sign of two cells is not cut in half, one that is written over another needs none.
        czech, chinese, emoji = "Příliš žluťoučký kůň úpěl ďábelské ódy, a dál", "鯨" * 30, "🐋" * 30
        cut = {czech: czech[:38], chinese: "鯨" * 19, emoji: "🐋" * 19, "x" + emoji: "x" + "🐋" * 18, "👍" * 30: "👍" * 19, "e\u0301" * 60: "e\u0301" * 38,
               "한 · " * 10 + "end": "한 · " * 7 + "한 ·"[:2]}
        self.sized(24, 40)
        self.starts(self.feeds(HELLO, HEAD, inbox(*cut)))
        self.until(lambda screen: "한" in screen)
        lines = str(self.screen).split("\n")
        for whole, shown in cut.items():
            with self.subTest(whole):
                self.assertIn(("> " if whole == czech else "  ") + shown, lines)
        self.types(b"\x03")
        self.leaves_with(130)


class WhatAnOfficeWrites(OnATerminal):
    def test_a_feed_that_ends_says_why_and_is_started_again(self):
        self.starts(self.feeds(HELLO, then='echo "eight feeds run already"; echo "a notice" >&2; exit 1'))
        self.until(lambda screen: "dsk: its feed ended with 1: eight feeds run already — it is tried again" in screen)
        self.until(lambda _: len(self.children()) >= 3)
        self.types(b"\x03")
        self.leaves_with(130)

    def test_ssh_s_own_failure_is_shown_with_its_last_line(self):
        self.starts("printf 'Warning: a\\r\\nssh: No route to host\\r\\n' >&2; exit 255")
        self.until(lambda screen: "dsk cannot be reached: ssh: No route to host — it is tried again" in screen)
        self.types(b"\x03")
        self.leaves_with(130)

    def test_a_line_longer_than_a_megabyte_is_said_and_the_next_ones_are_read(self):
        self.starts(self.feeds(HELLO, HEAD, "x" * 1_500_000, inbox("after it")))
        self.until(lambda screen: "after it" in screen and "dsk: a line longer than a megabyte is left out" in screen)
        self.types(b"\x03")
        self.leaves_with(130)

    def test_an_office_that_writes_without_end_does_not_hold_the_keys_back(self):
        frames = self.feeds(HELLO, HEAD, inbox("a", "b"), then=f'while :; do cat "{self.folder}/frames"; done')
        self.starts(frames, "dsk")
        self.until(lambda screen: "> a" in screen)
        self.types("j")
        self.until(lambda screen: "> b" in screen, seconds=2)
        self.types(":q\r")
        self.leaves_with(0)

    def test_an_office_of_this_machine_with_no_kp_says_so(self):
        if Path("/usr/local/bin/kp").exists():
            self.skipTest("this machine has a kp of its own, which no test calls")
        self.starts("exit 9", ".")
        self.until(lambda screen: "this machine: its feed ended with 127: kp-tui: /usr/local/bin/kp: there is no such program" in screen)
        self.types(b"\x03")
        self.ends_with(130)


class WhatIsAsked(OnATerminal):
    """A read and a transcript, each a child of its own beside the feed."""

    def office(self, *others):
        """A `kp` that feeds, and does for other words what stands here."""
        return "case \"$*\" in\nfeed) " + self.feeds(HELLO, HEAD, inbox("a", "b"), then="exec cat > /dev/null;;") + "\n".join(others) + "\nesac"

    def test_a_row_is_opened_and_what_kp_prints_is_shown(self):
        page = {"view": {"name": "item #0", "seq": 7, "title": "item #0", "empty": "", "lines": ["what it says, příliš"]}}
        self.starts(self.office(f'"view item #0") {writes(self.folder, "item", page)};;', '"view item #1") echo "kp: no item #1" >&2; exit 1;;'))
        self.until(lambda screen: "> a" in screen)
        self.types("\r")
        self.until(lambda screen: "what it says, příliš" in screen)
        self.types(b"\x1b")
        self.until(lambda screen: "> a" in screen)
        self.types("j\r")
        self.until(lambda screen: "kp: no item #1" in screen)
        self.types(b"\x03")
        self.leaves_with(130)

    def test_esc_ends_a_read_that_is_still_waited_for(self):
        self.starts(self.office('"view item #0") exec sleep 600;;'))
        self.until(lambda screen: "> a" in screen)
        self.types("\r")
        self.until(lambda screen: "waiting for kp view item #0 on dsk" in screen and len(self.children()) == 2)
        self.types(b"\x1b")
        self.until(lambda _: not alive(self.children()[1]), seconds=2)
        self.assertTrue(alive(self.children()[0]), "the feed goes on")
        self.types(b"\x03")
        self.leaves_with(130)

    def test_a_transcript_is_followed_line_by_line_until_esc(self):
        seats = {"view": {"name": "seats", "seq": 7, "title": "seats · 1", "empty": "", "rows": [{"key": "coder-9", "line": "coder-9", "transcript": "coder-9"}]}}
        feed = self.feeds(HELLO, HEAD, inbox("a"), seats, then="exec cat > /dev/null;;")
        (self.folder / "written").write_text("".join(f"line {n}\n" for n in range(40)))
        self.starts(f'case "$*" in\nfeed) {feed}"transcript coder-9 --follow") exec tail -n 500 -f "{self.folder}/written";;\nesac')
        self.until(lambda screen: "> a" in screen)
        self.types(":seats\r")
        self.until(lambda screen: "> coder-9" in screen)
        self.types("l")
        self.until(lambda screen: "line 39" in screen)
        with (self.folder / "written").open("a") as file:
            file.write("line 40\n")
        self.until(lambda screen: "line 40" in screen)
        self.types("k")
        self.until(lambda screen: "it is not followed" in screen and "line 40" not in screen)
        self.types(b"\x1b[F")
        self.until(lambda screen: "line 40" in screen and "it is not followed" not in screen)
        self.types(b"\x1b")
        self.until(lambda screen: "> coder-9" in screen and not alive(self.children()[1]))
        self.types(b"\x03")
        self.leaves_with(130)


class PrintOfAnOffice(unittest.TestCase):
    """`--print <view> [<word>…] -- <office>`: what the screen would start is started, and it leaves (D-22)."""

    def printed(self, kp, *words):
        with tempfile.TemporaryDirectory() as name:
            folder = Path(name)
            result = subprocess.run([PROGRAM, "--print", *words, "--", "dsk"], stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30,
                                    env=office(folder, kp(folder) if callable(kp) else kp))
            end = time.monotonic() + 2
            while any(alive(int(number)) for number in (folder / "children").read_text().split()):
                self.assertLess(time.monotonic(), end, "a child is left")
                select.select([], [], [], 0.02)
            return result.returncode, result.stdout, result.stderr

    def test_a_kind_that_is_fed_is_its_screen(self):
        # A beat of a second would leave a slow machine two for the whole of it.
        slower = {"hello": {**HELLO["hello"], "beat": "5s"}}
        code, out, err = self.printed(lambda folder: writes(folder, "frames", slower, HEAD, inbox("a")) + "\nexec sleep 600", "inbox")
        self.assertEqual((code, out, err), (0, "office dsk · log at seq 7 · as of 14:02:07        Bora: present · not signed in\n\ninbox · 1\n> a\n", ""))

    def test_anything_else_is_asked_once_as_kp_view(self):
        view = {"view": {"name": "messages --before m-1", "seq": 7, "title": "messages · 9", "empty": "", "rows": [{"key": "m-0", "line": "m-0 · note"}]}}
        code, out, err = self.printed(lambda folder: f'[ "$*" = "view messages --before m-1" ] && {writes(folder, "view", view)}', "messages", "--before", "m-1")
        self.assertEqual((code, out, err), (0, "messages · 9\n  m-0 · note\n", ""))

    def test_no_such_view_is_1_and_no_office_is_4(self):
        self.assertEqual(self.printed('echo "kp: no view x y"; exit 1', "x", "y"), (1, "", "kp: no view x y\n"))
        self.assertEqual(self.printed('echo "ssh: No route to host" >&2; exit 255', "inbox"), (4, "", "kp-tui: dsk cannot be reached: ssh: No route to host\n"))
        self.assertEqual(self.printed(lambda folder: writes(folder, "frames", HELLO) + "\nexec sleep 600", "inbox"), (4, "", "kp-tui: dsk has not answered in 2 seconds\n"))


class ItsChildren(OnATerminal):
    """A child that outlives the program holds a connection to an office for days: the guard ends it, whatever ended the program."""

    # Neither its input's end nor a signal that asks ends this one or the child it has; both are written down.
    STUBBORN = "trap '' TERM HUP INT\nsleep 600 &\necho $! >> \"$(dirname \"$0\")/children\"\nwait"

    def running(self, kp):
        self.starts(self.feeds(HELLO, HEAD, inbox("a"), then=kp), "dsk", "hartland")
        self.until(lambda screen: "dsk" in screen and len(self.children()) >= 2)

    def test_after_kill_9_none_is_left(self):
        for kp in ("exec sleep 600", self.STUBBORN):
            with self.subTest(kp):
                self.running(kp)
                self.program.kill()
                self.program.wait(timeout=5)
                self.no_child_is_left()

    def test_when_the_terminal_goes_away_it_ends_and_none_is_left(self):
        self.running("exec sleep 600")
        os.close(self.ours)
        os.close(self.its)
        self.ours = self.its = None
        self.assertEqual(self.program.wait(timeout=10), 0)
        self.no_child_is_left()


if __name__ == "__main__":
    unittest.main()
