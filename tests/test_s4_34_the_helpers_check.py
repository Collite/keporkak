"""KP/P4/S4.34 T7 — the swap's helper and its office check (contracts.md §7 "For S4.34", Amendment 121; D-318). The helper runs
the check with the daemon down: `just office-check --daemon-down`, and the check reports the board — which needs the daemon — as
later, not to do. The helper keeps the check's `RESULT:` line: `just`'s own line after a check that exits 1 is not the check's,
and it was the line every swap since S4.4 kept. Seams: `scripts/office-swap.py` on S4.26's swap office, its `just` a stub of the
test's; `scripts/office-check.py`'s board item, imported as `tests/test_office_check.py` imports it.
"""
import importlib.util
from pathlib import Path
import unittest
from unittest import mock

from test_s4_26_office_swap import SwapOffice

ROOT = Path(__file__).resolve().parents[1]
_check = importlib.util.spec_from_file_location("office_check_s434", ROOT / "scripts/office-check.py")
office_check = importlib.util.module_from_spec(_check)
_check.loader.exec_module(office_check)

RESULT = "RESULT: NOT READY — 1 to do, 1 later, 31 ok"


class TheHelpersCheck(unittest.TestCase):
    def test_the_helper_tells_the_check_the_daemon_is_down_and_keeps_its_result_line_not_justs(self):
        office = SwapOffice(self)
        office.stub("just", f'echo "$@" >> "{office.home}/just-calls"\necho "the board: later"\necho "{RESULT}"\n'
                            'echo "error: Recipe `office-check` failed on line 107 with exit code 1" >&2\nexit 1')
        office.ask()
        swapped = office.swap()
        self.assertEqual(swapped.returncode, 0, swapped.stderr)
        self.assertEqual(office.last()["check"], RESULT)
        self.assertEqual((office.home / "just-calls").read_text().splitlines(), ["office-check --daemon-down"])

    def test_a_check_that_says_no_result_line_is_kept_by_its_last_line_as_before(self):
        office = SwapOffice(self)
        office.ask()
        self.assertEqual(office.swap().returncode, 0)
        self.assertEqual(office.last()["check"], "office-check: 31 ok, 1 to do")

    def test_told_the_daemon_is_down_the_board_is_later_and_nothing_is_asked_of_it(self):
        report = office_check.Report()
        with mock.patch.object(office_check, "query", side_effect=AssertionError("the daemon is asked")), \
                mock.patch.object(office_check.shutil, "which", side_effect=AssertionError("kp is looked for")):
            office_check.check_board(report, {"listen": {"board": "127.0.0.1:1"}}, daemon_down=True)
        self.assertEqual(report.counts, {"ok": 0, "to do": 0, "later": 1})
        self.assertIn("the daemon's start after the swap", "\n".join(report.lines))

    def test_with_the_daemon_up_the_board_item_is_as_before(self):
        report = office_check.Report()
        with mock.patch.object(office_check.shutil, "which", return_value="/usr/local/bin/kp"), \
                mock.patch.object(office_check, "query", return_value=None):
            office_check.check_board(report, {"listen": {"board": "127.0.0.1:1"}})
        self.assertEqual(report.counts["to do"], 1)

    def test_the_flag_is_one_of_the_checks_arguments(self):
        self.assertIn('"--daemon-down"', (ROOT / "scripts/office-check.py").read_text())


if __name__ == "__main__":
    unittest.main()
