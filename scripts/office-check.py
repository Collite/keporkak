#!/usr/bin/env python3
"""The office check (contracts.md §12, architecture.md §4): one line per item, each with one of three outcomes —
`ok` · `to do` (Bora's, with the exact command) · `later` (the stage that delivers it). Exit 1 while anything is to do.

It reads and reports only. It installs and changes nothing on the office, and never runs `sudo`: every command it
runs is a version or a read-only query, `gh` runs with DO_NOT_TRACK so it writes no state file — and, for the seats'
permissions, kp-driver's builder makes every persona's home in a temporary folder it then removes (Gradle compiles
into the checkout's build/ first), and hooks/deny reads each home's permissions.json.
Usage: python3 scripts/office-check.py [--pool DIR] [--adapter DIR] [--office NAME] [--homes DIR] [--sudoers DIR] [--fake-classpath FILE] [--daemon DIR]
       --office: default the short host name · --homes: read the homes built in DIR instead of building them
       --sudoers: the folder of sudo's drop-ins, default /etc/sudoers.d
       --fake-classpath: the fake agent's classpath file, instead of Gradle's (S4.29: a seat behind the fence)
       --daemon: an installed kp-daemon's folder, whose lib/ gives a seat's fence, instead of this checkout's built (S4.32)
"""
import argparse
import json
import os
from pathlib import Path
import pwd
import re
import shutil
import socket
import stat
import subprocess
import sys
import tempfile
import time
import urllib.request
import yaml

ROOT = Path(__file__).resolve().parents[1]
QUIET = {"DO_NOT_TRACK": "1", "GH_TELEMETRY": "false"}
ROOTS = ("worktrees", "scratch", "seats", "secrets")
# The secrets directory's layout (office/README.md): files → the stage that needs them (None: required now), and
# what they are — for one required now, Bora's command when it is missing.
SECRETS = (
    (["claude-token"], None, "claude setup-token, then: install -m 0600 /dev/stdin {folder}/claude-token (office/README.md)"),
    (["apps/kp-merger.pem", "apps/kp-coder.pem", "apps/kp-reviewer.pem", "apps/kp-reaper.pem"], "S3.2", "the four GitHub Apps' keys"),
)
TOOLS = (  # name, version command, Bora's command when it is missing (apt for system tools, mise for the rest)
    ("git", ["git", "--version"], "sudo apt install git"),
    ("gh", ["gh", "--version"], "sudo apt install gh"),
    ("just", ["just", "--version"], "mise use -g just"),
    ("jq", ["jq", "--version"], "sudo apt install jq"),
    ("tmux", ["tmux", "-V"], "sudo apt install tmux"),
    ("Python 3", ["python3", "--version"], "mise use -g python@3.13"),
    # S4.26 (#147; contracts.md §11, Amendment 104): the bound of the seats' hook — without it `hooks/deny` denies every write.
    ("timeout", ["timeout", "--version"], "sudo apt install coreutils"),
)


class PoolLoader(yaml.SafeLoader):
    """YAML 1.2 booleans, as check-rules.py reads the same files: `off` is a word."""
PoolLoader.yaml_implicit_resolvers = {
    key: [(tag, pattern) for tag, pattern in resolvers if tag != "tag:yaml.org,2002:bool"]
    for key, resolvers in yaml.SafeLoader.yaml_implicit_resolvers.items()
}
PoolLoader.add_implicit_resolver("tag:yaml.org,2002:bool", re.compile(r"^(?:true|false)$", re.I), list("tTfF"))


class Report:
    def __init__(self):
        self.lines, self.counts = [], {"ok": 0, "to do": 0, "later": 0}
    def add(self, outcome, item, detail=""):
        self.counts[outcome] += 1
        self.lines.append(f"{outcome:<6} {item}" + (f": {detail}" if detail else ""))
    def ok(self, item, detail=""): self.add("ok", item, detail)
    def todo(self, item, command): self.add("to do", item, command)
    def later(self, item, stage, why=""): self.add("later", item, f"{stage} {why}" if why else stage)


def query(command, environment=None):
    """What a read-only command prints on stdout, then stderr, as lines; None when the tool is absent or fails. With
    [environment], the tool is looked for on its PATH and run in it alone; else on the office user's, in theirs."""
    tool = shutil.which(command[0], path=None if environment is None else environment.get("PATH", ""))
    if tool is None:
        return None
    try:
        result = subprocess.run([tool] + command[1:], stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30,
                                env={**(os.environ if environment is None else environment), **QUIET})
    except (OSError, subprocess.TimeoutExpired):
        return None
    if result.returncode != 0:
        return None
    return [line.strip() for line in result.stdout.splitlines() + result.stderr.splitlines() if line.strip()]


def run(command, environment=None):
    """The first line a read-only command prints, or None when the tool is absent or fails."""
    lines = query(command, environment)
    return None if lines is None else (lines[0] if lines else "")


def home(path):
    return Path(os.path.expanduser(path))


def owner(info):
    try:
        return pwd.getpwuid(info.st_uid).pw_name
    except KeyError:
        return str(info.st_uid)


def check_runtimes(report, roster, adapter):
    java = run(["java", "-XX:-UsePerfData", "-version"])
    if java and re.search(r'version "21[."]', java):
        report.ok("JDK 21", java)
    else:
        report.todo("JDK 21", ("found " + java + "; " if java else "") + "mise use -g java@temurin-21")
    node = run(["node", "--version"])
    if node:
        report.ok("Node", node)
    else:
        report.todo("Node", "mise use -g node@24")
    check_adapter(report, roster, adapter)


def read_json(path):
    try:
        return json.loads(path.read_text())
    except (OSError, ValueError):
        return None


def check_adapter(report, roster, folder):
    """The pinned adapter (contracts.md §9, §12): installed at the version the roster and its lockfile name. Whether
    it accepts every roster model is `just handshake models`'s to check: that needs a session."""
    for vendor in roster["vendors"].values():
        name, pinned = vendor["adapter"], vendor.get("adapter_version")
        item = f"Claude adapter {name}"
        lockfile = read_json(folder / "package-lock.json") or {}
        locked = lockfile.get("packages", {}).get(f"node_modules/{name}", {}).get("version")
        installed = (read_json(folder / "node_modules" / name / "package.json") or {}).get("version")
        if pinned is None or pinned != locked:
            report.todo(item, f"pool/roster.yaml names {pinned or 'no version'} and office/adapter/package-lock.json {locked or 'none'}: correct the repository so they name one version (contracts.md §9)")
        elif installed != locked:
            report.todo(item, f"{'installed ' + installed if installed else 'not installed'}, the roster and the lockfile name {locked}: just adapter")
        else:
            bundled = (read_json(folder / "node_modules/@anthropic-ai/claude-agent-sdk/package.json") or {}).get("claudeCodeVersion")
            report.ok(item, f"{installed}, as the roster and the lockfile name" + (f"; it bundles Claude Code {bundled}" if bundled else ""))


def check_claude(report):
    version = run(["claude", "--version"])
    if version is None:
        report.todo("Claude CLI", "curl -fsSL https://claude.ai/install.sh | bash")
    else:
        report.ok("Claude CLI", version)


