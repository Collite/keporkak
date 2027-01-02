#!/usr/bin/env python3
"""`just list-check <list> [--on <ref>]` — a stage's list read before it is proposed (S4.20 T5; contracts.md §2.2 "For S4.20",
§12, Amendment 89; P3's retro, row 5).

What `assignment-proposal` asks of a list, read from <ref>'s `rules/message-kinds.yaml` — each `require` whose fact is the
list's (`list.fence_complete`, `list.tasks_total`, `list.lines`), compared as the rules compare it with the caps of <ref>'s
`rules/engagement.yaml`; a requirement of the world (`plan.predecessors_exited`, `pool.seat_available`, `budget.slot_open`)
is named as not read here. The list is read as `kp-facts` reads it (`StageList.kt`, `Text.kt`): its lines split at line
feeds, the last one's dropped; a section from a line that begins `## ` to the next, named up to the first ` (`; the header's
values on the one line that begins `rolls:`, each up to the next ` · `; the title, the first line of the head that begins `# `
— front matter may stand before it — and the two lines after it (S4.34); the stop conditions `SC-<n>` of `Scope fence`; a
task each line of `Tasks` that begins `- [ ] T<n>` or `- [x] T<n>`.

Then every path the list cites between backticks — `path`, and a line of it, `path:12` or `path` followed by `:12` — against
<ref> (master unless said): a path is looked for at the root, then beside the last path cited, then as the one file at the
ref whose path ends with it; `project/…`, and a name the ref does not hold, in the project checkout ($KP_PROJECT, else
~/Dev/keporkak/project) as it stands. A line past a file's end fails, and so does a path found nowhere or found twice.
What is between backticks is a path when it holds no space and ends with a file's extension, with `/`, or is a name such as
`justfile`; a word with a `/` and neither — `Collite/keporkak` — is looked for, and not failed when it is not found.
S5.9 T12, T13 (architecture.md §10.13): a list whose `rolls:` line says `kind: testing` has no cap of tasks, as the rules'
`any` says; every test the list names — `<module>:<SpecClass>` or `python:<module>` between backticks — carries its level, `[L1]`,
`[L2]` or `[L3]`, right after it, and the head's line that begins `gate:` names the tests of its pull request's gate. In a phase
handed over — its effort's folder holds `phase-p<n>.md` — a test with no level fails the check; in any other it is a line of advice.
It writes nothing. Exit: 0 the list passes · 1 it does not · 2 the list or the ref cannot be read.
Usage: python3 scripts/list-check.py [--from DIR] <list> [--on <ref>] [--project DIR]
"""
import os
from pathlib import Path
import re
import subprocess
import sys

import yaml

ROOT = Path(__file__).resolve().parents[1]
PASSES, FAILS, UNREADABLE = 0, 1, 2
# StageList.kt, as kp-facts reads a list.
SC = re.compile(r"\bSC-[0-9]+\b")
TASK = re.compile(r"^- \[([ x])\] T([0-9]+)(?![0-9])")
FENCE, TASKS, ROLLS = "Scope fence", "Tasks", "rolls"
# The list's own facts among assignment-proposal's requirements; every other is the world's.
LIST_FACTS = ("list.fence_complete", "list.tasks_total", "list.lines", "list.kind", "list.tests_without_level")
# S5.9 T13 (Levels.kt, as kp-facts reads them): a test named, and its level right after it; the head's gate line.
TEST = re.compile(r"`((?:python|[a-z][a-z0-9-]*):[A-Za-z_][A-Za-z0-9_.]*(?:/[^`]+)?)`(?:\s*\[(L[123])])?")
GATE = "gate:"
LIST_NAME = re.compile(r"^tasks-p([0-9]+)-s[0-9]+\.[0-9]+-")
EXTENSIONS = {"kt", "kts", "py", "yaml", "yml", "md", "json", "jsonl", "toml", "properties", "sh", "txt", "diff", "patch",
              "service", "java", "gradle", "cfg", "ini", "xml", "html", "js", "mjs", "ts", "lock"}
