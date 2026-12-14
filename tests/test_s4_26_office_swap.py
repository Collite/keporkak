"""KP/P4/S4.26 T5 — the swap's helper, `scripts/office-swap.py` (contracts.md §7, Amendment 104): with the daemon gone it
fast-forwards the office's checkout to the commit `office.swap` asked, installs the kept launcher with the checkout's own
`scripts/install.py --dist`, the daemon before kept as `previous/`, runs the office check, writes its result and **starts
the service whatever came before**. The machine is fake: a data home, a checkout and its commits under a temporary folder; on
the path a `systemctl` that notes how it was called and a `just` that answers `office-check`; the checkout's own
`scripts/install.py` is a stand-in that copies the launcher where the real one does and writes the commit it installed."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
HELPER = ROOT / "scripts/office-swap.py"

# The checkout's install.py: what the real one does to the daemon's folder and its commit file, and an exit to fail with.
INSTALL = """import os, shutil, subprocess, sys
from pathlib import Path
dist = Path(sys.argv[sys.argv.index("--dist") + 1])
target = Path(os.environ["XDG_DATA_HOME"]) / "keporkak/daemon"
if os.environ.get("FAKE_INSTALL_FAILS"):
    shutil.rmtree(target, ignore_errors=True)
    print("install: the unit's PATH finds no JDK 21", file=sys.stderr)
    sys.exit(1)
