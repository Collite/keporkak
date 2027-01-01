"""KP S5.7 T6, T9 — the hands in kp, on a rehearsal's daemon process (slow: it builds the daemon and links kp-cli, and starts one).

`kp-daemon rehearse` plays a walk on a throwaway project behind a socket of its own, and waits there for the Admin's signed
step. Meanwhile both clients — `scripts/kp` and the linked program of `kp-cli` — are asked the commands of this stage a peer
that is not root may ask, and give the same lines: `kp log`, `kp start` of a daemon that runs, and each hand on the service
or a seat refused unsigned, nothing done. Then the rehearsal is ended as its unit would end it (SIGTERM): the daemon's clean
stop leaves its mark beside the socket, and both clients say, from it, since when the office is stopped — a daemon process's
own marks, read by the real clients. The signed hands are rehearsed in-process: kp-daemon's TheHandsRehearsedSpec.
"""
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_kp_client import KP  # noqa: E402
from test_kp_cli import linked_program  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
WALK = ROOT / "rules/walks/the-admin-speaks-for-the-teamlead.yaml"


class ARehearsalsDaemonProcess(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        built = subprocess.run(["./gradlew", "--console=plain", "-q", ":kp-daemon:installDist"], cwd=ROOT, capture_output=True, text=True,
                               timeout=1200, stdin=subprocess.DEVNULL)
        if built.returncode != 0:
            raise RuntimeError(f"the daemon did not build: {built.stdout}{built.stderr}")
        cls.linked = linked_program()
        cls.folder = Path(tempfile.mkdtemp(prefix="kp-rehearsed-"))
        cls.socket = cls.folder / "kp.sock"
        environment = {**os.environ, "XDG_DATA_HOME": str(cls.folder / "data")}
        environment.pop("INVOCATION_ID", None)
        environment.pop("KP_UNIT", None)
        # What the rehearsal says goes to a file: a pipe no one reads would stop the daemon once full.
        cls.said = open(cls.folder / "rehearsal.out", "wb")
        cls.daemon = subprocess.Popen([str(ROOT / "kp-daemon/build/install/kp-daemon/bin/kp-daemon"), "rehearse", str(WALK), "--root", str(ROOT),
                                       "--socket", str(cls.socket)], cwd=ROOT, env=environment, stdin=subprocess.DEVNULL,
                                      stdout=cls.said, stderr=subprocess.STDOUT)
        end = time.monotonic() + 180
        while not cls.socket.exists():
            if cls.daemon.poll() is not None or time.monotonic() > end:
                raise RuntimeError(f"the rehearsal's daemon did not open its socket: {(cls.folder / 'rehearsal.out').read_text(errors='replace')}")
            time.sleep(0.2)
        while cls.ask(KP, "status").returncode == 4 and time.monotonic() < end:  # the office starting
            time.sleep(0.5)

    @classmethod
    def tearDownClass(cls):
        if cls.daemon.poll() is None:
            cls.daemon.kill()
        cls.said.close()
        shutil.rmtree(cls.folder, True)

    @classmethod
    def ask(cls, client, *words):
        return subprocess.run([str(client), *words], env={"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8", "KP_SOCKET": str(cls.socket)},
                              stdin=subprocess.DEVNULL, capture_output=True, timeout=60)

    def both(self, *words):
        """What both clients say to [words]: the same, or the case fails with both."""
        said = [(result.returncode, result.stdout.decode(), result.stderr.decode())
                for result in (self.ask(client, *words) for client in [KP] + ([self.linked] if self.linked else []))]
        self.assertEqual(len(set(said)), 1, f"the clients differ on kp {' '.join(words)}: {said}")
        return said[0]

    def test_1_both_clients_alike_on_a_running_daemon(self):
        code, out, err = self.both("log")
        self.assertEqual((code, err), (0, ""))
        code, out, _ = self.both("log", "--kind", "as-role", "--since", "1d")
        self.assertEqual(code, 0)
        code, out, _ = self.both("start")
        self.assertEqual(code, 0)
        self.assertIn("runs, since ", out)
        for words in (["stop"], ["restart"], ["swap-back"], ["as", "teamlead", "status-report", "--reason", "a", "try"],
                      ["tell", "--wait", "teamlead-1", "where?"]):
            with self.subTest(words=words):
                code, out, _ = self.both(*words)
                self.assertEqual(code, 1, out)
                self.assertIn("counts only under sudo", out)
        self.assertEqual(self.daemon.poll(), None, "an unsigned stop ended the daemon")

    def test_2_a_clean_stop_leaves_its_mark_which_both_clients_read(self):
        self.daemon.send_signal(signal.SIGTERM)
        self.daemon.wait(60)
        code, out, err = self.both("inbox")
        self.assertEqual((code, out), (4, ""))
        self.assertRegex(err, r"^kp: the office is stopped since [0-9T:.-]+Z — service by the service, its unit was stopped \(SIGTERM\): "
                              r"just stop, systemctl or a swap; sudo kp start starts it\n$")


if __name__ == "__main__":
    unittest.main()
