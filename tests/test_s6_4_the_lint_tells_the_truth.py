"""KP/P6/S6.4 — the lint tells the truth (D-470, D-482, D-487; #322, #310).

T2 — `just lint` on a cold tree (#322): a new clone of the checkout's head in a temporary folder, nothing of it built, runs
`just lint` green, kp-rules built by one Gradle run that has ended before any other Gradle run starts — the clone's
`gradlew` wrapped to note when each run starts and ends — and no line of its output is a second Gradle or Kotlin daemon
fighting the first. The race is one red in five cold runs (#322), so its lines alone would hold the mend by chance; the
order of the runs holds it every time. What it reuses: the
Gradle user home (the wrapper's distribution and the dependencies, never fetched again), and the checkout's Python
environment, copied into the clone (its stamp says the requirements are installed, so pip is not run). What it does not:
the build cache, switched off for the clone's builds (`org.gradle.caching=false`), so that kp-rules is compiled there as on
CI's empty cache, and not taken from another worktree's results. Slow: a line of build-support/slow-specs.txt.
T3, T5 — the two lints of build-support/check_specs.py, on fixture trees written here: each form a case taken out in is red
once, and green when its comment names its issue; a real-time wait outside a bounded poll is red, and green in a poll or
on a line of the list.
T8 — the gate's step `specs` (#310), run as the gate's recipe writes it, on a fixture tree whose slow list names nothing:
the step fails before Gradle starts.
"""
from contextlib import redirect_stdout
import io
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "build-support"))
import check_specs  # noqa: E402

FIGHTS = ("Detected multiple Kotlin daemon sessions", "Could not delete", "Timeout waiting to lock", "is currently in use by another Gradle")


def write(path, text=""):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)


def recipe(name):
    """The recipe [name] of the checkout's justfile: its line and its indented body."""
    lines = (ROOT / "justfile").read_text().splitlines()
    at = next(index for index, line in enumerate(lines) if line == f"{name}:" or line.startswith(f"{name}: "))
    body = []
    for line in lines[at + 1:]:
        if line and not line.startswith(" "):
            break
        body.append(line)
    return "\n".join(body) + "\n"


# ---- T2: just lint on a cold tree

def cold_lint(clone):
    """`just lint` run in [clone], its build cache off: (exit, its output and each part's, as the recipe prints them) — what
    just echoes on stderr first, so that the recipe's own last line is the last."""
    environment = {**os.environ, "GRADLE_OPTS": (os.environ.get("GRADLE_OPTS", "") + " -Dorg.gradle.caching=false").strip()}
    just = shutil.which("just")
    ran = subprocess.run([just, "--justfile", str(clone / "justfile"), "--working-directory", str(clone), "lint"],
                         cwd=clone, env=environment, text=True, capture_output=True, timeout=1800)
    return ran.returncode, ran.stderr + ran.stdout


GRADLE_SHIM = """#!/bin/sh
here=$(cd "$(dirname "$0")" && pwd)
echo "start $(date +%s%N) $$ $*" >> "$here/build/gradle-runs.log"
"$here/gradlew.real" "$@"
status=$?
echo "end $(date +%s%N) $$" >> "$here/build/gradle-runs.log"
exit $status
"""


def gradle_runs(clone):
    """Each Gradle run of [clone], in the order they started: (start, end, its arguments), in nanoseconds."""
    starts, ends = {}, {}
    for line in (clone / "build/gradle-runs.log").read_text().splitlines():
        word, at, pid, *rest = line.split(" ", 3) + [""]
        (starts if word == "start" else ends)[pid] = (int(at), rest[0].strip()) if word == "start" else int(at)
    return sorted((start, ends.get(pid), arguments) for pid, (start, arguments) in starts.items())


def a_clone(into):
    """A new clone of the checkout's head in [into], nothing built; the checkout's Python environment copied into it, and its
    `gradlew` wrapped to note each run's start and end in build/gradle-runs.log."""
    head = subprocess.run(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True, capture_output=True, check=True).stdout.strip()
    subprocess.run(["git", "clone", "--quiet", "--shared", "--no-checkout", str(ROOT), str(into)], check=True)
    subprocess.run(["git", "checkout", "--quiet", "--detach", head], cwd=into, check=True)
    shutil.copytree(ROOT / "build/python", into / "build/python", symlinks=True)
    (into / "gradlew").rename(into / "gradlew.real")
    write(into / "gradlew", GRADLE_SHIM)
    (into / "gradlew").chmod(0o755)
    return into


