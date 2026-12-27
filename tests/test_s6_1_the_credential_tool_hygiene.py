"""KP/P6/S6.1 — R-1: the credential tool's hygiene (contracts.md §12 "For S4.3", Amendment 110; "For S6.1", Amendment 125;
D-470; issues #165, #166, #167, #168).

The seam is S4.3's: the tool run as a QA seat runs it, in the Keporkak tree and the repository of S4.3's `Office`, with the
faked cluster tool first on its PATH and a token endpoint on loopback. Here the tool is started as a process the test
holds — its streams, its signals, its time — and the endpoints are the test's own: one that answers a token, at once or
late, one that drips its answer, one that redirects to a second that would answer a token. No case reaches beyond loopback, and no case waits on the
machine's speed: each has its own limit, LIMIT, and fails by it.
"""
import contextlib
import errno
import http.server
import json
import os
import pathlib
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest

from test_s4_3_kp_cred_and_just_as import CLIENT_SECRET, TARGET, TOKEN, Office, forms_of, load_tool

# How long a case waits for the tool before it fails: far beyond what a passing run takes (about a second).
LIMIT = 20
# The token limit the tool is given in (b), and how far past it the tool may end.
LOWERED = 1
MARGIN = 1.5
# More than a pipe holds (64 KiB on Linux), and more than the tool's chunks.
BIG = 1 << 20


class Server:
    """A loopback server whose every request [answer] answers — given the handler — and is kept, method and path."""

    def __init__(self, answer):
        self.requests = []
        outer = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def ask(self):
                outer.requests.append((self.command, self.path))
                length = int(self.headers.get("Content-Length") or 0)
                if length:
                    self.rfile.read(length)
                try:
                    answer(self)
                except OSError:
                    pass

            do_GET = do_POST = do_PUT = do_HEAD = ask

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.daemon_threads = True
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}/realms/qa/protocol/openid-connect/token"
        # A short poll: shutting the server down waits for it, and a case shuts several.
        threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()


def token_answer(handler):
    data = json.dumps({"access_token": TOKEN, "token_type": "Bearer", "expires_in": 60}).encode()
    handler.send_response(200)
    handler.send_header("Content-Type", "application/json")
    handler.send_header("Content-Length", str(len(data)))
    handler.end_headers()
    handler.wfile.write(data)


def slow(handler):
    """The token, three seconds late."""
    time.sleep(3)
    token_answer(handler)


def dripping(handler):
    """The headers at once, then the body one byte every 0.4 s — a hundred seconds of it, far past every limit."""
    data = json.dumps({"access_token": TOKEN, "pad": "x" * 200}).encode()
    handler.send_response(200)
    handler.send_header("Content-Type", "application/json")
    handler.send_header("Content-Length", str(len(data)))
    handler.end_headers()
    handler.wfile.flush()
    for byte in data:
        handler.wfile.write(bytes([byte]))
        handler.wfile.flush()
        time.sleep(0.4)


def redirecting(status, where):
    def answer(handler):
        handler.send_response(status)
        handler.send_header("Location", where)
        handler.send_header("Content-Length", "0")
        handler.end_headers()
    return answer


# Run in the tool's place where its limit is lowered: the tool loaded from its path, TOKEN_LIMIT set, its main called.
LOWERED_RUN = r"""
import importlib.machinery, importlib.util, os, sys
loader = importlib.machinery.SourceFileLoader("kp_cred_tool", sys.argv[1])
tool = importlib.util.module_from_spec(importlib.util.spec_from_loader("kp_cred_tool", loader))
loader.exec_module(tool)
tool.TOKEN_LIMIT = int(sys.argv[2])
sys.exit(tool.main(sys.argv[3:], dict(os.environ)))
"""

# (a): a first line on the stream the test closes, more than a pipe holds after it, the token on the other stream; exit 4.
FLOOD = r"""
import os, sys
closed, other = (sys.stdout, sys.stderr) if sys.argv[1] == "stdout" else (sys.stderr, sys.stdout)
closed.buffer.write(b"first\n")
closed.flush()
closed.buffer.write(b"y" * int(sys.argv[2]) + b"\n")
closed.flush()
other.buffer.write(b"token: " + os.environ["TTR_BEARER"].encode() + b"\n")
other.flush()
sys.exit(4)
"""

# (d): a command that, its handlers set, writes the file argv[1] — it says it is ready there, not on a stream: the mask holds
# a stream's last bytes back until more come or it ends — and on SIGINT, SIGTERM or SIGHUP prints the token and the signal's
# number, exit 3.
TRAPPING = r"""
import os, signal, sys, time
def caught(number, frame):
    print("caught %d: %s" % (number, os.environ["TTR_BEARER"]), flush=True)
    sys.exit(3)
for number in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
    signal.signal(number, caught)
open(sys.argv[1], "w").close()
time.sleep(LIMIT)
sys.exit(9)
""".replace("LIMIT", str(LIMIT))


