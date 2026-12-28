#!/usr/bin/env python3
"""`just spec <filter>…` — run the specs the filters name, and no other (the retro of P2, candidate 8; S3.0 T4).

The narrowing `just mutant` does, without a patch and in the working tree: Gradle's `--tests` does not keep Kotest 6
from running a task's other specs, so each test task the filter reaches is narrowed to the named spec classes by an
init script (build/spec/narrowed.gradle), and run again whether or not it is up to date. The filter is what `just
mutant` takes: a spec class by its name or its qualified name, `*` a wildcard, `<module>:<filter>` to keep it to one
module; the hero's specs run in `:kp-daemon:hero`. Several filters run in one Gradle run, each task with its own (S4.17 T6);
a filter that names no spec stops it before it begins. S5.1 T6: `<module>:<Spec>/<case>` runs the cases of that spec whose
name <case> matches (`*` a wildcard), as `just many` reads it — such a filter runs alone; a bare module's name (`kp-rules`)
names no spec: it is refused, and the module's spec classes printed; and a filter that reached a task but whose run ran
none of its cases is red, as a run that ran nothing is.

It prints each spec case that ran — `<module> · <spec> — <case> — passed|failed`, a failure's message below it, whole —
and the counts. KP_SPEC_TIMEOUT, as for every test task, sets the default timeout of a spec.
Stopped — SIGTERM, SIGINT, SIGHUP, or `just` above it gone — it stops its Gradle run and waits until the run's test
workers have ended before it exits, 128 and the signal's number (S3.8 T6): a run ended by its timeout leaves nothing
going.
S6.3 T7 (#215): a multiplatform module's specs, under `src/commonTest/kotlin` and `src/jvmTest/kotlin`, run in its
`jvmTest` and are read from that task's reports; a module with specs for both `test` and `jvmTest` is refused (exit 3).
S6.3 T3 (#226): `--cached` leaves each task to Gradle, which skips it — or takes its result from the build cache — when
nothing it reads has changed: `just lint`'s way, where the specs' inputs are declared. Without it every task runs again.
S6.3 T2, T5 (#247): `--slow-script <file>` writes the gate's init script that leaves out the specs
build-support/slow-specs.txt lists, each line resolved to exactly one spec class of its module; a line that names none,
or a simple name two spec classes of its module share (both named), writes nothing and exits 3.
Exit: 0 every case passed · 1 one failed · 3 the filter names no spec — a bare module among them — or the run left a
filter none of its cases (before a failure: what was asked did not run) · 4 the build failed before its specs reported.
Usage: python3 build-support/spec.py [--cached] <spec filter>…
       python3 build-support/spec.py --slow-script <file>
"""
import os
import re
import shutil
import signal
import subprocess
import sys
import time
from pathlib import Path
import xml.etree.ElementTree as ElementTree
from fnmatch import fnmatchcase

sys.path.insert(0, str(Path(__file__).resolve().parent))
from mutant import ROOT, NamesNoSpec, TwoTestTasks, gradle_tests, narrowed, tasks_for, tasks_of, test_sources  # noqa: E402

PASSED, FAILED, RUNS_NOTHING, DOES_NOT_BUILD = 0, 1, 3, 4


def say(text):
    print(text, flush=True)


class Stopped(Exception):
    """The run was told to stop: by a signal, or because the `just` that started it is gone (SIGHUP's number then)."""

    def __init__(self, number):
        super().__init__(f"stopped by signal {number}")
        self.number = number


def on_signal(number, _frame):
    raise Stopped(number)


def workers():
    """The test workers of a run in this checkout: Gradle's test executors whose working directory is in it."""
    found = []
    for proc in Path("/proc").iterdir():
        try:
            cwd = os.readlink(proc / "cwd")
            if proc.name.isdigit() and (cwd == str(ROOT) or cwd.startswith(f"{ROOT}/")) and b"Gradle Test Executor" in (proc / "cmdline").read_bytes():
                found.append(int(proc.name))
        except OSError:
            continue
    return found


