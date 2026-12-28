"""KP/P4/S4.4 T8 — `just board [office]`, Bora's way in from the Mac (contracts.md §13, Amendment 117).

The seam: the recipe as Bora runs it, with `ssh` and `open` stand-ins first on PATH. The stand-in `ssh` records what it was
asked and answers HTTP on the port it was asked to forward, as the forward would; the stand-in `open` records the address
it was given and ends the forward. A pool of the test's names the office and its `listen.board` (KP_POOL), on a port the
system gives. No case waits on a clock: each waits on the recipe's own end.
"""
import http.server
import importlib.util
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import tempfile
import textwrap
import threading
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]

SSH = textwrap.dedent("""\
    #!/usr/bin/env python3
    import http.server, os, sys
    from pathlib import Path
    here = Path(os.environ["STUBS"])
    (here / "ssh.args").write_text("\\n".join(sys.argv[1:]) + "\\n")
    port = int(sys.argv[sys.argv.index("-L") + 1].split(":")[1])
    class Page(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(200); self.end_headers(); self.wfile.write(b"<html>the board</html>")
        def log_message(self, *args):
            pass
    server = http.server.HTTPServer(("127.0.0.1", port), Page)
    server.timeout = 0.2
    while not (here / "opened").exists():
        server.handle_request()
    """)

OPEN = textwrap.dedent("""\
    #!/bin/sh
    printf '%s\\n' "$1" > "$STUBS/opened"
    """)


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class JustBoard(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(self.temp.cleanup)
        base = Path(self.temp.name)
        self.stubs = base / "stubs"
        self.stubs.mkdir()
        for name, text in (("ssh", SSH), ("open", OPEN)):
            (self.stubs / name).write_text(text)
            (self.stubs / name).chmod(0o755)
        self.port = free_port()
        pool = base / "pool"
        pool.mkdir()
        (pool / "offices.yaml").write_text(textwrap.dedent(f"""\
            version: 1
            offices:
              other:
                listen: {{mcp: "127.0.0.1:1", board: "127.0.0.1:2"}}
              mac-test:
                os: linux
                listen: {{mcp: "127.0.0.1:{self.port - 1 if self.port > 1 else 1}", board: "127.0.0.1:{self.port}"}}
            """))
        self.env = dict(os.environ, PATH=f"{self.stubs}:{os.environ['PATH']}", STUBS=str(self.stubs), KP_POOL=str(pool))

    def board(self, *args):
        return subprocess.run([shutil.which("just"), "board", *args], cwd=ROOT, env=self.env, text=True, capture_output=True, timeout=120)

    def test_it_forwards_the_offices_listen_board_and_opens_the_browser_on_it_and_says_how_to_end_it(self):
        ran = self.board("mac-test")
        self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)
        asked = (self.stubs / "ssh.args").read_text().split()
        self.assertEqual(asked, ["-N", "-o", "ExitOnForwardFailure=yes", "-L", f"127.0.0.1:{self.port}:127.0.0.1:{self.port}", "mac-test"])
        self.assertEqual((self.stubs / "opened").read_text().strip(), f"http://127.0.0.1:{self.port}/")
        self.assertIn("Ctrl-C ends", ran.stdout)

    def test_an_office_the_pool_does_not_name_is_said_and_nothing_is_forwarded(self):
        ran = self.board("nowhere")
        self.assertEqual(ran.returncode, 2)
        self.assertIn("gives office nowhere no listen.board", ran.stderr)
        self.assertFalse((self.stubs / "ssh.args").exists())

    # S6.2 T1 (#209): on a copy of the repository's pool whose every office's listen.board is a port the system gave — no port
    # a host may use, so a dsk seat with the live board on 127.0.0.1:7712 runs it too, and nothing of it reaches 7712. dsk's
    # port differs from every other office's: a recipe that read another office's, or no pool, forwards another port.
    def test_the_office_is_dsk_unless_given_and_its_port_is_the_pools(self):
        pool = Path(self.temp.name) / "the-repositorys-pool"
        shutil.copytree(ROOT / "pool", pool)
        offices = pool / "offices.yaml"
        ports, office, lines = {}, None, []
        for line in offices.read_text().splitlines(keepends=True):
            named = re.match(r"^  ([A-Za-z0-9_-]+):", line)
            office = named.group(1) if named else office
            listen = re.match(r'^(    listen: .*board: "127\.0\.0\.1:)([0-9]+)(".*)$', line, re.S)
            if listen:
                ports[office] = next(p for p in iter(free_port, None) if p not in ports.values() and p != 7712)
                line = f"{listen.group(1)}{ports[office]}{listen.group(3)}"
            lines.append(line)
        offices.write_text("".join(lines))
        self.assertIn("dsk", ports, "the repository's pool gives dsk no listen.board")
        port = ports["dsk"]
        env = dict(self.env, KP_POOL=str(pool))
        (self.stubs / "ssh").write_text("#!/bin/sh\nprintf '%s\\n' \"$@\" > \"$STUBS/ssh.args\"\nexit 255\n")
        ran = subprocess.run([shutil.which("just"), "board"], cwd=ROOT, env=env, text=True, capture_output=True, timeout=120)
        self.assertEqual(ran.returncode, 1, ran.stdout + ran.stderr)
        self.assertEqual((self.stubs / "ssh.args").read_text().split()[-2:], [f"127.0.0.1:{port}:127.0.0.1:{port}", "dsk"])
        self.assertIn("ssh dsk ended before the board answered", ran.stderr)


