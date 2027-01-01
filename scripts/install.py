#!/usr/bin/env python3
"""`just install` (architecture.md §7; S1.5 T7): the office daemon as a systemd user service of the office user.

1. builds the daemon's launcher: ./gradlew :kp-daemon:installDist (or takes one built already, --dist);
2. copies it to <data home>/keporkak/daemon, replacing what is there (the data home is $XDG_DATA_HOME or ~/.local/share),
   and writes there, in `commit`, the commit of this checkout it installed — the one the daemon reads as the commit the office
   runs (S4.26, Amendment 104: `office.install_owed`);
3. checks that the unit's PATH — office/systemd/keporkak.service, mise's shims first — finds a JDK 21;
4. writes the unit, its launcher and working folder made real, to <config home>/systemd/user/keporkak.service, and beside it
   the swap's helper, keporkak-swap.service (S4.26, Amendment 104: what `office.swap` starts, never enabled);
5. systemctl --user daemon-reload — `just run`, `just stop` and `just logs` drive it from then on;
6. prints the one step that is Bora's, with sudo: kp, root-owned, where the sudo rule of office/sudoers.d names it — the
   linked program of this machine when `just kp-cli` has built it, else scripts/kp (KP S5.15);
7. writes the office's container engine's unit, kp-engine.service, beside the daemon's, and prints the engine's one root step —
   its wrapper, root-owned, where the unit names it — and the line that then enables and starts it (KP S5.11 T1;
   architecture.md §10.8, D-451).

It runs no sudo and writes nothing as root. It installs from the checkout it runs in: the daemon reads that checkout's
rules, so run it from the office's checkout (pool/offices.yaml: repos.keporkak), again after a pull that changes it.
Usage: python3 scripts/install.py [--dist DIR]
"""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
TEMPLATE = ROOT / "office/systemd/keporkak.service"
SWAP_TEMPLATE = ROOT / "office/systemd/keporkak-swap.service"
# KP S5.11 T1: the office's container engine — its unit, and its wrapper, which the Admin installs as root where the unit
# names it: what the wrapper binds every container reaches, so it is out of the office user's reach (D-451).
ENGINE_TEMPLATE = ROOT / "office/systemd/kp-engine.service"
ENGINE_WRAPPER = ROOT / "office/engine/kp-engine-root"
ENGINE_WRAPPER_TARGET = "/usr/local/libexec/keporkak/kp-engine-root"
KP_TARGET = "/usr/local/bin/kp"
# The linked kp of this machine (KP S5.15, Amendment 126): `just kp-cli` links it here; a machine with no target of its own
# has none. Where it is built, it is the file the one root step installs as kp; else scripts/kp, the fall-back, as before.
KP_CLI_TARGETS = {("Linux", "x86_64"): "linuxX64", ("Darwin", "arm64"): "macosArm64"}


def kp_source(root=ROOT, host=None):
    """The file the Admin's root step installs as kp: the linked program of this machine when it is built, else scripts/kp."""
    target = KP_CLI_TARGETS.get(host or (os.uname().sysname, os.uname().machine))
    linked = root / f"kp-cli/build/bin/{target}/releaseExecutable/kp.kexe" if target else None
    return linked if linked is not None and linked.is_file() else root / "scripts/kp"


def home():
    return Path(os.path.expanduser("~"))


def data_home():
    return Path(os.environ.get("XDG_DATA_HOME") or home() / ".local/share")


def config_home():
    return Path(os.environ.get("XDG_CONFIG_HOME") or home() / ".config")


def unit_path_finds_jdk21(template):
    """The JDK the unit's PATH finds (a user service does not read the login shell): None when it is a JDK 21, else why not."""
    match = re.search(r"^Environment=PATH=(.+)$", template, re.M)
    if not match:
        return "the unit sets no PATH"
    folders = [folder.replace("%h", str(home())) for folder in match.group(1).split(":")]
    java = shutil.which("java", path=os.pathsep.join(folders))
    if java is None:
        return f"no java on the unit's PATH ({match.group(1)}): mise use -g java@temurin-21"
    try:
        version = subprocess.run([java, "-XX:-UsePerfData", "-version"], capture_output=True, text=True, timeout=60, env={"PATH": os.pathsep.join(folders), "HOME": str(home())})
    except (OSError, subprocess.TimeoutExpired) as error:
        return f"{java} did not run: {error}"
    first = (version.stderr or version.stdout).strip().splitlines()[:1]
    if not first or not re.search(r'version "21[."]', first[0]):
        return f"{java} on the unit's PATH is {first[0] if first else 'no JDK'}, not 21: mise use -g java@temurin-21"
    return None


