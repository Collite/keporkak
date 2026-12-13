"""KP/P4/S4.23 T4 — the classpath tasks see their inputs (contracts.md §2.2 "For S4.23", Amendment 95).

`handshakeClasspath` and `fakeClasspath` of kp-driver and `handshakeClasspath` of kp-seat-api write a run-time classpath to a
file that `just handshake` and `just rehearse --seats fake` read. They declared their output and no input: once written, the
file was kept up to date whatever the classpath became — under another Gradle home too, its paths into the first home's
cache left in it. The seam: `./gradlew` on this checkout, the three tasks run three times — as the build has them, with an
init script that adds one file to each classpath, and as the build has them again. No test of this file starts an agent.
"""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
# Each task and the file it writes.
TASKS = {
    ":kp-driver:handshakeClasspath": "kp-driver/build/handshake.classpath",
    ":kp-driver:fakeClasspath": "kp-driver/build/fake.classpath",
    ":kp-seat-api:handshakeClasspath": "kp-seat-api/build/handshake.classpath",
}
# One file more on each classpath a task writes: the fake agent's (kp-driver's test fixtures) and the two handshakes'.
INIT = """
allprojects { p ->
    p.afterEvaluate {
        def extra = p.files(p.findProperty('kpExtra'))
        if (p.path == ':kp-driver') {
            p.dependencies.add('testFixturesRuntimeOnly', extra)
            p.dependencies.add('handshakeRuntimeOnly', extra)
        }
        if (p.path == ':kp-seat-api') p.dependencies.add('handshakeRuntimeOnly', extra)
    }
}
"""


def gradle(*arguments):
    run = subprocess.run(["./gradlew", "--console=plain", "-q", *arguments, *TASKS], cwd=ROOT, text=True, capture_output=True, timeout=1800)
    if run.returncode != 0:
        raise AssertionError(f"./gradlew {' '.join(arguments)} failed:\n{run.stdout}\n{run.stderr}")


def written():
    return {task: (ROOT / path).read_text() for task, path in TASKS.items()}


class TheClasspathTasksSeeTheirInputs(unittest.TestCase):
    def test_each_classpath_task_writes_its_file_again_when_the_classpath_it_writes_changes(self):
        with tempfile.TemporaryDirectory(dir=ROOT / "build") as temp:
            extra = Path(temp) / "an-extra-entry.jar"
            extra.write_bytes(b"")
            init = Path(temp) / "extra.init.gradle"
            init.write_text(INIT)

            gradle()
            self.assertEqual({task: str(extra) in text for task, text in written().items()}, dict.fromkeys(TASKS, False))
            # The classpath changed: each file is written again, and names the file added.
            gradle("--init-script", str(init), f"-PkpExtra={extra}")
            self.assertEqual({task: str(extra) in text.split(":") for task, text in written().items()}, dict.fromkeys(TASKS, True))
            # And back: none keeps it.
            gradle()
            self.assertEqual({task: str(extra) in text for task, text in written().items()}, dict.fromkeys(TASKS, False))


if __name__ == "__main__":
    unittest.main()
