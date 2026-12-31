#!/usr/bin/env python3
"""The specs tell the truth (KP/P6/S6.4 T3, T5; D-470, D-487): two lints of the spec and test files, in `just lint`.

The files read: each `.kt` under a module's test source sets (`kp-*/src/test/`, `kp-*/src/*Test/`) — the spec classes and
their helpers — and each `.py` under `tests/`. The tree only: nothing is read from GitHub or the network.

**A case taken out names its issue (T3).** A spec or test case taken out — switched off by a constant, so that it runs
nowhere — fails the lint with its file and line unless the line, or the comment lines and annotations right above it,
cite `Collite/keporkak#<n>`: the issue that puts it back (D-312). Taken out are the forms:
  Kotest   `enabled = false`, `enabledIf = { false }`, an x-prefixed case or container (`xtest(`, `xshould(`,
           `xcontext(`, `xdescribe(`, `xit(` …), a name that begins with `!` (`"!a case" {`), `@Ignored`
  JUnit    `@Disabled`, `@Ignore`
  Python   `@unittest.skip(` / `@skip(`, `@pytest.mark.skip`, `skipIf(True` / `skipUnless(False`, and
           `self.skipTest(` / `raise SkipTest(` when no `if`, `elif`, `else`, `except` or `with` opens its block
**Not taken out:** a case that runs only when its environment is given — `enabledIf = { runs(…) }`, `enabled = from !=
null`, `skipUnless(COUNT, …)`, `skipIf(not shutil.which(…), …)`, a `skipTest` under an `if`. They are told apart by the
switch: a constant (`false`, `True`, none at all) is taken out; a switch that reads anything — a variable, a call, the
environment — is a condition, and is not. What the lint does not see, since it reads one line at a time: a switch
written across two lines (`enabled =` then `false` on the next), and a condition that is always false but not a
constant (`val off = false` then `enabled = off`, `enabledIf = { 1 > 2 }`).

**A spec does not wait on the clock for a state (T5; D-303).** A real-time wait — `Thread.sleep(`, `TimeUnit.….sleep(`,
`LockSupport.parkNanos(`, `delay(`, `time.sleep(` — in a spec or test file fails the lint, with its file and line,
unless it is inside a bounded poll or named in build-support/allowed-waits.txt, whose header says what a line of it is.
A bounded poll is a loop that looks again until its state holds and fails past a deadline it reads from the clock: its
`while` is the sleep's own line or one of the 4 above it, and from that `while` to the sleep a line reads the clock
(`System.nanoTime()`, `System.currentTimeMillis()`, `Instant.now()`, `time.monotonic()`, `time.time()`). That is the
form of the specs' own poll helpers — `until` (Carried.kt, Serviced.kt, SeatsSupport.kt and their kin), `awaitSaid`,
`settled` — so a sleep inside one of them is never a failure. A loop bounded otherwise — by a count, by the case's
timeout — is not a bounded poll by this rule; its wait is a line of the list.
A wait in a string — the text of a fixture's program, a lint's own example — or in a comment is no wait of the spec, and
is not read: strings and comments are told by their quotes and markers, `\"\"\"` and `'''` across lines.

**A "red before" case names its commit (KP/P6/S6.5 T5; D-470).** A case that shows something fails "on master" by
reading the repository's own master — its merge base with the branch, or master's head — goes stale by its own merge:
after it, the base is the branch itself, and the case is red on every branch cut since (S5.6's walks, run 52945775566).
Such a case names the commit it reads, by its whole sha. The lint fails, with its file and line, a line of a spec or
test file that runs a command (`run(`, `git(`, `ProcessBuilder(`, `check_output(`) and either names `merge-base` beside
`master`, or names `origin/master` (or `"master"`) on the checkout itself (`ROOT`, `rootDir`, `rootProject`) — read on
the raw line, since the command's words are strings. A line that names a whole sha is not failed. What it does not see:
a command split across lines, and a fixture repository whose master the spec made itself (no `ROOT` on its line), which
is no stale base.

Prints a line per failure, `<file>:<line>: <what>`, then one line per lint with its counts; exit 0 both hold, 1 one
does not. Usage: python3 build-support/check_specs.py [--root DIR]
"""
from collections import Counter
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
LIST = "build-support/allowed-waits.txt"
ISSUE = re.compile(r"Collite/keporkak#\d+")

