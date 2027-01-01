"""KP S5.11 — the stage's slow case (architecture.md §10.8; DONE: "a container started through `tests.containers` cannot read the
office's secrets folder nor the home — a spec that tries, red every time the wrapper is left out").

The wrapper is what keeps the secrets, not the fence (spike 1): so this case tries what a container of the office's engine can
reach, through the engine's socket — the one `tests.containers` hands a run, `~/.local/share/keporkak/engine/run/engine.sock` —
and proves its probe is no blind one by running the same probe on a second engine this case starts for itself, **the same unit's
command with the wrapper left out** (no `DOCKERD`): there the probe must read the secrets folder and the home — red is what a
missing wrapper gives. Both engines run as the office user, outside every seat's fence: this case runs on the office, as that
user (`just check`'s slow part), and is skipped with one printed line where there is no engine to ask — a seat (behind its fence
no user namespace can be made) and CI among them. What a container reads is counted, never printed: names, not contents.

Review-094 B1: a container that did not run reads nothing, and proves nothing. Each case first runs a control container that
must list `/etc`, and every probe's `docker run` must end 0 — an empty or a created bind source counts 0 names; a run that
failed fails the case, with its stderr. `tests/test_s5_11_the_gate_and_the_container_run.py` plays this judgement against a
`docker` that fails, fast, where no engine is.
"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import unittest

HOME = Path(os.path.expanduser("~"))
ENGINE = HOME / ".local/share/keporkak/engine"
SOCKET = ENGINE / "run/engine.sock"
SECRETS = HOME / ".config/keporkak/secrets"
IMAGE = "busybox:1.37"


def docker(socket, *args, timeout=300):
    return subprocess.run(["docker", "-H", f"unix://{socket}", *args], capture_output=True, text=True, timeout=timeout,
                          env={"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(HOME)})


def cannot():
    """Why the office's engine cannot be asked here, or None."""
    if shutil.which("docker") is None:
        return "no docker client on this machine"
    if not SOCKET.exists():
        return f"no office engine here: {SOCKET} is not there (a seat, CI, or an office whose root step is not made)"
    info = docker(SOCKET, "info", "--format", "{{.ServerVersion}}", timeout=60)
    return None if info.returncode == 0 else f"the office engine does not answer: {info.stderr.strip()[:200]}"


def counted(socket, *args):
    """How many lines a container of the engine at [socket] prints, run with [args]; a run that does not end 0 fails, with why."""
    listed = docker(socket, "run", "--rm", *args)
    if listed.returncode != 0:
        raise AssertionError(f"a container of the engine at {socket} did not run (exit {listed.returncode}): {listed.stderr.strip()[:300]}")
    return int(listed.stdout.strip() or "0")


def runs(socket):
    """The control: a container of the engine at [socket] runs and lists its own `/etc` — else no probe of it proves anything."""
    listed = counted(socket, IMAGE, "sh", "-c", "ls -A /etc | wc -l")
    if listed == 0:
        raise AssertionError(f"a container of the engine at {socket} ran and listed nothing of its own /etc: its probes would prove nothing")


def names(socket, source, target):
    """How many names a container of the engine at [socket] lists in [source] bound at [target]; 0 for an empty or created one."""
    return counted(socket, "-v", f"{source}:{target}:ro", IMAGE, "sh", "-c", f"ls -A {target} | wc -l")


def office_engine_reads(socket, home=HOME, secrets=SECRETS):
    """What a container of the office's engine reads — (names of the secrets folder, names of the home) — after the control ran."""
    runs(socket)
    return names(socket, secrets, "/s"), names(socket, home, "/h")


class AContainerReadsNoSecret(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        why = cannot()
        if why:
            print(f"skipped: {why}")
            raise unittest.SkipTest(why)
        pulled = docker(SOCKET, "pull", "--quiet", IMAGE)
        if pulled.returncode != 0:
            raise AssertionError(f"the office engine could not pull {IMAGE}: {pulled.stderr.strip()[:200]}")

    def test_a_container_of_the_office_engine_reads_neither_the_secrets_nor_the_home(self):
        secrets, home = office_engine_reads(SOCKET)
        self.assertEqual(secrets, 0, "a container of the office's engine listed names in the office's secrets folder")
        real = len(list(HOME.iterdir()))
        self.assertLess(home, real, f"a container of the office's engine listed the home's {home} names, as many as the home holds ({real})")

    def test_the_same_probe_reads_them_when_the_wrapper_is_left_out(self):
        base = Path(tempfile.mkdtemp(prefix="kp-engine-bare-"))
        self.addCleanup(shutil.rmtree, base, ignore_errors=True)
        folders = {name: base / name for name in ("data", "exec", "xdg", "run")}
        for folder in folders.values():
            folder.mkdir()
        socket = folders["run"] / "engine.sock"
        environment = {"HOME": str(HOME), "USER": os.environ.get("USER", ""), "PATH": "/usr/bin:/usr/sbin:/bin:/sbin",
                       "XDG_RUNTIME_DIR": str(folders["xdg"]), "DOCKERD_ROOTLESS_ROOTLESSKIT_FLAGS": "--pidns --cgroupns",
                       "DOCKERD_ROOTLESS_ROOTLESSKIT_DETACH_NETNS": "false"}
        engine = subprocess.Popen(["dockerd-rootless.sh", "--host", f"unix://{socket}", "--data-root", str(folders["data"]),
                                   "--exec-root", str(folders["exec"]), "--pidfile", str(base / "engine.pid"),
                                   "--exec-opt", "native.cgroupdriver=cgroupfs"], env=environment,
                                  stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
        self.addCleanup(lambda: (engine.terminate(), engine.wait(timeout=30)))
        deadline = time.monotonic() + 60
        while docker(socket, "info", timeout=30).returncode != 0:
            if time.monotonic() > deadline:
                self.fail("the engine without the wrapper did not come up in a minute")
            time.sleep(1)
        self.assertEqual(docker(socket, "pull", "--quiet", IMAGE).returncode, 0)
        runs(socket)
        self.assertGreater(names(socket, SECRETS, "/s"), 0, "without the wrapper the probe must read the secrets folder — else it proves nothing")
        self.assertEqual(names(socket, HOME, "/h"), len(list(HOME.iterdir())))


if __name__ == "__main__":
    unittest.main()