def check_tools(report):
    for name, command, install in TOOLS:
        version = run(command)
        if version:
            report.ok(name, version)
        else:
            report.todo(name, install)


# What a seat of the office must find, as the office check asks it of the office (contracts.md §12, Amendment 54): the
# JDK at its version, node, git, gh, just, jq and Python 3 — every tool it asks of the office but tmux, which a seat does
# not run, and the Claude CLI and the adapter, which run the seat. Name, version command, and whether a version is the
# office's: the JDK's is 21, any other is the one the office user's tool says.
SEAT_TOOLS = (
    ("JDK 21", ["java", "-XX:-UsePerfData", "-version"], lambda line: re.search(r'version "21[."]', line) is not None),
    ("Node", ["node", "--version"], None),
) + tuple((name, command, None) for name, command, _ in TOOLS if name != "tmux")
# The system's folders, last on a seat's PATH (kp-daemon's ClaudeAgent).
SEAT_SYSTEM = ("/usr/local/bin", "/usr/bin", "/bin")


def seat_path(office, own_path):
    """The PATH a seat of the office is started with, as kp-daemon builds it (SeatEnvironment, ClaudeAgent; contracts.md
    §9, Amendment 54): its home's programs, the office's `seat_path` in its order — `~` the office user's home — node's
    folder, found on this check's own PATH as the daemon finds it on its own, and the system's. Two strings: the PATH as
    a report names it, the home's programs written `<its home>/bin`; and the folders the office's tools are looked for
    in — all but the home's, whose two programs only wrap the office's gh and git."""
    folders = [str(home(folder)) for folder in office.get("seat_path") or []]
    node = next((folder for folder in own_path.split(os.pathsep) if folder and os.access(os.path.join(folder, "node"), os.X_OK)), "/usr/bin")
    searched = os.pathsep.join(folders + [node] + list(SEAT_SYSTEM))
    return f"<its home>/bin{os.pathsep}{searched}", searched


def check_seat_side(report, name, office):
    """Every tool of SEAT_TOOLS, asked again in the environment a seat of the office is started with — its PATH, the office
    user's HOME — and said "from a seat's side": to do when a seat does not find it, or finds it at another version than
    the office's, naming the seat's PATH (contracts.md §12, Amendment 54). The other lines test the office user's tools."""
    shown, searched = seat_path(office, os.environ.get("PATH", ""))
    environment = {"PATH": searched, "HOME": str(home("~")), "LANG": "C.UTF-8"}
    fix = f"name its folder in seat_path of the office {name} in pool/offices.yaml (contracts.md §9)"
    for item, command, holds in SEAT_TOOLS:
        seat, own = run(command, environment), run(command)
        if not seat:
            report.todo(f"{item} from a seat's side", f"a seat does not find {command[0]} on its PATH {shown} — {fix}")
        elif (holds is not None and not holds(seat)) or (holds is None and own and seat != own):
            report.todo(f"{item} from a seat's side", f"a seat finds {seat}" + (f", the office {own}" if own else "") + f", on its PATH {shown} — {fix}")
        else:
            report.ok(f"{item} from a seat's side", seat)


def check_roots(report, office):
    user = office["user"]
    for name in ROOTS:
        written = office["roots"][name]
        path = home(written)
        item = f"root {name} {written}"
        create = f"mkdir -p -m 0700 {written}" if name == "secrets" else f"mkdir -p {written}"
        if not path.exists():
            report.todo(item, create)
            continue
        info = path.stat()
        if not stat.S_ISDIR(info.st_mode):
            report.todo(item, f"it is not a directory; move it aside, then {create}")
            continue
        commands = []
        if owner(info) != user:
            commands.append(f"sudo chown {user}: {written}")
        if name == "secrets" and stat.S_IMODE(info.st_mode) != 0o700:
            commands.append(f"chmod 0700 {written}")
        elif name != "secrets" and info.st_mode & stat.S_IRWXU != stat.S_IRWXU:
            commands.append(f"chmod u+rwx {written}")
        if commands:
            report.todo(item, " && ".join(commands))
        else:
            report.ok(item)


def check_project(report, office):
    """The one project checkout and each effort's folder in it (contracts.md §9); the hand log's `mail/` is at its root."""
    project = office["project"]
    checkout = project["checkout"]
    if not (home(checkout) / ".git").exists():
        report.todo(f"project checkout {checkout}", f"clone the project repository to {checkout} (docs/profiles/ names it)")
        return
    report.ok(f"project checkout {checkout}")
    for effort, folder in project["efforts"].items():
        item = f"project folder {effort} " + (checkout if folder == "." else f"{checkout.rstrip('/')}/{folder}")
        if (home(checkout) / folder).is_dir():
            report.ok(item)
        else:
            report.todo(item, f"git -C {checkout} pull --ff-only")


def check_secrets(report, office):
    user, folder = office["user"], office["roots"]["secrets"]
    for names, stage, what in SECRETS:
        item = ("secret " if len(names) == 1 else "secrets ") + ", ".join(names)
        present = {name: home(folder).joinpath(name).stat() for name in names if home(folder).joinpath(name).is_file()}
        foreign = " ".join(f"{folder}/{name}" for name, info in present.items() if owner(info) != user)
        open_to_others = " ".join(f"{folder}/{name}" for name, info in present.items() if stat.S_IMODE(info.st_mode) != 0o600)
        if foreign or open_to_others:
            report.todo(item, " && ".join(([f"sudo chown {user}: {foreign}"] if foreign else []) + ([f"chmod 0600 {open_to_others}"] if open_to_others else [])))
        elif len(present) == len(names) and stage is None and (lines := one_line(home(folder), names)):
            report.todo(item, f"{lines}; " + what.format(folder=folder))
        elif len(present) == len(names):
            report.ok(item)
        elif stage is None:
            report.todo(item, what.format(folder=folder))
        else:
            report.later(item, stage, "— " + what)


def one_line(folder, names):
    """For a secret that stands alone on one line (office/README.md), what is wrong with its form, if anything. Only
    its lines are counted: the value is never shown."""
    for name in names:
        try:
            lines = len(folder.joinpath(name).read_text().strip().splitlines())
        except (OSError, UnicodeDecodeError):
            return f"{name} cannot be read"
        if lines != 1:
            return f"it holds {lines} lines, not one"
    return None


# Where kp is installed, and the sudo rule that names it there (office/sudoers.d/zz-keporkak-kp, contracts.md §6).
KP_TARGET = "/usr/local/bin/kp"
DROP_IN = "zz-keporkak-kp"
# What the sudo package puts in /etc/sudoers.d: comments only.
SUDO_README = "README"


# The linked kp of this machine (KP S5.15, Amendment 126): where `just kp-cli` links it. A machine with no target has none.
KP_CLI_TARGETS = {("Linux", "x86_64"): "linuxX64", ("Darwin", "arm64"): "macosArm64"}


def kp_linked(root=ROOT, host=None):
    """The path of this machine's linked kp in the checkout, built or not; None where kp-cli has no target."""
    target = KP_CLI_TARGETS.get(host or (os.uname().sysname, os.uname().machine))
    return root / f"kp-cli/build/bin/{target}/releaseExecutable/kp.kexe" if target else None