NAMES = {"justfile", "Dockerfile", "LICENSE", "gradlew", "Makefile"}
TICKED = re.compile(r"`([^`]+)`")
LINE = re.compile(r"^:([0-9]+)(?:-([0-9]+))?$")
AT_LINE = re.compile(r"^(.*?):([0-9]+)(?:-([0-9]+))?$")


def git(*args, cwd=ROOT):
    return subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True)


class Unreadable(Exception):
    pass


def lines_of(text):
    """Text.kt: the lines without their line feeds; none for an empty text, the last line feed dropped."""
    if text == "":
        return []
    return [line.removesuffix("\r") for line in text.removesuffix("\n").split("\n")]


def sections(lines):
    """By name, each section's range of lines (from 0), its heading first; every section of that name."""
    headings = [at for at, line in enumerate(lines) if line.startswith("## ")]
    named = {}
    for n, index in enumerate(headings):
        name = lines[index].removeprefix("## ").split(" (")[0].strip()
        end = headings[n + 1] - 1 if n + 1 < len(headings) else len(lines) - 1
        named.setdefault(name, []).append(range(index, end + 1))
    return named


def section(lines, name):
    named = sections(lines).get(name)
    if not named:
        raise Unreadable(f"the list has no section '{name}'")
    if len(named) > 1:
        raise Unreadable(f"the list has {len(named)} sections '{name}', at lines " + ", ".join(str(r[0] + 1) for r in named))
    return named[0]


def title(lines):
    """The list's title (contracts.md §2.2 "For S4.34", Amendment 121), as the daemon reads it for `worktree.create` and the board:
    the first line of the head — the lines before the first `## ` — that begins `# `; front matter may stand before it. Its index
    (from 0), or None when the head holds none."""
    for at, line in enumerate(lines):
        if line.startswith("## "):
            return None
        if line.startswith("# "):
            return at
    return None


def fence_complete(lines):
    """`list.fence_complete`: the three header values written, and the fence naming a stop condition."""
    rolled = [at for at, line in enumerate(lines) if line.startswith(ROLLS + ":")]
    if len(rolled) != 1:
        return False, f"{len(rolled)} lines begin '{ROLLS}:' — one is read"
    segments = [part.strip() for part in lines[rolled[0]].split(" · ")]
    values = {}
    for label in ("rolls", "live", "touches"):
        segment = next((part for part in segments if part.startswith(label + ":")), None)
        if segment is None:
            return False, f"line {rolled[0] + 1}: no '{label}:'"
        values[label] = segment.removeprefix(label + ":").strip()
    empty = [label for label, value in values.items() if not value]
    if empty:
        return False, f"line {rolled[0] + 1}: " + ", ".join(f"'{label}:'" for label in empty) + " without a value"
    fence = section(lines, FENCE)
    stops = sorted({sc for at in fence for sc in SC.findall(lines[at])}, key=lambda sc: int(sc[3:]))
    if not stops:
        return False, f"the section '{FENCE}' (line {fence[0] + 1}) names no stop condition"
    return True, " · ".join(f"{label}: {value}" for label, value in values.items()) + "; " + ", ".join(stops)


def list_kind(lines):
    """`list.kind` (S5.9 T12): `testing` where the `rolls:` line says `kind: testing`, else `build`."""
    rolled = [line for line in lines if line.startswith(ROLLS + ":")]
    said = next((part.strip().removeprefix("kind:").strip() for part in (rolled[0].split(" · ") if len(rolled) == 1 else []) if part.strip().startswith("kind:")), None)
    if said is not None and said not in ("build", "testing"):
        raise Unreadable(f"'kind: {said}' — a list is of the kind build or testing")
    return said or "build", f"kind {said or 'build'}"


def tests(lines):
    """Each test the list names, with its line (from 0) and its level — None where it says none."""
    return [(match.group(1), at, match.group(2)) for at, line in enumerate(lines) for match in TEST.finditer(line)]


