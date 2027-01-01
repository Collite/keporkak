"""KP S5.11 — the gate and the container run: the stage's fast cases (architecture.md §10.8, §10.13; contracts.md §7 "For
S5.11", Amendment 133). The slow one, which starts the office's engine, is test_s5_11_a_container_reads_no_secret.py.

T1: the office's second engine — its wrapper, its unit, the one root step `just install` prints. The wrapper is what keeps
the secrets (spike 1, second part): these cases read what it binds and what its check refuses, not the fence."""
import importlib.util
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
WRAPPER = ROOT / "office/engine/kp-engine-root"
UNIT = ROOT / "office/systemd/kp-engine.service"
_install = importlib.util.spec_from_file_location("install_for_s5_11", ROOT / "scripts/install.py")
install = importlib.util.module_from_spec(_install)
_install.loader.exec_module(install)


def scratch(test):
    (ROOT / "build").mkdir(exist_ok=True)
    folder = Path(tempfile.mkdtemp(dir=ROOT / "build"))
    test.addCleanup(shutil.rmtree, folder)
    return folder


def wrapper_binding(test, folders):
    """A copy of the wrapper whose root binds [folders] instead of the machine's system folders: the office user's own copy."""
    copy = scratch(test) / "kp-engine-root"
    text = WRAPPER.read_text()
    edited = re.sub(r'^SYSTEM=".*"$', f'SYSTEM="{" ".join(str(f) for f in folders)}"', text, count=1, flags=re.M)
    test.assertNotEqual(edited, text, "the wrapper names its system folders on one line SYSTEM=\"…\"")
    edited = re.sub(r'^LINKS=".*"$', 'LINKS=""', edited, count=1, flags=re.M)
    resolver = "    [ -d /run/systemd/resolve ] && echo /run/systemd/resolve\n"
    test.assertIn(resolver, edited, "the wrapper binds the resolver on one line")
    edited = edited.replace(resolver, "")
    copy.write_text(edited)
    copy.chmod(0o755)
    return copy


def run(program, *args):
    return subprocess.run([str(program), *args], capture_output=True, text=True, env={"PATH": "/usr/bin:/bin", "LANG": "C.UTF-8"}, timeout=120)


class TheWrapperBindsNoneOfTheOffice(unittest.TestCase):
    """T1: what the new root binds of the machine — the system folders, never the home, /tmp, /var, /dev or /usr/local."""

    def test_the_root_binds_system_folders_and_nothing_of_the_office_users(self):
        binds = run(WRAPPER, "--binds")
        self.assertEqual(binds.returncode, 0, binds.stderr)
        folders = binds.stdout.split()
        self.assertIn("/etc", folders)
        self.assertIn("/usr/bin", folders)
        home = os.path.expanduser("~")
        for folder in folders:
            for kept_out in (home, "/home", "/tmp", "/var", "/dev", "/sys", "/proc", "/usr/local", "/opt", "/root", "/run/user"):
                self.assertFalse(folder == kept_out or folder.startswith(kept_out + "/"), f"the engine's root binds {folder}, under {kept_out}")
        self.assertNotIn("/usr", folders, "/usr is bound folder by folder, never whole: /usr/local is the office user's")

    def test_the_root_holds_the_engines_folder_and_leaves_the_old_one(self):
        text = WRAPPER.read_text()
        self.assertIn('mount --rbind "$engine" "$root$engine"', text)
        self.assertIn("pivot_root . .old", text)
        self.assertIn("umount -l /.old", text)
        self.assertIn('exec dockerd "$@"', text)


class TheEngineDoesNotStartOnWhatTheUserOwns(unittest.TestCase):
    """T1: the check before the engine starts refuses what the root binds of the office user's, and a wrapper of the user's."""

    def test_a_bound_folder_that_holds_a_file_of_the_office_users_is_refused(self):
        folder = scratch(self)
        (folder / "osc").write_text("a program of the user's, on every PATH")
        checked = run(wrapper_binding(self, [folder]), "--check")
        self.assertEqual(checked.returncode, 1, checked.stdout)
        self.assertIn(str(folder), checked.stderr)
        self.assertIn("the engine does not start", checked.stderr)

    def test_a_wrapper_the_office_user_could_change_is_refused(self):
        # The copy binds nothing — a machine's system folder may be the user's, as on CI's runner — so the check goes on to the
        # wrapper itself, which is the user's.
        copy = wrapper_binding(self, [])
        checked = run(copy, "--check")
        self.assertEqual(checked.returncode, 1, checked.stdout)
        self.assertIn(f"{copy} belongs to the office's user", checked.stderr)

    def test_the_unit_checks_before_it_starts_and_starts_the_engine_through_the_wrapper(self):
        unit = UNIT.read_text()
        self.assertRegex(unit, r"(?m)^ExecStartPre=/usr/local/libexec/keporkak/kp-engine-root --check$")
        start = unit[unit.index("ExecStart=/usr/bin/env -i"):]
        self.assertIn("DOCKERD=/usr/local/libexec/keporkak/kp-engine-root", start)
        self.assertIn('"DOCKERD_ROOTLESS_ROOTLESSKIT_FLAGS=--pidns --cgroupns"', start)
        self.assertIn("DOCKERD_ROOTLESS_ROOTLESSKIT_DETACH_NETNS=false", start)
        self.assertIn("--host unix://%h/.local/share/keporkak/engine/run/engine.sock", start)
        self.assertNotIn("DOCKER_HOST", start)
        self.assertRegex(unit, r"(?m)^WantedBy=default.target$", "the engine runs from the office user's start: the daemon starts nothing")


class JustInstallPrintsTheEnginesRootStep(unittest.TestCase):
    """T1: `just install` writes the engine's unit and prints its one root step — and runs no sudo."""

    def test_install_writes_the_unit_and_prints_the_wrapper_step(self):
        base = scratch(self)
        home, stubs, dist = base / "home", base / "bin", base / "dist"
        for folder in (home / ".local/share/mise/shims", stubs, dist / "bin", dist / "lib"):
            folder.mkdir(parents=True)
        for path, script in ((home / ".local/share/mise/shims/java", "echo 'openjdk version \"21.0.12.1\" 2026-08-18 LTS' >&2"),
                             (stubs / "sudo", ': > "$HOME/sudo-was-called"'), (stubs / "systemctl", "exit 0"), (dist / "bin/kp-daemon", "exit 0")):
            path.write_text("#!/bin/sh\n" + script + "\n")
            path.chmod(0o755)
        environment = {"HOME": str(home), "PATH": f"{stubs}:/usr/bin:/bin", "LANG": "C.UTF-8"}
        result = subprocess.run([sys.executable, str(ROOT / "scripts/install.py"), "--dist", str(dist)], cwd=ROOT, env=environment, text=True, capture_output=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((home / ".config/systemd/user/kp-engine.service").read_text(), UNIT.read_text())
        self.assertIn("  sudo install -D -o root -g root -m 0755 " + f"{WRAPPER} /usr/local/libexec/keporkak/kp-engine-root", result.stdout.splitlines())
        self.assertIn("then, as the office user, once: systemctl --user enable --now kp-engine.service", result.stdout.splitlines())
        self.assertFalse((home / "sudo-was-called").exists())
        self.assertEqual(install.ENGINE_WRAPPER_TARGET, re.search(r"DOCKERD=(\S+)", UNIT.read_text()).group(1))


if __name__ == "__main__":
    unittest.main()
