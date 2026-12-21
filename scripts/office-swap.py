#!/usr/bin/env python3
"""The swap's helper (KP/P4/S4.26; contracts.md §7, Amendment 104): what `keporkak-swap.service`, a oneshot, runs once
`office.swap` asked it and the daemon ended.

1. reads what the daemon left, <data home>/keporkak/swap/request.json: the checkout, the commit to move to, its kept launcher;
2. waits for the daemon to be gone (`systemctl --user is-active keporkak.service`), and stops it when it is not by then;
3. fast-forwards the checkout to the commit — a checkout with changes of its own, or whose commit is not an ancestor of it,
   is refused, and then nothing is changed;
4. keeps the daemon installed now as <data home>/keporkak/previous/ — the one before it removed — and installs the kept
   launcher with the checkout's own `scripts/install.py --dist`; when that fails the checkout goes back to where it was and
   the daemon before is put back;
5. runs `just office-check --daemon-down` in the checkout and keeps its `RESULT:` line (S4.34; else its last line);
6. writes its result, <data home>/keporkak/swap/last.json — from, to, ok or what failed, the check's line — which the
   daemon's next start records as the operation's result; the request is removed;
7. **starts the service whatever came before** — the new daemon, or the old one (`systemctl --user start --no-block`).

A helper killed between 2 and 7 leaves the office down: office/README.md says what Bora then types. It runs no sudo.
Usage: python3 scripts/office-swap.py [--gone-within SECONDS]
"""
import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time

SERVICE = "keporkak.service"
RUNNING = {"active", "activating", "deactivating", "reloading", "refreshing"}


def data_home():
    return Path(os.environ.get("XDG_DATA_HOME") or Path(os.path.expanduser("~")) / ".local/share")


def run(command, cwd=None, timeout=120):
    """[command]'s exit and its output's lines that are not blank; an exit of None when it could not run or did not end."""
    try:
        ran = subprocess.run(command, cwd=cwd, stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=timeout)
    except (OSError, subprocess.TimeoutExpired) as error:
        return None, [f"{command[0]}: {error}"]
    return ran.returncode, [line.rstrip() for line in (ran.stdout + ran.stderr).splitlines() if line.strip()]


def systemctl(*args):
    return run(["systemctl", "--user", *args])


def git(checkout, *args):
    return run(["git", "-C", str(checkout), *args])


def last_lines(lines, count=6):
    return " | ".join(line[:300] for line in lines[-count:])


def gone(within):
    """Waits up to [within] seconds for the daemon's unit to be inactive; stops it when it is not by then."""
    deadline = time.monotonic() + within
    while True:
        _, said = systemctl("is-active", SERVICE)
        if not said or said[-1] not in RUNNING:
            return None
        if time.monotonic() >= deadline:
            break
        time.sleep(1)
    code, said = systemctl("stop", SERVICE)
    return None if code == 0 else f"the daemon was still running and systemctl --user stop {SERVICE} exited {code}: {last_lines(said)}"


def fast_forward(checkout, to):
    """The checkout moved to [to]: (the commit it was at, None) or (that commit or None, why it was refused)."""
    code, head = git(checkout, "rev-parse", "--verify", "HEAD")
    if code != 0 or not head:
        return None, f"{checkout} is no checkout: {last_lines(head)}"
    head = head[-1]
    code, changes = git(checkout, "status", "--porcelain")
    if code != 0:
        return head, f"the status of {checkout} could not be read: {last_lines(changes)}"
    if changes:
        return head, f"{checkout} has changes of its own ({last_lines(changes, 3)}): it is not moved"
    if head == to:
        return head, None
    if git(checkout, "cat-file", "-e", f"{to}^{{commit}}")[0] != 0:
        return head, f"{checkout} holds no commit {to}: it is not moved"
    if git(checkout, "merge-base", "--is-ancestor", head, to)[0] != 0:
        return head, f"{checkout} is at {head}, which is not an ancestor of {to}: it is not moved"
    code, said = git(checkout, "merge", "--ff-only", "--quiet", to)
    if code != 0:
        return head, f"git merge --ff-only {to} in {checkout} exited {code}: {last_lines(said)}"
    return head, None