def gate_tests(lines):
    """The tests the head's line that begins `gate:` names, and that line (from 0); none when the head has none."""
    head = []
    for line in lines:
        if line.startswith("## "):
            break
        head.append(line)
    gates = [at for at, line in enumerate(head) if line.startswith(GATE)]
    if len(gates) > 1:
        raise Unreadable(f"{len(gates)} lines of the head begin '{GATE}'")
    return ([match.group(1) for match in TEST.finditer(lines[gates[0]])], gates[0]) if gates else ([], None)


def handed_over(listed):
    """Whether the list's phase was handed over — its effort's folder, the list's own, holds the hand-over `phase-p<n>.md`."""
    match = LIST_NAME.match(listed.name)
    return bool(match) and (listed.parent / f"phase-p{int(match.group(1))}.md").is_file()


def tasks_total(lines):
    tasks = [lines[at] for at in section(lines, TASKS)[1:] if TASK.search(lines[at])]
    return len(tasks), ", ".join("T" + TASK.search(task).group(2) for task in tasks) or "no task"


def compared(value, requirement, caps):
    """The requirement's comparison of [value], as the rules write it: `eq`, `gte`, `lte`, a number or a cap."""
    for word, holds in (("eq", lambda a, b: a == b), ("gte", lambda a, b: a >= b), ("lte", lambda a, b: a <= b),
                        ("gt", lambda a, b: a > b), ("lt", lambda a, b: a < b)):
        if word in requirement:
            bound = requirement[word]
            named = bound.get("cap") if isinstance(bound, dict) else None
            limit = caps[named] if named else bound
            return holds(value, limit), f"{word} {limit}" + (f" ({named})" if named else "")
    return value is True, "true"


class Tree:
    """What a ref of this repository holds: its files and folders, and a file's lines."""

    def __init__(self, sha):
        listed = git("ls-tree", "-r", "--name-only", sha)
        if listed.returncode != 0:
            raise Unreadable(f"the files of {sha} cannot be listed: {listed.stderr.strip()}")
        self.sha = sha
        self.files = set(listed.stdout.splitlines())
        self.folders = {"/".join(path.split("/")[:n]) for path in self.files for n in range(1, path.count("/") + 1)}

    def holds(self, path):
        return path.rstrip("/") in self.files or path.rstrip("/") in self.folders

    def lines(self, path):
        shown = git("show", f"{self.sha}:{path}")
        return len(lines_of(shown.stdout)) if shown.returncode == 0 else None


class Checkout:
    """The project checkout as it stands: what a list cites under `project/`."""

    def __init__(self, folder):
        self.folder = folder

    def holds(self, path):
        return self.folder is not None and (self.folder / path).exists()

    def lines(self, path):
        target = self.folder / path
        return len(lines_of(target.read_text(encoding="utf-8", errors="replace"))) if target.is_file() else None


def path_shaped(token):
    """Whether [token] is a path the list cites: no space, and a file's extension, a trailing `/`, or a file's name."""
    if any(c in token for c in " *{}<>$…#|") or token.startswith("-"):
        return False
    last = token.rstrip("/").split("/")[-1]
    if token.endswith("/") and len(token) > 1:
        return True
    if last in NAMES:
        return True
    return "." in last and last.rsplit(".", 1)[1] in EXTENSIONS and not last.startswith(".")


def cites(lines, tree, project, ref):
    """Every path, and line, the list cites: each found where it is, or a failure naming it."""
    failures, found, counted = [], 0, 0
    last = None  # (where, path) of the last path found: a line cited after it is its line
    whole = "\n".join(lines)
    # Backticks pair over the whole text, as Markdown pairs them: a span that runs over a line's end holds a space and no path.
    for match in TICKED.finditer(whole):
        at, token = whole.count("\n", 0, match.start()) + 1, match.group(1).strip()
        line = LINE.match(token)
        if line:
            if last is None:
                continue
            where, path = last
            total = where.lines(path)
            if total is None:
                continue
            counted += 1
            for number in filter(None, line.groups()):
                if int(number) > total or int(number) < 1:
                    failures.append(f"line {at}: `{token}` — {path} has {total} lines at {name_of(where, ref)}")
            continue
        path, numbers = token, []
        at_line = AT_LINE.match(token)
        if at_line and path_shaped(at_line.group(1)):
            path, numbers = at_line.group(1), [n for n in at_line.groups()[1:] if n]
        shaped = path_shaped(path)
        if not shaped and "/" not in path:
            continue
        resolved = resolve(path, tree, project, last)
        if isinstance(resolved, str):
            if shaped:
                failures.append(f"line {at}: `{path}` — {resolved}")
            continue
        last = resolved
        found += 1
        where, real = resolved
        for number in numbers:
            total = where.lines(real)
            counted += 1
            if total is not None and int(number) > total:
                failures.append(f"line {at}: `{token}` — {real} has {total} lines at {name_of(where, ref)}")
    return failures, found, counted