shutil.rmtree(target, ignore_errors=True)
shutil.copytree(dist, target)
head = subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True, cwd=Path(__file__).resolve().parents[1]).stdout
(target / "commit").write_text(head)
"""


class SwapOffice:
    def __init__(self, test, active="inactive"):
        self.base = Path(tempfile.mkdtemp(dir=ROOT / "build"))
        test.addCleanup(shutil.rmtree, self.base)
        self.bin, self.home, self.data = self.base / "bin", self.base / "home", self.base / "data"
        self.checkout = self.base / "keporkak"
        self.keporkak = self.data / "keporkak"
        for folder in (self.bin, self.home, self.checkout / "scripts"):
            folder.mkdir(parents=True)
        self.stub("systemctl", f'echo "$@" >> "{self.home}/systemctl-calls"\n[ "$2" = is-active ] && echo {active}\nexit 0')
        self.stub("just", 'echo "office-check: 31 ok, 1 to do"')
        self.git("init", "--quiet", "--initial-branch=master")
        (self.checkout / "scripts/install.py").write_text(INSTALL)
        (self.checkout / ".gitignore").write_text("build/\n")
        self.was = self.commit("the commit the office runs")
        self.git("checkout", "--quiet", "-b", "next")
        (self.checkout / "NEW.md").write_text("new\n")
        self.to = self.commit("the stage's merge")
        self.git("checkout", "--quiet", "master")
        self.daemon("the daemon that runs", self.keporkak / "daemon")
        self.launcher = self.keporkak / "next" / self.to
        self.daemon("the daemon built", self.launcher)

    def stub(self, name, script):
        path = self.bin / name
        path.write_text("#!/bin/sh\n" + script + "\n")
        path.chmod(0o755)

    def git(self, *args):
        return subprocess.run(["git", "-C", str(self.checkout), *args], check=True, capture_output=True, text=True,
                              env={**os.environ, "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@t", "GIT_COMMITTER_NAME": "t", "GIT_COMMITTER_EMAIL": "t@t"}).stdout.strip()

    def commit(self, message):
        self.git("add", "-A")
        self.git("commit", "--quiet", "-m", message)
        return self.git("rev-parse", "HEAD")

    @staticmethod
    def daemon(says, folder):
        (folder / "bin").mkdir(parents=True)
        (folder / "bin/kp-daemon").write_text(f"#!/bin/sh\necho '{says}'\n")

    def ask(self, to=None):
        folder = self.keporkak / "swap"
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "request.json").write_text(json.dumps({"stage": "KP/P4/S4.26", "cause": "m-dsk-000001", "checkout": str(self.checkout),
                                                         "to": to or self.to, "launcher": str(self.launcher), "from": self.was}))

    def swap(self, *args, fails=False):
        environment = {"HOME": str(self.home), "XDG_DATA_HOME": str(self.data), "PATH": f"{self.bin}:/usr/bin:/bin", "LANG": "C.UTF-8"}
        if fails:
            environment["FAKE_INSTALL_FAILS"] = "1"
        return subprocess.run([sys.executable, str(HELPER), "--gone-within", "0", *args], cwd=self.base, env=environment, text=True, capture_output=True)

    def last(self):
        return json.loads((self.keporkak / "swap/last.json").read_text())

    def calls(self):
        return (self.home / "systemctl-calls").read_text().splitlines()

    def runs(self):
        return (self.keporkak / "daemon/bin/kp-daemon").read_text()

    def head(self):
        return self.git("rev-parse", "HEAD")


class TheSwapsHelper(unittest.TestCase):
    def test_the_checkout_is_fast_forwarded_the_launcher_installed_the_one_before_kept_and_the_new_daemon_started(self):
        office = SwapOffice(self)
        office.ask()
        swapped = office.swap()
        self.assertEqual(swapped.returncode, 0, swapped.stderr)
        self.assertEqual(office.head(), office.to)
        self.assertIn("the daemon built", office.runs())
        self.assertEqual((office.keporkak / "daemon/commit").read_text().strip(), office.to)
        self.assertIn("the daemon that runs", (office.keporkak / "previous/bin/kp-daemon").read_text())
        last = office.last()
        self.assertEqual({key: last.get(key) for key in ("ok", "to", "from", "was", "stage", "cause", "check")}, {
            "ok": True, "to": office.to, "from": office.was, "was": office.was, "stage": "KP/P4/S4.26", "cause": "m-dsk-000001",
            "check": "office-check: 31 ok, 1 to do"})
        self.assertNotIn("failed", last)
        self.assertFalse((office.keporkak / "swap/request.json").exists())
        self.assertEqual(office.calls(), ["--user is-active keporkak.service", "--user start --no-block keporkak.service"])

    def test_a_checkout_with_changes_of_its_own_is_refused_nothing_changes_and_the_old_daemon_is_started(self):
        office = SwapOffice(self)
        (office.checkout / "NOTES.md").write_text("Bora's\n")
        office.ask()
        swapped = office.swap()
        self.assertEqual(swapped.returncode, 1)
        self.assertEqual(office.head(), office.was)
        self.assertIn("the daemon that runs", office.runs())
        self.assertFalse((office.keporkak / "previous").exists())
        self.assertFalse(office.last()["ok"])
        self.assertIn("has changes of its own (?? NOTES.md): it is not moved", office.last()["failed"])
        self.assertEqual(office.calls()[-1], "--user start --no-block keporkak.service")

    def test_a_checkout_whose_commit_is_not_an_ancestor_is_refused_and_the_old_daemon_is_started(self):
        office = SwapOffice(self)
        (office.checkout / "LOCAL.md").write_text("a commit of the checkout's own\n")
        local = office.commit("a commit on dsk only")
        office.ask()
        self.assertEqual(office.swap().returncode, 1)
        self.assertEqual(office.head(), local)
        self.assertIn("the daemon that runs", office.runs())
        self.assertEqual(office.last()["failed"], f"{office.checkout} is at {local}, which is not an ancestor of {office.to}: it is not moved")
        self.assertEqual(office.calls()[-1], "--user start --no-block keporkak.service")

    def test_an_install_that_fails_puts_the_checkout_and_the_daemon_back_and_starts_the_old_daemon(self):
        office = SwapOffice(self)
        office.ask()
        self.assertEqual(office.swap(fails=True).returncode, 1)
        self.assertEqual(office.head(), office.was)
        self.assertIn("the daemon that runs", office.runs())
        failed = office.last()["failed"]
        self.assertIn("install.py --dist", failed)
        self.assertIn("the unit's PATH finds no JDK 21", failed)
        self.assertIn(f"the checkout is back at {office.was}", failed)
        self.assertEqual(office.calls()[-1], "--user start --no-block keporkak.service")

    def test_with_no_request_the_service_is_started_all_the_same_and_the_result_says_why(self):
        office = SwapOffice(self)
        self.assertEqual(office.swap().returncode, 1)
        self.assertIn("no swap was asked that can be read", office.last()["failed"])
        self.assertEqual(office.head(), office.was)
        self.assertEqual(office.calls(), ["--user start --no-block keporkak.service"])

    def test_a_daemon_still_running_when_its_time_is_up_is_stopped_before_anything_moves(self):
        office = SwapOffice(self, active="active")
        office.ask()
        self.assertEqual(office.swap().returncode, 0)
        self.assertEqual(office.calls(), ["--user is-active keporkak.service", "--user stop keporkak.service", "--user start --no-block keporkak.service"])
        self.assertEqual(office.head(), office.to)


if __name__ == "__main__":
    unittest.main()