class TheCredentialToolsHygieneTest(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp(prefix="kp-cred-hygiene-"))
        self.servers = []
        # The token endpoint the identity names unless a case declares another: it answers as [plan] does.
        self.plan = token_answer
        self.endpoint = self.server(lambda handler: self.plan(handler))
        self.office = Office(self.folder, self.endpoint)

    def tearDown(self):
        for server in self.servers:
            server.close()
        shutil.rmtree(self.folder, ignore_errors=True)

    def server(self, answer):
        server = Server(answer)
        self.servers.append(server)
        return server

    def command(self, *command, lowered=None):
        tool = str(self.office.keporkak / "tools" / "kp-cred")
        words = ["run", f"qa-sales@{TARGET}", "--", *command]
        return [sys.executable, "-c", LOWERED_RUN, tool, str(lowered), *words] if lowered else [tool, *words]

    def start(self, *command, environment=None, **options):
        """The tool started, its streams the test's pipes; killed with its command when the case ends."""
        process = subprocess.Popen(self.command(*command, **options), stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                   stderr=subprocess.PIPE, env=environment or self.office.environment(), cwd=self.office.repo)
        self.addCleanup(self.ended, process)
        return process

    @staticmethod
    def ended(process):
        if process.poll() is None:
            process.kill()
        process.wait()
        for stream in (process.stdout, process.stderr):
            if stream and not stream.closed:
                stream.close()

    def finished(self, process, *streams):
        """The tool's exit code, and what [streams] held at its end; the case fails if it does not end within LIMIT."""
        read = {stream: [] for stream in streams}
        readers = [threading.Thread(target=lambda s=stream: read[s].append(s.read()), daemon=True) for stream in streams]
        for reader in readers:
            reader.start()
        try:
            code = process.wait(timeout=LIMIT)
        except subprocess.TimeoutExpired:
            self.fail(f"the tool did not end within {LIMIT} s")
        for reader in readers:
            reader.join(LIMIT)
        return code, [b"".join(read[stream]).decode(errors="replace") for stream in streams]

    def wait_for(self, holds, what):
        """Waits until [holds] does; the case fails, saying [what], if it does not within LIMIT."""
        deadline = time.monotonic() + LIMIT
        while not holds():
            self.assertLess(time.monotonic(), deadline, what)
            time.sleep(0.02)

    def assertNoValue(self, text):
        for value in (TOKEN, CLIENT_SECRET):
            for form in forms_of(value):
                self.assertNotIn(form, text)

    # (a), (e) — #165: the copying survives a closed stream; the mask holds on the stream that stays open
    def test_a_closed_stdout_does_not_hang_the_run_and_the_open_stream_is_still_masked(self):
        process = self.start(sys.executable, "-c", FLOOD, "stdout", str(BIG))
        self.assertEqual(process.stdout.readline(), b"first\n")
        process.stdout.close()
        code, (err,) = self.finished(process, process.stderr)
        self.assertEqual(code, 4, err[-2000:])
        self.assertIn("token: ***\n", err)
        self.assertNotIn("Traceback", err)
        self.assertNoValue(err)

    def test_a_closed_stderr_does_not_hang_the_run_and_the_open_stream_is_still_masked(self):
        process = self.start(sys.executable, "-c", FLOOD, "stderr", str(BIG))
        self.assertEqual(process.stderr.readline(), b"first\n")
        process.stderr.close()
        code, (out,) = self.finished(process, process.stdout)
        self.assertEqual(code, 4, out[-2000:])
        self.assertEqual(out, "token: ***\n")

    # (b) — #166: one limit for the whole answer
    def test_an_endpoint_that_drips_its_answer_fails_at_the_limit_and_the_tool_ends(self):
        drip = self.server(dripping)
        self.office.declare({"qa-sales": self.office.identity(token_endpoint=drip.url)})
        began = time.monotonic()
        process = self.start("echo", "ran the command", lowered=LOWERED)
        code, (out, err) = self.finished(process, process.stdout, process.stderr)
        took = time.monotonic() - began
        self.assertEqual(code, 1, err)
        self.assertIn(f"kp-cred: the token endpoint {drip.url} did not answer within {LOWERED} s", err.splitlines())
        self.assertNotIn("ran the command", out)
        self.assertLess(took, LOWERED + MARGIN, "the tool ended after its limit")
        self.assertGreaterEqual(took, LOWERED * 0.9, "the tool ended before its limit")
        self.assertEqual(len(drip.requests), 1)
        self.assertNoValue(out + err)

    # (c) — #167: no redirect is followed, and the client's secret is not resent
    def test_a_redirect_from_the_endpoint_is_a_failure_naming_its_status_and_its_target_is_never_asked(self):
        for status in (301, 302, 303, 307, 308):
            with self.subTest(status=status):
                second = self.server(token_answer)
                first = self.server(redirecting(status, second.url))
                self.office.declare({"qa-sales": self.office.identity(token_endpoint=first.url)})
                ran = subprocess.run(self.command("echo", "ran the command"), capture_output=True, env=self.office.environment(),
                                     cwd=self.office.repo, timeout=LIMIT)
                err = ran.stderr.decode()
                self.assertEqual(ran.returncode, 1, err)
                self.assertIn(f"kp-cred: the token endpoint answered {status}", err.splitlines())
                self.assertNotIn(b"ran the command", ran.stdout)
                self.assertEqual(first.requests, [("POST", "/realms/qa/protocol/openid-connect/token")])
                self.assertEqual(second.requests, [])
                self.assertNoValue(ran.stdout.decode() + err)

    def test_the_proxy_variables_do_not_route_the_token_request(self):
        # The brief of #167: with a proxy named in the environment, the request still reaches the endpoint, and only it.
        with socket.socket() as unused:
            unused.bind(("127.0.0.1", 0))
            proxy = f"http://127.0.0.1:{unused.getsockname()[1]}"
        environment = {**self.office.environment(), "http_proxy": proxy, "https_proxy": proxy, "HTTP_PROXY": proxy, "HTTPS_PROXY": proxy}
        ran = subprocess.run(self.command("echo", "ran the command"), capture_output=True, env=environment, cwd=self.office.repo, timeout=LIMIT)
        self.assertEqual(ran.returncode, 0, ran.stderr)
        self.assertEqual(ran.stdout, b"ran the command\n")
        self.assertEqual(self.endpoint.requests, [("POST", "/realms/qa/protocol/openid-connect/token")])

    # (d) — #168: SIGINT is the command's, as SIGTERM and SIGHUP are
    def test_sigint_sigterm_and_sighup_are_the_commands_and_the_tool_ends_with_its_code(self):
        for number in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
            with self.subTest(signal=number.name):
                ready = self.folder / f"ready-{number.name}"
                process = self.start(sys.executable, "-c", TRAPPING, str(ready))
                self.wait_for(ready.exists, "the command was never ready")
                process.send_signal(number)
                code, (out, err) = self.finished(process, process.stdout, process.stderr)
                self.assertEqual(code, 3, err)
                self.assertEqual(out, f"caught {int(number)}: ***\n")
                self.assertNotIn("Traceback", err)
                self.assertNoValue(out + err)

    def test_sigint_to_a_command_that_does_not_trap_it_ends_the_tool_with_130(self):
        ready = self.folder / "ready"
        process = self.start("sh", "-c", f"touch '{ready}'; exec sleep {LIMIT}")
        self.wait_for(ready.exists, "the command was never ready")
        process.send_signal(signal.SIGINT)
        code, (err,) = self.finished(process, process.stderr)
        self.assertEqual(code, 128 + signal.SIGINT, err)
        self.assertNotIn("Traceback", err)

    def test_sigint_before_the_command_is_started_ends_the_tool_without_starting_it(self):
        self.plan = slow
        process = self.start("echo", "ran the command")
        self.wait_for(lambda: self.endpoint.requests, "the token was never asked for")
        process.send_signal(signal.SIGINT)
        code, (out, err) = self.finished(process, process.stdout, process.stderr)
        self.assertEqual(code, 128 + signal.SIGINT, err)
        self.assertNotIn("ran the command", out)
        self.assertNotIn("Traceback", err)
        self.assertNoValue(out + err)

    def test_sigint_after_the_command_has_ended_leaves_its_code(self):
        # The command ends at once with 5; a child it leaves behind holds its streams a second more, so the tool still
        # runs, copying, when the signal comes. The command has ended when it is a zombie its parent has not reaped.
        pid_file = self.folder / "pid"
        process = self.start("sh", "-c", f"echo $$ > '{pid_file}'; (sleep 1; echo late) & exit 5")
        self.wait_for(lambda: pid_file.exists() and pid_file.read_text().endswith("\n") and state(int(pid_file.read_text())) in ("Z", None),
                      "the command did not end")
        process.send_signal(signal.SIGINT)
        code, (out, err) = self.finished(process, process.stdout, process.stderr)
        self.assertEqual(code, 5, err)
        self.assertEqual(out, "late\n")
        self.assertNotIn("Traceback", err)


    def test_sigint_while_the_command_is_being_started_is_held_and_then_the_commands(self):
        # The window between "start the command" and "it runs": the tool, loaded here, is given a Popen that sends this
        # process SIGINT as it is called — the handler runs there, before the command exists — then starts the command.
        tool = load_tool(self.office.keporkak / "tools" / "kp-cred")
        real, started, handler = tool.subprocess.Popen, [], signal.getsignal(signal.SIGINT)

        def popen(*args, **options):
            os.kill(os.getpid(), signal.SIGINT)
            started.append(args[0])
            return real(*args, **options)

        tool.subprocess = type("Subprocess", (), {"Popen": staticmethod(popen), "PIPE": subprocess.PIPE, "run": subprocess.run,
                                                  "TimeoutExpired": subprocess.TimeoutExpired})
        with contextlib.chdir(self.office.repo):
            code = tool.main(["run", f"qa-sales@{TARGET}", "--", "sleep", str(LIMIT)], self.office.environment())
        self.assertEqual(started, [["sleep", str(LIMIT)]])
        self.assertEqual(code, 128 + signal.SIGINT)
        self.assertIs(signal.getsignal(signal.SIGINT), handler)  # put back as it was


