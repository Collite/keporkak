#!/usr/bin/env python3
"""`just handover-check <file> [--on <ref>]` — a phase's hand-over read before the Admin hands it over (S5.9 T2; contracts.md §4
"For S5.9", Amendment 136; architecture.md §10.12).

The file `phase-p<n>.md` is read as `kp-facts` reads it (`HandOver.kt`): its front matter, the lines between a first line `---`
and the next, each key at the line's start — `goal`, `done`, `stages`, `border`, `checks`, `budget`, `positions`,
`planned_under` — with its value on its line or its items `- …` and fields `<name>: <value>` indented below. It refuses what the
office's guard of `hand-over` refuses (`handover.passes`): a part that cannot be read — a key the office does not read, a `done`
sentence without an id, a budget without a number for `stages`, `reserve`, `tokens` or `days` —; a first stage that is not a row
of the phase in `plan.md` beside the file; a position whose gauge <ref>'s `rules/engagement.yaml` does not name, or whose table
does not build it. Each problem is printed with the file, the line and the words, as the office says it.

It writes nothing. Exit: 0 the hand-over passes · 1 it does not · 2 the file or the ref cannot be read.
Usage: python3 scripts/handover-check.py [--from DIR] <file> [--on <ref>]
"""
from pathlib import Path
import re
import subprocess
import sys

import yaml

ROOT = Path(__file__).resolve().parents[1]
PASSES, FAILS, UNREADABLE = 0, 1, 2
FENCE = "---"
KEYS = ["goal", "done", "stages", "border", "checks", "budget", "positions", "planned_under"]
LEVELS = ["L1", "L2", "L3"]
BUDGET_KEYS = ["stages", "reserve", "tokens", "days"]
KEY = re.compile(r"^([a-z_]+):(?:\s+(.*))?\s*$")
FIELD = re.compile(r"^([A-Za-z0-9_.-]+):(?:\s+(.*))?\s*$")
DONE_ITEM = re.compile(r"^([A-Za-z][A-Za-z0-9_.-]*):\s+(.+)$")
INLINE = re.compile(r"^\[(.*)]$")
STAGE = re.compile(r"^S[0-9]+\.[0-9]+$")
SHA = re.compile(r"^[0-9a-f]{7,40}$")
WHOLE = re.compile(r"^[0-9]+$")
FILE_NAME = re.compile(r"^phase-p([0-9]+)\.md$")
STAGE_ROW = re.compile(r"^\*\*S([0-9]+)\.([0-9]+) ")
LONG_MAX = 2**63 - 1


class Unread(Exception):
    """What cannot be read: the file, the line and the words, as `kp-facts` says it."""


def lines_of(text):
    """Text.kt: the lines without their line feeds; none for an empty text, the last line feed dropped."""
    if text == "":
        return []
    return [line.removesuffix("\r") for line in text.removesuffix("\n").split("\n")]


def cite(path, indexes):
    """Text.kt's `path#L3,L5-L7` for the lines [indexes], counted from 0; the path alone for none."""
    numbers = sorted({i + 1 for i in indexes})
    if not numbers:
        return path
    runs, first, last = [], numbers[0], numbers[0]
    for n in numbers[1:]:
        if n == last + 1:
            last = n
            continue
        runs.append(f"L{first}" if first == last else f"L{first}-L{last}")
        first = last = n
    runs.append(f"L{first}" if first == last else f"L{first}-L{last}")
    return f"{path}#" + ",".join(runs)


def uncomment(line):
    """HandOver.kt: the line without its comment — from a `#` at its start or after a blank that no quote holds."""
    quote = None
    for at, c in enumerate(line):
        after = at == 0 or line[at - 1].isspace()
        if quote is not None:
            if c == quote:
                quote = None
        elif c in "'\"" and (after or line[at - 1] == ":"):
            quote = c
        elif c == "#" and after:
            return line[:at].rstrip()
    return line


def unquote(value):
    value = (value or "").strip()
    if len(value) >= 2 and value[0] == value[-1] and value[0] in "'\"":
        return value[1:-1]
    return value


