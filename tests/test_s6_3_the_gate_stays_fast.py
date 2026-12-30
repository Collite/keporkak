"""KP/P6/S6.3 — the gate stays fast (D-478; #248, #226, #247, #245, #215).

T2 — every spec runs somewhere: each Kotlin spec class of every module's test source sets and each Python test module under
tests/ runs in `just gate`, or is named in build-support/slow-specs.txt and so runs in `just check`, never in neither; a line
of the list that names no spec class or test module is a failure with the line. The seam is the checkout itself, read as the
gate and the check read it: `build-support/spec.py`'s reading of the list and the modules' source sets.
T5 — a slow spec is one class (#247): on a fixture module built here in a temporary folder, never a module of the build.
T6 — one place for the line (#245): the justfile's comments on the gate name no threshold that disagrees with the list's.
T7 — `just spec` and `just mutant` see a multiplatform module (#215): on a fixture checkout, with no Gradle run.
"""
from contextlib import redirect_stdout
import io
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "build-support"))
import mutant  # noqa: E402
import spec  # noqa: E402

LIST = ROOT / "build-support/slow-specs.txt"


def included_modules(root=ROOT):
    """The modules settings.gradle.kts includes: the ones whose test tasks `test` and `build` run."""
    settings = (root / "settings.gradle.kts").read_text()
    return set(re.findall(r'"(kp-[\w-]+)"', "".join(re.findall(r"include\(([^)]*)\)", settings))))


def where_each_spec_runs(root=ROOT, listed=LIST):
    """Each Kotlin spec class and Python test module of [root], with where it runs: `gate`, `check` or `neither`; and the
    list's wrong lines."""
    kotlin, python, wrong = spec.slow_classes(listed, root)
    modules = included_modules(root)
    runs = {}
    for folder in sorted(path for path in root.glob("kp-*/src/*/kotlin") if path.is_dir()):
        module, source_set = folder.parts[-4], folder.parts[-2]
        try:
            task = mutant.test_task(module, root)
        except mutant.TwoTestTasks:
            task = None
        compiled = module in modules and mutant.SOURCE_SETS.get(f"src/{source_set}/kotlin") == task
        for source in sorted(folder.rglob("*Spec.kt")):
            qualified = ".".join(source.relative_to(folder).with_suffix("").parts)
            hero = source.relative_to(folder).as_posix().startswith(mutant.HERO)
            listed_here = qualified in kotlin.get(module, [])
            runs[f"{module}:{qualified}"] = "neither" if not compiled else "check" if hero or listed_here else "gate"
    tests = root / "tests"
    for source in sorted(tests.rglob("test_*.py")):
        # The gate runs tests/test_*.py but the listed; the check discovers test_*.py under tests/ and its packages.
        top = source.parent == tests
        package = all((folder / "__init__.py").is_file() for folder in source.relative_to(tests).parents if folder != Path("."))
        name = source.stem if top else source.relative_to(tests).as_posix()
        runs[f"python:{name}"] = ("check" if source.stem in python else "gate") if top else ("check" if package else "neither")
    return runs, wrong


def write(path, text=""):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)


def kotlin_spec(root, module, source_set, qualified):
    package, _, name = qualified.rpartition(".")
    write(root / module / "src" / source_set / "kotlin" / Path(*package.split(".")) / f"{name}.kt",
          f"package {package}\n\nclass {name} : StringSpec()\n")


# ---- T2: every spec runs somewhere