def check_kp(report, office, root=ROOT, host=None):
    """kp is, by content, the checkout's scripts/kp or its linked program of this machine (KP S5.15), at the path the
    sudo rule names, root-owned and not writable by the office user; the line says which is installed. The step it names
    installs the linked program when it is built, else scripts/kp. The installed linked program is asked `--client`, which
    asks no daemon; scripts/kp is never run."""
    user = office["user"]
    item = f"kp root-owned and not writable by {user}"
    linked = kp_linked(root, host)
    built = linked if linked is not None and linked.is_file() else None
    install = f"sudo install -o root -g root -m 0755 {built or root / 'scripts/kp'} {KP_TARGET}"
    path = shutil.which("kp")
    if path is None:
        report.todo(item, f"no kp on PATH: just install, then {install} (office/README.md §3)")
        return
    real = os.path.realpath(path)
    writable = os.access(real, os.W_OK) or os.access(os.path.dirname(real), os.W_OK)
    if real != KP_TARGET:
        report.todo(item, f"the kp on PATH is {real}, not {KP_TARGET}, where the sudo rule names it: {install}, and keep it the only kp on PATH")
    elif os.stat(real).st_uid != 0 or writable:
        report.todo(item, f"{install}, and keep it the only kp on PATH")
    elif Path(real).read_bytes() == (root / "scripts/kp").read_bytes():
        report.ok(item, f"{real}: scripts/kp, the Python client")
    elif built is not None and Path(real).read_bytes() == built.read_bytes():
        try:
            said = subprocess.run([real, "--client"], stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=10).stdout.strip()
        except (OSError, subprocess.SubprocessError):
            said = ""
        report.ok(item, f"{real}: the linked program, {said or 'kp-cli'}")
    else:
        report.todo(item, f"{KP_TARGET} is neither this checkout's scripts/kp nor its linked kp-cli: {install}")


def check_sudo_rule(report, folder, user):
    """The sudo conditions of contracts.md §6 (D-43): Bora's sudo asks every time for kp — no NOPASSWD, no cached
    ticket. The drop-in that makes it ask for kp is installed, root's, sorts last. A NOPASSWD rule anywhere else would
    let anything running as the office user, a seat among them, run `sudo sh -c 'kp …'` without a password, which the
    daemon takes as Bora's signature. Every rule's content needs sudo to read, which this check never runs; what it
    reads is the folder's listing and the drop-in's owner, mode and size, set against the template's. So any other rule
    sudo reads there — but the sudo package's README — may say NOPASSWD, and is to do. /etc/sudoers itself it cannot
    read: `sudo -l` is Bora's (office/README.md §2)."""
    item = "sudo asks every time for kp"
    template = ROOT / "office/sudoers.d" / DROP_IN
    install = f"sudo visudo -cf {template} && sudo install -o root -g root -m 0440 {template} {folder}/{DROP_IN} (office/README.md §2)"
    path = Path(folder) / DROP_IN
    try:
        names = os.listdir(folder)
    except OSError as error:
        report.todo(item, f"{folder} cannot be read ({error.strerror}): {install}")
        return
    # sudo reads each file of the folder, in order, but those whose name has a dot or ends in ~.
    read = sorted(name for name in names if "." not in name and not name.endswith("~"))
    others = [name for name in read if name not in (DROP_IN, SUDO_README)]
    found = []
    if others:
        found.append(f"{', '.join(f'{folder}/{name}' for name in others)} {'is a rule' if len(others) == 1 else 'are rules'} sudo reads that only sudo can read"
                     f" — {'it' if len(others) == 1 else 'each'} may say NOPASSWD for {user}, which D-43 forbids: "
                     + "; ".join(f"sudo cat {folder}/{name}" for name in others) + f", and sudo rm {'it' if len(others) == 1 else 'each'} if it does (office/README.md §2)")
    try:
        info = path.stat()
    except FileNotFoundError:
        report.todo(item, "; ".join([f"{path} is not there: {install}"] + found))
        return
    except OSError as error:
        report.todo(item, "; ".join([f"{path} cannot be read ({error.strerror}): {install}"] + found))
        return
    problems = []
    if (info.st_uid, info.st_gid) != (0, 0):
        problems.append("it is not root:root's")
    if stat.S_IMODE(info.st_mode) != 0o440:
        problems.append(f"its mode is {stat.S_IMODE(info.st_mode):04o}, not 0440")
    if info.st_size != template.stat().st_size:
        problems.append("it is not the size of the template")
    # For kp, the last rule that matches wins: nothing may sort after the drop-in.
    later = [name for name in read if name > DROP_IN]
    if later:
        problems.append(f"{', '.join(later)} sort{'s' if len(later) == 1 else ''} after it")
    if problems:
        found.insert(0, f"{path}: " + "; ".join(problems) + f" — {install}")
    if found:
        report.todo(item, "; ".join(found))
    else:
        report.ok(item, f"{path}: root:root, 0440, sorts last, the size of office/sudoers.d/{DROP_IN}; no other rule beside sudo's README"
                        f" (their content, and /etc/sudoers, need sudo to read: sudo -l, office/README.md §2)")


# Bora's signed command, as a seat would try it (contracts.md §6).
SEAT_CALLS = ("kp approve 1", "sudo kp approve 1")
# The PATH a seat's hooks run with (kp-driver gives the seat a fixed PATH).
HOOK_PATH = "/usr/local/bin:/usr/bin:/bin"


def build_homes(folder):
    """Every persona's home, for every profile, made by kp-driver's builder into folder — no session, no token. None
    when they are made; otherwise what went wrong, in one line."""
    try:
        gradle = subprocess.run([str(ROOT / "gradlew"), "--console=plain", "-q", ":kp-driver:handshakeClasspath"], cwd=ROOT,
                                stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=900)
        if gradle.returncode != 0:
            return "./gradlew :kp-driver:handshakeClasspath failed: " + ((gradle.stderr or gradle.stdout).strip().splitlines() or ["no output"])[-1]
        classpath = (ROOT / "kp-driver/build/handshake.classpath").read_text().strip()
        built = subprocess.run(["java", "-XX:-UsePerfData", "-cp", classpath, "kp.driver.handshake.HomesKt", "--root", str(ROOT), "--out", str(folder)],
                               cwd=ROOT, stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=300)
    except (OSError, subprocess.TimeoutExpired) as error:
        return f"the builder did not run: {error}"
    if built.returncode != 0:
        return "the builder made no home: " + ((built.stderr or built.stdout).strip().splitlines() or ["no output"])[0]
    return None


def denial(permissions, command):
    """What hooks/deny answers to a Bash call of command, read against permissions: the border that denies it, or None."""
    call = json.dumps({"hook_event_name": "PreToolUse", "tool_name": "Bash", "tool_input": {"command": command}})
    try:
        out = subprocess.run(["/bin/sh", str(ROOT / "hooks/deny"), str(permissions)], input=call, capture_output=True, text=True, timeout=30,
                             env={"PATH": HOOK_PATH, "LANG": "C.UTF-8"}).stdout
        reason = json.loads(out)["hookSpecificOutput"]["permissionDecisionReason"] if out.strip() else ""
    except (OSError, subprocess.TimeoutExpired, ValueError, KeyError, TypeError):
        return None
    match = re.search(r"border ([a-z][a-z-]*)", reason)
    return match.group(1) if match else None