class TheLintOnAColdTree(unittest.TestCase):
    def test_a_new_clone_runs_the_lint_green_and_no_second_daemon_fights_the_first(self):
        self.assertIsNotNone(shutil.which("just"), "just is not on PATH")
        with tempfile.TemporaryDirectory(prefix="kp-cold-lint-") as folder:
            clone = a_clone(Path(folder) / "clone")
            self.assertFalse((clone / "kp-rules/build").exists(), "the clone is built already")
            code, said = cold_lint(clone)
            fights = [line for line in said.splitlines() if any(fight in line for fight in FIGHTS)]
            self.assertEqual(fights, [], said[-6000:])
            self.assertNotIn("FROM-CACHE", said, "the clone's build took results from the build cache: it was not cold")
            runs = gradle_runs(clone)
            first, others = runs[0], runs[1:]
            self.assertIn(":kp-rules:jar", first[2], runs)
            self.assertIsNotNone(first[1], runs)
            self.assertEqual([run for run in others if run[0] < first[1]], [], "a Gradle run started before kp-rules was built")
            self.assertEqual(code, 0, said[-6000:])
            self.assertRegex(said.strip().splitlines()[-1], r"^== just lint: [0-9]+ s$")


# ---- T3, T5: the lints of the specs, on fixture trees

KT = "kp-fix/src/test/kotlin/kp/fix/"


def lint(root):
    out = io.StringIO()
    with redirect_stdout(out):
        code = check_specs.main(["--root", str(root)])
    return code, out.getvalue()


