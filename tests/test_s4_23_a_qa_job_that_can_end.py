"""KP/P4/S4.23 T4 — the classpath tasks see their inputs (contracts.md §2.2 "For S4.23", Amendment 95).

`handshakeClasspath` and `fakeClasspath` of kp-driver and `handshakeClasspath` of kp-seat-api write a run-time classpath to a
file that `just handshake` and `just rehearse --seats fake` read. They declared their output and no input: once written, the
file was kept up to date whatever the classpath became — under another Gradle home too, its paths into the first home's
cache left in it. The seam: `./gradlew` on this checkout, the three tasks run three times — as the build has them, with an
init script that adds one file to each classpath, and as the build has them again. No test of this file starts an agent.
"""
import os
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


def gradle(*arguments, environment=None):
    run = subprocess.run(["./gradlew", "--console=plain", "-q", *arguments, *TASKS], cwd=ROOT, text=True, capture_output=True, timeout=1800,
                         env=environment)
    if run.returncode != 0:
        raise AssertionError(f"./gradlew {' '.join(arguments)} failed:\n{run.stdout}\n{run.stderr}")


def the_gradle_home():
    """The Gradle home the build runs under: GRADLE_USER_HOME, else ~/.gradle."""
    return Path(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle").resolve()


def a_second_home(folder):
    """KP/P4/S4.25 T6 (#139): a second Gradle home under [folder] that downloads nothing. Its wrapper's distributions and its
    dependency cache are the first home's, by a link each — the build runs offline from them — and nothing else of the first
    home is in it: no properties file, no build cache, no daemon. Every path the build resolves under it is the second home's."""
    first, home = the_gradle_home(), folder / "gradle-home"
    (home / "caches").mkdir(parents=True)
    (home / "wrapper").symlink_to(first / "wrapper", target_is_directory=True)
    (home / "caches" / "modules-2").symlink_to(first / "caches" / "modules-2", target_is_directory=True)
    return home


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

    def test_under_a_second_gradle_home_each_classpath_task_writes_that_homes_paths_and_back_under_the_first_its_own(self):
        # #139: a file written under one Gradle home is not kept under another — shown by a run under a second home, made under
        # the test's temporary folder, that downloads nothing (offline, from the first home's dependency cache). The second home's
        # daemon is stopped at the end; what it may still write while it goes is no failure of the test's cleanup.
        with tempfile.TemporaryDirectory(dir=ROOT / "build", ignore_cleanup_errors=True) as temp:
            home = a_second_home(Path(temp))
            second = {**os.environ, "GRADLE_USER_HOME": str(home)}
            gradle()
            first = written()
            self.assertEqual({task: str(home) in text for task, text in first.items()}, dict.fromkeys(TASKS, False))
            try:
                gradle("--offline", environment=second)
                under = written()
                self.assertEqual({task: str(home / "caches" / "modules-2") in text for task, text in under.items()}, dict.fromkeys(TASKS, True), under)
                self.assertEqual({task: str(the_gradle_home() / "caches" / "modules-2") in text for task, text in under.items()}, dict.fromkeys(TASKS, False))
            finally:
                subprocess.run(["./gradlew", "--stop"], cwd=ROOT, env=second, capture_output=True, timeout=300)
            # Back under the first home: each file names the first home's paths again, and none of the second's.
            gradle()
            self.assertEqual(written(), first)


if __name__ == "__main__":
    unittest.main()
