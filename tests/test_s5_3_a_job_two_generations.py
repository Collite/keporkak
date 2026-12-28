"""KP/P5/S5.3 T1 (j) — two generations read a job (Amendment 124; Amendment 122 §2.2; D-463).

The seam is `kp-daemon fold --check <project>` of two builds: this checkout's, by `:kp-daemon:installDist` as `just fold-check`
builds it, and S5.2's — the tree of `b9faa67`, taken with `git archive` and built once under `build/s5.3-two-generations/`,
kept for the next run. Each reads a copy of `tests/fixtures/s5_3/`: a log with `job` records as this stage's daemon writes
them. S5.2's daemon counts them as passed over and folds the rest; this one passes over none. A swap back across this stage
reads the log the stage wrote.
"""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
FIXTURE = ROOT / "tests/fixtures/s5_3"
LAUNCHER = "kp-daemon/build/install/kp-daemon/bin/kp-daemon"
S5_2 = "b9faa67"
OLD = ROOT / "build/s5.3-two-generations" / S5_2


def files(folder):
    return {path.relative_to(folder): path.read_bytes() for path in sorted(folder.rglob("*")) if path.is_file()}


def built(tree):
    subprocess.run([str(tree / "gradlew"), "--console=plain", "-q", ":kp-daemon:installDist"], cwd=tree, check=True, timeout=1800)
    return tree / LAUNCHER


class TwoGenerations(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.new = built(ROOT)
        if not (OLD / LAUNCHER).exists():
            shutil.rmtree(OLD, ignore_errors=True)
            OLD.mkdir(parents=True)
            archive = subprocess.run(["git", "archive", "--format=tar", S5_2], cwd=ROOT, check=True, capture_output=True).stdout
            subprocess.run(["tar", "-x", "-C", str(OLD)], input=archive, check=True)
        cls.old = built(OLD)

    def setUp(self):
        self.folder = Path(tempfile.mkdtemp(prefix="s5.3-two-generations-"))
        self.addCleanup(shutil.rmtree, self.folder, ignore_errors=True)
        self.project = self.folder / "project"
        shutil.copytree(FIXTURE, self.project)

    def fold(self, launcher):
        before = files(self.project)
        result = subprocess.run([str(launcher), "fold", "--check", str(self.project), "--office", "panda"], cwd=ROOT, capture_output=True, text=True, timeout=300)
        self.assertEqual(files(self.project), before)
        return result

    def test_s5_2s_daemon_folds_a_log_this_daemon_wrote_its_jobs_passed_over(self):
        result = self.fold(self.old)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(result.stdout.splitlines(), ["last seq 14", "rules a30ab07269fe", "passed over job 3 · unknown fields kept: none"])

    def test_this_daemon_reads_every_job_record_and_passes_over_none(self):
        result = self.fold(self.new)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(result.stdout.splitlines(), ["last seq 14", "rules a30ab07269fe", "passed over none · unknown fields kept: none"])


if __name__ == "__main__":
    unittest.main()
