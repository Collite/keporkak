"""KP S5.15 — `kp-cli`, `kp` in Kotlin/Native (contracts.md §6, Amendment 126; D-452): the linked program of this machine.

Every case talks to a socket the test opens in its own temporary folder; none needs root, none touches the office's socket.
The program is linked once for the module by `just kp-cli` (T8); a machine with no target of its own (Linux on ARM64)
skips the module.
"""
import os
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


def just_kp_cli(path=None):
    """`just kp-cli`, with `path` before the PATH when given (a fake uname)."""
    environment = dict(os.environ, PATH=f"{path}:{os.environ['PATH']}") if path else None
    return subprocess.run([shutil.which("just"), "kp-cli"], cwd=ROOT, env=environment, stdin=subprocess.DEVNULL,
                          capture_output=True, text=True, timeout=900)


def linked_program():
    """The host's program, linked by `just kp-cli` (T8): its path, the recipe's last line; None where no target builds."""
    if TARGETS.get((platform.system(), platform.machine())) is None:
        return None
    linked = just_kp_cli()
    if linked.returncode != 0:
        raise RuntimeError(f"just kp-cli failed: {linked.stdout}{linked.stderr}")
    return Path(linked.stdout.splitlines()[-1])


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


class JustKpCli(unittest.TestCase):
    """T8: `just kp-cli` links the host's program and prints its path last; Linux on ARM64 has no target."""

    def test_its_last_line_is_the_linked_program_of_this_machine(self):
        target = TARGETS[(platform.system(), platform.machine())]
        self.assertEqual(PROGRAM, ROOT / f"kp-cli/build/bin/{target}/releaseExecutable/kp.kexe")
        self.assertTrue(os.access(PROGRAM, os.X_OK))

    def test_on_linux_on_arm64_it_says_there_is_no_target_and_exits_2(self):
        stubs = Path(tempfile.mkdtemp(prefix="kp-cli-uname-"))
        self.addCleanup(shutil.rmtree, stubs, True)
        (stubs / "uname").write_text('#!/bin/sh\ncase "$1" in -s) echo Linux;; -m) echo aarch64;; esac\n')
        (stubs / "uname").chmod(0o755)
        ran = just_kp_cli(stubs)
        self.assertEqual(ran.returncode, 2)
        self.assertEqual(ran.stdout, "")
        self.assertIn("kp-cli: no target builds here — Linux on aarch64", ran.stderr)


if __name__ == "__main__":
    unittest.main()
