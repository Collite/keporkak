"""KP/P4/S4.20 T1, T5 — the Planner's tools: `just try-edit` and `just list-check` (contracts.md §2.2 "For S4.20", §12,
Amendment 89; P3's retro, rows 5 and 7).

`try-edit` — seam: `scripts/try-edit.py` on a folder the test writes, on a copy of this checkout's `HEAD`, with a fake of the
daemon's `rules` command (`tests/fakes/rules-hash`): a diff that does not apply, a walk that fails, an edit that passes —
the step that failed named, the rules hash of the copy printed. The checkout is left as it was.

`list-check` — seam: `scripts/list-check.py` on lists the test writes, against `HEAD`: five tasks, 151 lines, a fence with
no SC id, a file that is not at the ref, a line past a file's end, and a sound list.
"""
import difflib
import hashlib
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
FAKE_HASHER = f"{sys.executable} {ROOT / 'tests/fakes/rules-hash'}"


def git(*args):
    return subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True).stdout


def status():
    """What `git status` says of the checkout — the build output ignored, as `.gitignore` says."""
    return git("status", "--porcelain=v1", "--untracked-files=all")


class TryEdit(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(self.temp.cleanup)
        self.folder = Path(self.temp.name) / "rule-edits-test"
        self.folder.mkdir()
        self.before = status()

    def tried(self, *more):
        result = subprocess.run([sys.executable, str(ROOT / "scripts/try-edit.py"), str(self.folder), "--on", "HEAD", "--hasher", FAKE_HASHER, *more],
                                cwd=ROOT, capture_output=True, text=True)
        self.assertEqual(status(), self.before, "try-edit changed the checkout")
        self.assertEqual(list((ROOT / "build/try-edit").glob(self.folder.name + "-*")), [], "the copy was not removed")
        return result.returncode, result.stdout

    def persona_diff(self, name="qa.diff"):
        """A diff of `agents/qa/AGENT.md` as HEAD holds it — one sentence added at its end — and the file after it."""
        before = git("show", "HEAD:agents/qa/AGENT.md")
        after = before + "\nA sentence the test adds.\n"
        diff = difflib.unified_diff(before.splitlines(keepends=True), after.splitlines(keepends=True), "a/agents/qa/AGENT.md", "b/agents/qa/AGENT.md")
        (self.folder / name).write_text("".join(diff))
        return after

    def test_a_diff_that_does_not_apply_is_named_and_nothing_runs(self):
        (self.folder / "broken.diff").write_text(
            "--- a/agents/qa/AGENT.md\n+++ b/agents/qa/AGENT.md\n@@ -1,1 +1,1 @@\n-a line the persona never held\n+another\n")
        code, out = self.tried()
        self.assertEqual(code, 2, out)
        self.assertIn("FAIL the diff broken.diff does not apply on HEAD", out)
        self.assertNotIn("just rules", out)
        self.assertNotIn("\nrules ", out)

    def test_a_walk_that_fails_is_named_and_the_steps_before_it_are_run(self):
        walk = (ROOT / "rules/walks/the-reaper-sends-the-attack-plan.yaml").read_text()
        walk = walk.replace("name: the-reaper-sends-the-attack-plan", "name: a-walk-the-test-breaks")
        walk = walk.replace("  expect:\n    state: building", "  expect:\n    state: proposed")
        self.assertIn("state: proposed", walk)
        (self.folder / "a-walk-the-test-breaks.yaml").write_text(walk)
        code, out = self.tried()
        self.assertEqual(code, 1, out)
        self.assertIn("ok   the walk a-walk-the-test-breaks.yaml is under rules/walks/", out)
        self.assertIn("FAIL the walk a-walk-the-test-breaks.yaml (exit 1)", out)
        self.assertIn("ok   just changelog", out)
        self.assertIn("ok   just schema-check", out)
        self.assertRegex(out, r"try-edit: failed on HEAD \([0-9a-f]{12}\) — .*the walk a-walk-the-test-breaks\.yaml")

    def test_an_edit_that_passes_prints_the_rules_hash_of_the_copy_as_edited(self):
        after = self.persona_diff()
        code, out = self.tried()
        self.assertEqual(code, 0, out)
        for step in ("the diff qa.diff applies", "just rules", "just changelog", "just schema-check"):
            self.assertIn("ok   " + step, out)
        # The steps in `just check`'s order.
        self.assertLess(out.index("ok   just rules"), out.index("ok   just changelog"))
        self.assertLess(out.index("ok   just changelog"), out.index("ok   just schema-check"))
        self.assertIn("\nrules " + hashlib.sha256(after.encode()).hexdigest()[:12] + "\n", out)
        self.assertIn("try-edit: every step passed on HEAD", out)

    # S4.23 T3: S4.21's worked edit kept its walks in a subfolder named walks, and try-edit read none of them.
    def walk(self, name, where):
        """A walk that passes on HEAD — the Reaper's, renamed [name] — written to [where] under the folder."""
        text = (ROOT / "rules/walks/the-reaper-sends-the-attack-plan.yaml").read_text().replace("name: the-reaper-sends-the-attack-plan", "name: " + name)
        (self.folder / where).mkdir(parents=True, exist_ok=True)
        (self.folder / where / (name + ".yaml")).write_text(text)

    def test_the_walks_at_the_folders_top_and_in_its_walks_subfolder_are_taken_and_counted(self):
        self.walk("a-walk-at-the-top", ".")
        self.walk("a-walk-in-walks", "walks")
        code, out = self.tried()
        self.assertEqual(code, 0, out)
        self.assertIn("try-edit: took 2 walk(s): a-walk-at-the-top.yaml, walks/a-walk-in-walks.yaml\n", out)
        for name in ("a-walk-at-the-top", "a-walk-in-walks"):
            self.assertIn(f"ok   the walk {name}.yaml is under rules/walks/", out)
            self.assertIn(f"ok   the walk {name}.yaml\n", out)
        self.assertRegex(out, r"try-edit: every step passed on HEAD \([0-9a-f]{12}\) with 0 diff\(s\) and 2 walk\(s\)")

    def test_a_folder_with_its_walks_only_in_walks_takes_them(self):
        self.walk("a-walk-in-walks", "walks")
        code, out = self.tried()
        self.assertEqual(code, 0, out)
        self.assertIn("try-edit: took 1 walk(s): walks/a-walk-in-walks.yaml\n", out)

    def test_a_yaml_anywhere_else_in_the_folder_is_refused_naming_it_and_nothing_runs(self):
        self.persona_diff()
        self.walk("a-walk-at-the-top", ".")
        self.walk("a-walk-astray", "notes")
        self.walk("a-walk-deeper", "walks/old")
        code, out = self.tried()
        self.assertEqual(code, 1, out)
        self.assertEqual([line for line in out.splitlines() if line.startswith("FAIL")], [
            "FAIL notes/a-walk-astray.yaml is a *.yaml neither at the folder's top nor in its walks/: try-edit takes no walk from there",
            "FAIL walks/old/a-walk-deeper.yaml is a *.yaml neither at the folder's top nor in its walks/: try-edit takes no walk from there",
        ])
        self.assertNotIn("applies", out)
        self.assertNotIn("just rules", out)

    def test_just_try_edit_installs_the_daemon_and_runs_the_script_from_where_it_was_called(self):
        justfile = (ROOT / "justfile").read_text()
        self.assertRegex(justfile, r"(?m)^try-edit folder \*args: _python-env\n    \./gradlew --console=plain -q :kp-daemon:installDist\n"
                                   r"    build/python/bin/python scripts/try-edit\.py --from \"\{\{invocation_directory\(\)\}\}\" \"\$@\"")


SOUND = """# KP-keporkak-P9 · S9.1 — a list the test writes        (PR: feat/kp-keporkak-p9-s9.1-a-test)
Realizes: D-1 · Contract: none
rolls: none  ·  live: none  ·  touches: none

## Scope fence
- In scope: `scripts/list-check.py` and `justfile` (`list-check` `:3`).
- Stop conditions: SC-1 another repo must change · SC-2 the contract must change

## Pre-flight
- [ ] `kp-facts/src/main/kotlin/kp/facts/StageList.kt` (`:1`); beside it `Text.kt`; `rules/walks/`

## Tasks
{tasks}
## DONE (observable, all required)
- the list passes

## Found while doing

## Retro notes
"""


def tasks(n):
    return "".join(f"- [ ] T{i} — a task\n      done\n" for i in range(1, n + 1))


class ListCheck(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(self.temp.cleanup)

    def checked(self, text):
        listed = Path(self.temp.name) / "tasks-p9-s9.1-a-test.md"
        listed.write_text(text)
        empty = Path(self.temp.name) / "project"
        empty.mkdir(exist_ok=True)
        result = subprocess.run([sys.executable, str(ROOT / "scripts/list-check.py"), str(listed), "--on", "HEAD", "--project", str(empty)],
                                cwd=ROOT, capture_output=True, text=True)
        return result.returncode, result.stdout

    def test_a_sound_list_passes(self):
        code, out = self.checked(SOUND.format(tasks=tasks(6)))
        self.assertEqual(code, 0, out)
        self.assertIn("ok   list.fence_complete = True", out)
        self.assertIn("ok   list.tasks_total = 6 — gte 6 (stage_tasks_min)", out)
        self.assertIn("ok   cites: 5 paths and 2 lines cited, each found", out)
        self.assertIn("--   plan.predecessors_exited: the world's, not the list's — not read here", out)

    def test_five_tasks_fail_the_minimum(self):
        code, out = self.checked(SOUND.format(tasks=tasks(5)))
        self.assertEqual(code, 1, out)
        self.assertIn("FAIL list.tasks_total = 5 — gte 6 (stage_tasks_min)", out)

    def test_301_lines_fail_the_cap(self):
        # S5.1 T7 (D-362): the cap is 300 lines.
        text = SOUND.format(tasks=tasks(6))
        text += "a retro note\n" * (301 - len(text.removesuffix("\n").split("\n")))
        self.assertEqual(len(text.removesuffix("\n").split("\n")), 301)
        code, out = self.checked(text)
        self.assertEqual(code, 1, out)
        self.assertIn("FAIL list.lines = 301 — lte 300 (stage_list_lines)", out)

    def test_a_fence_with_no_stop_condition_fails(self):
        code, out = self.checked(SOUND.format(tasks=tasks(6)).replace("- Stop conditions: SC-1 another repo must change · SC-2 the contract must change\n", ""))
        self.assertEqual(code, 1, out)
        self.assertIn("FAIL list.fence_complete = False", out)
        self.assertIn("names no stop condition", out)

    def test_a_file_that_is_not_at_the_ref_fails_naming_it(self):
        code, out = self.checked(SOUND.format(tasks=tasks(6)).replace("`rules/walks/`", "`rules/walks/` and `kp-facts/src/main/kotlin/kp/facts/NoSuchList.kt`"))
        self.assertEqual(code, 1, out)
        self.assertRegex(out, r"FAIL cites: line 10: `kp-facts/src/main/kotlin/kp/facts/NoSuchList\.kt` — not at the ref \([0-9a-f]{12}\)")

    def test_a_path_cited_from_the_root_as_dot_slash_is_found(self):
        code, out = self.checked(SOUND.format(tasks=tasks(6)).replace("`rules/walks/`", "`rules/walks/` and `./gradlew`"))
        self.assertEqual(code, 0, out)

    def test_a_line_past_a_files_end_fails_naming_it(self):
        length = len(git("show", "HEAD:kp-facts/src/main/kotlin/kp/facts/StageList.kt").removesuffix("\n").split("\n"))
        code, out = self.checked(SOUND.format(tasks=tasks(6)).replace("(`:1`)", f"(`:1`, `:{length + 1}`)"))
        self.assertEqual(code, 1, out)
        self.assertIn(f"FAIL cites: line 10: `:{length + 1}` — kp-facts/src/main/kotlin/kp/facts/StageList.kt has {length} lines at HEAD", out)

    def test_a_list_read_as_kp_facts_reads_it_two_sections_of_one_name_fail(self):
        code, out = self.checked(SOUND.format(tasks=tasks(6)) + "## Tasks\n- [ ] T9 — a second section\n")
        self.assertEqual(code, 1, out)
        self.assertIn("FAIL list.tasks_total: the list has 2 sections 'Tasks'", out)


if __name__ == "__main__":
    unittest.main()
