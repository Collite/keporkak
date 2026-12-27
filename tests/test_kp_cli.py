"""KP S5.15 — `kp-cli`, `kp` in Kotlin/Native (contracts.md §6, Amendment 126; D-452): the linked program of this machine.

Every case talks to a socket the test opens in its own temporary folder; none needs root, none touches the office's socket.
The program is linked once for the module, `./gradlew :kp-cli:linkReleaseExecutable<target>`; a machine with no target of
its own (Linux on ARM64) skips the module.
"""
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from test_kp_client import ClientCases, KP  # noqa: E402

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


class TheLinkedKpClient(ClientCases, unittest.TestCase):
    """The linked program, case by case what scripts/kp does (T3, T4); T1's proof became its first case: a Unix stream
    socket from Kotlin/Native, connected, written and read with the platform's own calls."""

    @property
    def client(self):
        return PROGRAM

    def test_client_prints_kp_cli_its_version_and_its_target_and_asks_no_daemon(self):
        missing = Path(tempfile.mkdtemp(prefix="kp-")) / "kp.sock"
        self.addCleanup(shutil.rmtree, missing.parent, True)
        result = self.kp("--client", socket_path=missing)
        self.assertEqual((result.returncode, result.stderr), (0, b""))
        name, version, target = result.stdout.decode().split()
        self.assertEqual((name, target), ("kp-cli", TARGETS[(platform.system(), platform.machine())]))
        self.assertRegex(version, r"^[0-9][0-9A-Za-z.+-]*$")
        self.assertEqual(result.stdout.decode().count("\n"), 1)

    def test_a_socket_path_too_long_is_said_in_pythons_words(self):
        folder = Path(tempfile.mkdtemp(prefix="kp-"))
        self.addCleanup(shutil.rmtree, folder, True)
        long = folder / ("x" * 120) / "kp.sock"
        linked, python = (subprocess.run([str(client), "inbox"], env={"KP_SOCKET": str(long), "LANG": "C.UTF-8"}, capture_output=True,
                                         timeout=30) for client in (PROGRAM, KP))
        self.assertEqual((linked.returncode, linked.stdout, linked.stderr), (python.returncode, python.stdout, python.stderr))
        self.assertIn(b"(AF_UNIX path too long)", linked.stderr)


if __name__ == "__main__":
    unittest.main()