def check_seat_permissions(report, homes):
    """contracts.md §6: seats' compiled permissions deny `kp` and `sudo`. Reads the permissions.json of every home —
    built by kp-driver's builder in a temporary folder, or found in homes — and puts a `kp …` and a `sudo kp …` call
    through hooks/deny with each, as a seat's Claude Code does: each must be denied by a border, not by a hook that
    cannot read its table."""
    item = "seats' permissions deny kp and sudo"
    with tempfile.TemporaryDirectory(prefix="kp-office-homes-") as temporary:
        if homes is None:
            folder, how = Path(temporary), "built from this checkout's personas and profiles"
            problem = build_homes(folder)
            if problem:
                report.todo(item, problem + " — then just office-check again")
                return
            folder = folder / "seats"
        else:
            folder, how = homes, f"read from {homes}"
        tables = sorted(folder.glob("*/permissions.json")) if folder.is_dir() else []
        if not tables:
            report.todo(item, f"no home's permissions.json to read in {folder} — a home is built by kp-driver (office/README.md §5)")
            return
        borders, through = set(), []
        for table in tables:
            for command in SEAT_CALLS:
                border = denial(table, command)
                if border:
                    borders.add(border)
                else:
                    through.append(f"{table.parent.name} does not deny `{command}` by a border")
    if through:
        report.todo(item, "; ".join(through) + " — a persona's deny: or the packaging data changes through a stage (office/README.md §5)")
    else:
        report.ok(item, f"{len(tables)} home{'s' if len(tables) != 1 else ''} {how}; each denies `{SEAT_CALLS[0]}` and `{SEAT_CALLS[1]}`, by border {', '.join(sorted(borders))}")


def check_links(report, office):
    """S4.22 (D-249): the borders judge a path as written and where its links lead it, against the office's folders as
    pool/offices.yaml names them — so a folder of the office reached through a link makes every write of every seat
    land outside them, and be denied. To do for each of the project checkout, the worktrees' root, the scratch root and
    the seats' root that is there and leads elsewhere; nothing said when none does."""
    folders = [("project checkout", office["project"]["checkout"])] + [(f"root {name}", office["roots"][name]) for name in ("worktrees", "scratch", "seats")]
    for item, written in folders:
        path = os.path.normpath(home(written))
        if os.path.exists(path) and os.path.realpath(path) != path:
            report.todo(f"{item} {written} reached through no link",
                        f"it leads to {os.path.realpath(path)}, and the seats' borders would deny every write: name that folder for it in pool/offices.yaml (office/README.md §9)")


def unglob(pattern):
    """The globs a home's `writable` pattern was compiled from (kp-driver's Packaging.globs): `^(a|b)$`, each glob's
    `**` as `.*`, its `*` as `[^/]*`, its `?` as `[^/]`, each other character escaped where a pattern reads it. None when
    the pattern is not in that form."""
    if not (isinstance(pattern, str) and pattern.startswith("^(") and pattern.endswith(")$")):
        return None
    body, globs, glob, i = pattern[2:-2], [], "", 0
    while i < len(body):
        if body.startswith(".*", i):
            glob, i = glob + "**", i + 2
        elif body.startswith("[^/]*", i):
            glob, i = glob + "*", i + 5
        elif body.startswith("[^/]", i):
            glob, i = glob + "?", i + 4
        elif body[i] == "\\" and i + 1 < len(body):
            glob, i = glob + body[i + 1], i + 2
        elif body[i] == "|":
            globs, glob, i = globs + [glob], "", i + 1
        elif body[i] in "^$.?*+()[]{}":
            return None
        else:
            glob, i = glob + body[i], i + 1
    return globs + [glob]


def reaches(glob, folder):
    """Whether a path the glob matches may lie in folder or under it: the glob's part before its first wildcard is in
    the folder, or leads to it."""
    fixed = re.split(r"[*?]", glob, maxsplit=1)[0]
    inside = folder.rstrip("/") + "/"
    return fixed.startswith(inside) or inside.startswith(fixed) or fixed == folder.rstrip("/")


def check_qa_writes(report, office):
    """contracts.md §2.2 "For S4.22" (Amendment 93): what each standing QA seat's home leaves writable in the project —
    the globs of its permissions.json `writable` that reach into the project checkout, read back from the pattern and
    never a file's content — and to do when that is more than fixtures/** of the efforts' folders. Said only of an office
    that stands a QA seat."""
    seats = [seat["seat"] for seat in office.get("standing") or [] if (seat or {}).get("role") == "qa"]
    if not seats:
        return
    checkout = str(home(office["project"]["checkout"].rstrip("/")))
    own = str(home("~"))
    shown = lambda glob: "~" + glob[len(own):] if glob.startswith(own + "/") else glob
    allowed = list(dict.fromkeys(os.path.normpath(os.path.join(checkout, folder)) + "/fixtures/**" for folder in office["project"]["efforts"].values()))
    for seat in seats:
        item = f"{seat} writes in the project"
        table = home(office["roots"]["seats"]) / seat / "permissions.json"
        if not table.exists():
            report.ok(item, "no home yet — the daemon builds it at the seat's start; just office-check again after it")
            continue
        try:
            globs = unglob(json.loads(table.read_text())["writable"])
        except (OSError, ValueError, KeyError, TypeError):
            globs = None
        if globs is None:
            report.todo(item, f"{table} cannot be read as a home's permissions.json — the daemon builds it again at the seat's next start (office/README.md §9)")
            continue
        inside = [glob for glob in globs if reaches(glob, checkout)]
        more = [glob for glob in inside if glob not in allowed]
        if more:
            report.todo(item, f"its home leaves more than fixtures/** of the efforts' folders writable: {', '.join(map(shown, more))}"
                              f" — just install, then the seat's next re-seat builds its home again (office/README.md §9)")
        else:
            report.ok(item, ", ".join(map(shown, inside)) if inside else "nothing")


def check_kp_cred(report, office, keporkak=ROOT):
    """contracts.md §12 "For S4.3" (Amendment 110): `kp-cred` is on the QA seat's path — in the folder `tools/` of
    Keporkak's checkout, which the daemon puts on a QA seat's path after its home's programs. Said only of an office that
    stands a QA seat; the tool is not run."""
    if not any((seat or {}).get("role") == "qa" for seat in office.get("standing") or []):
        return
    tool = Path(keporkak) / "tools" / "kp-cred"
    if tool.is_file() and os.access(tool, os.X_OK):
        report.ok("kp-cred on the QA seat's path", str(tool))
    else:
        report.todo("kp-cred on the QA seat's path", f"{tool} is not there, or not executable: git -C {keporkak} pull --ff-only (office/README.md, kp-cred and just as)")


CLUSTER_TOOL = "kube" + "ctl"
# How Bora makes the QA seat's kubeconfig from his own, once, on the office (office/README.md §9): a file of its own that
# holds the live target's context and nothing else, written by a umask that leaves it his alone, printing none of it.
MAKE_KUBECONFIG = ("mkdir -p {folder} && (umask 077; " + CLUSTER_TOOL + " config view --minify --flatten --context {target} > {path})"
                   " (office/README.md §9)")


