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
Exit: 0 every case passed · 1 one failed · 3 the filter names no spec — a bare module among them — or the run left a
filter none of its cases (before a failure: what was asked did not run) · 4 the build failed before its specs reported.
Usage: python3 build-support/spec.py <spec filter>…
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
from mutant import ROOT, NamesNoSpec, gradle_tests, narrowed, tasks_for, tasks_of  # noqa: E402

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


def cases(tasks):
    """Every spec case the tasks ran, from their JUnit reports: (module, spec, case, its failure's message or None)."""
    found = []
    for task in tasks:
        _, module, name = task.split(":")
        for report in sorted((ROOT / module / "build/test-results" / name).glob("TEST-*.xml")):
            for case in ElementTree.parse(report).getroot().iter("testcase"):
                if case.find("skipped") is None:
                    broke = case.find("failure") if case.find("failure") is not None else case.find("error")
                    why = None if broke is None else ((broke.get("message") or broke.text or "(no message)").strip())
                    found.append((module, case.get("classname").rsplit(".", 1)[-1], case.get("name"), why))
    return found


def modules():
    """The modules that hold Kotlin specs: each `kp-*` folder with a `src/test/kotlin`."""
    return sorted(folder.name for folder in ROOT.glob("kp-*") if (folder / "src/test/kotlin").is_dir())


def spec_classes(module):
    """[module]'s spec classes, by name: each file of its tests whose name ends in `Spec`."""
    return sorted(source.stem for source in (ROOT / module / "src/test/kotlin").rglob("*Spec.kt"))


class Filter:
    """One filter as `just spec` reads it (S5.1 T6): what `just mutant` takes, and after a `/` the case it keeps to."""

    def __init__(self, text):
        self.text = text
        named, _, case = text.partition("/")
        self.named, self.case = named, case or None
        self.tasks, self.pattern = tasks_for(named)

    def ran(self, case):
        """Whether [case] — (module, spec, case, why) as [cases] reads it — is one this filter asked for."""
        module, spec, title, _ = case
        if not any(task.split(":")[1] == module for task in self.tasks):
            return False
        if not (fnmatchcase(spec, self.pattern) or fnmatchcase(spec, self.pattern.rsplit(".", 1)[-1])):
            return False
        return self.case is None or fnmatchcase(title, self.case)


def main(arguments):
    if not arguments:
        say(__doc__.strip().splitlines()[-1])
        return RUNS_NOTHING
    wanted = " ".join(arguments)
    # S5.1 T6: a bare module's name is no spec's; it reached nothing, and Gradle's own filter would run the module whole.
    for bare in (argument for argument in arguments if argument in modules()):
        say(f"error: '{bare}' is a module, not a spec — name its specs as '{bare}:*', or one of them as '{bare}:<Spec>' "
            f"(exit {RUNS_NOTHING}). Its spec classes:")
        for name in spec_classes(bare):
            say(f"  {bare}:{name}")
        return RUNS_NOTHING
    filters = [Filter(argument) for argument in arguments]
    cased = [each for each in filters if each.case is not None]
    if cased and len(filters) > 1:
        say(f"error: the filter '{cased[0].text}' names a case: it runs alone, for Kotest keeps one case filter a run "
            f"(exit {RUNS_NOTHING}) — nothing was run")
        return RUNS_NOTHING
    try:
        tasks = tasks_of([each.named for each in filters])
    except NamesNoSpec as none:
        say(f"error: the filter '{none}' names no spec of any module — nothing was run (exit {RUNS_NOTHING})")
        return RUNS_NOTHING
    script = ROOT / "build/spec/narrowed.gradle"
    script.parent.mkdir(parents=True, exist_ok=True)
    script.write_text(narrowed([each.named for each in filters]))
    command = ["./gradlew", "--console=plain", "--continue", "--init-script", str(script)] + gradle_tests(tasks)
    # A task that does not run — its compile failed — leaves no report of an earlier run behind to be read as this one's.
    for task in tasks:
        _, module, name = task.split(":")
        shutil.rmtree(ROOT / module / "build/test-results" / name, ignore_errors=True)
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
