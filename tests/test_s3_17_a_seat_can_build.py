"""S3.17 T3 — the office check from a seat's side (contracts.md §12, Amendment 54), for the next developer.

Seam: `scripts/office-check.py`'s seat side, called in this process with the office user's PATH and HOME given, and the
system's folders a seat's PATH ends with made a folder of the spec's — the machine's own /usr/bin may hold a java.
"""
import importlib.util
import os
from pathlib import Path
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
_check = importlib.util.spec_from_file_location("office_check", ROOT / "scripts/office-check.py")
office_check = importlib.util.module_from_spec(_check)
_check.loader.exec_module(office_check)

# What each tool says, as the office's did; `java` on stderr, as a JDK does.
SAYS = {
    "java": "echo 'openjdk version \"21.0.13.1\" 2026-11-17 LTS' >&2",
    "node": "echo v24.22.0",
    "git": "echo git version 2.43.0",
    "gh": "echo 'gh version 2.102.0 (2026-09-30)'",
    "just": "echo just 1.59.0",
    "jq": "echo jq-1.7",
    "python3": "echo Python 3.13.16",
    "timeout": "echo 'timeout (GNU coreutils) 9.4'",
}


class FromASeatsSide(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)
        self.home = self.base / "home"
        # As on dsk: node alone in its folder, the JDK and just in mise's shims, git, gh, jq, Python and — the seats' hook's
        # bound since S4.26 (#147) — timeout in the system's.
        self.node = self.folder("node", ["node"])
        self.shims = self.folder("home/.local/share/mise/shims", ["java", "just"])
        self.system = self.folder("usr-bin", ["git", "gh", "jq", "python3", "timeout"])
        # The office user's own PATH: every tool is theirs.
        self.own = os.pathsep.join([str(self.node), str(self.shims), str(self.system)])

    def folder(self, name, tools):
        folder = self.base / name
        folder.mkdir(parents=True)
        for tool in tools:
            (folder / tool).write_text("#!/bin/sh\n" + SAYS[tool] + "\n")
            (folder / tool).chmod(0o755)
        return folder

    def lines(self, office):
        report = office_check.Report()
        with mock.patch.dict(os.environ, {"PATH": self.own, "HOME": str(self.home)}), mock.patch.object(office_check, "SEAT_SYSTEM", (str(self.system),)):
            office_check.check_seat_side(report, "dsk", office)
        return report.lines

    def test_with_mises_shims_in_seat_path_a_seat_finds_every_tool_at_the_offices_version(self):
        self.assertEqual(self.lines({"seat_path": ["~/.local/share/mise/shims"]}), [
            'ok     JDK 21 from a seat\'s side: openjdk version "21.0.13.1" 2026-11-17 LTS',
            "ok     Node from a seat's side: v24.22.0",
            "ok     git from a seat's side: git version 2.43.0",
            "ok     gh from a seat's side: gh version 2.102.0 (2026-09-30)",
            "ok     just from a seat's side: just 1.59.0",
            "ok     jq from a seat's side: jq-1.7",
            "ok     Python 3 from a seat's side: Python 3.13.16",
            "ok     timeout from a seat's side: timeout (GNU coreutils) 9.4",
        ])

    def test_with_an_empty_seat_path_the_jdk_and_just_are_to_do_naming_the_seats_path(self):
        path = f"<its home>/bin:{self.node}:{self.system}"
        fix = "name its folder in seat_path of the office dsk in pool/offices.yaml (contracts.md §9)"
        lines = self.lines({"seat_path": []})
        self.assertEqual([line for line in lines if line.startswith("to do")], [
            f"to do  JDK 21 from a seat's side: a seat does not find java on its PATH {path} — {fix}",
            f"to do  just from a seat's side: a seat does not find just on its PATH {path} — {fix}",
        ])
        self.assertEqual(self.lines({}), lines)

    def test_a_tool_a_seat_finds_at_another_version_than_the_offices_is_to_do(self):
        older = self.folder("older", ["just"])
        (older / "just").write_text("#!/bin/sh\necho just 1.40.0\n")
        lines = self.lines({"seat_path": [str(older), "~/.local/share/mise/shims"]})
        self.assertIn(f"to do  just from a seat's side: a seat finds just 1.40.0, the office just 1.59.0, on its PATH <its home>/bin:{older}:{self.shims}:{self.node}:{self.system}"
                      " — name its folder in seat_path of the office dsk in pool/offices.yaml (contracts.md §9)", lines)


if __name__ == "__main__":
    unittest.main()
