"""KP S5.7 T6, T9, T10 — the hands in kp, in both clients (contracts.md §6 "For S5.7", Amendment 134).

What a client does by itself, with no daemon or with a daemon newer than it, asked of `scripts/kp` and of the linked program of
`kp-cli` alike, and their output compared line for line (T9):
- T6: no daemon answering, what a stop left beside the socket says since when the office is stopped, how and by whom; a daemon's
  own mark and no stop's is one that ended on its own; `kp start` runs `systemctl --user start` — a fake, first on the PATH —
  and waits for the socket to answer;
- T10: a line of a kind the client does not know is an office newer than it — it says so with the line to type, closes the
  connection at once (the office keeps no place for it) and ends;
- T9: the Python client ends when its input ends, for `kp feed` and `kp transcript --follow`, as the linked program does.
Every case talks to a socket in its own temporary folder: none needs root, none touches the office's socket or its systemd.
"""
import importlib.machinery
import importlib.util
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_kp_client import FakeDaemon, KP, OLDER  # noqa: E402
from test_kp_cli import InputEndDaemon, linked_program  # noqa: E402

LINKED = None


def setUpModule():
    global LINKED
    LINKED = linked_program()


def clients():
    """The clients of this machine: scripts/kp, and the linked program where one builds."""
    return [("scripts/kp", KP)] + ([("kp-cli", LINKED)] if LINKED else [])


class Folder:
    """A temporary folder for a socket and what is left beside it; a bin of fakes first on the clients' PATH."""

    def __init__(self, test):
        self.path = Path(tempfile.mkdtemp(prefix="kp-hands-"))
        test.addCleanup(shutil.rmtree, self.path, True)
        self.socket = self.path / "kp.sock"
        self.bin = self.path / "bin"
        self.bin.mkdir()
        self.calls = self.path / "calls"

    def leave(self, name, fields):
        (self.path / name).write_text(fields if isinstance(fields, str) else json.dumps(fields) + "\n")

    def systemctl(self, exit_code):
        """A fake `systemctl` that notes its words and exits [exit_code]."""
        fake = self.bin / "systemctl"
        fake.write_text(f"#!/bin/sh\nprintf '%s\\n' \"$*\" >> '{self.calls}'\nexit {exit_code}\n")
        fake.chmod(0o755)

    def environment(self, **more):
        return {"PATH": f"{self.bin}:/usr/bin:/bin", "LANG": "C.UTF-8", "KP_SOCKET": str(self.socket), **more}


def run(client, words, environment, timeout=60):
    return subprocess.run([str(client), *words], env=environment, stdin=subprocess.DEVNULL, capture_output=True, timeout=timeout)


class TheClientsWithNoDaemon(unittest.TestCase):
    """T6, T9: what each client says when no daemon answers, from what is on the disk — the same lines from both."""

    def said(self, folder, words=("inbox",), **environment):
        results = {name: run(client, words, folder.environment(**environment)) for name, client in clients()}
        outputs = {name: (result.returncode, result.stdout.decode(), result.stderr.decode()) for name, result in results.items()}
        self.assertEqual(len(set(outputs.values())), 1, f"the clients differ: {outputs}")
        return next(iter(outputs.values()))

    def test_a_stops_mark_says_since_when_the_office_is_stopped_how_and_by_whom(self):
        folder = Folder(self)
        folder.leave("stopped.json", {"at": "2027-01-01T10:00:00Z", "by": "the Admin", "how": "swap-back", "detail": "to the daemon of abc"})
        folder.leave("running.json", {"at": "2027-01-01T09:00:00Z", "by": "dsk", "how": "running"})
        self.assertEqual(self.said(folder), (4, "", "kp: the office is stopped since 2027-01-01T10:00:00Z — swap-back by the Admin, to the daemon of abc; "
                                                   "sudo kp start starts it\n"))

    def test_a_daemons_own_mark_and_no_stops_is_one_that_ended_on_its_own(self):
        folder = Folder(self)
        folder.leave("running.json", {"at": "2027-01-01T09:00:00Z", "by": "dsk", "how": "running"})
        folder.leave("stopped.json", "{half a mark")
        self.assertEqual(self.said(folder, KP_UNIT="kp-rehearsal.service"),
                         (4, "", "kp: the office's daemon ended with no stop — it started at 2027-01-01T09:00:00Z and crashed or was killed; "
                                 "journalctl --user -u kp-rehearsal.service says why, sudo kp start starts it\n"))

    def test_nothing_beside_the_socket_is_no_office_in_the_words_of_before(self):
        folder = Folder(self)
        code, out, err = self.said(folder)
        self.assertEqual((code, out), (4, ""))
        self.assertTrue(err.startswith(f"kp: no daemon answers at {folder.socket} (No such file or directory) — start it with `just run`"), err)


