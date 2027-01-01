"""S1.5 T3, KP S5.15 T3 — `kp`, Bora's thin client (contracts.md §6, Amendment 126): the same cases for both clients.

`ClientCases` holds every case of what a client does, by its output on both streams and its exit code: `TheKpClient` runs
them against `scripts/kp`, the Python fall-back, here; tests/test_kp_cli.py against the linked program of `kp-cli`. The
daemon is a fake one: a Unix socket in a temporary folder that records the request and answers as a case says. None needs
root and none touches the office's socket.
"""
import ast
import importlib.machinery
import importlib.util
import json
import os
from pathlib import Path
import select
import shutil
import signal
import socket
import stat
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
KP = ROOT / "scripts/kp"
# KP S5.7 T10: what a kp older than the office says, with the line to type.
OLDER = ("kp: this kp is older than the office: install it again — `just"
         " install` in the office's checkout prints the one sudo line that puts the new kp in place")


class FakeDaemon:
    """Accepts one connection on `path`, keeps the request line, writes `answers` — a dict as one JSON line, bytes as they
    are, a threading.Event waited on before what follows — then closes."""

    def __init__(self, test, answers, folder=None):
        self.folder = Path(folder or tempfile.mkdtemp(prefix="kp-"))
        test.addCleanup(shutil.rmtree, self.folder, True)
        self.path = self.folder / "kp.sock"
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.server.bind(str(self.path))
        self.server.listen(1)
        self.raw = None
        self.request = None
        self.answers = answers
        self.thread = threading.Thread(target=self.serve, daemon=True)
        self.thread.start()
        test.addCleanup(self.server.close)

    def serve(self):
        connection, _ = self.server.accept()
        try:
            with connection, connection.makefile("rwb") as stream:
                self.raw = stream.readline()
                self.request = json.loads(self.raw)
                for answer in self.answers:
                    if isinstance(answer, threading.Event):
                        answer.wait(20)
                        continue
                    stream.write(answer if isinstance(answer, bytes) else (json.dumps(answer) + "\n").encode())
                    stream.flush()
        except OSError:
            pass  # the client went away first


def readline(stream, seconds=10):
    """One line of a child's output, or None when none comes within `seconds`: a client that buffers fails here."""
    ready, _, _ = select.select([stream], [], [], seconds)
    return stream.readline() if ready else None