def name_of(where, ref):
    return ref if isinstance(where, Tree) else "the project checkout"


def resolve(path, tree, project, last):
    """(where, path) for [path] — at the ref's root, beside the last path cited, as the one file that ends with it, or in
    the project checkout — or what was wrong. A leading `./` is the root's."""
    path = path.removeprefix("./")
    if path.startswith("project/"):
        inside = path.removeprefix("project/")
        return (project, inside) if project.holds(inside) else f"not in the project checkout ({project.folder})"
    if tree.holds(path):
        return tree, path.rstrip("/")
    if last is not None:
        where, before = last
        beside = "/".join(before.split("/")[:-1] + [path.rstrip("/")])
        if where.holds(beside):
            return where, beside
    ending = sorted(file for file in tree.files | tree.folders if file.endswith("/" + path.rstrip("/")))
    if len(ending) == 1:
        return tree, ending[0]
    if len(ending) > 1:
        return f"names {len(ending)} paths at the ref: " + ", ".join(ending[:4])
    if project.holds(path):
        return project, path
    return f"not at the ref ({tree.sha[:12]}) nor in the project checkout"


# KP S6.7 T3: the plan as kp-facts reads it (`Plan.kt`) — a stage's row, its `after` cell, the lists of a stage.
STAGE_ROW = re.compile(r"^\*\*S([0-9]+)\.([0-9]+) ")
SEPARATOR = re.compile(r"^:?-+:?$")
PLAN_ID = re.compile(r"^(S[0-9]+\.[0-9]+|P[0-9]+)$")
LIST_FILE = re.compile(r"^tasks-p([0-9]+)-s([0-9]+)\.([0-9]+)-.*\.md$")
AFTER, NONE = "after", "—"


def cells(line):
    """A table line's cells, trimmed; `\\|` is a bar inside a cell (Plan.kt's `cells`)."""
    body = line.removeprefix("|")
    if body.endswith("|") and not body.endswith("\\|"):
        body = body[:-1]
    return [cell.strip().replace("\\|", "|") for cell in re.split(r"(?<!\\)\|", body)]


def plan_rows(lines):
    """Each stage row of the plan: (its id `S<n.m>`, its phase's number, its line from 0, its cells, its table's header)."""
    rows, table = [], None
    for index, line in enumerate(lines):
        trimmed = line.strip()
        if not trimmed.startswith("|"):
            table = None
        elif table is None:
            table = (cells(trimmed), index)
        elif index == table[1] + 1 and all(SEPARATOR.match(cell) for cell in cells(trimmed)):
            continue
        else:
            row = cells(trimmed)
            found = STAGE_ROW.match(row[0])
            if found:
                rows.append((f"S{found.group(1)}.{found.group(2)}", int(found.group(1)), index, row, table[0]))
    return rows


