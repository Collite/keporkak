#!/usr/bin/env python3
"""kp-grab: what a run of one stage left, in one text file whose path it prints (S4.12 T6, `just grab`).

usage: kp-grab.py <stage, e.g. KP/P4/S4.14> [--since <seq>] [--keep]

The file holds the stage's and the office's records since <seq> — the stage log's first by default — one readable line
each; the last 60 lines of each of the stage's seats' transcripts without their `agent:` lines — a stage's seats are those
its messages name and those the log's `seat.start` requests started for it, which name it by their cause (S4.19); `kp status --full` — the
stage it grabs has ended when it runs (S4.17, Amendment 81); `kp inbox`.
With --keep it writes the run's folder too, `<project>/rehearsals/<s4.nn>-run/`: the standing seats' transcripts from the
stage's first record on, the stage's seats' without `agent:` lines, `kp status --full` (S4.16), and what `kp-times.py` prints
of the stage with the stage's seats named to it — every file `.txt`, for a tracked `.log` or `.jsonl` outside `mail/` is a proof file, and a merge is then refused.

It reads, and writes nothing but its file and, with --keep, the run's folder. The project is $KP_PROJECT
(~/Dev/keporkak/project); the transcripts $KP_TRANSCRIPTS (the office's <roots.seats>/_transcripts, where the driver keeps
`<seat>.log`); `kp` is $KP_CLI (this checkout's scripts/kp); the file is written under $KP_GRAB (this checkout's
build/grab/). The standing seats are those `pool/offices.yaml` names for the office $KP_OFFICE (dsk).
"""
import json, os, pathlib, re, subprocess, sys
from datetime import datetime, timezone

ROOT = pathlib.Path(__file__).resolve().parents[1]
TAIL = 60
SEAT = re.compile(r"^[a-z]+-[0-9]+$")


def fail(text):
    sys.exit(f"kp-grab: {text}\n{__doc__}")


def arguments(argv):
    stage, since, keep, rest = None, None, False, list(argv)
    while rest:
        word = rest.pop(0)
        if word == "--keep": keep = True
        elif word == "--since":
            if not rest or not rest[0].isdigit(): fail("--since takes a seq")
            since = int(rest.pop(0))
        elif stage is None: stage = word
        else: fail(f"what is {word}?")
    if stage is None: fail("name a stage")
    parts = stage.split("/")
    if len(parts) != 3 or not parts[1].startswith("P") or not parts[2].startswith("S"): fail(f"not a stage: {stage} — a stage is like KP/P4/S4.14")
    return stage, parts, since, keep


def records(path):
    return [json.loads(line) for line in open(path, encoding="utf-8") if line.strip()]


def readable(r):
    """One record as one line: its seq and time, then what it is and what it is about."""
    head = f"seq {r.get('seq')} {r.get('at', '')}"
    event = r.get("event")
    if event == "fact":
        return f"{head} fact {r['fact']} {r.get('subject', '')} = {json.dumps(r.get('value'))}" + (f" — {r['evidence']}" if r.get("evidence") else "")
    if event is None and "kind" in r:
        about = f" about {r['stage']}" if r.get("stage") else ""
        re_ = f" re {r['re']}" if r.get("re") else ""
        return f"{head} {r['kind']} {r.get('id')} {r.get('from')}→{r.get('to')} ({r.get('by')}){about}{re_}: {r.get('subject', '')} {json.dumps(r.get('args') or {})}"
    if event == "transition":
        return f"{head} transition {r.get('machine')} {r.get('subject')} {r.get('from')}→{r.get('to')} ({r.get('rule')})"
    if event == "op":
        return f"{head} op {r.get('op')} {r.get('phase')} for {r.get('cause')}" + (f" — {r['reason']}" if r.get("reason") else "")
    if event == "refused":
        return f"{head} refused {r.get('id')} by {r.get('rule')}: {r.get('requirement', '')}"
    if event == "delivered":
        return f"{head} delivered {r.get('id')} to {','.join(r.get('to') or [])} ({r.get('rule')})" + (f" woke {r['woke']}" if r.get("woke") else "")
    rest = {k: v for k, v in r.items() if k not in ("v", "seq", "at", "event")}
    return f"{head} {event} {json.dumps(rest)}"


def transcript(folder, seat):
    path = folder / f"{seat}.log"
    return path.read_text(errors="replace").splitlines() if path.exists() else None


def without_agent(lines, seat):
    """A transcript less what the agent said: each `<time> <seat> agent: …` line, and the lines that go on from it."""
    kept, dropping = [], False
    for line in lines:
        words = line.split(" ", 3)
        if re.match(r"^20\d\d-\d\d-\d\dT", words[0]) and len(words) > 1 and words[1] == seat:
            dropping = len(words) > 2 and words[2] == "agent:"
        if not dropping:
            kept.append(line)
    return kept


