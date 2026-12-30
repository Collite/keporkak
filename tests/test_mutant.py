"""S2.8 T5 — `just mutant <patch> <spec filter>`: what is an error and never red or green. Its red and its green run
Gradle on a copy and are shown in the stage's evidence; these need no Gradle run."""
import importlib.util
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
MUTANT = ROOT / "build-support/mutant.py"


def status():
    return subprocess.run(["git", "status", "--porcelain"], cwd=ROOT, capture_output=True, text=True, check=True).stdout


def mutant(patch_text, spec_filter):
    with tempfile.NamedTemporaryFile("w", suffix=".patch", dir=ROOT / "build", delete=False) as patch:
        patch.write(patch_text)
    try:
        return subprocess.run([sys.executable, str(MUTANT), patch.name, spec_filter], cwd=ROOT, capture_output=True, text=True)
    finally:
        Path(patch.name).unlink()


A_COMMENT = """--- a/kp-engine/src/main/kotlin/kp/engine/Decision.kt
+++ b/kp-engine/src/main/kotlin/kp/engine/Decision.kt
@@ -1,3 +1,4 @@
 package kp.engine

+// a comment
 import kp.rules.MessageClass
"""

NOT_THERE = """--- a/kp-engine/src/main/kotlin/kp/engine/Decision.kt
+++ b/kp-engine/src/main/kotlin/kp/engine/Decision.kt
@@ -1,3 +1,4 @@
 package kp.engine.nowhere

+// a comment
 import kp.rules.MessageClass
"""


def narrowing():
    spec = importlib.util.spec_from_file_location("mutant", MUTANT)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module.includes


class JustMutant(unittest.TestCase):
    def test_the_hero_keeps_to_its_own_specs_when_a_filter_also_names_others(self):
        includes = narrowing()

        self.assertEqual(includes("hero", "*Spec"), ["kp/daemon/hero/**/*Spec.class"])
        self.assertEqual(includes("test", "*Spec"), ["**/*Spec.class"])
        self.assertEqual(includes("hero", "kp.daemon.hero.HeroesSpec"), ["kp/daemon/hero/HeroesSpec.class"])
        self.assertEqual(includes("hero", "kp.daemon.seats.TheSeatsSpec"), ["kp/daemon/hero/no-spec-the-filter-names"])

    def test_a_patch_that_does_not_apply_is_an_error_of_its_own_and_the_working_tree_stays_as_it_was(self):
        before = status()

        result = mutant(NOT_THERE, "FoldDeterminismSpec")

        self.assertEqual(result.returncode, 2, result.stdout)
        self.assertIn("the patch does not apply", result.stdout)
        self.assertNotIn("red", result.stdout.split())
        self.assertNotIn("green", result.stdout.split())
        self.assertEqual(status(), before)
        self.assertEqual(list((ROOT / "build/mutant").glob("copy-*")), [])

    def test_a_filter_that_names_no_spec_is_an_error_of_its_own_and_nothing_runs(self):
        result = mutant(A_COMMENT, "NoSuchSpec*")

        self.assertEqual(result.returncode, 3, result.stdout)
        self.assertIn("names no spec of any module", result.stdout)
        self.assertEqual(list((ROOT / "build/mutant").glob("copy-*")), [])

    def test_a_missing_patch_is_the_error_of_a_patch_that_does_not_apply(self):
        result = subprocess.run([sys.executable, str(MUTANT), "build/no-such.patch", "FoldDeterminismSpec"], cwd=ROOT, capture_output=True, text=True)

        self.assertEqual(result.returncode, 2, result.stdout)
        self.assertIn("no patch at", result.stdout)


def loaded():
    spec = importlib.util.spec_from_file_location("mutant", MUTANT)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def kotlin_spec(root, module, source_set, qualified):
    package, _, name = qualified.rpartition(".")
    source = root / module / "src" / source_set / "kotlin" / Path(*package.split(".")) / f"{name}.kt"
    source.parent.mkdir(parents=True, exist_ok=True)
    source.write_text(f"package {package}\n\nclass {name} : StringSpec()\n")