class TheEdgesInsideTheToolTest(unittest.TestCase):
    """The two edges no run of the tool reaches on purpose, at the tool's own seams: `pump` given a target that fails
    otherwise than closed, and `Forward` given a signal while the command is being started."""

    def setUp(self):
        self.tool = load_tool()

    def source(self, data):
        read, write = os.pipe()
        os.write(write, data)
        os.close(write)
        return os.fdopen(read, "rb")

    def test_a_closed_target_is_drained_and_any_other_failure_of_a_write_ends_the_copying(self):
        same = lambda part: part or b""
        read, write = os.pipe()
        os.close(read)
        with self.source(b"x" * 60000) as source:  # under what a pipe holds: written before it is read
            self.tool.pump(source, write, same)  # EPIPE: read to the end, nothing raised
            self.assertEqual(source.read(), b"")
        os.close(write)
        with self.source(b"x" * 10) as source:
            self.tool.pump(source, write, same)  # EBADF: the descriptor is closed
        full = os.open("/dev/full", os.O_WRONLY)
        try:
            with self.source(b"x" * 10) as source, self.assertRaises(OSError) as raised:
                self.tool.pump(source, full, same)
            self.assertEqual(raised.exception.errno, errno.ENOSPC)
        finally:
            os.close(full)

    def test_past_the_limit_the_cut_answer_the_shut_socket_lets_through_is_not_read(self):
        # The order at the limit made sure: the asking thread answers only once its socket is shut, and the shutting waits
        # until it has — the answer is there, cut, before the tool decides. It is still the limit's failure.
        self.tool.TOKEN_LIMIT = 1
        shut, asking = threading.Event(), []

        class Socket:
            def shutdown(self, how):
                shut.set()
                asking[0].join(LIMIT)

        def asked(request, sockets):
            asking.append(threading.current_thread())
            sockets.append(Socket())
            shut.wait(LIMIT)
            return "answered", 200, b'{"access_tok'

        self.tool.asked = asked
        url = "http://127.0.0.1:9/token"
        with self.assertRaises(self.tool.Failed) as failed:
            self.tool.minted("qa-sales", {"token_endpoint": url, "client_id": "qa-sales"}, "made-up")
        self.assertEqual(str(failed.exception), f"the token endpoint {url} did not answer within 1 s")

    def test_a_signal_while_the_command_is_being_started_is_held_and_sent_on_once_it_runs(self):
        class Child:
            def __init__(self):
                self.got = []

            def send_signal(self, number):
                self.got.append(number)

        before = self.tool.Forward()
        with self.assertRaises(self.tool.Interrupted) as raised:
            before(signal.SIGTERM, None)
        self.assertEqual(raised.exception.number, signal.SIGTERM)
        forward, child = self.tool.Forward(), Child()
        forward.starting = True
        forward(signal.SIGINT, None)
        self.assertEqual(child.got, [])
        forward.started(child)
        forward(signal.SIGHUP, None)
        self.assertEqual(child.got, [signal.SIGINT, signal.SIGHUP])


def state(pid):
    """A process's state as /proc says it — `Z` for a zombie — or None when it is gone."""
    try:
        return pathlib.Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()[0]
    except (OSError, IndexError):
        return None


if __name__ == "__main__":
    unittest.main()
