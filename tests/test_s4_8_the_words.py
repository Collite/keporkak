"""KP/P4/S4.8 T7 — `just owed` and the decisions that say whether the rulebook gets them (D-141; texts.md)."""
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]


class TheWords(unittest.TestCase):
    def test_just_owed_lists_a_decision_that_says_rulebook_yes_and_is_in_none_of_the_rulebooks_files_and_not_one_that_says_no(self):
        folder = pathlib.Path(tempfile.mkdtemp(prefix="s4.8-owed-", dir=ROOT / "build"))
        self.addCleanup(shutil.rmtree, folder, ignore_errors=True)
        log = folder / "control-room.md"
        log.write_text(
            "## 5. Decisions\n\n"
            "- 2026-12-01 · **D-141** · **A rule a seat must read.** It changes how a coder stops. · Tier C. · → rulebook: yes\n"
            "- 2026-12-01 · **D-142** · **A ruling about the plan only.** · Tier B. · → rulebook: no\n"
            "- 2026-12-01 · **D-143** · **A rule the planning chapter cites.** · Tier C. · → rulebook: yes — the planning rule\n"
            "- 2026-12-01 · **D-144** · **A rule the changelog names.** · Tier C. · → rulebook: yes\n\n"
            "## 6. Next\n")
        wow = folder / "wow"
        wow.mkdir()
        changelog = wow / "CHANGELOG.md"
        changelog.write_text("# Rulebook changelog\n\n- 2026-12-01 · EX-2 · SC-9 reworded. · KP D-144\n")
        (wow / "20-planning.md").write_text("# 20 — Planning\n\n- **PL-24 Read back.** A list is read back before it is handed over. `D-143`\n")

        owed = subprocess.run([sys.executable, str(ROOT / "build-support/owed.py"), str(log), "--changelog", str(changelog)], text=True, capture_output=True)

        self.assertEqual(owed.returncode, 1, owed.stdout + owed.stderr)
        self.assertEqual(re.findall(r"^owed: (D-\d+)", owed.stdout, re.M), ["D-141"], owed.stdout)
        self.assertIn("owed 1 of the 3 decisions marked", owed.stdout)


if __name__ == "__main__":
    unittest.main()
