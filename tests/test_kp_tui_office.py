"""KB S1.2 T13, T14 — `kp-tui` against a daemon (project kb/contracts.md §4, §8).

The office is a rehearsal (`kp-daemon rehearse`): the real daemon on a throwaway project of its own, with a log, scripted seats and
a socket in a folder of the test's, played to where its walk waits for Bora, who never answers. `kp` and `kp-tui` are this
checkout's linked programs, and what `kp-tui` finds as `ssh` runs that `kp` on that socket: no word of this file reaches an office's
own `kp`. It builds nothing: where one of the three programs is not built the cases are skipped by its name.
"""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_kp_tui_program import OnATerminal, PROGRAM, ROOT, TARGET, office  # noqa: E402

KP = ROOT / f"kp-cli/build/bin/{TARGET}/releaseExecutable/kp.kexe"
DAEMON = ROOT / "kp-daemon/build/install/kp-daemon/bin/kp-daemon"
WALK = ROOT / "rules/walks/a-seat-paused-for-its-refusals-reaches-bora.yaml"

# A ticket's number in a line of the inbox; and the office's beat in seconds, as its `hello` has it.
NUMBER = re.compile(r"#(\d+) · ")
BEAT = 5


class Rehearsal:
    """One office for the module: its folder holds the socket, and the `kp` of its cases."""

    def __init__(self):
        self.folder = Path(tempfile.mkdtemp(prefix="kp-tui-"))
        self.socket = self.folder / "kp.sock"
        self.log = (self.folder / "daemon.log").open("w+")
        self.kp_script = f'KP_SOCKET="{self.socket}" exec "{KP}" "$@"'
        # Its runtime folder is the test's too: a daemon looks for its own things there, and an office's are in the user's.
        self.daemon = subprocess.Popen([DAEMON, "rehearse", WALK, "--root", ROOT, "--office", "rehearsed", "--socket", self.socket],
                                       stdin=subprocess.DEVNULL, stdout=self.log, stderr=subprocess.STDOUT, start_new_session=True,
                                       env={**os.environ, "XDG_RUNTIME_DIR": str(self.folder)})
        end = time.monotonic() + 60
        # The walk has come to Bora's step when his ticket is open.
        while "ruling-request" not in self.kp("inbox")[1]:
            if self.daemon.poll() is not None or time.monotonic() > end:
                raise self.failed()
            time.sleep(0.1)

    def failed(self):
        self.log.seek(0)
        said = self.log.read()
        self.close()
        return AssertionError(f"the rehearsal did not come to Bora's step:\n{said}")

    def kp(self, *words):
        result = subprocess.run([KP, *words], stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30, env={**os.environ, "KP_SOCKET": str(self.socket)})
        return result.returncode, result.stdout, result.stderr

    def close(self):
        self.daemon.terminate()
        try:
            self.daemon.wait(timeout=20)
        except subprocess.TimeoutExpired:
            self.daemon.kill()
            self.daemon.wait()
        self.log.close()
        shutil.rmtree(self.folder, ignore_errors=True)


REHEARSAL = None


def setUpModule():
    for program, what in ((PROGRAM, "just tui"), (KP, "just kp-cli"), (DAEMON, "./gradlew :kp-daemon:installDist")):
        if TARGET is None or not program.is_file():
            raise unittest.SkipTest(f"skipped: {program.relative_to(ROOT)} is not there; `{what}` makes it")
    global REHEARSAL
    REHEARSAL = Rehearsal()
    unittest.addModuleCleanup(REHEARSAL.close)