def stop(gradle):
    """[gradle]'s run stopped: the client told to stop, then killed — its daemon then cancels the build — and the run's
    test workers awaited until they have ended, a minute at most."""
    if gradle.poll() is None:
        for sent, wait in ((signal.SIGTERM, 30), (signal.SIGKILL, 10)):
            try:
                gradle.send_signal(sent)
            except ProcessLookupError:
                break
            try:
                gradle.wait(timeout=wait)
                break
            except subprocess.TimeoutExpired:
                continue
    until = time.monotonic() + 60
    while workers() and time.monotonic() < until:
        time.sleep(0.5)


def run_gradle(command, environment=None):
    """[command] run to its end, its output as one text; stopped as [stop] says when a signal comes or its parent goes.
    [environment] is added to the run's own: Kotest's case filter (S5.1 T6)."""
    parent = os.getppid()
    gradle = subprocess.Popen(command, cwd=ROOT, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                              env={**os.environ, **environment} if environment else None)
    try:
        while True:
            try:
                output, _ = gradle.communicate(timeout=1)
                return subprocess.CompletedProcess(command, gradle.returncode, output)
            except subprocess.TimeoutExpired:
                if os.getppid() != parent:
                    raise Stopped(signal.SIGHUP)
    except Stopped:
        for number in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
            signal.signal(number, signal.SIG_IGN)
        stop(gradle)
        raise


def cases(tasks, root=None):
    """Every spec case the tasks ran, from their JUnit reports: (module, spec, case, its failure's message or None). A
    multiplatform module's `jvmTest` names each case with its target, `[jvm]`, which is no part of the case's name."""
    root, found = root or ROOT, []
    for task in tasks:
        _, module, name = task.split(":")
        for report in sorted((root / module / "build/test-results" / name).glob("TEST-*.xml")):
            for case in ElementTree.parse(report).getroot().iter("testcase"):
                if case.find("skipped") is None:
                    broke = case.find("failure") if case.find("failure") is not None else case.find("error")
                    why = None if broke is None else ((broke.get("message") or broke.text or "(no message)").strip())
                    title = case.get("name")
                    title = title.removesuffix("[jvm]") if name == "jvmTest" else title
                    found.append((module, case.get("classname").rsplit(".", 1)[-1], title, why))
    return found


def modules(root=ROOT):
    """The modules that hold Kotlin specs: each `kp-*` folder with a test source set — `src/test/kotlin`, or a
    multiplatform module's `src/commonTest/kotlin` or `src/jvmTest/kotlin`."""
    return sorted({module for module, _ in test_sources(root)})


def spec_classes(module, root=ROOT):
    """[module]'s spec classes, by name: each file of its tests whose name ends in `Spec`."""
    return sorted(path.stem for _, path in test_sources(root, module) if path.name.endswith("Spec.kt"))


def qualified_specs(module, root=ROOT):
    """[module]'s spec classes by qualified name — the folders under the source set, as every spec's package is."""
    return sorted(".".join(path.with_suffix("").parts) for _, path in test_sources(root, module) if path.name.endswith("Spec.kt"))


# ---- the slow specs (S6.3 T2, T5): what `just gate` leaves to `just check`

SLOW = ROOT / "build-support/slow-specs.txt"


def slow_entries(listed=SLOW):
    """The list's lines that name something: (line number, `<module>:<spec>` or `python:<test module>`), in order."""
    found = []
    for number, line in enumerate(listed.read_text().splitlines(), start=1):
        line = line.strip()
        if line and not line.startswith("#"):
            found.append((number, line.split()[0]))
    return found