def installed(checkout, launcher, keporkak, head):
    """The kept launcher installed, the one before kept as previous/: None, or why not — then all is put back."""
    daemon, previous = keporkak / "daemon", keporkak / "previous"
    if not (launcher / "bin/kp-daemon").is_file():
        return f"no launcher is kept at {launcher}"
    if previous.exists():
        shutil.rmtree(previous)
    if daemon.exists():
        shutil.copytree(daemon, previous, symlinks=True)
    code, said = run([sys.executable, str(checkout / "scripts/install.py"), "--dist", str(launcher)], cwd=checkout, timeout=600)
    if code == 0:
        return None
    if previous.exists():
        if daemon.exists():
            shutil.rmtree(daemon)
        shutil.copytree(previous, daemon, symlinks=True)
    back = git(checkout, "reset", "--keep", "--quiet", head)[0] == 0 if head else False
    return (f"scripts/install.py --dist {launcher} exited {code}: {last_lines(said)}; the daemon before is put back, and "
            + (f"the checkout is back at {head}" if back else f"the checkout could not be put back at {head}"))


def office_check(checkout):
    """`just office-check --daemon-down` in the checkout — the daemon is down while the helper runs (S4.34, Amendment 121) — and the
    check's own `RESULT:` line: `just`'s line after a check that exits 1 is its own complaint, not the check's (D-318)."""
    code, said = run(["just", "office-check", "--daemon-down"], cwd=checkout, timeout=300)
    result = next((line for line in reversed(said) if line.startswith("RESULT:")), None)
    return (result or (said[-1] if said else f"just office-check exited {code} and said nothing"))[:300]


def write(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    writing = path.with_name(f".{path.name}.writing")
    writing.write_text(json.dumps(value, indent=2) + "\n")
    writing.replace(path)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--gone-within", type=float, default=120, help="seconds the daemon is given to end before it is stopped")
    args = parser.parse_args()

    keporkak = data_home() / "keporkak"
    folder = keporkak / "swap"
    asked = folder / "request.json"
    result = {"ok": False}
    try:
        try:
            request = json.loads(asked.read_text())
            checkout, to, launcher = Path(request["checkout"]), request["to"], Path(request["launcher"])
        except (OSError, ValueError, KeyError, TypeError) as error:
            result["failed"] = f"no swap was asked that can be read ({asked}): {error}"
            write(folder / "last.json", result)
            return 1
        result.update({key: request.get(key) for key in ("stage", "cause", "from", "to")})
        failed = gone(args.gone_within)
        head = None
        if failed is None:
            head, failed = fast_forward(checkout, to)
        if failed is None:
            failed = installed(checkout, launcher, keporkak, head)
        result["was"] = head
        result["check"] = office_check(checkout)
        result["ok"] = failed is None
        if failed:
            result["failed"] = failed
        write(folder / "last.json", result)
        asked.unlink(missing_ok=True)
        print(f"office-swap: {'swapped to ' + to if failed is None else 'not swapped: ' + failed}")
        return 0 if failed is None else 1
    except Exception as error:  # noqa: BLE001 — whatever it is, the service is started below
        result["failed"] = f"the helper failed: {error!r}"
        try:
            write(folder / "last.json", result)
        except OSError:
            pass
        return 1
    finally:
        # Whatever came before: the new daemon, or the old one (Amendment 104).
        code, said = systemctl("start", "--no-block", SERVICE)
        if code != 0:
            print(f"office-swap: systemctl --user start {SERVICE} exited {code}: {last_lines(said)} — the office is down: just run", file=sys.stderr)


if __name__ == "__main__":
    sys.exit(main())
