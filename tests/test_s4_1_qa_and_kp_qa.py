"""KP/P4/S4.1 T1 — `tools/kp-qa` on a faked cluster tool (contracts.md §12, §2.2 "For S4.1", Amendment 85; D-207, D-208).

The seam: the tool run as a QA seat runs it, with the faked cluster tool of `tests/fakes/` first on its PATH, which keeps
a world of namespaces beside itself and records every call. No case reaches a cluster. What the fake assumes of the real
tool's answers is said in the fake, where each answer is made.
"""
import json
import os
import pathlib
import re
import shutil
import subprocess
import tempfile
import time
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
TOOL = ROOT / "tools" / "kp-qa"
FAKE = ROOT / "tests" / "fakes" / "kubectl"
TARGET = "bp-dsk"
SECRET = "a-made-up-credential-no-output-may-show"


class Cluster:
    """A folder holding the fake, its world and its record, and a made-up kubeconfig under the test's own folder."""

    def __init__(self, folder: pathlib.Path):
        self.bin = folder / "bin"
        self.bin.mkdir()
        shutil.copy(FAKE, self.bin / FAKE.name)
        (self.bin / FAKE.name).chmod(0o755)
        self.kubeconfig = folder / "kubeconfig.yaml"
        self.kubeconfig.write_text(f"# made up for the test\ncontexts:\n- name: {TARGET}\nusers:\n- name: u\n  user: {{token: {SECRET}}}\n")

    def world(self, **state):
        (self.bin / "state.json").write_text(json.dumps(state))

    def state(self) -> dict:
        return json.loads((self.bin / "state.json").read_text())

    def calls(self) -> list:
        record = self.bin / "calls.jsonl"
        return [json.loads(line)["args"] for line in record.read_text().splitlines()] if record.exists() else []

    def run(self, *args, target=TARGET, cwd=None):
        env = {"PATH": f"{self.bin}{os.pathsep}{os.environ.get('PATH', '')}", "KUBECONFIG": str(self.kubeconfig), "LANG": "C.UTF-8"}
        if target is not None:
            env["KP_LIVE_TARGET"] = target
        return subprocess.run([str(TOOL), *args], capture_output=True, text=True, env=env, timeout=60, cwd=cwd)


def namespace(labels=None, terminating=False):
    return {"labels": labels or {}, "annotations": {}, "pods": [], "terminating": terminating, "created": "2026-12-10T10:00:00Z"}


def context_of(call: list) -> str | None:
    for at, arg in enumerate(call):
        if arg == "--context" and at + 1 < len(call):
            return call[at + 1]
        if arg.startswith("--context="):
            return arg.split("=", 1)[1]
    return None