class Tree(unittest.TestCase):
    """A fixture checkout: one Kotlin spec file, one Python test module and the list of allowed waits, each as given."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        write(self.root / check_specs.LIST, "# the list\n")

    def tearDown(self):
        self.temp.cleanup()

    def kotlin(self, *lines, name="TheSpec.kt"):
        write(self.root / KT / name, "package kp.fix\n\nclass TheSpec : StringSpec({\n" + "".join(line + "\n" for line in lines) + "})\n")

    def python(self, *lines):
        write(self.root / "tests/test_fix.py", "import unittest\n\n\nclass Fix(unittest.TestCase):\n" + "".join(line + "\n" for line in lines))

    def allow(self, *lines):
        write(self.root / check_specs.LIST, "# the list\n" + "".join(line + "\n" for line in lines))

    def failures(self):
        code, said = lint(self.root)
        return code, [line for line in said.splitlines() if not line.startswith("specs: ")], said


class ACaseTakenOutNamesItsIssue(Tree):
    KOTLIN_FORMS = {
        "Kotest's enabled = false": '    "a case".config(enabled = false) { }',
        "Kotest's enabledIf = { false }": '    "a case".config(enabledIf = { false }) { }',
        "Kotest's x-prefixed case": '    xtest("a case") { }',
        "Kotest's !-prefixed case": '    "!a case" { }',
        "Kotest's @Ignored": "    @Ignored",
        "JUnit's @Disabled": "    @Disabled",
        "JUnit's @Ignore": "    @Ignore",
    }
    PYTHON_FORMS = {
        "unittest's skip": '    @unittest.skip("broken")',
        "pytest's skip": "    @pytest.mark.skip",
        "a skipIf that is always true": '    @unittest.skipIf(True, "broken")',
        "a skipUnless that is never true": '    @unittest.skipUnless(False, "broken")',
    }

    def test_each_kotlin_form_is_red_with_its_file_and_line_and_green_when_its_comment_names_the_issue(self):
        for form, line in self.KOTLIN_FORMS.items():
            with self.subTest(form=form):
                self.kotlin("    // taken out: it fails by chance", line)
                code, failures, said = self.failures()
                self.assertEqual(code, 1, said)
                self.assertEqual(failures, [f"{KT}TheSpec.kt:5: a case taken out ({form}) and no Collite/keporkak#<n> at it names "
                                            "what puts it back"])
                self.kotlin("    // taken out: it fails by chance. Collite/keporkak#182 names it", line)
                self.assertEqual(self.failures()[:2], (0, []))

    def test_each_python_form_is_red_and_green_when_its_comment_names_the_issue(self):
        for form, line in self.PYTHON_FORMS.items():
            with self.subTest(form=form):
                self.python(line, "    def test_it(self):", "        pass")
                code, failures, said = self.failures()
                self.assertEqual((code, failures), (1, [f"tests/test_fix.py:5: a case taken out ({form}) and no Collite/keporkak#<n> "
                                                        "at it names what puts it back"]), said)
                self.python("    # Collite/keporkak#7 puts it back", line, "    def test_it(self):", "        pass")
                self.assertEqual(self.failures()[:2], (0, []))

    def test_an_issue_cited_at_one_case_is_not_cited_at_the_next(self):
        # The comment at the case is the comment lines right above it: an issue further up, past code, names another case
        # (B3 of review-089).
        self.kotlin("    // taken out: it fails by chance. Collite/keporkak#182 names it",
                    '    "a case".config(enabled = false) { }',
                    '    "a case that runs" { }',
                    "    // taken out: it fails too",
                    '    "another case".config(enabled = false) { }')
        self.assertEqual(self.failures()[:2], (1, [f"{KT}TheSpec.kt:8: a case taken out (Kotest's enabled = false) and no "
                                                   "Collite/keporkak#<n> at it names what puts it back"]))
        (self.root / KT / "TheSpec.kt").unlink()
        self.python("    # Collite/keporkak#7 puts it back", '    @unittest.skip("broken")', "    def test_it(self):", "        pass",
                    "", '    @unittest.skip("broken too")', "    def test_that(self):", "        pass")
        self.assertEqual(self.failures()[:2], (1, ["tests/test_fix.py:10: a case taken out (unittest's skip) and no "
                                                   "Collite/keporkak#<n> at it names what puts it back"]))

    def test_a_skipTest_no_condition_opens_is_taken_out_and_one_under_an_if_is_not(self):
        self.python("    def test_it(self):", '        self.skipTest("broken")')
        self.assertEqual(self.failures()[1], ["tests/test_fix.py:6: a case taken out (a skipTest no condition opens) and no "
                                              "Collite/keporkak#<n> at it names what puts it back"])
        self.python("    def test_it(self):", "        if not TOOL:", '            self.skipTest("no tool")')
        self.assertEqual(self.failures()[:2], (0, []))
        self.python("    def test_it(self):", "        raise unittest.SkipTest('broken')")
        self.assertEqual(len(self.failures()[1]), 1)

    def test_a_case_that_runs_when_its_environment_is_given_is_not_taken_out(self):
        self.kotlin('    "a case".config(enabledIf = { runs("the fence") }) { }',
                    '    "a copy".config(enabled = from != null && to != null) { }')
        self.python('    @unittest.skipUnless(COUNT, "on demand: KP_MANY=<n>")', "    def test_it(self):", "        pass",
                    '    @unittest.skipIf(not shutil.which("just"), "no just")', "    def test_that(self):", "        pass")
        self.assertEqual(self.failures()[:2], (0, []))

    def test_a_form_in_a_string_or_a_comment_is_not_read(self):
        self.kotlin('    val text = "\\"a case\\".config(enabled = false) { }"',
                    '    // "a case".config(enabled = false) { }',
                    '    val raw = """',
                    '        "a case".config(enabled = false) { }',
                    '    """')
        self.assertEqual(self.failures()[:2], (0, []))

    def test_the_checkout_s_cases_taken_out_each_name_an_issue(self):
        code, said = lint(ROOT)
        self.assertEqual([line for line in said.splitlines() if "a case taken out" in line], [])
        self.assertIn("Collite/keporkak#289", (ROOT / "kp-daemon/src/test/kotlin/kp/daemon/carried/AScheduledSeatsJobSpec.kt").read_text())


