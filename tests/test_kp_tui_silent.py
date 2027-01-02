"""KB S1.3 — `kp-tui` and an office whose `kp` runs and says nothing, as one older than the feed does (KB D-23).

In a module of its own because it waits the two beats of five seconds that such an office has; what is between and after them is a
spec of `kp-tui`'s (`LiveSpec`), where the time is an event. Without a linked program it is skipped by name.
"""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_kp_tui_program import OnATerminal, setUpModule  # noqa: E402, F401

MUTE = "dsk: its kp says nothing and may be too old — start kp-tui again once it is replaced"


class AnOfficeThatSaysNothing(OnATerminal):
    def test_its_feed_is_ended_and_its_line_says_why(self):
        self.starts("exec sleep 600")
        self.until(lambda screen: "dsk has not been heard yet" in screen)
        self.until(lambda screen: MUTE in screen, seconds=20)
        self.no_child_is_left()
        self.assertEqual(len(self.children()), 1)
        self.types(b"\x03")
        self.leaves_with(130)


if __name__ == "__main__":
    unittest.main()
