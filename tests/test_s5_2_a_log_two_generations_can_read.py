"""KP/P5/S5.2 T4 — `kp-daemon fold --check <project>` (Amendment 122 §2.2, §6).

The seam is the daemon's own launcher, built by `:kp-daemon:installDist` as `just fold-check` builds it, run on copies of the
fixture logs of `kp-log/src/test/resources/fixtures/passed-over/` — master's lines with what a later daemon writes among
them — and on one with a line no reader can read. It folds with no socket, no seat and no write: each copy is the same,
byte for byte, after it. Once through `just fold-check` itself, for the recipe.
"""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / "kp-log/src/test/resources/fixtures/passed-over"
LAUNCHER = ROOT / "kp-daemon/build/install/kp-daemon/bin/kp-daemon"
FILE = "mail/_office/panda-2026-12.jsonl"
SAID = {
    "a-unknown-event": "passed over budget 1, service 1 · unknown fields kept: none",
    "b-unknown-record-field": "passed over none · unknown fields kept: delivered.day 1, rules.settings 1",
    "c-unknown-message-field": "passed over none · unknown fields kept: message.phase 1",
    "d-unknown-kind": "passed over none · unknown fields kept: none",
}
LAST = {"a-unknown-event": 20, "b-unknown-record-field": 15, "c-unknown-message-field": 15, "d-unknown-kind": 18}


def files(folder):
    """Every file under [folder] with its bytes: what a run that writes nothing leaves as it found."""
    return {path.relative_to(folder): path.read_bytes() for path in sorted(folder.rglob("*")) if path.is_file()}


class FoldCheck(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        subprocess.run([str(ROOT / "gradlew"), "--console=plain", "-q", ":kp-daemon:installDist"], cwd=ROOT, check=True)

    def setUp(self):
        self.folder = Path(tempfile.mkdtemp(prefix="s5.2-fold-check-"))
        self.addCleanup(shutil.rmtree, self.folder, ignore_errors=True)

    def copy(self, name):
        project = self.folder / name
        shutil.copytree(FIXTURES / name, project)
        return project

    def fold(self, project):
        return subprocess.run([str(LAUNCHER), "fold", "--check", str(project), "--office", "panda"], cwd=ROOT, capture_output=True, text=True, timeout=300)

    def test_each_sort_of_line_a_later_daemon_writes_is_folded_and_said(self):
        for name, said in SAID.items():
            with self.subTest(name):
                project = self.copy(name)
                before = files(project)
                result = self.fold(project)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(result.stdout.splitlines(), [f"last seq {LAST[name]}", "rules a30ab07269fe", said])
                self.assertEqual(files(project), before)

    def test_the_first_line_it_cannot_read_is_named_with_why_and_it_ends_1(self):
        project = self.copy("d-unknown-kind")
        with (project / FILE).open("a") as log:
            log.write('{"v":1,"seq":19,"event":"budget"}\n')
            log.write("not json\n")
        before = files(project)
        result = self.fold(project)
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertEqual(len(result.stdout.splitlines()), 1, result.stdout)
        self.assertRegex(result.stdout, r"^fold --check: \S+panda-2026-12\.jsonl:19: not a message or record of contracts\.md §2 \(missing required fields: \[at\]\)\n$")
        self.assertEqual(files(project), before)

    def test_just_fold_check_calls_it(self):
        project = self.copy("a-unknown-event")
        result = subprocess.run(["just", "fold-check", str(project), "--office", "panda"], cwd=ROOT, capture_output=True, text=True, timeout=900)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(result.stdout.splitlines()[-1], SAID["a-unknown-event"])


if __name__ == "__main__":
    unittest.main()