# ---- reading code apart from strings and comments


OPENS = {True: re.compile(r'"""|\'\'\'|"|\'|#'), False: re.compile(r'"""|"|\'|//|/\*')}
CLOSES = {'"""': re.compile(r'"""'), "'''": re.compile(r"'''"), "*/": re.compile(r"\*/"),
          '"': re.compile(r'(?:[^"\\]|\\.)*"'), "'": re.compile(r"(?:[^'\\]|\\.)*'")}


def code_masks(lines, python):
    """For each line, the text with every character of a string or a comment blanked, so that a pattern found in it is
    code. A triple-quoted string (and a Kotlin raw string) and a Kotlin block comment run across lines."""
    masked, state = [], None  # None, or the delimiter of the string or comment the line starts in
    for line in lines:
        out, i = [], 0
        while i < len(line):
            if state is not None:
                closing = CLOSES[state]
                found = closing.search(line, i) if len(state) > 1 else closing.match(line, i)
                stop = len(line) if found is None else found.end()
                out.append(" " * (stop - i))
                i, state = stop, (state if found is None else None)
                continue
            opened = OPENS[python].search(line, i)
            if opened is None:
                out.append(line[i:])
                break
            out.append(line[i:opened.start()])
            token = opened.group(0)
            if token in ("#", "//"):
                out.append(" " * (len(line) - opened.start()))
                break
            state = "*/" if token == "/*" else token
            out.append(" " * len(token))
            i = opened.end()
        if state in ('"', "'"):
            state = None  # a one-line string does not run on: a stray quote ends with its line
        masked.append("".join(out))
    return masked


def spec_files(root):
    """The spec and test files of [root]: (relative path, is Python)."""
    kotlin = sorted({path for pattern in ("kp-*/src/test/**/*.kt", "kp-*/src/*Test/**/*.kt") for path in root.glob(pattern)})
    python = sorted((root / "tests").rglob("*.py"))
    return [(path.relative_to(root).as_posix(), False) for path in kotlin] + \
           [(path.relative_to(root).as_posix(), True) for path in python]


# ---- T3: a case taken out names its issue

KOTLIN_OUT = [
    ("Kotest's enabled = false", re.compile(r"\benabled\s*=\s*false\b")),
    ("Kotest's enabledIf = { false }", re.compile(r"\benabledIf\s*=\s*\{\s*false\s*\}")),
    ("Kotest's x-prefixed case", re.compile(r"(?<![\w.])x(?:it|test|should|context|describe|given|when|then|and|feature|scenario|expect|"
                                            r"Given|When|Then|And|Feature|Scenario|Expect|Context|Describe)\s*[({]")),
    ("Kotest's @Ignored", re.compile(r"^\s*@Ignored\b")),
    ("JUnit's @Disabled", re.compile(r"^\s*@Disabled\b")),
    ("JUnit's @Ignore", re.compile(r"^\s*@Ignore\b")),
]
# A case whose name begins with `!`: the name is a string, so it is read on the raw line, at the case's start.
KOTLIN_BANG = re.compile(r'^\s*(?:\w+\s*\(\s*)?"!')
PYTHON_OUT = [
    ("unittest's skip", re.compile(r"^\s*@(?:unittest\.)?skip\s*\(")),
    ("pytest's skip", re.compile(r"^\s*@pytest\.mark\.skip\b(?!if)")),
    ("a skipIf that is always true", re.compile(r"\bskipIf\s*\(\s*True\b")),
    ("a skipUnless that is never true", re.compile(r"\bskipUnless\s*\(\s*(?:False|None)\b")),
]
PYTHON_SKIP_CALL = re.compile(r"(?:\bself\.skipTest\s*\(|\braise\s+(?:unittest\.)?SkipTest\b)")
OPENS_A_BLOCK = re.compile(r"^\s*(?:if|elif|else|except|with|for|while)\b")


