"""KP/P4/S4.3 — `tools/kp-cred` and `just as`, on fakes (contracts.md §12 "For S4.3", Amendment 110; D-37, D-288, D-290).

The seam: the tool run as a QA seat runs it — by its path, with the faked cluster tool of `tests/fakes/` first on its PATH
and `KP_LIVE_TARGET` set — in a repository that declares its identities. The tool is copied into a Keporkak tree of the
test's own, beside a profile that names the declarations' path and a pool whose office — this host's short name, as the
daemon takes it — names the live targets. The token endpoint is one the spec serves on loopback. No case reaches a
network beyond loopback, a real Secret or a kubeconfig of the machine's; the tool never reads one.

What the token endpoint answers: a 200 with `access_token`, `token_type`, `expires_in` and `scope` is the form of
Keycloak's own documentation (server_admin, "Using a service account"). A 401 whose body is
`{"error": "unauthorized_client", "error_description": "Invalid client or Invalid client credentials"}` is assumed — what
Keycloak answers a wrong secret with, not written in its documentation; the tool reads no more of it than the status
and the word in `error`. A 200 without `access_token` and an answer after the limit are made up: no realm answers so
on purpose.
"""
import base64
import contextlib
import http.server
import importlib.machinery
import importlib.util
import io
import json
import os
import pathlib
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import urllib.parse

import yaml

ROOT = pathlib.Path(__file__).resolve().parents[1]
TOOL = ROOT / "tools" / "kp-cred"
FAKE = ROOT / "tests" / "fakes" / "kubectl"
TARGET = "bp-dsk"
OFFICE = socket.gethostname().split(".")[0]
# `?>~` near its start: the secret's base64 holds `+` or `/` at each alignment, so its URL-safe form is another text.
CLIENT_SECRET = "made?>~up-client-secret-0f3a9c71b2"
TOKEN = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJxYS1zYWxlcyJ9.c2lnbmF0dXJlLW1hZGUtdXAtZm9yLWEtc3BlYw"
DECLARED = "qa/identities.yaml"


class Endpoint:
    """A token endpoint on loopback: answers as [plan] says — `ok`, `401`, `no-token`, `slow` — and keeps each request's
    form."""

    def __init__(self):
        self.plan, self.forms = "ok", []
        outer = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                length = int(self.headers.get("Content-Length") or 0)
                form = urllib.parse.parse_qs(self.rfile.read(length).decode())
                outer.forms.append({key: values[0] for key, values in form.items()})
                if outer.plan == "slow":
                    time.sleep(3)
                if outer.plan == "401":
                    self.answer(401, {"error": "unauthorized_client", "error_description": "Invalid client or Invalid client credentials"})
                elif outer.plan == "no-token":
                    self.answer(200, {"token_type": "Bearer", "expires_in": 60})
                elif form.get("client_secret") == [CLIENT_SECRET] and form.get("grant_type") == ["client_credentials"]:
                    self.answer(200, {"access_token": TOKEN, "token_type": "Bearer", "expires_in": 60, "scope": "profile"})
                else:
                    self.answer(400, {"error": "invalid_request"})

            def answer(self, status, body):
                data = json.dumps(body).encode()
                try:
                    self.send_response(status)
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(data)))
                    self.end_headers()
                    self.wfile.write(data)
                except OSError:
                    pass

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.daemon_threads = True
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}/realms/qa/protocol/openid-connect/token"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()