def plan_faults(plan, lists, stage):
    """What the office cannot read of the plan at [plan] (its path, its text), as kp-facts says it, each with its line: the row of
    [stage] (`S<n.m>`), when one is asked; each `after` cell of a table that has the column; two rows for one stage; a predecessor with no row; two lists of [lists] — the names of its folder's list files — for one
    stage. A row in a table with no `after` column is read only when it is [stage]'s: an older phase's table has none, and its stages are past."""
    path, text = plan
    lines = lines_of(text)
    rows = plan_rows(lines)
    faults = []
    by_stage = {}
    for row in rows:
        by_stage.setdefault(row[0], []).append(row)
    cut = {}
    for name in lists:
        found = LIST_FILE.match(name)
        if found:
            cut.setdefault(f"S{found.group(2)}.{found.group(3)}", []).append(name)
    if stage is not None and stage not in by_stage:
        faults.append(f"{path} has no row for {stage}")
    for local, found in by_stage.items():
        if len(found) > 1:
            faults.append(f"{path}#" + ",".join(f"L{row[2] + 1}" for row in found) + f": {path} has {len(found)} rows for {local}")
    for local, names in sorted(cut.items()):
        if len(names) > 1:
            faults.append(f"{'two' if len(names) == 2 else len(names)} list files for {local}: {', '.join(sorted(names))}")
    for local, phase, index, row, header in rows:
        where = f"{path}#L{index + 1}"
        if AFTER not in header:
            if local == stage:
                faults.append(f"{where}: the table of {local} has no column '{AFTER}'")
            continue
        column = header.index(AFTER)
        if column >= len(row):
            faults.append(f"{where}: the row of {local} has no cell under '{AFTER}'")
            continue
        cell = row[column]
        if cell == NONE:
            continue
        ids = [part.strip() for part in cell.split(",")]
        if any(not PLAN_ID.match(one) for one in ids):
            faults.append(f"{where}: the cell '{AFTER}' of {local} holds '{cell}', not stage and phase ids")
            continue
        for one in ids:
            if one.startswith("P"):
                if not any(other[1] == int(one[1:]) for other in rows):
                    faults.append(f"{where}: {local}'s predecessor {one} has no stage row")
            elif one not in by_stage:
                faults.append(f"{where}: {local}'s predecessor {one} has no row")
    return rows, faults


def check_plan(listed):
    """KP S6.7 T3: the plan beside the list — its effort's `plan.md` — as the office reads it; (failed, lines to print)."""
    named = LIST_FILE.match(listed.name)
    stage = f"S{named.group(2)}.{named.group(3)}" if named else None
    plan = listed.parent / "plan.md"
    if not plan.is_file():
        return False, [f"--   plan: no plan.md beside {listed.name} — the stage's row and its effort's plan are not read here"]
    try:
        text = plan.read_text(encoding="utf-8")
    except OSError as error:
        return True, [f"FAIL plan: {plan} cannot be read: {error.strerror}"]
    lists = [path.name for path in listed.parent.glob("tasks-p*-s*.md")]
    rows, faults = plan_faults((plan.name, text), lists, stage)
    if faults:
        return True, [f"FAIL plan: {fault}" for fault in faults]
    return False, [f"ok   plan: {plan.name}, {len(rows)} stage rows — " + (f"{stage}'s row, " if stage else "") +
                   "every 'after' the office reads, one row and at most one list a stage, each predecessor a row"]