class KpQaTest(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(tempfile.mkdtemp(prefix="kp-qa-"))
        self.cluster = Cluster(self.folder)

    def tearDown(self):
        shutil.rmtree(self.folder, ignore_errors=True)

    def assertEveryCallNames(self, context):
        calls = self.cluster.calls()
        self.assertTrue(calls, "the tool made no call")
        self.assertEqual([context_of(call) for call in calls], [context] * len(calls), calls)

    def assertNoSecret(self, ran):
        self.assertNotIn(SECRET, ran.stdout + ran.stderr)

    def test_up_makes_the_namespace_labelled_with_the_stage_and_the_ttl_and_every_call_names_the_context(self):
        before = int(time.time())
        ran = self.cluster.run("up", "s1", "registry.example/hello:1", "--ttl", "30m")
        self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)
        ns = self.cluster.state()["namespaces"]["qa-s1"]
        self.assertEqual(ns["labels"]["keporkak.qa/stage"], "s1")
        self.assertEqual(ns["labels"]["keporkak.qa/ttl"], "30m")
        expires = int(ns["labels"]["keporkak.qa/expires"])
        self.assertTrue(before + 1800 <= expires <= int(time.time()) + 1800, expires)
        self.assertEqual(ns["annotations"]["keporkak.qa/stage"], "s1")
        self.assertEqual([pod["image"] for pod in ns["pods"]], ["registry.example/hello:1"])
        self.assertEveryCallNames(TARGET)
        self.assertNoSecret(ran)

    def test_a_stage_id_is_made_a_namespace_name_and_kept_whole_as_an_annotation(self):
        ran = self.cluster.run("up", "KP/P4/S4.1", "img")
        self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)
        ns = self.cluster.state()["namespaces"]["qa-kp-p4-s4-1"]
        self.assertEqual(ns["labels"]["keporkak.qa/stage"], "kp-p4-s4-1")
        self.assertEqual(ns["annotations"]["keporkak.qa/stage"], "KP/P4/S4.1")
        self.assertEqual(ns["labels"]["keporkak.qa/ttl"], "2h")

    def test_the_target_is_the_flag_else_the_offices_only_live_target_else_refused_with_no_call(self):
        ran = self.cluster.run("up", "s1", "img", "--target", "other-ctx")
        self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)
        self.assertEveryCallNames("other-ctx")
        for command in (["up", "s2", "img"], ["down", "s2"], ["janitor"]):
            (self.cluster.bin / "calls.jsonl").unlink(missing_ok=True)
            refused = self.cluster.run(*command, target=None)
            self.assertNotEqual(refused.returncode, 0, command)
            self.assertIn("KP_LIVE_TARGET", refused.stderr)
            self.assertEqual(self.cluster.calls(), [], command)

    def test_up_refuses_a_ttl_that_is_no_duration_and_a_namespace_that_stands(self):
        self.assertEqual(self.cluster.run("up", "s1", "img", "--ttl", "soon").returncode, 2)
        self.assertEqual(self.cluster.calls(), [])
        self.cluster.world(namespaces={"qa-s1": namespace()})
        ran = self.cluster.run("up", "s1", "img")
        self.assertNotEqual(ran.returncode, 0)
        self.assertIn("qa-s1", ran.stderr)

    def test_down_exits_0_only_when_the_namespace_is_gone(self):
        self.cluster.world(namespaces={"qa-s1": namespace()}, delete="gone")
        ran = self.cluster.run("down", "s1")
        self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)
        self.assertNotIn("qa-s1", self.cluster.state()["namespaces"])
        self.assertEveryCallNames(TARGET)
        self.assertNoSecret(ran)
        # Gone already: still 0.
        self.assertEqual(self.cluster.run("down", "s1").returncode, 0)

    def test_down_is_non_zero_while_the_namespace_is_terminating(self):
        self.cluster.world(namespaces={"qa-s1": namespace()}, delete="terminating")
        ran = self.cluster.run("down", "s1")
        self.assertNotEqual(ran.returncode, 0, ran.stdout)
        self.assertIn("qa-s1", ran.stderr)
        self.assertEveryCallNames(TARGET)

    def test_down_is_non_zero_when_the_target_cannot_be_asked(self):
        self.cluster.world(namespaces={"qa-s1": namespace()}, fail="Unable to connect to the server")
        self.assertNotEqual(self.cluster.run("down", "s1").returncode, 0)

    def test_janitor_drops_qa_namespaces_past_their_ttl_and_keeps_one_within_it_and_every_other(self):
        now = int(time.time())
        past = {"keporkak.qa/ttl": "30m", "keporkak.qa/expires": str(now - 60)}
        within = {"keporkak.qa/ttl": "2h", "keporkak.qa/expires": str(now + 3600)}
        self.cluster.world(delete="gone", namespaces={
            "qa-old": namespace(past), "qa-new": namespace(within), "qa-unlabelled": namespace(),
            "default": namespace(), "kube-system": namespace(), "olymp": namespace(past), "qa": namespace(past),
        })
        ran = self.cluster.run("janitor")
        self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)
        self.assertEqual(sorted(self.cluster.state()["namespaces"]), ["default", "kube-system", "olymp", "qa", "qa-new", "qa-unlabelled"])
        deletes = [call for call in self.cluster.calls() if "delete" in call]
        self.assertEqual(len(deletes), 1)
        self.assertIn("qa-old", deletes[0])
        self.assertEveryCallNames(TARGET)
        self.assertNoSecret(ran)

    # KP/P4/S4.2 T6 (contracts.md §12, Amendment 99): `smoke <stage> <recipe…>` runs `just <recipe…>` in the main checkout of
    # the stage's repository — the one whose git holds the worktree the stage's worktree.create record names — the target in
    # KP_LIVE_TARGET; its last lines, then one line `smoke: pass` or `smoke: fail (exit n)`; exit 0 only on a pass.
    def smoke_office(self, recorded=True):
        """A project checkout with the stage's log, the toy's main checkout and the stage's worktree of it, and a faked `just`
        that says where it ran and with which target, and ends as the file `plan` beside it says."""
        quiet = {**os.environ, "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_NOSYSTEM": "1", "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@x.invalid",
                 "GIT_COMMITTER_NAME": "t", "GIT_COMMITTER_EMAIL": "t@x.invalid"}
        def git(*args):
            subprocess.run(["git", *args], check=True, capture_output=True, env=quiet)
        main, project, worktree = self.folder / "kp-toy", self.folder / "project", self.folder / "worktrees" / "toy-p0-s0.2"
        for folder in (main, project):
            git("init", "--quiet", str(folder))
            (folder / "README.md").write_text("x\n")
            git("-C", str(folder), "add", "-A")
            git("-C", str(folder), "commit", "--quiet", "-m", "first")
        git("-C", str(main), "worktree", "add", "--quiet", "-b", "feat/toy-smoke", str(worktree))
        (project / "mail/TOY").mkdir(parents=True)
        made = {"v": 1, "seq": 7, "event": "op", "op": "worktree.create", "phase": "ok", "cause": "m-panda-000003",
                "result": {"repository": "kp-toy", "branch": "feat/toy-smoke", "worktree": str(worktree)}}
        (project / "mail/TOY/p0-s0.2.jsonl").write_text((json.dumps(made) + "\n" if recorded else "") + '{"v":1,"seq":8,"event":"read"}\n')
        (self.cluster.bin / "just").write_text("#!/bin/sh\nfor n in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 22; do echo \"line $n\"; done\n"
            "echo \"ran $* in $(pwd -P) on $KP_LIVE_TARGET\"\nexit $(cat '" + str(self.cluster.bin / "plan") + "' 2>/dev/null || echo 0)\n")
        (self.cluster.bin / "just").chmod(0o755)
        return main, project

    def test_smoke_runs_the_recipe_in_the_stages_main_checkout_with_the_target_and_says_pass(self):
        main, project = self.smoke_office()
        ran = self.cluster.run("smoke", "TOY/P0/S0.2", "smoke", "hello", cwd=project)
        self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)
        lines = ran.stdout.splitlines()
        self.assertEqual(lines[0], f"smoke: TOY/P0/S0.2 on {TARGET}: just smoke hello in {main.resolve()}")
        self.assertEqual(lines[-2], f"ran smoke hello in {main.resolve()} on {TARGET}")
        self.assertEqual(lines[-1], "smoke: pass")
        self.assertNotIn("line 1\n", ran.stdout, "only the last lines")
        self.assertEqual(self.cluster.calls(), [])
        self.assertNoSecret(ran)

    def test_smoke_says_fail_with_the_exit_and_exits_1_and_names_the_target_it_was_given(self):
        main, project = self.smoke_office()
        (self.cluster.bin / "plan").write_text("3")
        ran = self.cluster.run("smoke", "TOY/P0/S0.2", "smoke", "--target", "other-ctx", "--project", str(project))
        self.assertEqual(ran.returncode, 1, ran.stdout + ran.stderr)
        self.assertEqual(ran.stdout.splitlines()[-2:], [f"ran smoke in {main.resolve()} on other-ctx", "smoke: fail (exit 3)"])

    def test_smoke_with_no_record_of_the_stages_worktree_runs_nothing_and_without_a_target_is_refused(self):
        _, project = self.smoke_office(recorded=False)
        ran = self.cluster.run("smoke", "TOY/P0/S0.2", "smoke", cwd=project)
        self.assertEqual(ran.returncode, 1)
        self.assertIn("names no worktree.create that ended ok", ran.stderr)
        self.assertNotIn("ran smoke", ran.stdout)
        refused = self.cluster.run("smoke", "TOY/P0/S0.2", "smoke", target=None, cwd=project)
        self.assertEqual(refused.returncode, 2)
        self.assertIn("KP_LIVE_TARGET", refused.stderr)
        self.assertEqual(self.cluster.run("smoke", "TOY/P0/S0.2", cwd=project).returncode, 2, "a smoke names its recipe")

    def test_it_has_no_show_export_or_copy_and_names_no_kubeconfig_flag(self):
        for word in ("show", "export", "copy"):
            self.assertEqual(self.cluster.run(word).returncode, 2, word)
        self.assertEqual(self.cluster.calls(), [])
        text = TOOL.read_text()
        self.assertNotIn("--kubeconfig", text)
        self.assertIsNone(re.search(r"^import (?!argparse|json|os|re|subprocess|sys|time)", text, re.M), "the standard library only")


if __name__ == "__main__":
    unittest.main()
