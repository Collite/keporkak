"""KP S5.15 — `kp-cli`, `kp` in Kotlin/Native (contracts.md §6, Amendment 126; D-452): the linked program of this machine.

Every case talks to a socket the test opens in its own temporary folder; none needs root, none touches the office's socket.
The program is linked once for the module, `./gradlew :kp-cli:linkReleaseExecutable<target>`; a machine with no target of
its own (Linux on ARM64) skips the module.
"""
import json
import os
from pathlib import Path
import platform
import shutil
import socket
import subprocess
import tempfile
import threading
import unittest

ROOT = Path(__file__).resolve().parents[1]
TARGETS = {("Linux", "x86_64"): "linuxX64", ("Darwin", "arm64"): "macosArm64"}


def linked_program():
    """The host's program, linked if it is not yet: its path, or None where no target builds."""
    target = TARGETS.get((platform.system(), platform.machine()))
    if target is None:
        return None
    task = target[0].upper() + target[1:]
    subprocess.run([str(ROOT / "gradlew"), "--console=plain", "-q", f":kp-cli:linkReleaseExecutable{task}"], cwd=ROOT,
                   stdin=subprocess.DEVNULL, check=True, timeout=900)
    return ROOT / f"kp-cli/build/bin/{target}/releaseExecutable/kp.kexe"


PROGRAM = None


def setUpModule():
    global PROGRAM
    PROGRAM = linked_program()
    if PROGRAM is None:
        raise unittest.SkipTest(f"no target of kp-cli builds on {platform.system()} {platform.machine()}")


class TheProof(unittest.TestCase):
    """T1 (D-452): a Unix stream socket from Kotlin/Native on this machine, with the platform's own calls."""

    def test_the_linked_program_connects_writes_a_line_and_reads_the_lines_to_the_end(self):
        folder = Path(tempfile.mkdtemp(prefix="kp-cli-"))
        self.addCleanup(shutil.rmtree, folder, True)
        path = folder / "kp.sock"
        server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.addCleanup(server.close)
        server.bind(str(path))
        server.listen(1)
        received = []

        def serve():
            connection, _ = server.accept()
            with connection, connection.makefile("rw", encoding="utf-8") as stream:
                received.append(stream.readline())
                for line in ({"text": "one"}, {"text": "zwei · ü"}, {"done": True, "code": 0}):
                    stream.write(json.dumps(line) + "\n")
                    stream.flush()

        thread = threading.Thread(target=serve, daemon=True)
        thread.start()
        ran = subprocess.run([str(PROGRAM), str(path), '{"v": 1}'], capture_output=True, timeout=30)
        thread.join(5)

        self.assertEqual(ran.returncode, 0, ran.stderr)
        self.assertEqual(received, ['{"v": 1}\n'])
        self.assertEqual(ran.stdout.decode(), '{"text": "one"}\n{"text": "zwei \\u00b7 \\u00fc"}\n{"done": true, "code": 0}\n')


if __name__ == "__main__":
    unittest.main()