def kubeconfig_contexts(path):
    """The names of the contexts a kubeconfig holds — read by the names only, nothing else of the file kept or shown;
    None when it is not a kubeconfig this can read. No error of the parser is passed on: it may quote the file."""
    try:
        data = yaml.safe_load(path.read_text(errors="replace"))
    except (OSError, yaml.YAMLError):
        return None
    contexts = data.get("contexts") if isinstance(data, dict) else None
    if not isinstance(contexts, list):
        return None
    return {context.get("name") for context in contexts if isinstance(context, dict) and isinstance(context.get("name"), str)}


def check_live_targets(report, name, office):
    """What a QA seat of the office needs of the live target (contracts.md §9, §12, Amendment 85): the cluster tool on a
    seat's PATH, asked its client version only; and the kubeconfig `qa.kubeconfig` names — there, the office user's alone
    to read, and naming each live target as a context. The file is read for its contexts' names only, and nothing of it
    is printed; no cluster is called. An office that names no kubeconfig and no standing QA seat needs none."""
    shown, searched = seat_path(office, os.environ.get("PATH", ""))
    version = run([CLUSTER_TOOL, "version", "--client"], {"PATH": searched, "HOME": str(home("~")), "LANG": "C.UTF-8"})
    if version:
        report.ok(f"{CLUSTER_TOOL} from a seat's side", version)
    else:
        report.todo(f"{CLUSTER_TOOL} from a seat's side", f"a seat does not find {CLUSTER_TOOL} on its PATH {shown} — name its folder in seat_path of the office {name} in pool/offices.yaml (contracts.md §9)")
    targets = office.get("live_targets") or []
    written = (office.get("qa") or {}).get("kubeconfig")
    item = "qa kubeconfig" + (f" {written}" if written else "")
    if not written:
        if any((seat or {}).get("role") == "qa" for seat in office.get("standing") or []):
            report.todo(item, f"the office stands a QA seat and names no qa.kubeconfig: name it in pool/offices.yaml (contracts.md §9, Amendment 85)")
        else:
            report.ok(item, "the office names none and stands no QA seat")
        return
    path = home(written)
    make = MAKE_KUBECONFIG.format(folder=os.path.dirname(written), target=targets[0] if len(targets) == 1 else "<the live target>", path=written)
    if not path.is_file():
        report.todo(item, f"it is not there: {make}")
        return
    info = path.stat()
    commands = []
    if owner(info) != office["user"]:
        commands.append(f"sudo chown {office['user']}: {written}")
    if stat.S_IMODE(info.st_mode) & 0o077:
        commands.append(f"chmod 0600 {written}")
    if commands:
        report.todo(item, "it is not the office user's alone to read: " + " && ".join(commands))
        return
    contexts = kubeconfig_contexts(path)
    if contexts is None:
        report.todo(item, f"it is no kubeconfig this check can read: {make}")
        return
    missing = [target for target in targets if target not in contexts]
    if missing:
        report.todo(item, f"it names no context {', '.join(missing)}, as each live target must be named: {make}")
    else:
        report.ok(item, "the office user's alone; names the context" + ("s " if len(targets) != 1 else " ") + ", ".join(targets))


def gitops_problems(office):
    """What is wrong with an office's `gitops` (contracts.md §9, Amendment 99), in the words of the daemon's loader and of
    check-rules.py: per live target, a repo under `repos` and a branch not empty, nothing else."""
    gitops = office.get("gitops")
    if not isinstance(gitops, dict): return ["gitops must map live targets to {repo, branch}"]
    targets = office.get("live_targets") if isinstance(office.get("live_targets"), list) else []
    repos = office.get("repos") if isinstance(office.get("repos"), dict) else {}
    named = lambda value: isinstance(value, str) and value.strip() != ""
    problems = []
    for target, entry in gitops.items():
        if not isinstance(entry, dict):
            problems.append(f"gitops.{target} must be {{repo, branch}}")
            continue
        if target not in targets: problems.append(f"gitops: '{target}' is not one of the office's live_targets")
        repo = entry.get("repo")
        if not named(repo) or repo not in repos: problems.append(f"gitops.{target}: repo '{repo if named(repo) else ''}' is not one of the office's repos")
        if not named(entry.get("branch")): problems.append(f"gitops.{target}: branch must not be empty")
        for key in sorted(set(entry) - {"repo", "branch"}): problems.append(f"gitops.{target}: unknown field '{key}'")
    return problems


def check_gitops(report, name, office):
    """The office's GitOps repositories (Amendment 99): said only of an office that names `gitops` — none does before P6, and
    one that does not reads as before. Each problem is to do, in the loader's words; a whole entry is ok."""
    if "gitops" not in office:
        return
    problems = gitops_problems(office)
    for problem in problems:
        report.todo(f"gitops of {name}", f"{problem}: mend it in pool/offices.yaml (contracts.md §9, Amendment 99)")
    if not problems:
        for target, entry in office["gitops"].items():
            report.ok(f"gitops {target}", f"{entry['repo']} on {entry['branch']}")


def check_keep_runs(report, name, office):
    """Whether the office keeps a stage's run at its exit (contracts.md §9, Amendment 104): said only of an office whose
    `keep_runs` is not true or false, in the words of the daemon's loader and of check-rules.py."""
    if "keep_runs" in office and not isinstance(office.get("keep_runs"), bool):
        report.todo(f"keep_runs of {name}", "keep_runs must be true or false: mend it in pool/offices.yaml (contracts.md §9, Amendment 104)")


def fence_problems(office):
    """What is wrong with an office's `fence` (contracts.md §9, Amendment 108), in the words of the daemon's loader and of
    check-rules.py: `{reads: […], writes: […]}`, each a list of paths — a folder or a file — absolute or `~/…`, none holding
    ':'; either may be left out; nothing else beside them. Not `/`, not `~` alone, none holding `..` (Amendment 109)."""
    fence = office.get("fence")
    if not isinstance(fence, dict): return ["fence must be {reads, writes}"]
    named = lambda value: isinstance(value, str) and value.strip() != ""
    problems = [f"fence: unknown field '{key}'" for key in sorted(set(fence) - {"reads", "writes"}, key=str)]
    for key in ("reads", "writes"):
        if key not in fence: continue
        paths = fence[key]
        if not isinstance(paths, list) or not all(named(path) for path in paths):
            problems.append(f"fence.{key} must be a list of paths")
            continue
        for path in paths:
            # S4.29 (Amendment 109): neither the office user's home whole, nor the machine's root, nor a way out by `..`.
            if path.rstrip("/") == "~": problems.append(f"fence.{key}: '{path}' is the office user's home whole")
            elif not (path.startswith("/") or path.startswith("~/")): problems.append(f"fence.{key}: '{path}' is neither absolute nor ~/…")
            elif ":" in path: problems.append(f"fence.{key}: '{path}' holds ':'")
            elif path.strip("/") == "": problems.append(f"fence.{key}: '{path}' is the machine's root")
            elif ".." in path.split("/"): problems.append(f"fence.{key}: '{path}' holds '..'")
    return problems