class Office:
    """A Keporkak tree with the tool, a profile and a pool; a repository under test; the faked cluster tool and its world."""

    def __init__(self, folder: pathlib.Path, endpoint: Endpoint):
        self.folder, self.endpoint = folder, endpoint
        self.keporkak = folder / "keporkak"
        (self.keporkak / "tools").mkdir(parents=True)
        shutil.copy(TOOL, self.keporkak / "tools" / "kp-cred")
        (self.keporkak / "tools" / "kp-cred").chmod(0o755)
        # The tool reads YAML; where the interpreter on the PATH has no PyYAML, it runs under Keporkak's own: this test's.
        (self.keporkak / "build").mkdir()
        (self.keporkak / "build" / "python").symlink_to(pathlib.Path(sys.prefix))
        (self.keporkak / "docs" / "profiles").mkdir(parents=True)
        self.profile(DECLARED)
        (self.keporkak / "docs" / "profiles" / "keporkak.md").write_text("---\neffort: KP\ndefault_branch: master\n---\n# none\n")
        (self.keporkak / "pool").mkdir()
        (self.keporkak / "pool" / "offices.yaml").write_text(yaml.safe_dump({"version": 1, "offices": {OFFICE: {"live_targets": [TARGET, "bp-other"]}}}))
        self.bin = folder / "bin"
        self.bin.mkdir()
        shutil.copy(FAKE, self.bin / FAKE.name)
        (self.bin / FAKE.name).chmod(0o755)
        self.world(secrets={"qa/qa-sales-client": {"client-secret": CLIENT_SECRET}})
        self.repo = folder / "repo"
        self.repo.mkdir()
        subprocess.run(["git", "init", "--quiet", str(self.repo)], check=True)
        self.declare()

    def profile(self, path):
        text = "---\neffort: TT\ndefault_branch: main\n" + (f"identities: {path}\n" if path else "") + "---\n# a repository under test\n"
        (self.keporkak / "docs" / "profiles" / "tester.md").write_text(text)

    def identity(self, **changes):
        entry = {"roles": ["sales", "approver"], "target": TARGET, "token_endpoint": self.endpoint.url, "client_id": "qa-sales",
                 "secret": {"namespace": "qa", "name": "qa-sales-client", "key": "client-secret"}}
        entry.update(changes)
        return {key: value for key, value in entry.items() if value is not None}

    def declare(self, identities=None, **top):
        document = {"version": 1, "identities": {"qa-sales": self.identity()} if identities is None else identities, **top}
        path = self.repo / DECLARED
        path.parent.mkdir(exist_ok=True)
        path.write_text(yaml.safe_dump(document))

    def world(self, **state):
        """The fake's world: each Secret `<namespace>/<name>` with its data in plain words, base64-encoded here."""
        secrets = {name: {"data": {key: base64.b64encode(value.encode()).decode() for key, value in data.items()}}
                   for name, data in state.pop("secrets", {}).items()}
        (self.bin / "state.json").write_text(json.dumps({"namespaces": {}, "secrets": secrets, **state}))

    def calls(self):
        record = self.bin / "calls.jsonl"
        return [json.loads(line)["args"] for line in record.read_text().splitlines()] if record.exists() else []

    def environment(self, target=TARGET):
        env = {"PATH": f"{self.bin}{os.pathsep}{os.environ.get('PATH', '')}", "LANG": "C.UTF-8", "HOME": str(self.folder)}
        if target is not None:
            env["KP_LIVE_TARGET"] = target
        return env

    def run(self, *args, target=TARGET, cwd=None, python=None):
        command = ([python, "-S", "-I"] if python else []) + [str(self.keporkak / "tools" / "kp-cred"), *args]
        return subprocess.run(command, capture_output=True, env=self.environment(target), timeout=60, cwd=cwd or self.repo)