def main(argv):
    args = list(argv)

    def option(name, default=None):
        if name not in args:
            return default
        at = args.index(name)
        value = args[at + 1] if at + 1 < len(args) else None
        del args[at:at + 2]
        return value

    invoked = Path(option("--from", os.getcwd()))
    ref = option("--on", "master")
    given = option("--project") or os.environ.get("KP_PROJECT")
    project = Path(given).expanduser() if given else Path.home() / "Dev/keporkak/project"
    if len(args) != 1:
        print("usage: just list-check <list> [--on <ref>]", file=sys.stderr)
        return UNREADABLE
    listed = (invoked / args[0]).resolve()
    try:
        text = listed.read_text(encoding="utf-8")
    except OSError as error:
        print(f"FAIL the list {listed} cannot be read: {error.strerror}")
        return UNREADABLE
    sha = git("rev-parse", "--verify", "--quiet", ref + "^{commit}").stdout.strip()
    if not sha:
        print(f"FAIL {ref} is no commit of {ROOT}")
        return UNREADABLE
    try:
        tree = Tree(sha)
        kinds = yaml.safe_load(git("show", f"{sha}:rules/message-kinds.yaml").stdout) or {}
        engagement = yaml.safe_load(git("show", f"{sha}:rules/engagement.yaml").stdout) or {}
    except (Unreadable, yaml.YAMLError) as error:
        print(f"FAIL the rules of {ref} cannot be read: {error}")
        return UNREADABLE
    caps = engagement.get("caps") or {}
    proposal = (kinds.get("kinds") or kinds).get("assignment-proposal") or {}
    lines = lines_of(text)
    print(f"list-check: {listed} against {ref} ({sha[:12]}), as assignment-proposal asks there")
    failures = []
    # The title and the two lines after it (S4.34): what `worktree.create` reads the repository and the branch from, and the head's lines.
    at = title(lines)
    if at is None:
        failures.append("title")
        print(f"FAIL title: {listed.name} has no title — no line of its head begins '# '")
    else:
        after = " | ".join(lines[at + 1:at + 3]) or "nothing"
        print(f"ok   title: line {at + 1}, {lines[at]}" + (f" (after {at} line(s) of front matter)" if at else "") + f"; then: {after}")
    named = tests(lines)
    bare = [(test, at) for test, at, level in named if level is None]
    readers = {"list.fence_complete": lambda: fence_complete(lines), "list.tasks_total": lambda: tasks_total(lines),
               "list.lines": lambda: (len(lines), f"{len(lines)} lines"), "list.kind": lambda: list_kind(lines),
               "list.tests_without_level": lambda: (len(bare), ", ".join(test for test, _ in bare) or "each test carries its level")}

    def judged(requirement):
        """A requirement of the list's own facts, read as the rules read it: (holds, words); None for one of the world's."""
        if "any" in requirement:
            items = [item for item in requirement["any"] if item.get("fact") in LIST_FACTS]
            if len(items) != len(requirement["any"]):
                return None
            read = [judged(item) for item in items]
            return any(holds for holds, _ in read), " or ".join(words for _, words in read)
        fact = requirement.get("fact")
        if fact not in LIST_FACTS:
            return None
        value, evidence = readers[fact]()
        holds, against = compared(value, requirement, caps)
        return holds, f"{fact} = {value} — {against}: {evidence}"

    for requirement in proposal.get("require") or []:
        try:
            read = judged(requirement)
        except Unreadable as missing:
            failures.append(str(requirement))
            print(f"FAIL {requirement.get('fact') or 'any'}: {missing}")
            continue
        if read is None:
            print(f"--   {requirement.get('fact') or 'any'}: the world's, not the list's — not read here")
            continue
        holds, words = read
        print(("ok   " if holds else "FAIL ") + words)
        if not holds:
            failures.append(words)
    # S5.9 T13: every test named carries its level — a failure in a phase handed over, a line of advice in any other.
    phase_handed_over = handed_over(listed)
    for test, at in bare:
        if phase_handed_over:
            failures.append(f"level of {test}")
            print(f"FAIL level: line {at + 1}: {test} carries no level [L1], [L2] or [L3] — its phase was handed over")
        else:
            print(f"--   advice: line {at + 1}: {test} carries no level [L1], [L2] or [L3] — a phase handed over would refuse it")
    if named and not bare:
        print(f"ok   levels: each of the {len(named)} tests named carries its level")
    try:
        gated, at = gate_tests(lines)
        print(f"ok   gate: line {at + 1}, " + (", ".join(gated) or "no test") if at is not None else "--   gate: the head names no line 'gate:' — the gate runs the repository's own")
    except Unreadable as missing:
        failures.append("gate")
        print(f"FAIL gate: {missing}")
    # KP S6.7 T3: the stage's row and the whole plan of its effort, as the office will read them.
    planned, said = check_plan(listed)
    for line in said:
        print(line)
    if planned:
        failures.append("plan")
    cited, found, counted = cites(lines, tree, Checkout(project if project.is_dir() else None), ref)
    for failure in cited:
        print("FAIL cites: " + failure)
    if not cited:
        print(f"ok   cites: {found} paths and {counted} lines cited, each found")
    if failures or cited:
        print(f"list-check: fails — {len(failures)} requirement(s), {len(cited)} citation(s)")
        return FAILS
    print("list-check: the list passes")
    return PASSES


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