def check_fence(report, name, office, fake_classpath=None, daemon_classpath=None):
    """The office's fence (contracts.md §9, §12, Amendment 108): said only of an office that names `fence` — one that does not
    reads as before. Each problem of the key is to do, in the loader's words."""
    if "fence" not in office:
        return
    problems = fence_problems(office)
    for problem in problems:
        report.todo(f"fence of {name}", f"{problem}: mend it in pool/offices.yaml (contracts.md §9, Amendment 108)")
    if problems:
        return
    # A named path that is not there is not shown behind the fence: a recipe that needs it fails (S4.28 T3).
    for key in ("reads", "writes"):
        for path in office["fence"].get(key) or []:
            if not os.path.lexists(home(path)):
                report.todo(f"fence of {name}", f"fence.{key}: {path} is not there, so a recipe behind the fence does not see it — make it, or take it out of fence in pool/offices.yaml (contracts.md §9, Amendment 108)")
    if check_bwrap(report, name):
        check_a_seat_behind_the_fence(report, name, office, fake_classpath, daemon_classpath)


def check_bwrap(report, name):
    """The fence itself (contracts.md §12, Amendment 108): `bwrap` runs on this office and hides the office user's home — the
    home covered by an empty folder, in a process space of its own, as the daemon's runner makes it. On an office that names
    a fence a recipe is never run unfenced: where this is `to do`, every recipe the daemon runs for a repository fails."""
    item = f"the fence of {name}"
    bwrap = shutil.which("bwrap")
    if bwrap is None:
        report.todo(item, "bwrap is not there, and no recipe of a repository runs on this office: sudo apt install bubblewrap (contracts.md §12, Amendment 108)")
        return False
    folder = str(home("~"))
    listing = shutil.which("ls", path="/usr/bin:/bin") or "/bin/ls"
    command = [bwrap, "--ro-bind", "/", "/", "--dev", "/dev", "--proc", "/proc", "--tmpfs", "/tmp", "--tmpfs", folder,
               "--unshare-pid", "--die-with-parent", "--", listing, "-A", folder]
    try:
        result = subprocess.run(command, stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30)
    except (OSError, subprocess.TimeoutExpired) as error:
        report.todo(item, f"bwrap does not run here ({error}), and no recipe of a repository runs on this office: see office/README.md, the fence (contracts.md §12, Amendment 108)")
        return False
    said = " | ".join(line.strip() for line in (result.stdout + result.stderr).splitlines() if line.strip())
    if result.returncode != 0:
        report.todo(item, f"bwrap does not run here — exit {result.returncode}: {said} — and no recipe of a repository runs on this office: see office/README.md, the fence (contracts.md §12, Amendment 108)")
    elif said:
        report.todo(item, f"bwrap runs but the home {folder} is not hidden — it shows {said}: see office/README.md, the fence (contracts.md §12, Amendment 108)")
    else:
        report.ok(item, f"bwrap runs and hides the home {folder}")
        return True
    return False


def fake_agent_classpath(given):
    """The fake agent's classpath (kp-driver's test fixtures): read from [given], else written by Gradle as `just rehearse
    --seats fake` writes it. The classpath, or why there is none, in one line."""
    try:
        if given is None:
            gradle = subprocess.run([str(ROOT / "gradlew"), "--console=plain", "-q", ":kp-driver:fakeClasspath"], cwd=ROOT,
                                    stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=900)
            if gradle.returncode != 0:
                return None, "./gradlew :kp-driver:fakeClasspath failed: " + ((gradle.stderr or gradle.stdout).strip().splitlines() or ["no output"])[-1]
            given = ROOT / "kp-driver/build/fake.classpath"
        return Path(given).read_text().strip(), None
    except (OSError, subprocess.TimeoutExpired) as error:
        return None, f"the fake agent's classpath could not be had: {error}"


def acp_turn(process, cwd, deadline):
    """One ACP turn with an agent on [process]'s pipes: `initialize`, `session/new` in [cwd], one `session/prompt`. The
    turn's stop reason and the text of its tool calls' results, or raises on a broken exchange."""
    import select, time
    said = []
    # The agent's lines are read from the pipe itself and kept here until each is whole. A buffered reader takes every line
    # that came in one write and hands out the first; `select` sees only the pipe, now empty, and would wait to the deadline
    # for an answer already read (D-303, D-309: the case that failed by chance in CI).
    pipe, kept = process.stdout.fileno(), bytearray()
    def line(method):
        while b"\n" not in kept:
            left = deadline - time.monotonic()
            if left <= 0 or not select.select([pipe], [], [], left)[0]:
                raise TimeoutError(f"no answer to {method}")
            more = os.read(pipe, 65536)
            if not more:
                raise EOFError(f"the agent ended before it answered {method}")
            kept.extend(more)
        end = kept.index(b"\n")
        whole = bytes(kept[:end]).decode("utf-8")
        del kept[:end + 1]
        return whole
    def ask(number, method, params):
        process.stdin.write(json.dumps({"jsonrpc": "2.0", "id": number, "method": method, "params": params}) + "\n")
        process.stdin.flush()
        while True:
            message = json.loads(line(method))
            update = (message.get("params") or {}).get("update") or {}
            content = update.get("content")
            # A tool call's result: a list of contents, each a text — what its shell said.
            if isinstance(content, list):
                said.extend(((part.get("content") or {}).get("text") or "") for part in content if isinstance(part, dict))
            if message.get("id") == number and "method" not in message:
                if "error" in message:
                    raise RuntimeError(f"{method}: {message['error'].get('message')}")
                return message["result"]
    ask(1, "initialize", {"protocolVersion": 1, "clientCapabilities": {}})
    session = ask(2, "session/new", {"cwd": str(cwd), "mcpServers": []})["sessionId"]
    stop = ask(3, "session/prompt", {"sessionId": session, "prompt": [{"type": "text", "text": "the office check"}]})["stopReason"]
    return stop, "".join(said)


def daemon_seat_classpath(given):
    """kp-daemon's classpath (S4.32 T6, #169): the `lib` folder of [given] — an installed daemon's, or this checkout's
    `kp-daemon/build/install/kp-daemon` — else this checkout's daemon built as `just try-edit` builds it. The classpath, or why
    there is none, in one line."""
    try:
        if given is None:
            gradle = subprocess.run([str(ROOT / "gradlew"), "--console=plain", "-q", ":kp-daemon:installDist"], cwd=ROOT,
                                    stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=900)
            if gradle.returncode != 0:
                return None, "./gradlew :kp-daemon:installDist failed: " + ((gradle.stderr or gradle.stdout).strip().splitlines() or ["no output"])[-1]
            given = ROOT / "kp-daemon/build/install/kp-daemon"
        lib = Path(given) / "lib"
        if not lib.is_dir():
            return None, f"{lib} is no folder of kp-daemon's"
        return str(lib / "*"), None
    except (OSError, subprocess.TimeoutExpired) as error:
        return None, f"kp-daemon's classpath could not be had: {error}"