class JustMutantSeesAMultiplatformModule(unittest.TestCase):
    """S6.3 T7 (#215): on a fixture checkout, with no Gradle run."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.mutant = loaded()
        kotlin_spec(self.root, "kp-jvm", "test", "kp.jvm.TheJvmSpec")
        kotlin_spec(self.root, "kp-multi", "commonTest", "kp.multi.TheCommonSpec")
        kotlin_spec(self.root, "kp-multi", "jvmTest", "kp.multi.TheJvmOnlySpec")

    def tearDown(self):
        self.temp.cleanup()

    def test_a_multiplatform_spec_runs_in_jvmTest_and_a_jvm_one_in_test(self):
        tasks = self.mutant.tasks_of(["kp-multi:TheCommonSpec", "TheJvmOnlySpec", "kp-jvm:TheJvmSpec"], self.root)
        self.assertEqual(tasks, {":kp-multi:jvmTest": ["TheCommonSpec", "TheJvmOnlySpec"], ":kp-jvm:test": ["TheJvmSpec"]})
        self.assertEqual(self.mutant.gradle_tests(tasks), [":kp-multi:jvmTest", "--rerun", "--tests", "TheCommonSpec", "--tests", "TheJvmOnlySpec",
                                                           ":kp-jvm:test", "--rerun", "--tests", "TheJvmSpec"])

    def test_a_filter_that_names_nothing_still_names_no_task(self):
        with self.assertRaises(self.mutant.NamesNoSpec):
            self.mutant.tasks_of(["kp-multi:NoSuchSpec"], self.root)

    def test_a_module_with_specs_for_both_test_and_jvmTest_is_refused(self):
        kotlin_spec(self.root, "kp-multi", "test", "kp.multi.AStraySpec")
        with self.assertRaises(self.mutant.TwoTestTasks):
            self.mutant.tasks_for("kp-multi:TheCommonSpec", self.root)

    def test_the_jvmTest_reports_are_read_and_a_case_named_without_its_target(self):
        report = self.root / "kp-multi/build/test-results/jvmTest/TEST-kp.multi.TheCommonSpec.xml"
        report.parent.mkdir(parents=True)
        report.write_text('<testsuite name="TheCommonSpec[jvm]"><testcase name="a case[jvm]" classname="kp.multi.TheCommonSpec">'
                          '<failure message="broken"/></testcase></testsuite>')
        self.assertEqual(self.mutant.reports(self.root, [":kp-multi:jvmTest"]), [("kp.multi.TheCommonSpec", "a case", "broken")])

    def test_the_checkout_s_cast_spec_is_found(self):
        self.assertEqual(self.mutant.tasks_for("kp-cast:TheHistorySpec"), ([":kp-cast:jvmTest"], "TheHistorySpec"))


def loaded_many():
    sys.path.insert(0, str(ROOT / "build-support"))
    spec = importlib.util.spec_from_file_location("many", ROOT / "build-support/many.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class JustManyCompilesTheTaskTheModuleHas(unittest.TestCase):
    """S6.4 T7 (#308): `just many` on a multiplatform module's spec compiled `<module>:testClasses`, which that module does
    not have, and exited 4. It compiles the classes of the task `mutant.tasks_for` gives — with no Gradle run here."""

    def test_a_multiplatform_module_s_spec_compiles_jvmTestClasses(self):
        many = loaded_many()
        tasks, _ = many.tasks_for("kp-cast:TheHistorySpec")
        self.assertEqual(many.classes_of(tasks[0]), ":kp-cast:jvmTestClasses")
        self.assertEqual(many.Spec("kp-cast:TheHistorySpec").tasks, [":kp-cast:jvmTest"])

    def test_just_many_on_a_multiplatform_spec_runs_the_compile_of_jvmTestClasses(self):
        # many.main itself, its copies and its Gradle faked: the compile it runs is the one that is held (B2 of review-089).
        many = loaded_many()
        ran = []

        def run(command, *arguments, **options):
            ran.append(command)
            return subprocess.CompletedProcess(command, 1 if command[0] == "./gradlew" else 0, "", "")

        handlers = {number: signal.getsignal(number) for number in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP)}
        try:
            with mock.patch.object(many, "copy_of_the_working_tree", lambda copy: (copy / "build").mkdir()), \
                    mock.patch.object(many.subprocess, "run", run), mock.patch.object(many, "say", lambda text: None):
                code = many.main(["kp-cast:TheHistorySpec", "1"])
        finally:
            for number, handler in handlers.items():
                signal.signal(number, handler)
        compiles = [command for command in ran if command[0] == "./gradlew"]
        self.assertEqual(code, many.DOES_NOT_BUILD)
        self.assertEqual(len(compiles), 1, ran)
        self.assertEqual(compiles[0][-1], ":kp-cast:jvmTestClasses", compiles)

    def test_a_jvm_module_s_spec_and_a_hero_compile_testClasses_as_before(self):
        many = loaded_many()
        self.assertEqual(many.classes_of(many.tasks_for("kp-engine:FoldDeterminismSpec")[0][0]), ":kp-engine:testClasses")
        self.assertEqual(many.classes_of(":kp-daemon:hero"), ":kp-daemon:testClasses")


if __name__ == "__main__":
    unittest.main()