class EveryKind(unittest.TestCase):
    """The one rule that binds the printers (contracts §4): a view's title and lines are what the kind's own `kp` command prints."""

    # The commands that print a view and nothing else; and those that print its lines without its title, with others: which are its own.
    ALONE = ("seats", "messages", "plan", "holds", "budgets", "settings")  # KP S5.8: the view settings, `kp settings`
    AMONG = {"inbox": ("inbox", lambda line: line and not line.startswith("   ")), "stages": ("status", lambda line: line.startswith("stage "))}

    def printed(self, *words):
        with tempfile.TemporaryDirectory() as name:
            result = subprocess.run([PROGRAM, "--print", *words, "--", "rehearsed"], stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30,
                                    env=office(Path(name), REHEARSAL.kp_script))
        self.assertEqual((result.returncode, result.stderr), (0, ""), words)
        return result.stdout

    def view(self, kind):
        """The title and the lines `--print` gives of this kind, without the marks before the lines."""
        top, *views = self.printed(kind).rstrip("\n").split("\n\n")
        self.assertIn(" · as of ", top)
        title, *lines = next(view for view in views if view.split(" ")[0] == kind).split("\n")
        self.assertTrue(all(line[:2] in ("> ", "  ") for line in lines), lines)
        return title, [line[2:] for line in lines]

    def kinds(self):
        """What the office's `hello` names. Its feed ends when its input does: that is held open until the line is there."""
        feed = subprocess.Popen([KP, "feed"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, env={**os.environ, "KP_SOCKET": str(REHEARSAL.socket)})
        with feed:
            hello = json.loads(feed.stdout.readline())["hello"]
            feed.stdin.close()
        self.assertEqual(hello["feed"], 1)
        return hello["kinds"]

    def test_every_kind_the_office_feeds_is_printed_as_its_own_command_prints_it(self):
        kinds = self.kinds()
        self.assertEqual([kind for kind in kinds if kind not in self.ALONE and kind not in self.AMONG], [], "a kind this case does not know")
        for kind in kinds:
            with self.subTest(kind):
                title, lines = self.view(kind)
                command, own = self.AMONG.get(kind, (kind, None))
                code, said, _ = REHEARSAL.kp(command)
                self.assertEqual(code, 0)
                printed = said.rstrip("\n").split("\n")
                self.assertEqual([title, *lines] if own is None else lines, printed if own is None else [line for line in printed if own(line)])

    def test_the_office_s_ticket_is_in_its_inbox_and_its_page_is_printed(self):
        _, lines = self.view("inbox")
        ticket = next(line for line in lines if "ruling-request" in line)
        page = self.printed("item", NUMBER.search(ticket).group(1))
        code, said, _ = REHEARSAL.kp("show", NUMBER.search(ticket).group(1))
        self.assertEqual(code, 0)
        self.assertEqual([line for line in said.rstrip("\n").split("\n") if line not in page], [], page)

    def test_a_view_the_office_does_not_know_is_1(self):
        with tempfile.TemporaryDirectory() as name:
            result = subprocess.run([PROGRAM, "--print", "whales", "--", "rehearsed"], stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30,
                                    env=office(Path(name), REHEARSAL.kp_script))
        self.assertEqual((result.returncode, result.stdout), (1, ""))
        self.assertIn("whales", result.stderr)


class WhileItIsOpen(OnATerminal):
    """The hero's first leg: what is written to the office's log is on the screen with no key pressed."""

    SIZE = (50, 160)

    def test_a_record_written_while_the_program_is_open_is_on_the_screen_within_two_beats(self):
        self.starts(REHEARSAL.kp_script, "rehearsed")
        self.until(lambda screen: "ruling-request" in screen and " · as of " in screen)
        self.types(":messages\r")
        self.until(lambda screen: "\nmessages · " in screen and "ruling-request" in screen)
        self.assertNotIn("· approval ·", str(self.screen))
        # Unsigned, it is refused and moves nothing; the message is in the log all the same.
        ticket = NUMBER.search(REHEARSAL.kp("inbox")[1]).group(1)
        asked = time.monotonic()
        code, said, _ = REHEARSAL.kp("approve", ticket)
        self.assertEqual(code, 1, said)
        self.until(lambda screen: "· approval ·" in screen, seconds=2 * BEAT)
        print(f"{self.id()}: on the screen {time.monotonic() - asked:.2f} s after it was asked", file=sys.stderr)
        self.types(":q\r")
        self.leaves_with(0)


if __name__ == "__main__":
    unittest.main()
