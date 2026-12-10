"""KP/P4/S4.12 T1, T3 — what stops a stall: the sheets say the forms (D-176, D-177, D-189; contracts.md §10).

Seam: `scripts/render-agents.py` run on a copy of the checkout's rules, robots, pool, personas and skills; the render it
writes there, read as the seat reads its own. reviewer-4 and reviewer-5 each lost three refusals and their day to the form
of `blockers` and `reviewed`: the sheet said "blockers (a list)", and nothing of what the list holds. The render now gives
each argument with its form — a list's items, an object's required fields — tells required from optional, and gives an
`any:` of `arg:` as "a or b", from the rules alone: a copy whose rules change a form renders the change.
"""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

import yaml

ROOT = Path(__file__).resolve().parents[1]
FOLDERS = ("scripts", "rules", "robots", "pool", "agents", "docs", "skills")


def render(edit=None):
    """The renders of a copy of the checkout — [edit] applied to its rules first — and the script's run."""
    temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
    copy = Path(temp.name)
    for folder in FOLDERS:
        shutil.copytree(ROOT / folder, copy / folder)
    if edit:
        edit(copy)
    result = subprocess.run([sys.executable, str(copy / "scripts/render-agents.py")], text=True, capture_output=True)
    return temp, copy / "renders", result


def row(renders, role, kind):
    """The cells of [kind]'s row in [role]'s table of the messages it may send."""
    text = (renders / f"{role}.md").read_text()
    found = re.search(rf"(?m)^\| `{re.escape(kind)}` \|(.*)\|$", text)
    if found is None:
        raise AssertionError(f"renders/{role}.md has no row for {kind}")
    return [cell.strip() for cell in re.split(r"(?<!\\)\|", found.group(1))]


def carries(renders, role, kind):
    return row(renders, role, kind)[1]