def slow_classes(listed=SLOW, root=ROOT):
    """Each line of the list resolved: ({module: [qualified spec class]}, {python test module}, [each line that is wrong,
    with why]). A spec is named by its simple name, which one spec class of its module has, or by its qualified name; a
    simple name two of the module's spec classes share is wrong, both named (#247); so is a line that names nothing."""
    kotlin, python, wrong = {}, set(), []
    for number, entry in slow_entries(listed):
        if entry.startswith("python:"):
            name = entry.removeprefix("python:")
            if (root / "tests" / f"{name}.py").is_file():
                python.add(name)
            else:
                wrong.append(f"{listed.name}:{number}: '{entry}' names no test module of tests/")
            continue
        module, colon, spec = entry.partition(":")
        if not colon or not spec:
            wrong.append(f"{listed.name}:{number}: '{entry}' is no `<module>:<SpecClass>` nor `python:<test module>`")
            continue
        named = [each for each in qualified_specs(module, root) if spec in (each, each.rsplit(".", 1)[-1])]
        if not named:
            wrong.append(f"{listed.name}:{number}: '{entry}' names no spec class of {module}")
        elif len(named) > 1:
            wrong.append(f"{listed.name}:{number}: '{entry}' names {len(named)} spec classes of {module} — "
                         f"{', '.join(named)}: name the one meant by its qualified name")
        else:
            kotlin.setdefault(module, []).append(named[0])
    return kotlin, python, wrong


def slow_script(kotlin):
    """The gate's init script: per module, each listed spec class's files — the class and its nested ones, by their path,
    in its package and no other — are no candidate of its test tasks."""
    excluded = {module: [pattern for each in sorted(classes) for pattern in (each.replace(".", "/") + ".class",
                                                                             each.replace(".", "/") + "$*.class")]
                for module, classes in sorted(kotlin.items())}
    listed = ", ".join(f"'{module}': [{', '.join(repr(pattern) for pattern in patterns)}]" for module, patterns in excluded.items())
    return (f"def slow = [{listed or ':'}]\n"
            "allprojects { p -> p.tasks.withType(Test).configureEach { t -> (slow[p.name] ?: []).each { t.exclude(it) } } }\n")


def write_slow_script(target, listed=SLOW, root=ROOT):
    """[target] written as the gate's init script, 0; or each wrong line of the list said, nothing written, 3."""
    kotlin, _, wrong = slow_classes(listed, root)
    if wrong:
        for line in wrong:
            say(f"error: {line}")
        say(f"error: the slow-spec list names what is not one spec class or test module — the gate leaves nothing out (exit {RUNS_NOTHING})")
        return RUNS_NOTHING
    target = Path(target)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(slow_script(kotlin))
    say(f"spec: the gate leaves {sum(len(each) for each in kotlin.values())} slow spec classes to `just check` ({listed.name})")
    return PASSED


class Filter:
    """One filter as `just spec` reads it (S5.1 T6): what `just mutant` takes, and after a `/` the case it keeps to."""

    def __init__(self, text, root=ROOT):
        self.text = text
        named, _, case = text.partition("/")
        self.named, self.case = named, case or None
        self.tasks, self.pattern = tasks_for(named, root)

    def ran(self, case):
        """Whether [case] — (module, spec, case, why) as [cases] reads it — is one this filter asked for."""
        module, spec, title, _ = case
        if not any(task.split(":")[1] == module for task in self.tasks):
            return False
        if not (fnmatchcase(spec, self.pattern) or fnmatchcase(spec, self.pattern.rsplit(".", 1)[-1])):
            return False
        return self.case is None or fnmatchcase(title, self.case)