class HandOver:
    """HandOver.kt's reading of the front matter."""

    def __init__(self, path, text):
        self.path = path
        self.lines = lines_of(text)
        lines = self.lines
        if not lines or lines[0].strip() != FENCE:
            raise Unread(f"{path} has no front matter: its first line is not '{FENCE}'")
        end = next((i for i in range(1, len(lines)) if lines[i].strip() == FENCE), None)
        if end is None:
            raise Unread(f"{cite(path, [0])}: the front matter opened by '{FENCE}' is never closed")
        self.keys = {}
        opened = None
        for index in range(1, end):
            line = uncomment(lines[index])
            if not line.strip():
                continue
            if not line[0].isspace():
                match = KEY.match(line)
                if not match:
                    raise self.unread(index, "no '<key>: <value>'")
                key, value = match.group(1), match.group(2) or ""
                if key not in KEYS:
                    raise self.unread(index, f"the office reads no key '{key}' — it reads {', '.join(KEYS)}")
                if key in self.keys:
                    raise Unread(f"{cite(path, [self.keys[key]['index'], index])}: two keys '{key}'")
                entry = {"index": index, "value": unquote(value) or None, "items": [], "fields": []}
                self.keys[key] = entry
                opened = entry if not value.strip() else None
                continue
            if opened is None:
                raise self.unread(index, "an indented line under no key that holds lines")
            body = line.strip()
            if body.startswith("- ") or body == "-":
                opened["items"].append((index, unquote(body[1:].strip())))
                continue
            match = FIELD.match(body)
            if not match:
                raise self.unread(index, "neither an item '- …' nor a field '<name>: <value>'")
            opened["fields"].append((match.group(1), unquote(match.group(2)), index))

    def unread(self, index, why):
        return Unread(f"{cite(self.path, [index])}: '{self.lines[index].strip()}' — {why}")

    def key(self, name):
        if name not in self.keys:
            raise Unread(f"{self.path}'s front matter has no '{name}:'")
        return self.keys[name]

    def scalar(self, name):
        entry = self.key(name)
        if entry["items"] or entry["fields"]:
            raise self.unread(entry["index"], f"'{name}:' takes its value on its own line")
        if entry["value"] is None:
            raise self.unread(entry["index"], f"'{name}:' has no value")
        return entry["value"], entry["index"]

    def done(self):
        entry = self.key("done")
        if entry["value"] is not None or entry["fields"]:
            raise self.unread(entry["index"], "'done:' holds items '- <id>: <sentence>'")
        if not entry["items"]:
            raise self.unread(entry["index"], "'done:' holds no sentence")
        done = []
        for index, text in entry["items"]:
            match = DONE_ITEM.match(text)
            if not match:
                raise self.unread(index, "a 'done' sentence without an id '- <id>: <sentence>'")
            done.append((match.group(1), unquote(match.group(2)), index))
        seen = {}
        for id_, _, index in done:
            seen.setdefault(id_, []).append(index)
        for id_, indexes in seen.items():
            if len(indexes) > 1:
                raise Unread(f"{cite(self.path, indexes)}: two 'done' sentences of the id {id_}")
        for id_, sentence, index in done:
            if not sentence:
                raise self.unread(index, f"the 'done' sentence {id_} says nothing")
        return done

    def stages(self):
        entry = self.key("stages")
        if entry["fields"]:
            raise self.unread(entry["index"], "'stages:' holds items '- S<n.m>' or '[S<n.m>, …]'")
        if entry["value"] is not None:
            if entry["items"]:
                raise self.unread(entry["index"], "'stages:' holds its stages on its line or below it, not both")
            match = INLINE.match(entry["value"])
            if not match:
                raise self.unread(entry["index"], "'stages:' holds '[S<n.m>, …]' on its line")
            stages = [(entry["index"], unquote(s)) for s in (p.strip() for p in match.group(1).split(",")) if s]
        else:
            stages = list(entry["items"])
        if not stages:
            raise self.unread(entry["index"], "'stages:' names no stage")
        for index, text in stages:
            if not STAGE.match(text):
                raise self.unread(index, f"'{text}' is no stage S<n.m>")
        return stages

    def fields(self, name):
        entry = self.key(name)
        if entry["items"]:
            raise self.unread(entry["items"][0][0], f"'{name}:' holds fields '<name>: <value>', not items")
        if entry["value"] is not None:
            if entry["value"] == "{}":
                return []
            raise self.unread(entry["index"], f"'{name}:' holds its fields below it, or '{{}}' for none")
        seen = {}
        for field, _, index in entry["fields"]:
            seen.setdefault(field, []).append(index)
        for field, indexes in seen.items():
            if len(indexes) > 1:
                raise Unread(f"{cite(self.path, indexes)}: two fields '{field}' under '{name}:'")
        return entry["fields"]


def goal(h):
    h.scalar("goal")


def border(h):
    h.scalar("border")


def planned_under(h):
    commit, at = h.scalar("planned_under")
    if not SHA.match(commit):
        raise h.unread(at, f"'{commit}' is no commit: 7 to 40 hex digits")


def checks(h):
    fields = h.fields("checks")
    for name, value, index in fields:
        if name not in LEVELS:
            raise h.unread(index, f"'{name}' is no level: {', '.join(LEVELS)}")
    for name, value, index in fields:
        if not value:
            raise h.unread(index, f"the level {name} names no check")