# A command that prints the token and the client's secret in every form T3 names, on both streams.
PRINTER = r"""
import base64, os, sys, time
token = os.environ["TTR_BEARER"]
secret = sys.argv[1]
for stream in (sys.stdout, sys.stderr):
    out = stream.buffer
    out.write(b"whole: " + token.encode() + b"\n")
    out.write(b"secret: " + secret.encode() + b"\n")
    out.write(b"base64: " + base64.b64encode(token.encode()) + b"\n")
    out.write(b"basic: " + base64.b64encode(("qa-sales:" + secret).encode()) + b"\n")
    out.write(b"bearer: " + base64.b64encode(("Bearer " + token).encode()) + b"\n")
    out.write(b"urlsafe: " + base64.urlsafe_b64encode(("x" + secret).encode()) + b"\n")
    for value in (token, secret):
        for at in range(3):
            raw = b"x" * at + value.encode()
            out.write(b"aligned %d: " % at + base64.b64encode(raw) + b"\n")
            out.write(b"aligned urlsafe %d: " % at + base64.urlsafe_b64encode(raw) + b"\n")
    out.write(b"split: " + token[:20].encode())
    out.flush()
    time.sleep(0.2)
    out.write(token[20:].encode() + b" end\n")
    out.flush()
    long = b"a" * 4090 + token.encode() + b"b" * 70000 + secret.encode() + b"c" * 10
    out.write(b"long: " + long + b"\n")
    out.flush()
print("done", flush=True)
"""


