"""KP/P4/S4.11 T1 — after the first carried stage: the Pool Manager's render names the message that starts a seat.

Seam: `scripts/render-agents.py` run on a copy of the checkout's rules, robots, pool, personas and skills; the render it
writes there, read as the seat reads its own. On 2026-12-04 the Pool Manager's seat left two `session-request`s
unanswered: nothing it was given named the `session-report` that starts a seat (S4.9's run, finding 2; D-161). The
checkout's `renders/pool.md` is the one the script makes: a render not regenerated would tell the seat the old words.
"""
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


class ThePoolManagersRender(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        copy = Path(cls.temp.name)
        for folder in ("scripts", "rules", "robots", "pool", "agents", "docs", "skills"):
            shutil.copytree(ROOT / folder, copy / folder)
        cls.result = subprocess.run([sys.executable, str(copy / "scripts/render-agents.py")], text=True, capture_output=True)
        cls.renders = copy / "renders"

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def provision(self):
        """The render's section `## provision`, up to the next section."""
        text = (self.renders / "pool.md").read_text()
        found = re.search(r"^## provision\n(.*?)(?=^## )", text, re.M | re.S)
        self.assertIsNotNone(found, "renders/pool.md has no section ## provision")
        return " ".join(found.group(1).split())

    def test_the_render_is_made(self):
        self.assertEqual(self.result.returncode, 0, self.result.stdout + self.result.stderr)

    def test_provision_names_the_session_report_in_reply_to_the_session_request_as_the_step_that_starts_the_seat(self):
        said = self.provision()
        self.assertIn("A `session-request` that asks to add a seat", said)
        self.assertIn("Answer it with a `session-report` sent in reply to it, its `args` the `seat` and the `role` the request names", said)
        self.assertIn("that report is the step that starts the seat", said)

    def test_the_render_the_seat_may_send_holds_the_session_report_it_is_told_to_send(self):
        text = (self.renders / "pool.md").read_text()
        self.assertRegex(text, r"(?m)^\| `session-report` \|")

    def test_the_checkouts_render_is_the_one_the_script_makes(self):
        self.assertEqual((ROOT / "renders/pool.md").read_text(), (self.renders / "pool.md").read_text())


if __name__ == "__main__":
    unittest.main()