def installed_commit():
    """The commit this checkout is at — what the daemon installed from it runs (S4.26); None when git cannot say."""
    try:
        head = subprocess.run(["git", "-C", str(ROOT), "rev-parse", "--verify", "HEAD"], stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=60)
    except (OSError, subprocess.TimeoutExpired):
        return None
    commit = head.stdout.strip()
    return commit if head.returncode == 0 and re.fullmatch(r"[0-9a-f]{40}", commit) else None


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--dist", type=Path, help="a daemon distribution built already (bin/kp-daemon, lib/)")
    args = parser.parse_args()

    template = TEMPLATE.read_text()
    problem = unit_path_finds_jdk21(template)
    if problem:
        print(f"install: {problem} — nothing was installed", file=sys.stderr)
        return 1

    dist = args.dist
    if dist is None:
        built = subprocess.run([str(ROOT / "gradlew"), "--console=plain", "-q", ":kp-daemon:installDist"], cwd=ROOT, stdin=subprocess.DEVNULL)
        if built.returncode != 0:
            print("install: ./gradlew :kp-daemon:installDist failed — nothing was installed", file=sys.stderr)
            return 1
        dist = ROOT / "kp-daemon/build/install/kp-daemon"
    if not (dist / "bin/kp-daemon").is_file():
        print(f"install: {dist} holds no bin/kp-daemon — nothing was installed", file=sys.stderr)
        return 1

    target = data_home() / "keporkak/daemon"
    if target.exists():
        shutil.rmtree(target)
    shutil.copytree(dist, target)
    launcher = target / "bin/kp-daemon"
    print(f"ok     the daemon: {launcher}")
    commit = installed_commit()
    if commit:
        (target / "commit").write_text(commit + "\n")
        print(f"ok     the commit it was installed from: {commit} ({target / 'commit'})")
    else:
        print(f"install: the commit of {ROOT} cannot be read — the daemon cannot tell the commit the office runs, and office.install_owed is unknown", file=sys.stderr)

    unit = template.replace("@DAEMON_LAUNCHER@", f"{launcher} run --root {ROOT}").replace("@DAEMON_WORKING_DIRECTORY@", str(ROOT))
    units = config_home() / "systemd/user"
    units.mkdir(parents=True, exist_ok=True)
    (units / "keporkak.service").write_text(unit)
    print(f"ok     the unit: {units / 'keporkak.service'} (the daemon reads the rules of {ROOT})")
    (units / "keporkak-swap.service").write_text(SWAP_TEMPLATE.read_text().replace("@DAEMON_WORKING_DIRECTORY@", str(ROOT)))
    print(f"ok     the swap's unit: {units / 'keporkak-swap.service'} (office.swap starts it; scripts/office-swap.py of {ROOT})")
    (units / "kp-engine.service").write_text(ENGINE_TEMPLATE.read_text())
    print(f"ok     the container engine's unit: {units / 'kp-engine.service'} (its wrapper is root's: the step below)")

    reloaded = subprocess.run(["systemctl", "--user", "daemon-reload"], stdin=subprocess.DEVNULL, capture_output=True, text=True)
    if reloaded.returncode != 0:
        print(f"install: systemctl --user daemon-reload failed: {(reloaded.stderr or reloaded.stdout).strip()}", file=sys.stderr)
        return 1
    print("ok     systemctl --user daemon-reload — `just run` starts the daemon, `just stop` stops it, `just logs` follows it")

    print(engine_step())
    print("Bora's one step, with sudo — kp, root-owned and not writable by the office user, where the sudo rule names it:")
    print(f"  sudo install -o root -g root -m 0755 {kp_source()} {KP_TARGET}")
    return 0


def engine_step(wrapper=ENGINE_WRAPPER, target=ENGINE_WRAPPER_TARGET):
    """The engine's one root step (KP S5.11 T1): its wrapper, root-owned and not writable by the office user, where the unit names it."""
    return ("The container engine's one step, with sudo — its wrapper, root-owned, where kp-engine.service names it:\n"
            f"  sudo install -D -o root -g root -m 0755 {wrapper} {target}\n"
            "then, as the office user, once: systemctl --user enable --now kp-engine.service")


if __name__ == "__main__":
    sys.exit(main())
