"""KP/P4/S4.9 T1 — the checks: two pins the stage list names that are the Python side's.

1. The `fact` record's `cause` (contracts.md §2.2, Amendment 65): the record schema has the field, a text — the id of the
   message the record was written with. Seam: `schemas/record.schema.json` as `build-support/check_schemas.py` loads it.
2. A kind's `window: stage` for a message about no stage (contracts.md §4.2, Amendments 58, 60; Collite/keporkak#87 item 2),
   as the walker reads it: its sender's deliveries of the kind about no stage, and none of its deliveries about a stage.
   Seam: `scripts/check-rules.py` on a copy of the checkout's rules with one walk more — the copy is the spec's, so
   `rules/` is not edited. kp-engine's suite pins the engine's reading (`EveryKindSpec`).
"""
import importlib.util
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


def schema_checks():
    spec = importlib.util.spec_from_file_location("check_schemas", ROOT / "build-support/check_schemas.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module.validators()


FACT = {"v": 1, "seq": 7, "at": "2026-12-04T10:00:00Z", "event": "fact", "fact": "list.sections", "subject": "TOY/P0/S0.2",
        "value": {"Tasks": "a1"}}


class TheFactRecordsCause(unittest.TestCase):
    def test_a_fact_record_may_carry_its_cause_a_message_id(self):
        self.assertTrue(schema_checks()["record"].is_valid({**FACT, "cause": "m-dsk-000330"}))

    def test_a_fact_records_cause_is_a_text(self):
        self.assertFalse(schema_checks()["record"].is_valid({**FACT, "cause": 330}))


# The Principal asks three rulings about S9.9 — the stage's window full — then three about no stage, all on the walker's one
# day: those about no stage are counted apart from those about the stage, so the first three are delivered, the fourth refused.
ABOUT_A_STAGE_AND_NONE = """\
name: rulings-about-a-stage-and-none
stage: S9.9
initial: planned
final: planned
facts: {}
steps:
""" + "".join(f"""\
- who: principal
  kind: ruling-request
{stage}  args: {{happened: a question, work: fine, type: [a line], default: reseat, citation: T-81}}
{expect}""" for stage, expect in [
    ("", ""), ("", ""), ("", ""),
    ("  stage: null\n", ""), ("  stage: null\n", ""), ("  stage: null\n", ""),
    ("  stage: null\n", "  expect:\n    refused: true\n    refusal_contains: cap exhausted\n    refused_by: ruling-request\n"),
])


class AWindowAboutNoStageCountsNoneAboutAStage(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(self.temp.cleanup)
        self.copy = Path(self.temp.name)
        for folder in ("scripts", "rules", "robots", "pool", "agents", "docs", "skills"):
            shutil.copytree(ROOT / folder, self.copy / folder)
        (self.copy / "gradle").mkdir()
        shutil.copy(ROOT / "gradle/libs.versions.toml", self.copy / "gradle")
        (self.copy / "rules/walks/rulings-about-a-stage-and-none.yaml").write_text(ABOUT_A_STAGE_AND_NONE)

    def test_three_about_the_stage_then_three_about_none_delivered_the_fourth_about_none_refused(self):
        result = subprocess.run([sys.executable, str(self.copy / "scripts/check-rules.py")], text=True, capture_output=True)
        lines = [line for line in result.stdout.splitlines() if "rulings-about-a-stage-and-none" in line or line.startswith("FAIL")]
        self.assertEqual(lines, ["ok   walk rulings-about-a-stage-and-none reached planned"], result.stdout[-2000:])


if __name__ == "__main__":
    unittest.main()