def forms_of(value: str) -> list:
    """What no output may hold: the value, and its base64 at each of the three alignments, enough of it to be the value's,
    in the standard alphabet and the URL-safe one."""
    raw = value.encode()
    found = [value]
    for at in range(3):
        text = base64.b64encode(b"x" * at + raw).decode()
        text = text[(at * 8) // 6 + (1 if at else 0):][:16]
        found += [text, text.translate(str.maketrans("+/", "-_"))]
    return found


class KpCredTest(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp(prefix="kp-cred-"))
        self.endpoint = Endpoint()
        self.office = Office(self.folder, self.endpoint)

    def tearDown(self):
        self.endpoint.close()
        shutil.rmtree(self.folder, ignore_errors=True)

    def assertNoValue(self, ran):
        output = (ran.stdout + ran.stderr).decode(errors="replace")
        for value in (TOKEN, CLIENT_SECRET):
            for form in forms_of(value):
                self.assertNotIn(form, output, f"a form of a value: {form}")

    def run_command(self, *command, **options):
        return self.office.run("run", f"qa-sales@{TARGET}", *options.pop("flags", ()), "--", *command, **options)

    # T2 — list
    def test_list_shows_each_identity_its_roles_and_target_and_asks_the_cluster_nothing(self):
        self.office.declare({"qa-sales": self.office.identity(), "qa-operator": self.office.identity(roles=["operator"], target="bp-other")})
        ran = self.office.run("list")
        self.assertEqual(ran.returncode, 0, ran.stderr)
        self.assertEqual(ran.stdout.decode().splitlines(), ["qa-operator  roles: operator  target: bp-other", "qa-sales  roles: sales, approver  target: bp-dsk"])
        self.assertEqual(self.office.calls(), [])
        self.assertEqual(self.endpoint.forms, [])
        self.assertNoValue(ran)
        self.assertNotIn(self.endpoint.url, ran.stdout.decode())

    def test_a_repository_whose_profile_names_no_identities_declares_none(self):
        self.office.profile(None)
        ran = self.office.run("list")
        self.assertEqual(ran.returncode, 0, ran.stderr)
        self.assertEqual(ran.stdout.decode().strip(), "kp-cred: this repository declares no identities")
        refused = self.run_command("true")
        self.assertEqual(refused.returncode, 2)
        self.assertIn("the identity qa-sales is not declared", refused.stderr.decode())

    def test_keporkaks_own_profile_names_no_identities(self):
        front = yaml.safe_load((ROOT / "docs" / "profiles" / "keporkak.md").read_text().split("---")[1])
        self.assertIsInstance(front, dict)
        self.assertNotIn("identities", front)

    # T1 — the declarations, read and refused in one place
    def test_the_declarations_are_refused_in_plain_words(self):
        cases = {
            "an unknown key at the top": ({"qa-sales": self.office.identity()}, {"extra": 1}, "unknown key 'extra'"),
            "an unknown key of an identity": ({"qa-sales": {**self.office.identity(), "password": "x"}}, {}, "qa-sales: unknown key 'password'"),
            "a missing field": ({"qa-sales": self.office.identity(client_id=None)}, {}, "qa-sales: no client_id"),
            "a missing field of the secret": ({"qa-sales": self.office.identity(secret={"namespace": "qa", "name": "n"})}, {}, "qa-sales: secret has no key"),
            "an endpoint that is not https": ({"qa-sales": self.office.identity(token_endpoint="http://keycloak.example/realms/qa/protocol/openid-connect/token")}, {},
                                              "qa-sales: token_endpoint is not https"),
            "a target the office does not name": ({"qa-sales": self.office.identity(target="hartland")}, {}, f"qa-sales: target hartland is not a live target of the office {OFFICE}"),
            "roles that are no list of words": ({"qa-sales": self.office.identity(roles="sales")}, {}, "qa-sales: roles is no list of words"),
        }
        for what, (identities, top, line) in cases.items():
            with self.subTest(what=what):
                self.office.declare(identities, **top)
                for ran in (self.office.run("list"), self.run_command("true")):
                    self.assertEqual(ran.returncode, 2, ran.stdout)
                    self.assertIn(f"kp-cred: {DECLARED}: {line}", ran.stderr.decode())
                self.assertEqual(self.office.calls(), [])
                self.assertEqual(self.endpoint.forms, [])
        self.office.declare(version=2)
        self.assertIn("version is not 1", self.office.run("list").stderr.decode())

    # T2, T3 — run
    def test_run_hands_a_minted_token_to_the_command_and_filters_every_form_of_both_values_from_both_streams(self):
        standard = forms_of(CLIENT_SECRET)[1::2]
        self.assertTrue(all(set(form) & set("+/") for form in standard), standard)
        ran = self.run_command(sys.executable, "-c", PRINTER, CLIENT_SECRET)
        self.assertEqual(ran.returncode, 0, ran.stderr)
        self.assertNoValue(ran)
        out, err = ran.stdout.decode(), ran.stderr.decode()
        for stream in (out, err):
            for at in range(3):
                for alphabet in ("", "urlsafe "):
                    self.assertEqual(len(re.findall(rf"^aligned {alphabet}{at}: .*\*\*\*", stream, re.M)), 2, (alphabet, at))
            self.assertIn("whole: ***\n", stream)
            self.assertIn("secret: ***\n", stream)
            self.assertIn("split: *** end\n", stream)
            self.assertIn("long: " + "a" * 4090 + "***" + "b" * 70000 + "***" + "c" * 10 + "\n", stream)
        self.assertTrue(out.endswith("done\n"))
        self.assertEqual(self.endpoint.forms, [{"grant_type": "client_credentials", "client_id": "qa-sales", "client_secret": CLIENT_SECRET}])
        self.assertEqual(self.office.calls(), [["--context", TARGET, "-n", "qa", "get", "secret", "qa-sales-client", "-o", "json"]])

    def test_the_token_is_in_the_named_variable_and_nowhere_else_and_the_secret_in_none(self):
        probe = ("import json, os, sys; token = os.environ.get('QA_TOKEN', ''); "
                 "print(json.dumps({'given': bool(token) and token.count('.') == 2, "
                 "'elsewhere': sorted(k for k, v in os.environ.items() if k != 'QA_TOKEN' and token and token in v), "
                 "'secret': sorted(k for k, v in os.environ.items() if sys.argv[1] in v), 'argv': any(token in a for a in sys.argv)}))")
        ran = self.run_command(sys.executable, "-c", probe, CLIENT_SECRET, flags=("--env", "QA_TOKEN"))
        self.assertEqual(ran.returncode, 0, ran.stderr)
        self.assertEqual(json.loads(ran.stdout), {"given": True, "elsewhere": [], "secret": [], "argv": False})

    def test_its_exit_code_is_the_commands(self):
        self.assertEqual(self.run_command(sys.executable, "-c", "import sys; sys.exit(7)").returncode, 7)
        self.assertEqual(self.run_command("no-such-command-anywhere").returncode, 127)

    def test_the_filter_replaces_a_value_split_across_any_two_writes(self):
        mask = load_tool().Mask([TOKEN, CLIENT_SECRET])
        text = ("a " + TOKEN + " b " + CLIENT_SECRET + " c").encode()
        for cut in range(1, len(text)):
            with self.subTest(cut=cut):
                said = mask_of(mask, [text[:cut], text[cut:]])
                self.assertEqual(said, b"a *** b *** c")

    # T2 — what run refuses
    def test_run_refuses_a_target_that_is_not_the_seats_and_without_one_asking_nothing(self):
        other = self.office.run("run", "qa-sales@bp-other", "--", "true")
        self.assertEqual(other.returncode, 2)
        self.assertIn("kp-cred: the target bp-other is not this seat's: KP_LIVE_TARGET is bp-dsk", other.stderr.decode())
        none = self.run_command("true", target=None)
        self.assertEqual(none.returncode, 2)
        self.assertIn("KP_LIVE_TARGET", none.stderr.decode())
        self.assertEqual(self.office.calls(), [])
        self.assertEqual(self.endpoint.forms, [])

    def test_run_refuses_an_identity_not_declared_for_the_target(self):
        ran = self.office.run("run", f"qa-nobody@{TARGET}", "--", "true")
        self.assertEqual(ran.returncode, 2)
        self.assertIn(f"kp-cred: the identity qa-nobody is not declared for {TARGET} in {DECLARED}", ran.stderr.decode())
        self.office.declare({"qa-sales": self.office.identity(target="bp-other")})
        elsewhere = self.run_command("true")
        self.assertEqual(elsewhere.returncode, 2)
        self.assertIn(f"kp-cred: the identity qa-sales is not declared for {TARGET} in {DECLARED}", elsewhere.stderr.decode())
        self.assertEqual(self.office.calls(), [])

    def test_no_show_export_or_copy_and_browser_and_login_refuse_naming_what_brings_them(self):
        for word in ("show", "export", "copy"):
            ran = self.office.run(word, f"qa-sales@{TARGET}")
            self.assertEqual(ran.returncode, 2, word)
            self.assertIn("kp-cred: usage: kp-cred list | run", ran.stderr.decode(), word)
            self.assertIn("(no show, export or copy)", ran.stderr.decode(), word)
        browser = self.office.run("browser", f"qa-sales@{TARGET}", "--out", str(self.folder))
        self.assertEqual(browser.returncode, 2)
        self.assertIn("comes with the QA desk (S4.7)", browser.stderr.decode())
        login = self.office.run("login", TARGET)
        self.assertEqual(login.returncode, 2)
        self.assertIn("comes in P6", login.stderr.decode())
        self.assertEqual(self.office.calls(), [])
        text = TOOL.read_text()
        self.assertNotIn("--kubeconfig", text)
        self.assertIsNone(re.search(r"^import (?!base64|json|os|re|signal|socket|subprocess|sys|threading|urllib)", text, re.M), "the standard library, and PyYAML")

    # T4 — what can fail, one line that names no value
    def assertFails(self, ran, line):
        self.assertNotEqual(ran.returncode, 0)
        lines = ran.stderr.decode().splitlines()
        self.assertIn(line, lines)
        self.assertNoValue(ran)
        self.assertNotIn(b"ran the command", ran.stdout)

    def test_the_secret_not_there_or_not_readable_or_without_its_key(self):
        self.office.world(secrets={})
        self.assertFails(self.run_command("echo", "ran the command"), f"kp-cred: the Secret qa/qa-sales-client is not there on {TARGET}")
        self.office.world(secrets={"qa/qa-sales-client": {"client-secret": CLIENT_SECRET}}, forbidden=["qa/qa-sales-client"])
        self.assertFails(self.run_command("echo", "ran the command"), f"kp-cred: the Secret qa/qa-sales-client is not readable on {TARGET}: forbidden")
        self.office.world(secrets={"qa/qa-sales-client": {"other": CLIENT_SECRET}})
        self.assertFails(self.run_command("echo", "ran the command"), "kp-cred: the Secret qa/qa-sales-client holds no key client-secret")
        self.office.world(fail="Unable to connect to the server: dial tcp 10.0.0.1:6443: i/o timeout")
        self.assertFails(self.run_command("echo", "ran the command"),
                         f"kp-cred: the Secret qa/qa-sales-client cannot be read on {TARGET}: Unable to connect to the server: dial tcp 10.0.0.1:6443: i/o timeout")
        self.assertEqual(self.endpoint.forms, [])

    def test_the_endpoint_refusing_the_client_or_answering_without_a_token(self):
        self.endpoint.plan = "401"
        self.assertFails(self.run_command("echo", "ran the command"), "kp-cred: the token endpoint refused the client qa-sales: 401 unauthorized_client")
        self.endpoint.plan = "no-token"
        self.assertFails(self.run_command("echo", "ran the command"), "kp-cred: the token endpoint answered 200 without an access_token")

    def test_the_endpoint_not_answering(self):
        with socket.socket() as closed:
            closed.bind(("127.0.0.1", 0))
            port = closed.getsockname()[1]
        url = f"http://127.0.0.1:{port}/token"
        self.office.declare({"qa-sales": self.office.identity(token_endpoint=url)})
        ran = self.run_command("echo", "ran the command")
        self.assertNotEqual(ran.returncode, 0)
        self.assertTrue(any(line.startswith(f"kp-cred: the token endpoint {url} does not answer") for line in ran.stderr.decode().splitlines()), ran.stderr)
        self.assertNoValue(ran)

    def test_the_endpoint_answering_after_the_limit(self):
        # The limit stays ten seconds in the tool; the tool is loaded here and its limit, for this run alone, one second.
        self.endpoint.plan = "slow"
        tool = load_tool(self.office.keporkak / "tools" / "kp-cred")
        self.assertEqual(tool.TOKEN_LIMIT, 10)
        tool.TOKEN_LIMIT = 1
        said, out = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(said), contextlib.chdir(self.office.repo):
            code = tool.main(["run", f"qa-sales@{TARGET}", "--", "echo", "ran the command"], self.office.environment())
        self.assertEqual(code, 1)
        self.assertIn(f"kp-cred: the token endpoint {self.endpoint.url} did not answer within 1 s", said.getvalue().splitlines())
        self.assertNotIn(TOKEN, said.getvalue() + out.getvalue())

    def test_it_runs_where_the_python_on_the_path_has_no_pyyaml(self):
        base = getattr(sys, "_base_executable", None) or shutil.which("python3")
        ran = self.office.run("list", python=base)
        self.assertEqual(ran.returncode, 0, ran.stderr)
        self.assertEqual(ran.stdout.decode().splitlines(), ["qa-sales  roles: sales, approver  target: bp-dsk"])


def load_tool(path=TOOL):
    loader = importlib.machinery.SourceFileLoader("kp_cred_tool", str(path))
    tool = importlib.util.module_from_spec(importlib.util.spec_from_loader("kp_cred_tool", loader))
    loader.exec_module(tool)
    return tool


def mask_of(mask, writes):
    feed = mask.stream()
    return b"".join(feed(chunk) for chunk in writes) + feed(None)


class JustAsTest(unittest.TestCase):
    """T5 — `just as <identity> <recipe…>`: Keporkak's own recipe and the template under office/ are one text; it calls
    `kp-cred run <identity>@$KP_LIVE_TARGET -- just <recipe…>`, and without KP_LIVE_TARGET refuses and says so."""

    TEMPLATE = ROOT / "office" / "just" / "as.just"

    def recipe(self, text):
        match = re.search(r"(?ms)^(# `just as .*?^\[positional-arguments\]\nas identity \+recipe:\n(?:    [^\n]*\n|\n(?=    ))*)", text)
        self.assertIsNotNone(match, "no recipe `as`")
        return match.group(1)

    def test_keporkaks_recipe_is_the_templates(self):
        self.assertEqual(self.recipe((ROOT / "justfile").read_text()), self.recipe(self.TEMPLATE.read_text()))

    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp(prefix="just-as-"))
        self.bin = self.folder / "bin"
        self.bin.mkdir()
        self.record = self.folder / "record"
        (self.bin / "kp-cred").write_text("#!/bin/sh\nfor a in \"$@\"; do printf '%s\\n' \"$a\"; done > '" + str(self.record) + "'\n")
        (self.bin / "kp-cred").chmod(0o755)
        # The template alone, as a repository under test copies it: no `set positional-arguments` of its own.
        (self.folder / "justfile").write_text(self.recipe(self.TEMPLATE.read_text()))

    def tearDown(self):
        shutil.rmtree(self.folder, ignore_errors=True)

    def just(self, *args, target=TARGET):
        # The test's own environment — a `just` that is mise's shim needs its HOME — but its PATH and the seat's target.
        env = {key: value for key, value in os.environ.items() if key != "KP_LIVE_TARGET"}
        env["PATH"] = f"{self.bin}{os.pathsep}{os.environ.get('PATH', '')}"
        if target:
            env["KP_LIVE_TARGET"] = target
        return subprocess.run([shutil.which("just") or "just", *args], cwd=self.folder, capture_output=True, text=True, env=env, timeout=60)

    @unittest.skipUnless(shutil.which("just"), "just is not installed")
    def test_it_calls_kp_cred_run_with_the_seats_target_and_just_with_the_recipe_and_its_words(self):
        ran = self.just("as", "qa-sales", "smoke", "two words", "--flag")
        self.assertEqual(ran.returncode, 0, ran.stderr)
        self.assertEqual(self.record.read_text().splitlines(), ["run", f"qa-sales@{TARGET}", "--", "just", "smoke", "two words", "--flag"])

    @unittest.skipUnless(shutil.which("just"), "just is not installed")
    def test_without_kp_live_target_it_refuses_and_says_so(self):
        ran = self.just("as", "qa-sales", "smoke", target=None)
        self.assertNotEqual(ran.returncode, 0)
        self.assertEqual(ran.returncode, 2, ran.stderr)
        self.assertIn("just as: refused — no KP_LIVE_TARGET", ran.stderr)
        self.assertFalse(self.record.exists())