class ClientCases:
    """The cases both clients pass, the same way (KP S5.15 T3). A subclass names its program as `client`."""
    client = None

    def environment(self, socket_path=None, environment=None):
        env = {"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", **(environment or {})}
        if socket_path:
            env["KP_SOCKET"] = str(socket_path)
        return env

    def kp(self, *args, socket_path=None, environment=None, cwd=None):
        return subprocess.run([str(self.client), *args], env=self.environment(socket_path, environment), cwd=cwd,
                              capture_output=True, timeout=30)

    def start(self, *args, socket_path):
        child = subprocess.Popen([str(self.client), *args], env=self.environment(socket_path), stdout=subprocess.PIPE,
                                 stderr=subprocess.PIPE)
        self.addCleanup(child.stderr.close)
        self.addCleanup(child.stdout.close)
        self.addCleanup(lambda: child.poll() is None and child.kill())
        return child

    def test_it_sends_one_request_and_prints_each_text_until_the_code(self):
        daemon = FakeDaemon(self, [{"text": "#5 · B · assignment-proposal"}, {"text": "   rolls: none"}, {"done": True, "code": 0}])
        result = self.kp("approve", "5", socket_path=daemon.path)
        daemon.thread.join(5)
        self.assertEqual(daemon.request, {"v": 1, "cmd": "approve", "args": ["5"], "tty": False})
        self.assertEqual(result.stdout.decode(), "#5 · B · assignment-proposal\n   rolls: none\n")
        self.assertEqual((result.returncode, result.stderr), (0, b""))

    def test_the_request_line_is_the_same_byte_for_byte(self):
        daemon = FakeDaemon(self, [{"done": True, "code": 0}])
        self.kp("decline", "5", "nicht für \"dich\" \\ 🐋", socket_path=daemon.path)
        daemon.thread.join(5)
        self.assertEqual(daemon.raw, b'{"v": 1, "cmd": "decline", "args": ["5", "nicht f\\u00fcr \\"dich\\" \\\\ \\ud83d\\udc0b"], "tty": false}\n')

    def test_no_word_is_help(self):
        daemon = FakeDaemon(self, [{"done": True, "code": 0}])
        self.kp(socket_path=daemon.path)
        daemon.thread.join(5)
        self.assertEqual(daemon.request, {"v": 1, "cmd": "help", "args": [], "tty": False})

    def test_it_exits_with_the_daemons_code(self):
        for code in (1, 2, 3):
            with self.subTest(code=code):
                daemon = FakeDaemon(self, [{"text": "refused m-panda-000009 — approval: signed by Bora's CLI"}, {"done": True, "code": code}])
                result = self.kp("approve", "5", socket_path=daemon.path)
                self.assertEqual((result.returncode, result.stdout.decode()), (code, "refused m-panda-000009 — approval: signed by Bora's CLI\n"))

    def test_a_line_of_neither_kind_is_an_office_newer_than_this_kp(self):
        # KP S5.7 T10: the line says so, with the line to type; nothing after it is read or printed, and kp ends with 4.
        daemon = FakeDaemon(self, [{"text": "a"}, {"beat": 1}, {"text": "b"}, {"done": True, "code": 0}])
        result = self.kp("status", socket_path=daemon.path)
        self.assertEqual((result.returncode, result.stdout, result.stderr.decode()), (4, b"a\n", OLDER + "\n"))

    def test_follow_is_passed_on_and_each_line_is_printed_as_it_comes(self):
        # The daemon writes the second line only once the first has reached the reader: a client that holds its output in
        # a buffer until it ends never shows the first, and the case fails within ten seconds.
        first_seen = threading.Event()
        daemon = FakeDaemon(self, [{"text": "#5"}, first_seen, {"text": "#9"}, {"done": True, "code": 0}])
        child = self.start("inbox", "--follow", socket_path=daemon.path)
        first = readline(child.stdout)
        first_seen.set()
        rest = child.stdout.read()
        self.assertEqual(child.wait(10), 0)
        daemon.thread.join(5)
        self.assertEqual(daemon.request["args"], ["--follow"])
        self.assertEqual((first, rest), (b"#5\n", b"#9\n"))

    def test_check_names_its_logs_by_absolute_path_and_its_options_as_they_are(self):
        daemon = FakeDaemon(self, [{"done": True, "code": 0}])
        folder = tempfile.mkdtemp(prefix="kp-cwd-")
        self.addCleanup(shutil.rmtree, folder, True)
        self.kp("check", "mail/KP/_hand/p0-s0.3.jsonl", "--quiet", "/abs/log.jsonl", "../up.jsonl", socket_path=daemon.path, cwd=folder)
        daemon.thread.join(5)
        real = os.path.realpath(folder)
        self.assertEqual(daemon.request["args"], [os.path.join(real, "mail/KP/_hand/p0-s0.3.jsonl"), "--quiet", "/abs/log.jsonl",
                                                  os.path.join(os.path.dirname(real), "up.jsonl")])

    def test_with_no_daemon_it_says_so_in_one_line_and_exits_4(self):
        missing = Path(tempfile.mkdtemp(prefix="kp-")) / "kp.sock"
        self.addCleanup(shutil.rmtree, missing.parent, True)
        result = self.kp("inbox", socket_path=missing)
        self.assertEqual(result.returncode, 4)
        self.assertEqual(result.stdout, b"")
        self.assertEqual(result.stderr.decode(), f"kp: no daemon answers at {missing} (No such file or directory) — start it with "
                                                 "`just run`, or rehearse a walk with `just rehearse <walk>`\n")

    def test_a_socket_no_daemon_listens_on_is_no_daemon_either(self):
        folder = Path(tempfile.mkdtemp(prefix="kp-"))
        self.addCleanup(shutil.rmtree, folder, True)
        dead = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        dead.bind(str(folder / "kp.sock"))
        dead.close()
        result = self.kp("inbox", socket_path=folder / "kp.sock")
        self.assertEqual(result.returncode, 4)
        self.assertIn(b"(Connection refused)", result.stderr)

    def test_a_connection_that_ends_without_a_code_is_exit_4(self):
        daemon = FakeDaemon(self, [{"text": "half an answer"}])
        result = self.kp("status", socket_path=daemon.path)
        self.assertEqual((result.returncode, result.stdout), (4, b"half an answer\n"))
        self.assertEqual(result.stderr, b"kp: the daemon closed the connection without an answer\n")

    def test_an_interrupt_is_exit_130_and_nothing_more(self):
        never = threading.Event()
        self.addCleanup(never.set)
        daemon = FakeDaemon(self, [{"text": "#5"}, never])
        child = self.start("inbox", "--follow", socket_path=daemon.path)
        self.assertEqual(readline(child.stdout), b"#5\n")
        child.send_signal(signal.SIGINT)
        self.assertEqual(child.wait(10), 130)
        self.assertEqual((child.stdout.read(), child.stderr.read()), (b"", b""))

    def test_a_reader_that_goes_away_is_silence_and_exit_0(self):
        gone = threading.Event()
        daemon = FakeDaemon(self, [{"text": "#1"}, gone, *({"text": f"#{n}"} for n in range(2, 2000)), {"done": True, "code": 1}])
        child = self.start("inbox", socket_path=daemon.path)
        self.assertEqual(readline(child.stdout), b"#1\n")
        child.stdout.close()
        gone.set()
        self.assertEqual(child.wait(10), 0)
        self.assertEqual(child.stderr.read(), b"")

    def test_a_long_answer_is_printed_whole(self):
        many = [{"text": f"line {n}"} for n in range(20000)]
        daemon = FakeDaemon(self, [*many, {"text": "x" * 300000}, {"done": True, "code": 0}])
        result = self.kp("status", "--full", socket_path=daemon.path)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout, ("".join(f"line {n}\n" for n in range(20000)) + "x" * 300000 + "\n").encode())

    def test_an_answer_in_utf8_is_printed_in_utf8(self):
        daemon = FakeDaemon(self, [{"text": "für Bora · ⏳ 🐋"}, '{"text": "roh ü"}\n'.encode(), {"done": True, "code": 0}])
        result = self.kp("status", socket_path=daemon.path)
        self.assertEqual((result.returncode, result.stdout.decode("utf-8")), (0, "für Bora · ⏳ 🐋\nroh ü\n"))

    def test_a_frame_is_printed_as_one_line_of_compact_json_as_received(self):
        # Written raw, so the keys' order and the spaces are the daemon's: the client prints the object under frame,
        # compact, keys in the order received, nothing added; characters past ASCII as they are, control ones escaped.
        frame = (b'{"frame": {"view": {"name": "inbox", "seq": 48211, "title": "inbox \xc2\xb7 2", "shown": [2, 2],'
                 b' "rows": [{"line": "a\\tb \\u00fc \\ud83d\\udc0b \\"q\\" \\\\ \\/", "key": "#4127", "n": null, "ok": true, "f": 2.5}]}}}\n')
        daemon = FakeDaemon(self, [{"text": "before"}, frame, {"done": True, "code": 0}])
        result = self.kp("feed", socket_path=daemon.path)
        self.assertEqual((result.returncode, result.stderr), (0, b""))
        self.assertEqual(result.stdout.decode("utf-8"), "before\n" + '{"view":{"name":"inbox","seq":48211,"title":"inbox · 2","shown":[2,2],'
                         '"rows":[{"line":"a\\tb ü 🐋 \\"q\\" \\\\ /","key":"#4127","n":null,"ok":true,"f":2.5}]}}\n')

    def test_a_kind_of_line_it_does_not_know_ends_it_without_waiting_for_the_rest(self):
        # KP S5.7 T10: an office newer than this kp, in the middle of a feed that would go on for ever — kp does not wait for it.
        never = threading.Event()
        self.addCleanup(never.set)
        daemon = FakeDaemon(self, [{"frame": {"hello": {"feed": 1}}}, {"figure": {"x": 1}}, never, {"done": True, "code": 0}])
        result = self.kp("feed", socket_path=daemon.path)
        self.assertEqual((result.returncode, result.stdout, result.stderr.decode()), (4, b'{"hello":{"feed":1}}\n', OLDER + "\n"))

    def test_without_kp_socket_it_finds_the_socket_in_the_callers_runtime_folder(self):
        runtime = Path(tempfile.mkdtemp(prefix="kp-run-"))
        self.addCleanup(shutil.rmtree, runtime, True)
        daemon = FakeDaemon(self, [{"done": True, "code": 0}], folder=runtime / "keporkak")
        result = self.kp("status", environment={"XDG_RUNTIME_DIR": str(runtime)})
        self.assertEqual(result.returncode, 0, result.stderr)
        daemon.thread.join(5)
        self.assertEqual(daemon.request["cmd"], "status")

    def test_an_empty_kp_socket_is_none(self):
        runtime = Path(tempfile.mkdtemp(prefix="kp-run-"))
        self.addCleanup(shutil.rmtree, runtime, True)
        daemon = FakeDaemon(self, [{"done": True, "code": 0}], folder=runtime / "keporkak")
        result = self.kp("status", environment={"XDG_RUNTIME_DIR": str(runtime), "KP_SOCKET": ""})
        self.assertEqual(result.returncode, 0, result.stderr)