def budget(h):
    fields = h.fields("budget")
    for name, _, index in fields:
        if name not in BUDGET_KEYS:
            raise h.unread(index, f"the budget has no '{name}': it is {', '.join(BUDGET_KEYS)}")
    for name, value, index in fields:
        if not WHOLE.match(value):
            raise h.unread(index, f"the budget's {name} is no number: a whole number, at least 0")
    for name, value, index in fields:
        if int(value) > LONG_MAX:
            raise h.unread(index, f"the budget's {name} is too large to hold")
    for key in BUDGET_KEYS:
        if not any(name == key for name, _, _ in fields):
            raise h.unread(h.key("budget")["index"], f"the budget has no number for '{key}'")


def positions(h):
    if "positions" not in h.keys:
        return {}, f"{h.path}'s front matter has no 'positions:'"
    entry = h.key("positions")
    fields = h.fields("positions")
    for name, value, index in fields:
        if not value:
            raise h.unread(index, f"the gauge {name} is given no position")
    return {name: value for name, value, _ in fields}, cite(h.path, [entry["index"]] + [index for _, _, index in fields])


def plan_rows(plan_text, n):
    """Plan.kt: the stage rows of the phase P<n> — a table line whose first cell begins `**S<n.m> `."""
    rows = []
    for line in lines_of(plan_text):
        trimmed = line.strip()
        if not trimmed.startswith("|"):
            continue
        cells = [c.strip() for c in re.split(r"(?<!\\)\|", trimmed.removeprefix("|"))]
        match = STAGE_ROW.match(cells[0]) if cells else None
        if match and int(match.group(1)) == n:
            rows.append(f"S{match.group(1)}.{match.group(2)}")
    return rows


def gauges_at(ref, start):
    """Each gauge of <ref>'s `rules/engagement.yaml` and the positions its table builds — a position `not built` is none."""
    shown = subprocess.run(["git", "show", f"{ref}:rules/engagement.yaml"], cwd=start, capture_output=True, text=True)
    if shown.returncode != 0:
        raise Unread(f"rules/engagement.yaml cannot be read at {ref}: {shown.stderr.strip()}")
    engagement = yaml.safe_load(shown.stdout) or {}
    return {name: {p for p, v in (g.get("positions") or {}).items() if v != "not built"} for name, g in (engagement.get("gauges") or {}).items()}


def check(path, shown_as, ref, start):
    """Each problem of the hand-over at [path], as the office's `handover.passes` names it; none — it passes."""
    match = FILE_NAME.match(path.name)
    if not match:
        raise Unread(f"{shown_as} is no hand-over's file: its name is phase-p<n>.md")
    n = int(match.group(1))
    try:
        text = path.read_text()
    except OSError as error:
        raise Unread(f"{shown_as} cannot be read: {error}") from error
    h = HandOver(shown_as, text)
    problems = []

    def part(read):
        try:
            return read(h)
        except Unread as unread:
            problems.append(str(unread))
            return None

    for read in (goal, lambda h: h.done(), border, checks, budget, planned_under):
        part(read)
    stages = part(lambda h: h.stages())
    if stages is not None:
        plan = path.parent / "plan.md"
        if not plan.is_file():
            problems.append(f"{shown_as.rsplit('/', 1)[0] + '/' if '/' in shown_as else ''}plan.md does not exist")
        else:
            rows = plan_rows(plan.read_text(), n)
            where = cite(shown_as, [h.key("stages")["index"]] + [index for index, _ in stages])
            plan_path = (shown_as.rsplit('/', 1)[0] + '/' if '/' in shown_as else '') + "plan.md"
            for _, stage in stages:
                if stage not in rows:
                    problems.append(f"{where}: {stage} is not in {plan_path}'s rows of P{n}")
    found = part(positions)
    if found is not None:
        named, where = found
        gauges = gauges_at(ref, start)
        for gauge, position in named.items():
            if gauge not in gauges:
                problems.append(f"{where}: the rules have no gauge '{gauge}'")
            elif position not in gauges[gauge]:
                problems.append(f"{where}: the gauge {gauge} builds no position '{position}' — it builds {', '.join(sorted(gauges[gauge]))}")
    return problems


def main(argv):
    args = list(argv)
    start = Path.cwd()
    if "--from" in args:
        at = args.index("--from")
        start = Path(args[at + 1])
        del args[at:at + 2]
    ref = "master"
    if "--on" in args:
        at = args.index("--on")
        ref = args[at + 1]
        del args[at:at + 2]
    if len(args) != 1:
        print(__doc__.strip().splitlines()[-1], file=sys.stderr)
        return UNREADABLE
    path = (start / args[0]).resolve()
    try:
        problems = check(path, args[0], ref, ROOT)
    except Unread as unread:
        print(f"handover-check: {unread}")
        return UNREADABLE
    for problem in problems:
        print(f"refused: {problem}")
    if problems:
        print(f"handover-check: {args[0]} does not pass — {len(problems)} {'problem' if len(problems) == 1 else 'problems'}")
        return FAILS
    print(f"handover-check: {args[0]} passes its check")
    return PASSES


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