class TheBorderTest(unittest.TestCase):
    """DONE: a seat of a role other than `qa` is still refused `kp-cred` by master's border — the packaging's `live-target`
    word (agents/packaging/claude.yaml; contracts.md §10, §4.4), which every persona but QA's denies."""

    def test_every_persona_but_qa_denies_live_target_and_its_rule_matches_kp_cred(self):
        data = yaml.safe_load((ROOT / "agents" / "packaging" / "claude.yaml").read_text())
        rules = data["deny"]["live-target"]["rules"]
        # S4.32 (Amendment 115): live-target's rules are by `line` — found anywhere in a line, no command_start before them.
        commands = [re.compile(rule["line"]) for rule in rules if rule.get("line") and "{" not in rule["line"]]
        for line in ("kp-cred run qa-sales@bp-dsk -- just smoke", "/home/x/keporkak/tools/kp-cred list", "true && kp-cred run a@b -- true"):
            self.assertTrue(any(command.search(line) for command in commands), line)
        denied = {}
        for persona in sorted((ROOT / "agents").glob("*/AGENT.md")):
            front = yaml.safe_load(persona.read_text().split("---")[1])
            denied[front["role"]] = "live-target" in (front.get("deny") or [])
        self.assertEqual({role for role, denies in denied.items() if not denies}, {"qa"})
        self.assertGreater(len(denied), 5)


if __name__ == "__main__":
    unittest.main()