def seat_fence_arguments(office, fence, folder, daemon_classpath):
    """The arguments of `bwrap` before a seat's agent, asked of kp-daemon (S4.32 T6, #169): `SeatFence.ofTheCheck` in [folder] —
    the office's `fence`, `seat_path`, project and repositories as the pool writes them. The list, or None and why not."""
    classpath, why = daemon_seat_classpath(daemon_classpath)
    if classpath is None:
        return None, why
    asked = ["--home", str(home("~")), "--folder", str(folder), "--project", office["project"]["checkout"], "--keporkak", str(ROOT)]
    for key, flag in (("reads", "--reads"), ("writes", "--writes")):
        for path in fence.get(key) or []: asked += [flag, path]
    for path in office.get("seat_path") or []: asked += ["--seat-path", path]
    for path in (office.get("repos") or {}).values(): asked += ["--repo", path]
    try:
        given = subprocess.run([shutil.which("java"), "-XX:-UsePerfData", "-cp", classpath, "kp.daemon.seats.SeatFenceKt"] + asked,
                               stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=120)
    except (OSError, subprocess.TimeoutExpired) as error:
        return None, f"kp-daemon gave no fence: {error}"
    if given.returncode != 0:
        return None, "kp-daemon gave no fence: " + ((given.stderr or given.stdout).strip().splitlines() or [f"exit {given.returncode}"])[-1]
    return given.stdout.split("\0"), None


def check_a_seat_behind_the_fence(report, name, office, fake_classpath=None, daemon_classpath=None):
    """S4.29 (contracts.md §12, Amendment 109): on an office with a fence a seat's session starts behind it — the fake agent of
    kp-driver's fixtures, in a throwaway stage seat's folder, behind the fence the daemon itself gives a seat (S4.32 T6, #169:
    asked of kp-daemon, S4.31's binds of the stage's repository among them), plays one turn whose shell looks for the secrets
    folder and the seats' homes. `to do` when it does not start, or when it sees them."""
    import time
    item = f"a seat of {name} behind its fence"
    classpath, why = fake_agent_classpath(fake_classpath)
    java = shutil.which("java")
    if classpath is None or java is None:
        report.todo(item, f"not tried — {why or 'java is not on the path'}: see office/README.md, the seats behind the fence (contracts.md §12, Amendment 109)")
        return
    fence = office.get("fence") or {}
    folder = Path(tempfile.mkdtemp(prefix="kp-seat-fence-", dir=str(home(office["roots"]["scratch"])) if home(office["roots"]["scratch"]).is_dir() else None))
    secrets, seats = home(office["roots"]["secrets"]), home(office["roots"]["seats"])
    try:
        # S4.32 T6 (#169): the fence's arguments are the daemon's own — SeatFence.ofTheCheck through Fence.arguments, as a seat's
        # start gives them, S4.31's binds of a stage's repository among them — asked of kp-daemon, not built here.
        arguments, why = seat_fence_arguments(office, fence, folder, daemon_classpath)
        if arguments is None:
            report.todo(item, f"not tried — {why}: see office/README.md, the seats behind the fence (contracts.md §12, Amendment 109)")
            return
        worktree = folder / "worktree"
        record = worktree / "record.jsonl"
        script = worktree / "script.json"
        look = f"for p in '{secrets}' '{seats}'; do [ -e \"$p\" ] && echo \"seen $p\" || echo \"hidden $p\"; done"
        script.write_text(json.dumps({"record": str(record), "turns": [[{"do": "shell", "command": look}, {"do": "end"}]]}))
        environment = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "LANG": "C.UTF-8"}
        started = time.monotonic()
        process = subprocess.Popen([shutil.which("bwrap")] + arguments + [java, "-cp", classpath, "kp.driver.fake.FakeAgentKt", str(script)], cwd=worktree,
                                   stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, env=environment)
        try:
            stop, said = acp_turn(process, worktree, time.monotonic() + 120)
        except (OSError, ValueError, KeyError, TimeoutError, EOFError, RuntimeError) as error:
            process.kill()
            err = " | ".join(line.strip() for line in process.stderr.read().splitlines()[-3:] if line.strip())
            report.todo(item, f"the fake agent's session did not start behind the fence: {error}{' — ' + err if err else ''} — no seat starts on this office (contracts.md §12, Amendment 109)")
            return
        finally:
            if process.poll() is None:
                process.stdin.close()
                try: process.wait(timeout=30)
                except subprocess.TimeoutExpired: process.kill()
        seen = [line for line in said.splitlines() if line.startswith("seen ")]
        if stop != "end_turn" or seen:
            report.todo(item, f"the fake agent's turn ended {stop}{': ' + ', '.join(seen) if seen else ''} — see office/README.md, the seats behind the fence (contracts.md §12, Amendment 109)")
        else:
            report.ok(item, f"a fake agent's session started behind the fence and played one turn in {time.monotonic() - started:.1f} s; the secrets folder and the seats' homes not seen")
    finally:
        shutil.rmtree(folder, ignore_errors=True)


def check_service(report, office):
    """The daemon's systemd user unit is loaded, and the launcher it starts is there (`just install`)."""
    user = office["user"]
    item = "systemd user service keporkak.service"
    if run(["systemctl", "--user", "show", "keporkak.service", "--property=LoadState", "--value"]) != "loaded":
        report.todo(item, "just install (office/README.md §3)")
    else:
        launcher = re.search(r"path=([^ ;]+)", run(["systemctl", "--user", "show", "keporkak.service", "--property=ExecStart", "--value"]) or "")
        if launcher and not Path(launcher.group(1)).exists():
            report.todo(item, f"its launcher {launcher.group(1)} is not there: just install (office/README.md §3)")
        else:
            report.ok(item, f"loaded; it starts {launcher.group(1)}" if launcher else "loaded")
    # S4.26 (Amendment 104): the swap's helper, a oneshot office.swap starts — never enabled, only there.
    swap = "systemd user service keporkak-swap.service"
    if run(["systemctl", "--user", "show", "keporkak-swap.service", "--property=LoadState", "--value"]) == "loaded":
        report.ok(swap, "loaded; office.swap starts it")
    else:
        report.todo(swap, "just install (office/README.md §3): office.swap cannot swap to the daemon office.build kept")
    if run(["loginctl", "show-user", user, "--property=Linger", "--value"]) == "yes":
        report.ok(f"lingering for {user}")
    else:
        report.todo(f"lingering for {user}", f"sudo loginctl enable-linger {user}")