def _indent(line):
    return len(line) - len(line.lstrip())


def _unconditional(lines, at):
    """A `skipTest` call at [at] that no condition opens the block of: neither on its own line nor by a line above it."""
    if re.match(r"^\s*(?:if|elif|else)\b.*:", lines[at]):
        return False
    depth = _indent(lines[at])
    for line in reversed(lines[:at]):
        if not line.strip():
            continue
        if _indent(line) < depth:
            if OPENS_A_BLOCK.match(line):
                return False
            if re.match(r"^\s*(?:async\s+)?def\b", line):
                return True
            depth = _indent(line)
    return True


def _cites_an_issue(lines, at):
    """The case's line, or the comment lines and annotations right above it, cite an issue."""
    if ISSUE.search(lines[at]):
        return True
    for line in reversed(lines[:at]):
        stripped = line.strip()
        if not stripped.startswith(("//", "#", "*", "/*", "@")):
            return False
        if ISSUE.search(stripped):
            return True
    return False


# A line that holds none of these words is no case taken out: the forms are read only on the lines that do.
ANY_FORM = {False: re.compile(r'enabled|\bx[a-zA-Z]+\s*[({]|@Ign|@Disabled|"!'), True: re.compile(r"skip|Skip")}


def taken_out(lines, masks, python):
    """Each case of the file taken out with no issue cited: (line number, the form)."""
    found = []
    for at, (line, code) in enumerate(zip(lines, masks)):
        if not ANY_FORM[python].search(line):
            continue
        forms = [name for name, pattern in (PYTHON_OUT if python else KOTLIN_OUT) if pattern.search(code)]
        if not python and KOTLIN_BANG.match(line) and code.strip():
            forms.append("Kotest's !-prefixed case")
        if python and PYTHON_SKIP_CALL.search(code) and _unconditional(lines, at):
            forms.append("a skipTest no condition opens")
        if forms and not _cites_an_issue(lines, at):
            found.append((at + 1, forms[0]))
    return found


# ---- T5: a spec does not wait on the clock for a state

WAIT = re.compile(r"\bThread\.sleep\s*\(|\bTimeUnit\.\w+\.sleep\s*\(|\bLockSupport\.park(?:Nanos|Until)\s*\(|(?<![\w.])delay\s*\(|"
                  r"\btime\.sleep\s*\(")
LOOP = re.compile(r"^\s*(?:\}\s*)?while\b|[;{]\s*while\s*[( ]")
CLOCK = re.compile(r"\bnanoTime\(\)|\bcurrentTimeMillis\(\)|\bInstant\.now\(\)|\btime\.monotonic\(\)|\btime\.time\(\)")
LOOK_BACK = 4


def in_a_bounded_poll(masks, at):
    for start in range(at, max(-1, at - LOOK_BACK - 1), -1):
        if LOOP.search(masks[start]):
            return any(CLOCK.search(line) for line in masks[start:at + 1])
    return False


def waits(lines, masks):
    """Each real-time wait of the file outside a bounded poll: (line number, the line's text, stripped)."""
    return [(at + 1, lines[at].strip()) for at, code in enumerate(masks) if WAIT.search(code) and not in_a_bounded_poll(masks, at)]


# ---- S6.5 T5: a "red before" case names its commit

RUNS = re.compile(r"\b(?:run|git|ProcessBuilder|check_output|check_call|Popen)\s*\(")
MERGE_BASE_WITH_MASTER = re.compile(r"merge-base\b.*\bmaster\b|\bmaster\b.*merge-base\b")
MASTER_REF = re.compile(r"""\borigin/master\b|["']master["']""")
THE_CHECKOUT = re.compile(r"\bROOT\b|\brootDir\b|\brootProject\b")
A_COMMIT = re.compile(r"\b[0-9a-f]{40}\b")