class KpStart(unittest.TestCase):
    """T6: `kp start` with no daemon answering starts the service through systemd — a fake here — and waits for its socket."""

    def test_it_runs_systemctl_and_says_the_office_answers_again_once_its_socket_does(self):
        for name, client in clients():
            with self.subTest(client=name):
                folder = Folder(self)
                folder.systemctl(0)
                folder.leave("stopped.json", {"at": "2027-01-01T10:00:00Z", "by": "the Admin", "how": "stop"})
                # The "daemon": a socket opened once systemctl has been asked, which takes the client's one connection.
                listening = threading.Thread(target=self.answer_after_the_call, args=(folder,), daemon=True)
                listening.start()
                result = run(client, ["start"], folder.environment())
                self.assertEqual((result.returncode, result.stderr.decode()), (0, ""))
                self.assertEqual(result.stdout.decode(), "starting the office: systemctl --user start keporkak.service\n"
                                 "the office answers again — it was stopped since 2027-01-01T10:00:00Z (stop by the Admin); its start records it\n")
                self.assertEqual(folder.calls.read_text(), "--user start keporkak.service\n")

    def answer_after_the_call(self, folder):
        end = time.monotonic() + 30
        while not folder.calls.exists() and time.monotonic() < end:
            time.sleep(0.05)
        time.sleep(0.6)  # the client tries at least once before the socket is there
        server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        server.bind(str(folder.socket))
        server.listen(1)
        server.settimeout(30)
        try:
            connection, _ = server.accept()
            connection.close()
        finally:
            server.close()

    def test_a_systemctl_that_fails_is_said_and_exit_3_the_same_from_both(self):
        outputs = set()
        for name, client in clients():
            folder = Folder(self)
            folder.systemctl(1)
            result = run(client, ["start"], folder.environment(KP_UNIT="kp-rehearsal.service"))
            outputs.add((result.returncode, result.stdout.decode(), result.stderr.decode()))
        self.assertEqual(outputs, {(3, "starting the office: systemctl --user start kp-rehearsal.service\n",
                                    "kp: systemctl exited 1: the office is not started\n")})

    def test_under_sudo_the_python_client_starts_the_unit_of_the_user_of_sudo_uid(self):
        loader = importlib.machinery.SourceFileLoader("kp_hands", str(KP))
        module = importlib.util.module_from_spec(importlib.util.spec_from_loader("kp_hands", loader))
        loader.exec_module(module)
        asked = []
        folder = Folder(self)
        with mock.patch.object(module.os, "getuid", return_value=0), \
                mock.patch.dict(module.os.environ, {"SUDO_UID": "1000", "KP_SOCKET": str(folder.socket)}, clear=True), \
                mock.patch.object(module.pwd, "getpwuid", return_value=mock.Mock(pw_name="bora")), \
                mock.patch.object(module.subprocess, "run", side_effect=lambda words, **_: asked.append(words) or mock.Mock(returncode=1)), \
                mock.patch("sys.stdout"), mock.patch("sys.stderr"):
            self.assertEqual(module.main(["start"]), 3)
        self.assertEqual(asked, [["systemctl", "--user", "-M", "bora@", "start", "keporkak.service"]])


class AnOlderClient(unittest.TestCase):
    """T10: a line of a kind the client does not know — an office newer than it — is said with the line to type, and the client ends
    at once: it closes its connection, so that the office's follower sees it gone and keeps no place for it."""

    def test_it_says_so_closes_the_connection_and_ends_without_waiting(self):
        outputs = set()
        for name, client in clients():
            with self.subTest(client=name):
                folder = Folder(self)
                server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
                server.bind(str(folder.socket))
                server.listen(1)
                self.addCleanup(server.close)
                closed = threading.Event()

                def serve():
                    connection, _ = server.accept()
                    with connection:
                        connection.makefile("rb").readline()
                        connection.sendall(b'{"text": "the office\'s first line"}\n{"hand": {"start": "client"}}\n')
                        # A feed that would go on for ever: the daemon only looks whether its reader is still there.
                        connection.settimeout(10)
                        try:
                            while connection.recv(4096):
                                pass
                            closed.set()
                        except OSError:
                            pass

                threading.Thread(target=serve, daemon=True).start()
                started = time.monotonic()
                result = run(client, ["feed"], {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "KP_SOCKET": str(folder.socket)}, timeout=20)
                self.assertLess(time.monotonic() - started, 10)
                self.assertTrue(closed.wait(5), "the client left its connection open")
                outputs.add((result.returncode, result.stdout.decode(), result.stderr.decode()))
        self.assertEqual(outputs, {(4, "the office's first line\n", OLDER + "\n")})


class ThePythonClientsInputEnd(unittest.TestCase):
    """T9 (KB's contract §3): `scripts/kp` ends `kp feed` and `kp transcript --follow` when its input ends — its connection's writing
    side shut, the daemon reads that end and answers done — as the linked program does (S5.16 T10); `kp view` watches no input."""

    def run_with_input(self, words, first, seconds):
        daemon = InputEndDaemon(self, first, seconds)
        child = subprocess.Popen([str(KP), *words], env={"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "KP_SOCKET": str(daemon.path)},
                                 stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.addCleanup(lambda: child.poll() is None and child.kill())
        first_line = child.stdout.readline()
        return daemon, child, first_line

    def test_kp_feed_and_kp_transcript_follow_end_when_their_input_ends(self):
        for words, first in ((["feed"], {"frame": {"hello": {"feed": 1}}}), (["transcript", "coder-1", "--follow"], {"text": "a line"})):
            with self.subTest(words=words):
                daemon, child, first_line = self.run_with_input(words, first, seconds=20)
                time.sleep(0.5)
                self.assertIsNone(child.poll(), "kp ended before its input did")
                self.assertFalse(daemon.answered.is_set(), "the daemon read an end of input before kp's input ended")
                child.stdin.close()
                out, err = child.communicate(timeout=10)
                self.assertEqual(child.returncode, 0, err)
                self.assertTrue(daemon.ended, "the daemon read no end of kp's input")
                self.assertEqual(first_line.decode(), '{"hello":{"feed":1}}\n' if words == ["feed"] else "a line\n")

    def test_kp_view_watches_no_input(self):
        daemon, child, first_line = self.run_with_input(["view", "inbox"], {"frame": {"view": {"name": "inbox"}}}, seconds=2)
        child.stdin.close()
        out, err = child.communicate(timeout=10)
        self.assertEqual((child.returncode, first_line), (0, b'{"view":{"name":"inbox"}}\n'), err)
        self.assertFalse(daemon.ended, "kp view shut its writing side: it watches its input")


if __name__ == "__main__":
    unittest.main()