class ASpecDoesNotWaitOnTheClock(Tree):
    def test_a_sleep_outside_a_bounded_poll_is_red_with_its_file_and_line(self):
        self.kotlin('    "a case" {', "        Thread.sleep(2_000)", "        held.calls() shouldBe \"\"", "    }")
        self.python("    def test_it(self):", "        time.sleep(0.5)")
        code, failures, said = self.failures()
        self.assertEqual(code, 1)
        self.assertEqual(failures, [f"{KT}TheSpec.kt:5: a real-time wait outside a bounded poll, not in {check_specs.LIST}: Thread.sleep(2_000)",
                                    f"tests/test_fix.py:6: a real-time wait outside a bounded poll, not in {check_specs.LIST}: time.sleep(0.5)"])

    def test_each_form_of_a_wait_is_seen(self):
        for wait in ("Thread.sleep(10)", "TimeUnit.SECONDS.sleep(1)", "LockSupport.parkNanos(10)", "delay(10)"):
            with self.subTest(wait=wait):
                self.kotlin(f"        {wait}")
                self.assertEqual(len(self.failures()[1]), 1, wait)

    def test_a_sleep_inside_a_bounded_poll_s_own_helper_is_not_a_failure(self):
        self.kotlin("    fun until(what: String, seconds: Long = 30, done: () -> Boolean) {",
                    "        val end = System.nanoTime() + seconds * 1_000_000_000",
                    "        while (!done()) {",
                    "            followTheirRenders()",
                    '            check(System.nanoTime() < end) { "$what did not happen in ${seconds}s" }',
                    "            Thread.sleep(200)",
                    "        }",
                    "    }",
                    "    fun seen() { while (!ready.exists() && System.nanoTime() < until) Thread.sleep(50) }")
        self.python("    def holds(self):",
                    "        deadline = time.monotonic() + LIMIT",
                    "        while not holds():",
                    "            self.assertLess(time.monotonic(), deadline, what)",
                    "            time.sleep(0.02)")
        self.assertEqual(self.failures()[:2], (0, []))

    def test_a_loop_bounded_by_no_clock_is_no_bounded_poll(self):
        self.kotlin('    fun seen() { while (none()) Thread.sleep(100) }')
        self.python("    def told(self):", "        for _ in range(3000):", "            time.sleep(0.1)")
        self.assertEqual(len(self.failures()[1]), 2)

    def test_a_wait_in_a_string_or_a_comment_is_not_read(self):
        self.kotlin('    val agent = "import time; time.sleep(120)"',
                    "    // Thread.sleep(2_000) would do it",
                    '    val script = """',
                    "        time.sleep(0.1)",
                    '    """')
        self.python('    PROGRAM = """', "time.sleep(LIMIT)", '"""', "    # time.sleep(1)")
        self.assertEqual(self.failures()[:2], (0, []))

    def test_a_listed_wait_is_green_under_its_reason_and_the_last_line_counts_them(self):
        self.kotlin("        Thread.sleep(QUIET_MILLIS)", "        Thread.sleep(QUIET_MILLIS)", "        Thread.sleep(300)")
        self.allow("[quiet]", f"{KT}TheSpec.kt | Thread.sleep(QUIET_MILLIS)", f"{KT}TheSpec.kt | Thread.sleep(QUIET_MILLIS)",
                   "[Collite/keporkak#400]", f"{KT}TheSpec.kt | Thread.sleep(300)")
        code, failures, said = self.failures()
        self.assertEqual((code, failures), (0, []), said)
        self.assertEqual(said.strip().splitlines()[-1], "specs: 3 waits allowed — 2 for good (quiet 2, fixture 0, clock 0, poll 0), "
                                                        "1 with an issue to mend them")

    def test_a_wait_the_file_has_once_more_than_the_list_is_red(self):
        self.kotlin("        Thread.sleep(QUIET_MILLIS)", "        Thread.sleep(QUIET_MILLIS)")
        self.allow("[quiet]", f"{KT}TheSpec.kt | Thread.sleep(QUIET_MILLIS)")
        self.assertEqual(self.failures()[1], [f"{KT}TheSpec.kt:4: a real-time wait outside a bounded poll, not in {check_specs.LIST}: "
                                              "Thread.sleep(QUIET_MILLIS)",
                                              f"{KT}TheSpec.kt:5: a real-time wait outside a bounded poll, not in {check_specs.LIST}: "
                                              "Thread.sleep(QUIET_MILLIS)"])

    def test_a_line_of_the_list_that_names_nothing_is_red(self):
        self.kotlin("        Thread.sleep(300)")
        self.allow("[quiet]", f"{KT}TheSpec.kt | Thread.sleep(300)", f"{KT}Gone.kt | Thread.sleep(300)")
        self.assertEqual(self.failures()[1], [f"allowed-waits.txt:4: {KT}Gone.kt | Thread.sleep(300) — names no wait of the tree"])
        self.allow(f"{KT}TheSpec.kt | Thread.sleep(300)")
        self.assertEqual(self.failures()[1], [f"allowed-waits.txt:2: {KT}TheSpec.kt | Thread.sleep(300) — names no reason and no issue"])
        self.allow("[Collite/keporkak#?]", f"{KT}TheSpec.kt | Thread.sleep(300)")
        self.assertEqual(self.failures()[1], ["allowed-waits.txt:2: [Collite/keporkak#?] is no reason: one of quiet, fixture, clock, "
                                              "poll, or Collite/keporkak#<n>",
                                              f"allowed-waits.txt:3: {KT}TheSpec.kt | Thread.sleep(300) — names no reason and no issue"])

    def test_the_lints_read_no_network_and_build_nothing(self):
        source = (ROOT / "build-support/check_specs.py").read_text()
        for word in ("urllib", "http", "socket", "subprocess", "gh "):
            self.assertNotIn(f"import {word}", source)