class TheSheetsSayTheForms(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp, cls.renders, cls.result = render()

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def test_the_render_is_made(self):
        self.assertEqual(self.result.returncode, 0, self.result.stdout + self.result.stderr)

    def test_the_reviewers_re_verdict_says_blockers_is_a_list_of_objects_each_with_id_and_reviewed_a_list_of_strings(self):
        said = carries(self.renders, "reviewer", "re-verdict")
        self.assertIn("blockers (a list of objects, each with id)", said)
        self.assertIn("reviewed (a list of strings)", said)

    def test_the_reviewers_verdict_says_its_blockers_form_though_it_need_not_carry_them(self):
        said = carries(self.renders, "reviewer", "verdict")
        self.assertIn("optional: ", said)
        self.assertIn("blockers (a list of objects, each with id)", said.split("optional: ", 1)[1])

    def test_an_argument_a_kind_may_carry_and_need_not_is_named_as_such(self):
        said = carries(self.renders, "reviewer", "re-verdict")
        required, optional = said.split("optional: ", 1)
        self.assertIn("follow_ups (a list)", optional)
        self.assertNotIn("follow_ups", required)
        self.assertIn("reviewed", required)

    def test_the_principals_settle_carries_office_or_origin_each_a_list_of_strings(self):
        said = carries(self.renders, "principal", "settle")
        self.assertIn("office (a list of strings) or origin (a list of strings)", said)
        self.assertNotEqual(said, "nothing")

    def test_no_kinds_must_carry_has_lost_an_argument_it_requires(self):
        kinds = yaml.safe_load((ROOT / "rules/message-kinds.yaml").read_text())["kinds"]
        for role_file in sorted(self.renders.glob("*.md")):
            role = role_file.stem
            for kind in re.findall(r"(?m)^\| `([a-z-]+)` \|", role_file.read_text()):
                if kind not in kinds:
                    continue
                said = carries(self.renders, role, kind)
                for name, spec in (kinds[kind].get("args") or {}).items():
                    if isinstance(spec, dict) and spec.get("required"):
                        self.assertRegex(said, rf"(^| ){re.escape(name)}\b", f"{role}: {kind} must carry {name}")

    def test_the_checkouts_renders_are_the_ones_the_script_makes(self):
        for made in sorted(self.renders.glob("*.md")):
            self.assertEqual((ROOT / "renders" / made.name).read_text(), made.read_text(), f"renders/{made.name} is not regenerated")


class NothingIsWrittenByHandForOneKind(unittest.TestCase):
    """A copy of the rules whose forms change: its render says the new forms, with no word of the script changed."""

    def test_a_blocker_that_must_carry_id_and_text_is_said_so(self):
        def edit(copy):
            path = copy / "rules/message-kinds.yaml"
            data = yaml.safe_load(path.read_text())
            data["kinds"]["re-verdict"]["args"]["blockers"]["items"]["required_fields"] = ["id", "text"]
            path.write_text(yaml.safe_dump(data, sort_keys=False, allow_unicode=True))
        temp, renders, result = render(edit)
        try:
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("blockers (a list of objects, each with id and text)", carries(renders, "reviewer", "re-verdict"))
        finally:
            temp.cleanup()

    def test_an_any_of_three_args_is_said_as_a_or_b_or_c(self):
        def edit(copy):
            path = copy / "rules/message-kinds.yaml"
            data = yaml.safe_load(path.read_text())
            settle = data["kinds"]["settle"]
            settle["args"]["both"] = {"type": "boolean"}
            settle["require"] = [{"any": [{"arg": "office"}, {"arg": "origin"}, {"arg": "both"}]}]
            path.write_text(yaml.safe_dump(data, sort_keys=False, allow_unicode=True))
        temp, renders, result = render(edit)
        try:
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("office (a list of strings) or origin (a list of strings) or both (true or false)", carries(renders, "principal", "settle"))
        finally:
            temp.cleanup()




# ---- T6: two recipes to read a run with — `just times` and `just grab`, on logs and transcripts of the spec's own making

STAGE_LOG = [
    {"v": 1, "seq": 10, "at": "2026-12-06T09:00:00Z", "id": "m-dsk-000010", "thread": "m-dsk-000010", "from": "teamlead-1", "to": "coder-1",
     "kind": "assign", "stage": "TOY/P0/S0.9", "subject": "assign TOY/P0/S0.9", "args": {"seat": "coder-1"}, "by": "seat:teamlead-1"},
    {"v": 1, "seq": 11, "at": "2026-12-06T09:00:01Z", "event": "delivered", "id": "m-dsk-000010", "to": ["coder-1"], "rule": "T-03"},
    {"v": 1, "seq": 12, "at": "2026-12-06T09:00:01Z", "event": "transition", "machine": "stage", "subject": "TOY/P0/S0.9", "from": "assigned", "to": "building", "rule": "T-08"},
    {"v": 1, "seq": 14, "at": "2026-12-06T09:30:00Z", "event": "fact", "fact": "seat.usage", "subject": "coder-1, turn", "value": 1000, "stage": "TOY/P0/S0.9"},
    {"v": 1, "seq": 15, "at": "2026-12-06T09:31:00Z", "event": "fact", "fact": "seat.cost", "subject": "coder-1", "value": 1.3,
     "evidence": "the agent's own reckoning at list prices; the session ended"},
    {"v": 1, "seq": 17, "at": "2026-12-06T10:00:00Z", "event": "fact", "fact": "seat.usage", "subject": "coder-1, turn", "value": 500, "stage": "TOY/P0/S0.9"},
    {"v": 1, "seq": 18, "at": "2026-12-06T10:01:00Z", "event": "fact", "fact": "seat.cost", "subject": "coder-1", "value": 2.4, "evidence": "the agent's own reckoning at list prices"},
    {"v": 1, "seq": 19, "at": "2026-12-06T10:02:00Z", "event": "transition", "machine": "stage", "subject": "TOY/P0/S0.9", "from": "building", "to": "ready_for_review", "rule": "T-17"},
]
OFFICE_LOG = [
    {"v": 1, "seq": 9, "at": "2026-12-06T08:59:00Z", "event": "fact", "fact": "seat.usage", "subject": "teamlead-1, turn", "value": 7},
    {"v": 1, "seq": 13, "at": "2026-12-06T09:10:00Z", "event": "fact", "fact": "seat.usage", "subject": "teamlead-1, turn", "value": 300},
    {"v": 1, "seq": 16, "at": "2026-12-06T09:40:00Z", "event": "op", "op": "seat.wake", "phase": "requested", "cause": "m-dsk-000010"},
]


def project_of_our_making(folder):
    """A project with the stage TOY/P0/S0.9's log and the office's, a transcript of the coder's and the TeamLead's, and a `kp` that answers."""
    (folder / "project/mail/TOY").mkdir(parents=True)
    (folder / "project/mail/_office").mkdir(parents=True)
    (folder / "project/mail/TOY/p0-s0.9.jsonl").write_text("".join(json.dumps(r) + "\n" for r in STAGE_LOG))
    (folder / "project/mail/_office/dsk.jsonl").write_text("".join(json.dumps(r) + "\n" for r in OFFICE_LOG))
    transcripts = folder / "transcripts"
    transcripts.mkdir()
    coder = [f"2026-12-06T09:{m:02d}:00Z coder-1 tool t{m} updated: completed" for m in range(0, 50)]
    coder += ["2026-12-06T09:50:00Z coder-1 agent: I think the build is", "slow today", "2026-12-06T09:51:00Z coder-1 prompt: Mail m-dsk-000020"]
    (transcripts / "coder-1.log").write_text("\n".join(coder + [f"2026-12-06T10:{m:02d}:00Z coder-1 tool u{m} updated: completed" for m in range(0, 30)]) + "\n")
    (transcripts / "teamlead-1.log").write_text("2026-12-06T08:00:00Z teamlead-1 prompt: before the stage\n2026-12-06T09:05:00Z teamlead-1 agent: during the stage\n")
    cli = folder / "cli"
    cli.write_text("#!/bin/sh\necho \"kp $*: as Bora sees it\"\n")
    cli.chmod(0o755)
    return {**os.environ, "KP_PROJECT": str(folder / "project"), "KP_TRANSCRIPTS": str(transcripts), "KP_CLI": str(cli), "KP_GRAB": str(folder / "grab"), "KP_OFFICE": "dsk"}


def run(script, *args, env):
    return subprocess.run([sys.executable, str(ROOT / "scripts" / script), *args], text=True, capture_output=True, env=env)


class TheTimesOfAStage(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.env = project_of_our_making(Path(self.temp.name))

    def tearDown(self):
        self.temp.cleanup()

    def test_it_takes_a_stages_id(self):
        said = run("kp-times.py", "TOY/P0/S0.9", env=self.env)
        self.assertEqual(said.returncode, 0, said.stderr)
        self.assertIn("== 1. The stage, state by state (local time)", said.stdout)
        self.assertIn("counted from seq 10; stage log 8 records, seq 10 to 19", said.stdout)
        refused = run("kp-times.py", "p0-s0.9", env=self.env)
        self.assertNotEqual(refused.returncode, 0)
        self.assertIn("a stage is like KP/P4/S4.14", refused.stderr)

    def test_each_seats_cost_stands_beside_its_tokens_as_the_stages_share(self):
        # S4.16 (Amendment 79, amending 76 and 78): a figure is its session's whole life — a re-seat's load does not start it
        # again — so the stage's share is a difference: the coder's session began before seq 9 (no seat.start), 2.40 less 1.30.
        said = run("kp-times.py", "TOY/P0/S0.9", "9", "10000", env=self.env).stdout
        six = said.split("== 6.", 1)[1].split("\n== ", 1)[0].splitlines()
        self.assertIn("coder-1             1,500  in 2 turns  · 1.10 USD", six)
        self.assertIn("teamlead-1            307  in 2 turns", six)
        self.assertIn("all                 1,807  = 18% of the bound 10,000  · 1.10 USD, the agents' own reckoning at list prices", six)

    def test_a_stage_with_no_cost_prints_its_tokens_as_before(self):
        log = Path(self.env["KP_PROJECT"]) / "mail/TOY/p0-s0.9.jsonl"
        log.write_text("".join(json.dumps(r) + "\n" for r in STAGE_LOG if r.get("fact") != "seat.cost"))
        six = run("kp-times.py", "TOY/P0/S0.9", "9", env=self.env).stdout.split("== 6.", 1)[1].splitlines()
        self.assertIn("coder-1             1,500  in 2 turns", six)
        self.assertIn("all                 1,807", six)


class GrabAStage(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.folder = Path(self.temp.name)
        self.env = project_of_our_making(self.folder)

    def tearDown(self):
        self.temp.cleanup()

    def grab(self, *args):
        said = run("kp-grab.py", "TOY/P0/S0.9", *args, env=self.env)
        self.assertEqual(said.returncode, 0, said.stderr)
        return said.stdout.splitlines()

    def test_one_text_file_whose_path_it_prints(self):
        printed = self.grab()
        self.assertEqual(len(printed), 1)
        path = Path(printed[0])
        self.assertEqual(path.parent, self.folder / "grab")
        self.assertEqual(path.suffix, ".txt")
        text = path.read_text()
        self.assertIn("## kp status --full\nkp status --full: as Bora sees it", text)
        self.assertIn("## kp inbox\nkp inbox: as Bora sees it", text)

    def test_the_stages_and_the_offices_records_since_a_seq_one_readable_line_each(self):
        text = Path(self.grab("--since", "13")[0]).read_text()
        records = text.split("## The records since seq 13", 1)[1].split("\n## ", 1)[0].strip().splitlines()[1:]
        self.assertEqual([line.split(" ", 2)[1] for line in records], ["13", "14", "15", "16", "17", "18", "19"])
        self.assertIn("seq 19 2026-12-06T10:02:00Z transition stage TOY/P0/S0.9 building→ready_for_review (T-17)", records)
        self.assertIn("seq 16 2026-12-06T09:40:00Z op seat.wake requested for m-dsk-000010", records)
        whole = Path(self.grab()[0]).read_text()
        self.assertIn("seq 10 2026-12-06T09:00:00Z assign m-dsk-000010 teamlead-1→coder-1 (seat:teamlead-1) about TOY/P0/S0.9", whole)
        self.assertNotIn("seq 9 ", whole)

    def test_the_last_60_lines_of_each_of_the_stages_seats_transcripts_without_their_agent_lines(self):
        text = Path(self.grab()[0]).read_text()
        tail = text.split("## coder-1: the last 60 lines of its transcript, without its agent: lines\n", 1)[1].split("\n## ", 1)[0].splitlines()
        self.assertEqual(len(tail), 60)
        self.assertEqual(tail[-1], "2026-12-06T10:29:00Z coder-1 tool u29 updated: completed")
        self.assertNotIn("agent:", "\n".join(tail))
        self.assertNotIn("slow today", "\n".join(tail))
        self.assertIn("2026-12-06T09:51:00Z coder-1 prompt: Mail m-dsk-000020", tail)
        self.assertNotIn("## teamlead-1:", text)

    def test_keep_writes_the_runs_folder_every_file_txt(self):
        printed = self.grab("--keep")
        run_folder = Path(self.env["KP_PROJECT"]) / "rehearsals/s0.9-run"
        self.assertEqual(printed[1], str(run_folder))
        self.assertEqual(sorted(p.name for p in run_folder.iterdir()), ["coder-1.txt", "kp-status.txt", "kp-times.txt", "teamlead-1.txt"])
        self.assertEqual((run_folder / "teamlead-1.txt").read_text(), "2026-12-06T09:05:00Z teamlead-1 agent: during the stage\n")
        self.assertNotIn("agent:", (run_folder / "coder-1.txt").read_text())
        self.assertIn("== 6. Tokens, weighted, as the daemon counted (a lower bound)", (run_folder / "kp-times.txt").read_text())


if __name__ == "__main__":
    unittest.main()