def reads_master(lines, masks):
    """Each line of the file that reads the repository's own master to run a command, naming no commit: (line number, text)."""
    found = []
    for at, (line, code) in enumerate(zip(lines, masks)):
        if "master" not in line or not RUNS.search(code) or A_COMMIT.search(line):
            continue
        if MERGE_BASE_WITH_MASTER.search(line) or (MASTER_REF.search(line) and THE_CHECKOUT.search(code)):
            found.append((at + 1, line.strip()))
    return found


# ---- the list of allowed waits

FOR_GOOD = ("quiet", "fixture", "clock", "poll")
SECTION = re.compile(r"^\[(.+)\]\s*$")


def allowed(list_path):
    """The list's lines: (line number, path, text, reason or None); and its lines that are not of its form."""
    entries, wrong, reason = [], [], None
    for number, raw in enumerate(list_path.read_text().splitlines(), start=1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        section = SECTION.match(line)
        if section:
            word = section.group(1).strip()
            reason = word if word in FOR_GOOD or re.fullmatch(r"Collite/keporkak#\d+", word) else None
            if reason is None:
                wrong.append(f"{list_path.name}:{number}: [{word}] is no reason: one of {', '.join(FOR_GOOD)}, or Collite/keporkak#<n>")
            continue
        path, separator, text = line.partition(" | ")
        if not separator or not text.strip():
            wrong.append(f"{list_path.name}:{number}: not `<file> | <the wait's line>`")
            continue
        entries.append((number, path.strip(), text.strip(), reason))
    return entries, wrong


def main(arguments):
    root = Path(arguments[arguments.index("--root") + 1]).resolve() if "--root" in arguments else ROOT
    failures = []
    found_waits = []
    for path, python in spec_files(root):
        lines = (root / path).read_text(errors="replace").splitlines()
        masks = code_masks(lines, python)
        for number, form in taken_out(lines, masks, python):
            failures.append(f"{path}:{number}: a case taken out ({form}) and no Collite/keporkak#<n> at it names what puts it back")
        found_waits += [(path, number, text) for number, text in waits(lines, masks)]
        for number, text in reads_master(lines, masks):
            failures.append(f"{path}:{number}: reads master's base or head to show what fails there — name the commit instead: {text}")

    list_path = root / LIST
    entries, wrong = allowed(list_path) if list_path.is_file() else ([], [f"{LIST}: not there"])
    failures += wrong
    listed = Counter((path, text) for _, path, text, _ in entries)
    places = Counter((path, text) for path, _, text in found_waits)
    for path, number, text in found_waits:
        if listed[(path, text)] < places[(path, text)]:
            failures.append(f"{path}:{number}: a real-time wait outside a bounded poll, not in {LIST}: {text}")
    named = set()
    for number, path, text, reason in entries:
        if reason is None:
            failures.append(f"{list_path.name}:{number}: {path} | {text} — names no reason and no issue")
        elif (path, text) not in places:
            failures.append(f"{list_path.name}:{number}: {path} | {text} — names no wait of the tree")
        elif listed[(path, text)] > places[(path, text)] and (path, text) not in named:
            failures.append(f"{list_path.name}:{number}: {path} | {text} — listed {listed[(path, text)]} times, "
                            f"the file has it {places[(path, text)]} times")
        named.add((path, text))

    for failure in failures:
        print(failure)
    good = Counter(reason for _, _, _, reason in entries if reason in FOR_GOOD)
    with_issue = sum(1 for _, _, _, reason in entries if reason and reason.startswith("Collite/"))
    print(f"specs: cases taken out — each names its issue{'' if not any('a case taken out' in f for f in failures) else ': NOT'}")
    print(f"specs: {len(entries)} waits allowed — {sum(good.values())} for good ("
          + ", ".join(f"{reason} {good[reason]}" for reason in FOR_GOOD) + f"), {with_issue} with an issue to mend them")
    if failures:
        print(f"specs: {len(failures)} failures")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