def python_client():
    """scripts/kp loaded as a module, for the branches of its socket path that need another uid than the test's."""
    loader = importlib.machinery.SourceFileLoader("kp_client", str(KP))
    module = importlib.util.module_from_spec(importlib.util.spec_from_loader("kp_client", loader))
    loader.exec_module(module)
    return module


class TheKpClient(ClientCases, unittest.TestCase):
    """scripts/kp, the fall-back and the client of a machine with no linked program."""
    client = KP

    def test_kp_imports_nothing_outside_the_standard_library(self):
        tree = ast.parse(KP.read_text())
        modules = {alias.name.split(".")[0] for node in ast.walk(tree) if isinstance(node, ast.Import) for alias in node.names}
        modules |= {node.module.split(".")[0] for node in ast.walk(tree) if isinstance(node, ast.ImportFrom)}
        self.assertEqual(sorted(modules - set(sys.stdlib_module_names)), [])
        # S5.7: pwd, subprocess, threading and time for kp start and the input's end — the standard library still.
        self.assertEqual(sorted(modules), ["json", "os", "pwd", "socket", "subprocess", "sys", "threading", "time"])

    def test_kp_is_one_executable_file_that_runs_the_systems_python_in_isolated_mode(self):
        self.assertEqual(KP.read_text().splitlines()[0], "#!/usr/bin/python3 -I")
        self.assertTrue(KP.stat().st_mode & stat.S_IXUSR)

    def test_its_socket_path_branch_by_branch_as_kp_clis_spec_has_them(self):
        """The same cases as kp-cli's TheSocketPathSpec: the one place the two clients could differ silently."""
        client = python_client()
        cases = [
            (1000, {"KP_SOCKET": "/tmp/x/kp.sock", "XDG_RUNTIME_DIR": "/run/user/1000"}, "/tmp/x/kp.sock"),
            (0, {"KP_SOCKET": "/tmp/x/kp.sock", "SUDO_UID": "1000"}, "/tmp/x/kp.sock"),
            (1000, {"KP_SOCKET": "", "XDG_RUNTIME_DIR": "/run/user/1000"}, "/run/user/1000/keporkak/kp.sock"),
            (1000, {"XDG_RUNTIME_DIR": "/tmp/run"}, "/tmp/run/keporkak/kp.sock"),
            (1000, {"XDG_RUNTIME_DIR": "/tmp/run/"}, "/tmp/run/keporkak/kp.sock"),
            (1000, {}, "/run/user/1000/keporkak/kp.sock"),
            (1000, {"XDG_RUNTIME_DIR": ""}, "/run/user/1000/keporkak/kp.sock"),
            (0, {"SUDO_UID": "1000", "XDG_RUNTIME_DIR": "/run/user/0"}, "/run/user/1000/keporkak/kp.sock"),
            (0, {"SUDO_UID": "1000"}, "/run/user/1000/keporkak/kp.sock"),
            (0, {"SUDO_UID": "01000", "XDG_RUNTIME_DIR": "/run/user/0"}, "/run/user/1000/keporkak/kp.sock"),
            (0, {"SUDO_UID": "0", "XDG_RUNTIME_DIR": "/run/user/0"}, "/run/user/0/keporkak/kp.sock"),
            (1000, {"SUDO_UID": "1001", "XDG_RUNTIME_DIR": "/tmp/run"}, "/tmp/run/keporkak/kp.sock"),
            (0, {"SUDO_UID": "bora", "XDG_RUNTIME_DIR": "/run/user/0"}, "/run/user/0/keporkak/kp.sock"),
            (0, {"SUDO_UID": "", "XDG_RUNTIME_DIR": "/run/user/0"}, "/run/user/0/keporkak/kp.sock"),
            (0, {"SUDO_UID": "-1"}, "/run/user/0/keporkak/kp.sock"),
        ]
        for uid, environment, expected in cases:
            with self.subTest(uid=uid, environment=environment), mock.patch.dict(os.environ, environment, clear=True), \
                    mock.patch("os.getuid", return_value=uid):
                self.assertEqual(client.socket_path(), expected)


if __name__ == "__main__":
    unittest.main()