def main(arguments):
    if arguments[:1] == ["--slow-script"] and len(arguments) == 2:
        return write_slow_script(arguments[1])
    cached = "--cached" in arguments
    arguments = [argument for argument in arguments if argument != "--cached"]
    if not arguments:
        say(__doc__.strip().splitlines()[-2])
        return RUNS_NOTHING
    wanted = " ".join(arguments)
    # S5.1 T6: a bare module's name is no spec's; it reached nothing, and Gradle's own filter would run the module whole.
    for bare in (argument for argument in arguments if argument in modules(ROOT)):
        say(f"error: '{bare}' is a module, not a spec — name its specs as '{bare}:*', or one of them as '{bare}:<Spec>' "
            f"(exit {RUNS_NOTHING}). Its spec classes:")
        for name in spec_classes(bare, ROOT):
            say(f"  {bare}:{name}")
        return RUNS_NOTHING
    try:
        filters = [Filter(argument, ROOT) for argument in arguments]
        tasks = tasks_of([each.named for each in filters], ROOT)
    except NamesNoSpec as none:
        say(f"error: the filter '{none}' names no spec of any module — nothing was run (exit {RUNS_NOTHING})")
        return RUNS_NOTHING
    except TwoTestTasks as both:
        say(f"error: {both} has specs for both `test` and `jvmTest` — refused rather than guessed; nothing was run (exit {RUNS_NOTHING})")
        return RUNS_NOTHING
    cased = [each for each in filters if each.case is not None]
    if cased and len(filters) > 1:
        say(f"error: the filter '{cased[0].text}' names a case: it runs alone, for Kotest keeps one case filter a run "
            f"(exit {RUNS_NOTHING}) — nothing was run")
        return RUNS_NOTHING
    script = ROOT / "build/spec/narrowed.gradle"
    script.parent.mkdir(parents=True, exist_ok=True)
    script.write_text(narrowed([each.named for each in filters]))
    command = ["./gradlew", "--console=plain", "--continue", "--init-script", str(script)] + gradle_tests(tasks, rerun=not cached)
    # A task that does not run — its compile failed — leaves no report of an earlier run behind to be read as this one's.
    for task in tasks:
        _, module, name = task.split(":")
        shutil.rmtree(ROOT / module / "build/test-results" / name, ignore_errors=True)
    # With --cached a task Gradle skips as up to date would leave no report once its folder is gone: the folder is an output
    # of the task, so Gradle runs it again, or takes it back from the build cache — the reports of a run of the same inputs.
    # Kotest matches its filter against `<spec>/<case>` (as `just many` runs one): the spec's name goes first, as any.
    environment = {"kotest_filter_tests": "*/" + cased[0].case} if cased else None
    say(f"spec: running {' '.join(tasks)} --tests " + " ".join(f"'{pattern}'" for patterns in tasks.values() for pattern in patterns)
        + (f" — the cases '{cased[0].case}'" if cased else ""))
    for number in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
        signal.signal(number, on_signal)
    try:
        run = run_gradle(command, environment)
    except Stopped as stopped:
        say(f"spec: {stopped}; its run stopped — no spec's verdict")
        return 128 + stopped.number
    ran = cases(list(tasks))
    if not ran:
        say(run.stdout[-6000:])
        others = [task for task in re.findall(r"> Task (\S+) FAILED", run.stdout) if task not in tasks]
        if others:
            say(f"error: the build failed before the specs reported: {', '.join(others)} (exit {DOES_NOT_BUILD})")
            return DOES_NOT_BUILD
        say(f"error: the filter '{wanted}' ran no spec (exit {RUNS_NOTHING})")
        return RUNS_NOTHING
    for module, spec, case, why in ran:
        say(f"{module} · {spec} — {case} — {'passed' if why is None else 'failed'}")
        if why is not None:
            say("\n".join("      " + line for line in why.splitlines()))
    failed = sum(1 for *_, why in ran if why is not None)
    specs = sorted({(module, spec) for module, spec, _, _ in ran})
    say(f"spec: {len(ran)} cases of {len(specs)} spec classes ran — {len(ran) - failed} passed, {failed} failed")
    for task, state in re.findall(r"^> Task (\S+) (FROM-CACHE|UP-TO-DATE)$", run.stdout, re.MULTILINE) if cached else ():
        if task in tasks:
            say(f"spec: {task} {state} — its cases are those of an earlier run on the same inputs")
    # S5.1 T6: each filter reached a task; one whose run ran none of its cases did not run what was asked.
    empty = [each.text for each in filters if not any(each.ran(case) for case in ran)]
    if empty:
        say(f"error: the filter{'s' if len(empty) > 1 else ''} {', '.join(repr(text) for text in empty)} reached "
            f"{'their tasks' if len(empty) > 1 else 'its task'} but ran no case (exit {RUNS_NOTHING})")
        return RUNS_NOTHING
    if failed:
        return FAILED
    if run.returncode != 0:
        say(run.stdout[-6000:])
        say(f"error: the run failed, but no spec did (exit {DOES_NOT_BUILD})")
        return DOES_NOT_BUILD
    return PASSED


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