class EverySpecRunsSomewhere(unittest.TestCase):
    def test_each_spec_class_and_test_module_of_the_checkout_runs_in_the_gate_or_the_check(self):
        runs, wrong = where_each_spec_runs()
        self.assertEqual(wrong, [], "lines of the slow-spec list that name no spec class or test module")
        self.assertEqual(sorted(name for name, where in runs.items() if where == "neither"), [],
                         "specs that run neither in `just gate` nor in `just check`")
        # The reading is not empty: every module's specs are seen, the multiplatform ones among them.
        self.assertGreater(sum(1 for name in runs if name.startswith("kp-daemon:")), 100)
        self.assertIn("gate", {where for name, where in runs.items() if name.startswith("kp-cast:")})
        self.assertEqual(runs["kp-engine:kp.engine.WalksCoveredSpec"], "check")
        self.assertEqual(runs["python:test_s3_8_after_the_first_wave"], "check")

    def test_a_spec_whose_source_set_its_module_does_not_compile_runs_in_neither(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            write(root / "settings.gradle.kts", 'include("kp-jvm", "kp-multi")\n')
            write(root / "tests/test_here.py")
            write(LISTED := root / "slow.txt", "# none\n")
            kotlin_spec(root, "kp-jvm", "test", "kp.jvm.RunsSpec")
            kotlin_spec(root, "kp-multi", "commonTest", "kp.multi.RunsSpec")
            kotlin_spec(root, "kp-multi", "jvmTest", "kp.multi.AlsoRunsSpec")
            kotlin_spec(root, "kp-left", "test", "kp.left.NotIncludedSpec")
            write(root / "tests/lost/test_nowhere.py")
            runs, wrong = where_each_spec_runs(root, LISTED)
        self.assertEqual(wrong, [])
        self.assertEqual(runs, {"kp-jvm:kp.jvm.RunsSpec": "gate", "kp-multi:kp.multi.RunsSpec": "gate",
                                "kp-multi:kp.multi.AlsoRunsSpec": "gate", "kp-left:kp.left.NotIncludedSpec": "neither",
                                "python:test_here": "gate", "python:lost/test_nowhere.py": "neither"})

    def test_a_line_that_names_nothing_is_a_failure_with_its_line(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            kotlin_spec(root, "kp-jvm", "test", "kp.jvm.RunsSpec")
            write(root / "tests/test_here.py")
            write(listed := root / "slow.txt", "# a header\nkp-jvm:RunsSpec   12 s\nkp-jvm:GoneSpec   11 s\npython:test_gone  13 s\n"
                                                "python:test_here  14 s\nkp-gone:RunsSpec  15 s\n")
            kotlin, python, wrong = spec.slow_classes(listed, root)
            out = io.StringIO()
            with redirect_stdout(out):
                code = spec.write_slow_script(root / "slow.gradle", listed, root)
            written = (root / "slow.gradle").exists()
        self.assertEqual(kotlin, {"kp-jvm": ["kp.jvm.RunsSpec"]})
        self.assertEqual(python, {"test_here"})
        self.assertEqual(wrong, ["slow.txt:3: 'kp-jvm:GoneSpec' names no spec class of kp-jvm",
                                 "slow.txt:4: 'python:test_gone' names no test module of tests/",
                                 "slow.txt:6: 'kp-gone:RunsSpec' names no spec class of kp-gone"])
        self.assertEqual(code, 3)
        self.assertFalse(written, "a wrong list wrote the gate's script")
        self.assertIn("error: slow.txt:3: 'kp-jvm:GoneSpec' names no spec class of kp-jvm", out.getvalue())


# ---- T5: a slow spec is one class

class ASlowSpecIsOneClass(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        kotlin_spec(self.root, "kp-twins", "test", "kp.twins.a.TwinSpec")
        kotlin_spec(self.root, "kp-twins", "test", "kp.twins.b.TwinSpec")
        kotlin_spec(self.root, "kp-twins", "test", "kp.twins.a.OtherSpec")

    def tearDown(self):
        self.temp.cleanup()

    def gate_script(self, line):
        write(listed := self.root / "slow.txt", f"# header\n{line}\n")
        out = io.StringIO()
        with redirect_stdout(out):
            code = spec.write_slow_script(self.root / "slow.gradle", listed, self.root)
        script = (self.root / "slow.gradle").read_text() if (self.root / "slow.gradle").exists() else None
        return code, out.getvalue(), script

    def test_a_simple_name_two_specs_of_the_module_share_fails_the_gate_and_names_both(self):
        code, said, script = self.gate_script("kp-twins:TwinSpec   12 s")
        self.assertEqual(code, 3, said)
        self.assertIsNone(script)
        self.assertIn("'kp-twins:TwinSpec' names 2 spec classes of kp-twins — kp.twins.a.TwinSpec, kp.twins.b.TwinSpec", said)

    def test_a_qualified_name_leaves_out_that_class_and_its_nested_ones_and_the_other_runs(self):
        code, said, script = self.gate_script("kp-twins:kp.twins.a.TwinSpec   12 s")
        self.assertEqual(code, 0, said)
        self.assertEqual(script.splitlines()[0], "def slow = ['kp-twins': ['kp/twins/a/TwinSpec.class', 'kp/twins/a/TwinSpec$*.class']]")
        self.assertNotIn("kp/twins/b/", script)
        self.assertNotIn("**", script, "an exclusion that reaches into every package")

    def test_a_simple_name_one_spec_has_is_that_class_by_its_package(self):
        code, said, script = self.gate_script("kp-twins:OtherSpec   12 s")
        self.assertEqual(code, 0, said)
        self.assertIn("['kp/twins/a/OtherSpec.class', 'kp/twins/a/OtherSpec$*.class']", script)

    def test_every_line_of_the_checkout_s_list_names_one_class(self):
        kotlin, _, wrong = spec.slow_classes()
        self.assertEqual(wrong, [])
        self.assertEqual(sorted(kotlin["kp-engine"]), ["kp.engine.EngineJudgesSpec", "kp.engine.WalksCoveredSpec"])


# ---- T6: one place for the line

def recipe(name, with_comment=False):
    """The recipe [name] of the checkout's justfile: its line and its indented body; with its comment above it, asked."""
    lines = (ROOT / "justfile").read_text().splitlines()
    at = next(index for index, line in enumerate(lines) if line == f"{name}:" or line.startswith(f"{name}: "))
    above = at
    while with_comment and above > 0 and lines[above - 1].startswith("#"):
        above -= 1
    body = []
    for line in lines[at + 1:]:
        if line and not line.startswith(" "):
            break
        body.append(line)
    return "\n".join(lines[above:at + 1] + body) + "\n"


def durations(text):
    """Every duration [text] names, in seconds, in whatever words (#311): "over 60 s", "60-second", "over 60 seconds",
    "60s", "60 sec", "a 2-minute", "1 min" — a number then a unit of seconds or minutes, by a space, a hyphen or nothing."""
    units = {"s": 1, "sec": 1, "secs": 1, "second": 1, "seconds": 1, "min": 60, "mins": 60, "minute": 60, "minutes": 60}
    return [int(number) * units[unit.lower()]
            for number, unit in re.findall(r"\b(\d+)(?:\s*|-)(seconds?|secs?|s|minutes?|mins?)\b", text, re.IGNORECASE)]


class OnePlaceForTheLine(unittest.TestCase):
    def test_no_threshold_in_the_gate_s_comments_disagrees_with_the_list_s_header(self):
        header = re.search(r"took over (\d+) s", LIST.read_text())
        self.assertIsNotNone(header, "the slow-spec list's header names its line")
        comments = [line.strip() for line in recipe("gate", with_comment=True).splitlines() if line.strip().startswith("#")]
        said = [number for line in comments for number in durations(line)]
        self.assertTrue(all(number == int(header.group(1)) for number in said), (said, header.group(0)))
        # The comment points to the header and repeats no number.
        self.assertEqual(said, [])
        self.assertIn("by the line its own header gives", " ".join(comments))

    def test_the_lint_reads_a_duration_in_each_form_the_issue_names_and_their_kin(self):
        for comment, seconds in [("# a spec over 60 s is slow", [60]), ("# a spec over 60 seconds is slow", [60]),
                                 ("# a 60-second spec is slow", [60]), ("# slower than 60s", [60]),
                                 ("# above 60 sec", [60]), ("# a spec of 1 second", [1]), ("# a 2-minute spec", [120]),
                                 ("# more than 1 min", [60]), ("# under 90 Seconds", [90])]:
            with self.subTest(comment):
                self.assertEqual(durations(comment), seconds)

    def test_the_lint_reads_no_duration_in_a_number_that_is_none(self):
        for comment in ["# #245: the number is written there alone", "# KP S5.2 T8; D-453, D-463", "# 3 specs, 2 steps",
                        "# the 60th spec"]:
            with self.subTest(comment):
                self.assertEqual(durations(comment), [])


# ---- T7: a multiplatform module, seen

class Run:
    """spec.py's main on [root], its Gradle run faked: the command it was given; the cases it reports are [cases]."""

    def __init__(self, root, cases=()):
        self.root, self.reported, self.command = root, list(cases), None

    def __call__(self, arguments):
        def gradle(command, environment=None):
            self.command = command
            return subprocess.CompletedProcess(command, 0, "")
        out = io.StringIO()
        with mock.patch.object(spec, "ROOT", self.root), mock.patch.object(spec, "run_gradle", gradle), \
                mock.patch.object(spec, "cases", lambda tasks: self.reported), redirect_stdout(out):
            code = spec.main(arguments)
        return code, out.getvalue()


class AMultiplatformModuleIsSeen(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        kotlin_spec(self.root, "kp-jvm", "test", "kp.jvm.TheJvmSpec")
        kotlin_spec(self.root, "kp-multi", "commonTest", "kp.multi.TheCommonSpec")
        kotlin_spec(self.root, "kp-multi", "jvmTest", "kp.multi.TheJvmOnlySpec")
        kotlin_spec(self.root, "kp-daemon", "test", "kp.daemon.hero.HeroesSpec")

    def tearDown(self):
        self.temp.cleanup()

    def test_the_finder_names_jvmTest_for_a_multiplatform_module_and_test_for_a_jvm_one(self):
        self.assertEqual(mutant.tasks_for("kp-multi:TheCommonSpec", self.root), ([":kp-multi:jvmTest"], "TheCommonSpec"))
        self.assertEqual(mutant.tasks_for("TheJvmOnlySpec", self.root), ([":kp-multi:jvmTest"], "TheJvmOnlySpec"))
        self.assertEqual(mutant.tasks_for("kp.multi.TheCommonSpec", self.root), ([":kp-multi:jvmTest"], "kp.multi.TheCommonSpec"))
        self.assertEqual(mutant.tasks_for("kp-jvm:TheJvmSpec", self.root), ([":kp-jvm:test"], "TheJvmSpec"))
        self.assertEqual(mutant.tasks_for("HeroesSpec", self.root), ([":kp-daemon:hero"], "HeroesSpec"))
        self.assertEqual(mutant.tasks_for("The*Spec", self.root)[0], [":kp-jvm:test", ":kp-multi:jvmTest"])
        self.assertEqual(spec.spec_classes("kp-multi", self.root), ["TheCommonSpec", "TheJvmOnlySpec"])
        self.assertEqual(spec.modules(self.root), ["kp-daemon", "kp-jvm", "kp-multi"])

    def test_just_spec_runs_a_multiplatform_spec_in_jvmTest_and_prints_its_cases(self):
        run = Run(self.root, [("kp-multi", "TheCommonSpec", "a case", None)])
        code, said = run(["kp-multi:TheCommonSpec"])
        self.assertEqual(code, 0, said)
        self.assertEqual(run.command[run.command.index(":kp-multi:jvmTest"):], [":kp-multi:jvmTest", "--rerun", "--tests", "TheCommonSpec"])
        self.assertIn("kp-multi · TheCommonSpec — a case — passed", said)

    def test_a_filter_that_names_nothing_still_exits_3(self):
        run = Run(self.root)
        code, said = run(["kp-multi:NoSuchSpec"])
        self.assertEqual(code, 3, said)
        self.assertIsNone(run.command)
        code, said = run(["kp-multi"])
        self.assertEqual(code, 3, said)
        self.assertIn("  kp-multi:TheCommonSpec", said)

    def test_a_module_with_specs_for_both_test_and_jvmTest_is_refused(self):
        kotlin_spec(self.root, "kp-multi", "test", "kp.multi.AStraySpec")
        run = Run(self.root)
        code, said = run(["kp-multi:TheCommonSpec"])
        self.assertEqual(code, 3, said)
        self.assertIsNone(run.command)
        self.assertIn("kp-multi has specs for both `test` and `jvmTest`", said)

    def test_a_jvmTest_report_names_its_cases_without_the_target(self):
        report = self.root / "kp-multi/build/test-results/jvmTest/TEST-kp.multi.TheCommonSpec.xml"
        write(report, '<testsuite name="TheCommonSpec[jvm]"><testcase name="a case[jvm]" classname="kp.multi.TheCommonSpec"/>'
                      '<testcase name="a broken one[jvm]" classname="kp.multi.TheCommonSpec"><failure message="no"/></testcase></testsuite>')
        self.assertEqual(spec.cases([":kp-multi:jvmTest"], self.root),
                         [("kp-multi", "TheCommonSpec", "a case", None), ("kp-multi", "TheCommonSpec", "a broken one", "no")])

    def test_the_checkout_s_cast_specs_are_found(self):
        self.assertEqual(mutant.tasks_for("kp-cast:TheHistorySpec"), ([":kp-cast:jvmTest"], "TheHistorySpec"))
        self.assertEqual(mutant.tasks_for("kp-cli:*")[0], [":kp-cli:jvmTest"])


if __name__ == "__main__":
    unittest.main()