# ---- T3, T5: `just lint` fails on them — its part `specs`, as the recipe writes it (B1 of review-089)

class TheLintsPartFailsOnTheLints(unittest.TestCase):
    """The part `specs` of the `lint` recipe, run on a fixture tree as the recipe writes it: the real check_specs.py, and
    spec.py faked — it notes that it ran and exits as it is told — so that no Gradle runs."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        part = re.search(r'if \[ "\$part" = specs \]; then\n(.*?)\n\s*else\n', recipe("lint"), re.DOTALL)
        self.assertIsNotNone(part, "the lint has a part `specs`")
        self.part = part.group(1)
        write(self.root / check_specs.LIST, "# the list\n")
        shutil.copy(ROOT / "build-support/check_specs.py", self.root / "build-support/check_specs.py")
        write(python := self.root / "build/python/bin/python", f"#!/bin/sh\nexec {sys.executable} \"$@\"\n")
        python.chmod(0o755)
        self.specs(0)

    def tearDown(self):
        self.temp.cleanup()

    def specs(self, code):
        write(self.root / "build-support/spec.py", f"from pathlib import Path\nimport sys\nPath('spec-ran').write_text('')\nsys.exit({code})\n")

    def run_part(self):
        (self.root / "spec-ran").unlink(missing_ok=True)
        ran = subprocess.run(["sh", "-c", self.part], cwd=self.root, text=True, capture_output=True)
        self.assertTrue((self.root / "spec-ran").exists(), "the three specs did not run")
        return ran.returncode, ran.stdout + ran.stderr

    def test_a_clean_tree_is_green(self):
        self.assertEqual(self.run_part(), (0, "specs: cases taken out — each names its issue\n"
                                              "specs: 0 waits allowed — 0 for good (quiet 0, fixture 0, clock 0, poll 0), 0 with an issue to mend them\n"))

    def test_a_case_taken_out_with_no_issue_fails_the_part_with_its_file_and_line(self):
        write(self.root / KT / "TheSpec.kt", 'package kp.fix\n\nclass TheSpec : StringSpec({\n    xtest("a case") { }\n})\n')
        code, said = self.run_part()
        self.assertNotEqual(code, 0, said)
        self.assertIn(f"{KT}TheSpec.kt:4: a case taken out (Kotest's x-prefixed case)", said)

    def test_a_wait_not_in_the_list_fails_the_part_with_its_file_and_line(self):
        write(self.root / "tests/test_fix.py", "import time\n\n\ndef test_it():\n    time.sleep(1)\n")
        code, said = self.run_part()
        self.assertNotEqual(code, 0, said)
        self.assertIn(f"tests/test_fix.py:5: a real-time wait outside a bounded poll, not in {check_specs.LIST}", said)

    def test_the_three_specs_failing_fail_the_part_on_a_clean_tree(self):
        self.specs(1)
        self.assertNotEqual(self.run_part()[0], 0)


# ---- T8: the gate's step `specs` with a wrong slow list

class TheGatesSpecsStepWithAWrongList(unittest.TestCase):
    def test_a_slow_list_that_names_nothing_fails_the_step_before_gradle_starts(self):
        arm = re.search(r"^\s*specs\) (.*) ;;$", recipe("gate"), re.MULTILINE)
        self.assertIsNotNone(arm, "the gate has a step `specs`")
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "build-support").mkdir()
            for name in ("spec.py", "mutant.py"):
                shutil.copy(ROOT / "build-support" / name, root / "build-support" / name)
            write(root / "build-support/slow-specs.txt", "# the header\nkp-gone:GoneSpec   12 s\n")
            write(root / "kp-jvm/src/test/kotlin/kp/jvm/TheJvmSpec.kt", "package kp.jvm\n\nclass TheJvmSpec : StringSpec()\n")
            python = root / "build/python/bin/python"
            write(python, f"#!/bin/sh\nexec {sys.executable} \"$@\"\n")
            python.chmod(0o755)
            write(root / "gradlew", "#!/bin/sh\necho \"$*\" > gradle-started\n")
            (root / "gradlew").chmod(0o755)
            ran = subprocess.run(["sh", "-c", arm.group(1)], cwd=root, text=True, capture_output=True)
            self.assertNotEqual(ran.returncode, 0, ran.stdout + ran.stderr)
            self.assertIn("error: slow-specs.txt:2: 'kp-gone:GoneSpec' names no spec class of kp-gone", ran.stdout)
            self.assertFalse((root / "gradle-started").exists(), "Gradle started on a wrong slow list")


if __name__ == "__main__":
    unittest.main()