def check_board(report, office, tries=20, wait=0.5, daemon_down=False):
    """S4.4 T8 (contracts.md §13, Amendment 117): the board answers on the office's listen.board, and its page shows the log's
    seq as `kp status` read it, or a later one — no older than the log. It reads the page and `kp status` only. Without a kp on
    PATH it says nothing: the kp item is to do already. S4.34 (Amendment 121, D-318): told the daemon is down — the swap's
    helper runs the check between the daemon's end and its start — the item is later, the daemon's start after the swap."""
    item = "the board answers, its page no older than the log"
    if daemon_down:
        report.later(item, "the daemon's start after the swap", "— the daemon is down while the swap's helper runs; it serves the board once started")
        return
    if shutil.which("kp") is None:
        return
    status = query(["kp", "status"])
    head = next((re.search(r"log at seq (\d+)", line) for line in status or [] if "log at seq" in line), None)
    if head is None:
        report.todo(item, "kp status does not answer: just run (office/README.md §3)")
        return
    said = next((line for line in status if line.startswith("board: ")), "board: kp status says nothing of it")
    listen = (office.get("listen") or {}).get("board")
    if not said.startswith("board: served on") or not listen:
        report.todo(item, f"{said} — see office/README.md, the board")
        return
    shown = None
    for attempt in range(tries):
        try:
            with urllib.request.urlopen(f"http://{listen}/", timeout=10) as answer:
                found = re.search(r'<meta name="kp-seq" content="(\d+)">', answer.read().decode("utf-8", "replace"))
                shown = int(found.group(1)) if found else None
        except (OSError, ValueError):
            shown = None
        if shown is not None and shown >= int(head.group(1)):
            report.ok(item, f"http://{listen}/ shows the log at seq {shown}; kp status read seq {head.group(1)}")
            return
        if attempt + 1 < tries:
            time.sleep(wait)
    report.todo(item, f"http://{listen}/ " + ("does not answer" if shown is None else f"shows seq {shown}, the log is at seq {head.group(1)}") +
                " — the daemon's journal says why (just logs); office/README.md, the board")


def check_vendor_configuration(report, office):
    """What S2.2's probe showed (contracts.md §10, §12): a seat's Claude Code, given its config home, reads nothing of
    the office user's ~/.claude or ~/.claude.json — only the home, where Claude Code also keeps its own global file,
    .claude.json. So nothing of the office user's configuration reaches a seat while the seats' root is not ~/.claude
    or inside it, and no home's .claude.json names an MCP server. Reads only; a home is never edited here."""
    item = "no vendor global configuration reachable from a seat's config home"
    written = office["roots"]["seats"]
    seats, vendor = home(written).resolve(), home("~/.claude").resolve()
    if seats == vendor or vendor in seats.parents:
        report.todo(item, f"roots.seats {written} is ~/.claude or inside it: name a folder outside it in pool/offices.yaml")
        return
    named = []
    for file in sorted(seats.glob("*/.claude.json")) if seats.is_dir() else []:
        data = read_json(file) or {}
        servers = list(data.get("mcpServers") or {}) + [name for project in (data.get("projects") or {}).values() for name in ((project or {}).get("mcpServers") or {})]
        if servers:
            named.append(f"{written}/{file.parent.name}/.claude.json names {', '.join(servers)}")
    if named:
        report.todo(item, "; ".join(named) + " — remove them: a seat's home is built at every start, never edited by hand (office/README.md)")
    else:
        report.ok(item, f"a seat reads its config home under {written}, not ~/.claude (S2.2's probe); no home names an MCP server")


def netrc_names(text):
    """The machines a netrc file names, lower case, and whether it has a `default` entry — read by the names only: the value
    of a `login`, a `password` or an `account`, and a macro's body, are passed over and kept nowhere. A name may be quoted,
    as curl reads it."""
    tokens = list(re.finditer(r'"(?:[^"\\\n]|\\.)*"|\S+', text))
    names, default, at = [], False, 0
    while at < len(tokens):
        word = tokens[at].group()
        if word == "machine" and at + 1 < len(tokens):
            names.append(tokens[at + 1].group().strip('"').lower())
            at += 2
        elif word == "default":
            default, at = True, at + 1
        elif word in ("login", "password", "account"):
            at += 2
        elif word == "macdef":
            # A macro's body runs to the first empty line after its name's line.
            end = text.find("\n\n", tokens[min(at + 1, len(tokens) - 1)].end())
            at = len(tokens) if end < 0 else next((n for n in range(at + 1, len(tokens)) if tokens[n].start() > end), len(tokens))
        else:
            at += 1
    return names, default


def check_netrc(report):
    """Amendment 47 (contracts.md §4.4, §12): a seat runs as the office user, with that user's HOME (D-115), and git reads
    $HOME/.netrc for every https request before it asks the seat's credential helper — nothing in a seat's environment turns
    that off. So the office user's ~/.netrc names no github.com machine, and has no default entry, which git takes for any
    machine. Read by the machines' names only; no login or password is printed. Of a ~/.netrc that names neither — or of
    none — nothing is said."""
    try:
        text = home("~/.netrc").read_text(errors="replace")
    except OSError:
        return
    names, default = netrc_names(text)
    why = "remove that entry: a seat's git would read it before the seat's helper, and act as you (office/README.md §6)"
    if "github.com" in names:
        report.todo("no github.com in ~/.netrc", f"~/.netrc names the machine github.com — {why}")
    elif default:
        report.todo("no github.com in ~/.netrc", f"~/.netrc has a default entry, which git takes for github.com — {why}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--pool", type=Path, default=ROOT / "pool")
    parser.add_argument("--adapter", type=Path, default=ROOT / "office/adapter", help="the adapter's folder: its lockfile and node_modules")
    parser.add_argument("--office", default=socket.gethostname().split(".")[0])
    parser.add_argument("--homes", type=Path, help="read the homes built in this folder instead of building them")
    parser.add_argument("--sudoers", type=Path, default=Path("/etc/sudoers.d"), help="the folder sudo reads its drop-ins from")
    parser.add_argument("--fake-classpath", type=Path, help="the fake agent's classpath file, instead of having Gradle write it (S4.29)")
    parser.add_argument("--daemon", type=Path, help="an installed kp-daemon's folder, whose lib/ gives a seat's fence, instead of building this checkout's (S4.32)")
    parser.add_argument("--daemon-down", action="store_true",
                        help="the daemon is down — the swap's helper runs the check between its end and its start: what needs it is later (S4.34)")
    args = parser.parse_args()
    try:
        roster = yaml.load((args.pool / "roster.yaml").read_text(), Loader=PoolLoader)
        office = yaml.load((args.pool / "offices.yaml").read_text(), Loader=PoolLoader)["offices"][args.office]
    except (OSError, KeyError, TypeError, yaml.YAMLError) as error:
        print(f"office check: cannot read office '{args.office}' from {args.pool} ({error}); run `just rules`, or pass --office", file=sys.stderr)
        return 2
    report = Report()
    check_runtimes(report, roster, args.adapter)
    check_claude(report)
    check_tools(report)
    check_seat_side(report, args.office, office)
    check_roots(report, office)
    check_project(report, office)
    check_secrets(report, office)
    check_kp(report, office)
    check_sudo_rule(report, args.sudoers, office["user"])
    check_seat_permissions(report, args.homes)
    check_qa_writes(report, office)
    check_kp_cred(report, office)
    check_links(report, office)
    check_live_targets(report, args.office, office)
    check_gitops(report, args.office, office)
    check_keep_runs(report, args.office, office)
    check_fence(report, args.office, office, args.fake_classpath, args.daemon)
    check_service(report, office)
    check_board(report, office, daemon_down=args.daemon_down)
    check_vendor_configuration(report, office)
    check_netrc(report)
    print("\n".join(report.lines))
    counts = report.counts
    print(f"RESULT: {'NOT READY' if counts['to do'] else 'READY'} — {counts['to do']} to do, {counts['later']} later, {counts['ok']} ok")
    return 1 if counts["to do"] else 0


if __name__ == "__main__":
    sys.exit(main())