_check = importlib.util.spec_from_file_location("office_check_board", ROOT / "scripts/office-check.py")
office_check = importlib.util.module_from_spec(_check)
_check.loader.exec_module(office_check)


class TheOfficeChecksBoard(unittest.TestCase):
    """The office check's line (T8): the board answers on listen.board, and its page shows the log's seq or a later one. A page
    is served by the test on a port the system gives; `kp status` is what the test says it prints."""

    def page(self, seq):
        body = f'<!DOCTYPE html><html><head><meta name="kp-seq" content="{seq}"></head></html>'.encode()
        class Page(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                self.send_response(200); self.end_headers(); self.wfile.write(body)
            def log_message(self, *args):
                pass
        server = http.server.HTTPServer(("127.0.0.1", 0), Page)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return f"127.0.0.1:{server.server_address[1]}"

    def line(self, status, listen, kp="/usr/local/bin/kp"):
        report = office_check.Report()
        with mock.patch.object(office_check.shutil, "which", lambda name, **_: kp if name == "kp" else None), \
                mock.patch.object(office_check, "query", lambda command, environment=None: status):
            office_check.check_board(report, {"listen": {"board": listen}}, tries=2, wait=0)
        return report.lines

    def test_a_board_that_answers_with_the_logs_seq_or_later_is_ok(self):
        listen = self.page(42)
        self.assertEqual(self.line(["office dsk · rules abc · log at seq 42", f"board: served on {listen}, from /x"], listen),
                         [f"ok     the board answers, its page no older than the log: http://{listen}/ shows the log at seq 42; kp status read seq 42"])

    def test_a_page_older_than_the_log_is_to_do(self):
        listen = self.page(41)
        [line] = self.line(["office dsk · rules abc · log at seq 42", f"board: served on {listen}, from /x"], listen)
        self.assertTrue(line.startswith(f"to do  the board answers, its page no older than the log: http://{listen}/ shows seq 41, the log is at seq 42"), line)

    def test_a_board_kp_status_says_is_not_served_is_to_do_with_what_it_says(self):
        [line] = self.line(["office dsk · rules abc · log at seq 42", "board: not served — 127.0.0.1:7712: BindException: Address already in use"], "127.0.0.1:7712")
        self.assertIn("board: not served — 127.0.0.1:7712: BindException", line)
        self.assertTrue(line.startswith("to do"))

    def test_a_daemon_that_does_not_answer_is_to_do_and_no_kp_says_nothing(self):
        [line] = self.line(None, "127.0.0.1:7712")
        self.assertIn("kp status does not answer: just run", line)
        self.assertEqual(self.line(None, "127.0.0.1:7712", kp=None), [])


if __name__ == "__main__":
    unittest.main()