def since_time(lines, at):
    """The lines of a transcript dated at [at] or later: a line carries its time first, as the driver writes it."""
    kept, keeping = [], False
    for line in lines:
        stamp = line.split(" ", 1)[0]
        if re.match(r"^20\d\d-\d\d-\d\dT", stamp):
            keeping = stamp >= at
        if keeping:
            kept.append(line)
    return kept


def standing(office):
    import yaml
    offices = yaml.safe_load((ROOT / "pool/offices.yaml").read_text()).get("offices") or {}
    return [entry["seat"] for entry in ((offices.get(office) or {}).get("standing") or []) if isinstance(entry, dict) and "seat" in entry]


def kp(*words):
    command = [os.environ.get("KP_CLI", str(ROOT / "scripts/kp")), *words]
    try:
        ran = subprocess.run(command, text=True, capture_output=True, timeout=60)
        return (ran.stdout + ran.stderr).rstrip("\n") + ("" if ran.returncode == 0 else f"\n(kp {' '.join(words)} exited {ran.returncode})")
    except (OSError, subprocess.TimeoutExpired) as error:
        return f"(kp {' '.join(words)} could not be asked: {error})"


def main(argv):
    stage, parts, since, keep = arguments(argv)
    project = pathlib.Path(os.path.expanduser(os.environ.get("KP_PROJECT", "~/Dev/keporkak/project")))
    transcripts = pathlib.Path(os.path.expanduser(os.environ.get("KP_TRANSCRIPTS", "~/.local/share/keporkak/seats/_transcripts")))
    stem = f"{parts[1].lower()}-{parts[2].lower()}"
    log = project / "mail" / parts[0] / f"{stem}.jsonl"
    if not log.exists(): fail(f"no such log: {log}")
    own = records(log)
    if not own: fail(f"{log} holds no record")
    since = own[0]["seq"] if since is None else since
    office = [r for path in sorted((project / "mail/_office").glob("*.jsonl")) for r in records(path)]
    lines = sorted((r for r in own + office if r.get("seq", 0) >= since), key=lambda r: r["seq"])
    seats = {who for r in own if "kind" in r for who in (r.get("from"), r.get("to")) if isinstance(who, str) and SEAT.match(who)}
    # And the seats the log's requests started for the stage (S4.19 T6): a `seat.start` names its stage by its cause, the
    # stage's `session-report` — so a seat that has sent nothing is in the file too.
    ids = {r["id"] for r in own if "kind" in r and "id" in r}
    seats |= {r["with"]["seat"] for r in own + office if r.get("event") == "op" and r.get("op") == "seat.start" and r.get("phase") == "requested"
              and r.get("cause") in ids and isinstance(r.get("with"), dict) and isinstance(r["with"].get("seat"), str) and SEAT.match(r["with"]["seat"])}
    seats = sorted(seats)
    still = standing(os.environ.get("KP_OFFICE", "dsk"))
    theirs = [seat for seat in seats if seat not in still]

    out = [f"# kp-grab {stage} since seq {since} — {datetime.now(timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ')}", "",
           f"## The records since seq {since}: the stage's and the office's ({len(lines)})"]
    out += [readable(r) for r in lines]
    for seat in theirs:
        said = transcript(transcripts, seat)
        out += ["", f"## {seat}: the last {TAIL} lines of its transcript, without its agent: lines"]
        out += [f"no transcript at {transcripts / (seat + '.log')}"] if said is None else without_agent(said, seat)[-TAIL:]
    out += ["", "## kp status --full", kp("status", "--full"), "", "## kp inbox", kp("inbox"), ""]

    folder = pathlib.Path(os.environ.get("KP_GRAB", str(ROOT / "build/grab")))
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / f"{stem}-{datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ')}.txt"
    path.write_text("\n".join(out))
    print(path)

    if keep:
        run = project / "rehearsals" / f"{parts[2].lower()}-run"
        run.mkdir(parents=True, exist_ok=True)
        first = own[0].get("at", "")
        for seat in still:
            said = transcript(transcripts, seat)
            if said is not None: (run / f"{seat}.txt").write_text("\n".join(since_time(said, first)) + "\n")
        for seat in theirs:
            said = transcript(transcripts, seat)
            if said is not None: (run / f"{seat}.txt").write_text("\n".join(without_agent(said, seat)) + "\n")
        (run / "kp-status.txt").write_text(kp("status", "--full") + "\n")
        # The stage's seats named to kp-times (S4.16): where each sat quiet, from its transcript.
        times = subprocess.run([sys.executable, str(ROOT / "scripts/kp-times.py"), stage, str(since), *theirs], text=True, capture_output=True)
        (run / "kp-times.txt").write_text(times.stdout + (times.stderr and "\n" + times.stderr))
        print(run)


if __name__ == "__main__":
    main(sys.argv[1:])
