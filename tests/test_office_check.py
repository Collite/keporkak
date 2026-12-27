"""The office check's other paths, on the same fake machine as the S0.3 specs — for the next developer."""
import importlib.util
import json
import os
from pathlib import Path
import shutil
import stat as stat_module
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[1]
_spec = importlib.util.spec_from_file_location("office_specs", Path(__file__).with_name("test_s0_3_the_office.py"))
_specs = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_specs)
FakeMachine, USER, ADAPTER, PIN, SIDE_CHANNELS = _specs.FakeMachine, _specs.USER, _specs.ADAPTER, _specs.PIN, _specs.SIDE_CHANNELS


_check = importlib.util.spec_from_file_location("office_check", ROOT / "scripts/office-check.py")
office_check = importlib.util.module_from_spec(_check)
_check.loader.exec_module(office_check)
# The file the root step installs as kp (KP S5.15 T7): this machine's linked program when the checkout has built it.
KP_SOURCE = next((path for path in [office_check.kp_linked()] if path is not None and path.is_file()), ROOT / "scripts/kp")
TEMPLATE = ROOT / "office/sudoers.d/zz-keporkak-kp"
CLUSTER = "kube" + "ctl"
SECRET = "a-made-up-credential-the-check-never-prints"
# A made-up kubeconfig: no test reads or copies the office's own (S4.1, Amendment 85).
KUBECONFIG = "apiVersion: v1\nkind: Config\ncontexts:\n- name: {context}\n  context: {{cluster: c, user: u}}\nusers:\n- name: u\n  user: {{token: " + SECRET + "}}\n"


def installed(folder):
    """The drop-in as Bora installs it: the template's bytes; its owner and mode are root's, which only root can make
    them — the check reads them through os.stat, so they are given there."""
    (folder / "zz-keporkak-kp").write_bytes(TEMPLATE.read_bytes())


def sudo_rule_line(folder):
    """The office check's line for the sudo rule, with the drop-in in [folder] read as root:root 0440."""
    real = os.stat
    def stat(path, *args, **kwargs):
        info = real(path, *args, **kwargs)
        if os.fspath(path) == os.fspath(folder / "zz-keporkak-kp"):
            return os.stat_result((stat_module.S_IFREG | 0o440, info.st_ino, info.st_dev, info.st_nlink, 0, 0, info.st_size, info.st_atime, info.st_mtime, info.st_ctime))
        return info
    report = office_check.Report()
    with mock.patch("os.stat", stat):
        office_check.check_sudo_rule(report, folder, USER)
    return report.lines[0]


class OfficeCheckTests(unittest.TestCase):
    def setUp(self):
        self.machine = FakeMachine(self, roots=["worktrees", "scratch", "seats", "secrets"], linger="yes")
        self.secrets = self.machine.home / ".config/keporkak/secrets"
        self.secrets.chmod(0o700)
        self.machine.install_adapter()
        self.machine.put_token()

    def lines(self):
        return self.machine.office_check().stdout.splitlines()

    def test_a_machine_where_bora_did_his_steps_but_roots_lacks_only_those(self):
        self.machine.stub("systemctl", "echo loaded")
        result = self.machine.office_check()
        self.assertEqual(result.returncode, 1, result.stdout)
        self.assertEqual([line.split(":")[0] for line in result.stdout.splitlines() if line.startswith("to do")],
                         [f"to do  kp root-owned and not writable by {USER}", "to do  sudo asks every time for kp"])

    def test_every_home_whose_compiled_permissions_deny_kp_and_sudo_by_a_border_is_ok(self):
        self.machine.put_home("reviewer-keporkak", SIDE_CHANNELS)
        self.assertIn(f"ok     seats' permissions deny kp and sudo: 2 homes read from {self.machine.homes}; each denies `kp approve 1` and `sudo kp approve 1`, by border side-channels", self.lines())

    def test_a_home_that_lets_kp_or_sudo_through_is_to_do(self):
        self.machine.put_home("deputy-keporkak", {**SIDE_CHANNELS, "rules": [{**SIDE_CHANNELS["rules"][0], "command": "(^|[;&|(])\\s*kp(\\s|$)"}]})
        self.assertIn("to do  seats' permissions deny kp and sudo: deputy-keporkak does not deny `sudo kp approve 1` by a border"
                      " — a persona's deny: or the packaging data changes through a stage (office/README.md §5)", self.lines())

    def test_a_home_whose_permissions_the_hook_cannot_read_is_to_do_though_the_hook_denies(self):
        self.machine.put_home("pool-keporkak", "{not json")
        self.assertIn("to do  seats' permissions deny kp and sudo: pool-keporkak does not deny `kp approve 1` by a border; pool-keporkak does not deny `sudo kp approve 1` by a border"
                      " — a persona's deny: or the packaging data changes through a stage (office/README.md §5)", self.lines())

    def test_no_home_to_read_is_to_do(self):
        empty = self.machine.base / "no-homes"
        empty.mkdir()
        self.machine.homes = empty
        self.assertIn(f"to do  seats' permissions deny kp and sudo: no home's permissions.json to read in {empty} — a home is built by kp-driver (office/README.md §5)", self.lines())

    def test_a_secrets_root_open_to_others_is_to_do(self):
        self.secrets.chmod(0o755)
        self.assertIn("to do  root secrets ~/.config/keporkak/secrets: chmod 0700 ~/.config/keporkak/secrets", self.lines())

    def test_a_missing_project_checkout_or_effort_folder_is_to_do(self):
        project = self.machine.home / _specs.PROJECT
        (project / "toy").rmdir()
        self.assertIn("to do  project folder TOY ~/Dev/keporkak/project/toy: git -C ~/Dev/keporkak/project pull --ff-only", self.lines())
        (project / ".git").rmdir()
        lines = self.lines()
        self.assertIn("to do  project checkout ~/Dev/keporkak/project: clone the project repository to ~/Dev/keporkak/project (docs/profiles/ names it)", lines)
        self.assertFalse(any(line.startswith(("ok     project folder", "to do  project folder")) for line in lines))

    def test_a_token_in_place_is_ok_and_one_open_to_others_on_two_lines_or_missing_is_to_do(self):
        token = self.secrets / "claude-token"
        self.assertIn("ok     secret claude-token", self.lines())
        token.chmod(0o644)
        self.assertIn("to do  secret claude-token: chmod 0600 ~/.config/keporkak/secrets/claude-token", self.lines())
        token.chmod(0o600)
        token.write_text("not a real\ntoken\n")
        self.assertIn("to do  secret claude-token: it holds 2 lines, not one; claude setup-token, then: install -m 0600 /dev/stdin ~/.config/keporkak/secrets/claude-token (office/README.md)", self.lines())
        token.unlink()
        self.assertIn("to do  secret claude-token: claude setup-token, then: install -m 0600 /dev/stdin ~/.config/keporkak/secrets/claude-token (office/README.md)", self.lines())

    def test_the_adapter_installed_at_the_pin_is_ok_and_at_another_version_is_to_do(self):
        self.assertIn(f"ok     Claude adapter {ADAPTER}: {PIN}, as the roster and the lockfile name; it bundles Claude Code 2.1.322", self.lines())
        self.machine.install_adapter("0.0.1")
        self.assertIn(f"to do  Claude adapter {ADAPTER}: installed 0.0.1, the roster and the lockfile name {PIN}: just adapter", self.lines())

    def test_a_roster_and_a_lockfile_that_name_different_adapter_versions_is_to_do(self):
        roster = self.machine.pool / "roster.yaml"
        roster.write_text(roster.read_text().replace(f'adapter_version: "{PIN}"', 'adapter_version: "0.0.1"'))
        self.assertIn(f"to do  Claude adapter {ADAPTER}: pool/roster.yaml names 0.0.1 and office/adapter/package-lock.json {PIN}: correct the repository so they name one version (contracts.md §9)", self.lines())

    def test_a_missing_claude_cli_is_to_do(self):
        (self.machine.bin / "claude").unlink()
        self.assertIn("to do  Claude CLI: curl -fsSL https://claude.ai/install.sh | bash", self.lines())

    def test_a_jdk_other_than_21_is_to_do(self):
        self.machine.stub("java", "echo 'openjdk version \"17.0.9\" 2023-10-17' >&2")
        self.assertIn('to do  JDK 21: found openjdk version "17.0.9" 2023-10-17; mise use -g java@temurin-21', self.lines())

    def test_a_missing_tool_is_to_do_with_its_install_command(self):
        (self.machine.bin / "jq").unlink()
        self.assertIn("to do  jq: sudo apt install jq", self.lines())

    def test_an_office_without_timeout_is_to_do(self):
        # S4.26 T7 (#147): without `timeout` the seats' hook denies every write — the office check says so, and what to type.
        # (A seat's side ends in the system's folders, where the machine's own is found: only the office's side is faked here.)
        (self.machine.bin / "timeout").unlink()
        self.assertIn("to do  timeout: sudo apt install coreutils", self.lines())

    def test_a_seat_home_whose_claude_json_names_an_mcp_server_is_to_do(self):
        seat = self.machine.home / ".local/share/keporkak/seats/coder-1"
        seat.mkdir(parents=True)
        (seat / ".claude.json").write_text('{"userID": "x", "projects": {"/wt": {"mcpServers": {"slack": {}}}}, "mcpServers": {"poison": {"type": "http"}}}')
        self.assertIn("to do  no vendor global configuration reachable from a seat's config home: ~/.local/share/keporkak/seats/coder-1/.claude.json names poison, slack"
                      " — remove them: a seat's home is built at every start, never edited by hand (office/README.md)", self.lines())
        (seat / ".claude.json").write_text('{"userID": "x", "projects": {"/wt": {"mcpServers": {}}}}')
        self.assertIn("ok     no vendor global configuration reachable from a seat's config home: a seat reads its config home under ~/.local/share/keporkak/seats,"
                      " not ~/.claude (S2.2's probe); no home names an MCP server", self.lines())

    def test_a_seats_root_inside_the_office_users_claude_folder_is_to_do(self):
        offices = self.machine.pool / "offices.yaml"
        offices.write_text(offices.read_text().replace("seats: ~/.local/share/keporkak/seats", "seats: ~/.claude/seats"))
        (self.machine.home / ".claude/seats").mkdir(parents=True)
        self.assertIn("to do  no vendor global configuration reachable from a seat's config home: roots.seats ~/.claude/seats is ~/.claude or inside it:"
                      " name a folder outside it in pool/offices.yaml", self.lines())

    def test_no_kp_on_path_is_to_do_with_just_install_and_the_sudo_step(self):
        line = next(line for line in self.lines() if line.startswith("to do  kp root-owned"))
        self.assertEqual(line, f"to do  kp root-owned and not writable by {USER}: no kp on PATH: just install, then sudo install -o root -g root -m 0755 {KP_SOURCE} /usr/local/bin/kp (office/README.md §3)")

    def test_a_kp_elsewhere_than_where_the_sudo_rule_names_it_is_to_do(self):
        self.machine.stub("kp", "exit 0")
        line = next(line for line in self.lines() if line.startswith("to do  kp root-owned"))
        self.assertEqual(line, f"to do  kp root-owned and not writable by {USER}: the kp on PATH is {self.machine.bin}/kp, not /usr/local/bin/kp, where the sudo rule names it:"
                               f" sudo install -o root -g root -m 0755 {KP_SOURCE} /usr/local/bin/kp, and keep it the only kp on PATH")

    def test_a_sudo_drop_in_that_is_not_roots_not_0440_not_the_templates_or_not_last_is_to_do(self):
        drop_in = self.machine.sudoers / "zz-keporkak-kp"
        drop_in.write_text("bora ALL=(root) NOPASSWD: /usr/local/bin/kp\n")
        drop_in.chmod(0o644)
        (self.machine.sudoers / "zzz-later").write_text("")
        (self.machine.sudoers / "zzz-skipped.bak").write_text("")
        line = next(line for line in self.lines() if line.startswith("to do  sudo asks"))
        self.assertEqual(line, f"to do  sudo asks every time for kp: {drop_in}: it is not root:root's; its mode is 0644, not 0440; it is not the size of the template;"
                               f" zzz-later sorts after it — sudo visudo -cf {ROOT}/office/sudoers.d/zz-keporkak-kp && sudo install -o root -g root -m 0440"
                               f" {ROOT}/office/sudoers.d/zz-keporkak-kp {drop_in} (office/README.md §2);"
                               f" {self.machine.sudoers}/zzz-later is a rule sudo reads that only sudo can read — it may say NOPASSWD for {USER}, which D-43 forbids:"
                               f" sudo cat {self.machine.sudoers}/zzz-later, and sudo rm it if it does (office/README.md §2)")

    def test_a_drop_in_in_place_beside_another_rule_sudo_reads_is_not_ok_and_alone_it_is(self):
        """review-014 B1: with the drop-in installed as it must be — root's, 0440, the template's size, sorting last — a
        NOPASSWD rule beside it (Panda's 90-bora-nopasswd) still lets anything running as the office user, a seat
        among them, run `sudo sh -c 'kp …'` without a password. Its content needs sudo to read, so the check cannot
        tell it from a harmless rule: any rule sudo reads but the drop-in and sudo's own README is to do (D-43)."""
        folder = self.machine.sudoers
        installed(folder)
        (folder / "90-bora-nopasswd").write_text("bora ALL=(ALL) NOPASSWD: ALL\n")
        beside = sudo_rule_line(folder)
        (folder / "90-bora-nopasswd").unlink()
        alone = sudo_rule_line(folder)

        self.assertEqual(beside, f"to do  sudo asks every time for kp: {folder}/90-bora-nopasswd is a rule sudo reads that only sudo can read — it may say NOPASSWD"
                                 f" for {USER}, which D-43 forbids: sudo cat {folder}/90-bora-nopasswd, and sudo rm it if it does (office/README.md §2)")
        self.assertEqual(alone, f"ok     sudo asks every time for kp: {folder}/zz-keporkak-kp: root:root, 0440, sorts last, the size of office/sudoers.d/zz-keporkak-kp;"
                                f" no other rule beside sudo's README (their content, and /etc/sudoers, need sudo to read: sudo -l, office/README.md §2)")

    def test_a_kp_and_a_drop_in_installed_as_bora_installs_them_are_ok(self):
        """Issue #29: the office check's ok for kp and for the sudo rule, both reached. Only root can make a file
        root's or keep the office user from writing it; the check reads that through os.stat and os.access, so it is
        given there — for the kp the sudo rule names, here a copy of scripts/kp, and for the installed drop-in."""
        folder = self.machine.sudoers
        installed(folder)
        kp = Path(os.path.realpath(self.machine.home)) / "usr/local/bin/kp"
        kp.parent.mkdir(parents=True)
        kp.write_bytes((ROOT / "scripts/kp").read_bytes())
        roots = {os.fspath(kp): 0o755, os.fspath(folder / "zz-keporkak-kp"): 0o440}
        real_stat, real_access = os.stat, os.access
        def stat(path, *args, **kwargs):
            info = real_stat(path, *args, **kwargs)
            mode = roots.get(os.fspath(path))
            if mode is None:
                return info
            return os.stat_result((stat_module.S_IFREG | mode, info.st_ino, info.st_dev, info.st_nlink, 0, 0, info.st_size, info.st_atime, info.st_mtime, info.st_ctime))
        def access(path, mode, *args, **kwargs):
            if mode == os.W_OK and os.fspath(path) in (os.fspath(kp), os.fspath(kp.parent)):
                return False
            return real_access(path, mode, *args, **kwargs)
        report = office_check.Report()
        with mock.patch("os.stat", stat), mock.patch("os.access", access), mock.patch.object(office_check, "KP_TARGET", os.fspath(kp)), \
                mock.patch("shutil.which", lambda name, *args, **kwargs: os.fspath(kp) if name == "kp" else None):
            office_check.check_kp(report, {"user": USER})
            office_check.check_sudo_rule(report, folder, USER)

        self.assertEqual(report.lines, [
            f"ok     kp root-owned and not writable by {USER}: {kp}: scripts/kp, the Python client",
            f"ok     sudo asks every time for kp: {folder}/zz-keporkak-kp: root:root, 0440, sorts last, the size of office/sudoers.d/zz-keporkak-kp;"
            f" no other rule beside sudo's README (their content, and /etc/sudoers, need sudo to read: sudo -l, office/README.md §2)",
        ])

    def test_kp_is_either_client_by_content_and_the_line_says_which(self):
        """KP S5.15 T7: a checkout with a fake linked program for linuxX64 (a script that answers --client); the installed kp
        read by content — scripts/kp, the linked program, or neither — and the step naming the linked program once built."""
        root = Path(tempfile.mkdtemp(dir=ROOT / "build"))
        self.addCleanup(shutil.rmtree, root)
        (root / "scripts").mkdir()
        (root / "scripts/kp").write_bytes((ROOT / "scripts/kp").read_bytes())
        linked = root / "kp-cli/build/bin/linuxX64/releaseExecutable/kp.kexe"
        installed_kp = root / "usr/local/bin/kp"
        installed_kp.parent.mkdir(parents=True)

        def line(content, built):
            if built:
                linked.parent.mkdir(parents=True, exist_ok=True)
                linked.write_text("#!/bin/sh\necho kp-cli 1 linuxX64\n")
                linked.chmod(0o755)
            elif linked.exists():
                linked.unlink()
            installed_kp.write_bytes(content() if callable(content) else content)
            installed_kp.chmod(0o755)
            real_stat, real_access = os.stat, os.access
            def stat(path, *args, **kwargs):
                info = real_stat(path, *args, **kwargs)
                if os.fspath(path) != os.fspath(installed_kp):
                    return info
                return os.stat_result((stat_module.S_IFREG | 0o755, info.st_ino, info.st_dev, info.st_nlink, 0, 0, info.st_size, info.st_atime, info.st_mtime, info.st_ctime))
            def access(path, mode, *args, **kwargs):
                if mode == os.W_OK and os.fspath(path) in (os.fspath(installed_kp), os.fspath(installed_kp.parent)):
                    return False
                return real_access(path, mode, *args, **kwargs)
            report = office_check.Report()
            with mock.patch("os.stat", stat), mock.patch("os.access", access), mock.patch.object(office_check, "KP_TARGET", os.fspath(installed_kp)), \
                    mock.patch("shutil.which", lambda name, *args, **kwargs: os.fspath(installed_kp) if name == "kp" else None):
                office_check.check_kp(report, {"user": USER}, root=root, host=("Linux", "x86_64"))
            return report.lines[0]

        item = f"kp root-owned and not writable by {USER}"
        self.assertEqual(line((ROOT / "scripts/kp").read_bytes(), built=False), f"ok     {item}: {installed_kp}: scripts/kp, the Python client")
        self.assertEqual(line((ROOT / "scripts/kp").read_bytes(), built=True), f"ok     {item}: {installed_kp}: scripts/kp, the Python client")
        self.assertEqual(line(lambda: linked.read_bytes(), built=True), f"ok     {item}: {installed_kp}: the linked program, kp-cli 1 linuxX64")
        self.assertEqual(line(b"something else", built=True), f"to do  {item}: {installed_kp} is neither this checkout's scripts/kp nor its linked kp-cli:"
                                                             f" sudo install -o root -g root -m 0755 {linked} {installed_kp}")
        self.assertEqual(line(b"something else", built=False), f"to do  {item}: {installed_kp} is neither this checkout's scripts/kp nor its linked kp-cli:"
                                                              f" sudo install -o root -g root -m 0755 {root}/scripts/kp {installed_kp}")

    def test_a_loaded_service_whose_launcher_is_gone_is_to_do_and_one_whose_launcher_is_there_is_ok(self):
        self.machine.stub("systemctl", 'case "$*" in *ExecStart*) echo "{ path=/nowhere/kp-daemon ; argv[]=/nowhere/kp-daemon run ; ignore_errors=no }";; *) echo loaded;; esac')
        self.assertIn("to do  systemd user service keporkak.service: its launcher /nowhere/kp-daemon is not there: just install (office/README.md §3)", self.lines())
        launcher = self.machine.base / "kp-daemon"
        launcher.write_text("")
        self.machine.stub("systemctl", f'case "$*" in *ExecStart*) echo "{{ path={launcher} ; argv[]={launcher} run ; ignore_errors=no }}";; *) echo loaded;; esac')
        self.assertIn(f"ok     systemd user service keporkak.service: loaded; it starts {launcher}", self.lines())

    def test_the_office_checks_build_of_the_homes_leaves_nothing_behind(self):
        """Issue #24: without --homes the check builds every persona's home with kp-driver's builder, in a temporary folder
        it removes; the machine is as it was, and so is the temporary folder (the checkout's build/ is Gradle's)."""
        java_home = next(line.split("=", 1)[1].strip() for line in subprocess.run(["java", "-XshowSettings:properties", "-version"], text=True, capture_output=True).stderr.splitlines() if "java.home =" in line)
        (self.machine.bin / "java").unlink()
        temporary = self.machine.base / "tmp"
        temporary.mkdir()
        before = self.machine.snapshot()
        environment = {"HOME": str(self.machine.home), "PATH": f"{self.machine.bin}:{java_home}/bin:/usr/bin:/bin", "LANG": "C.UTF-8", "TMPDIR": str(temporary),
                       "JAVA_HOME": java_home, "GRADLE_USER_HOME": os.environ.get("GRADLE_USER_HOME") or str(Path.home() / ".gradle")}
        result = subprocess.run([sys.executable, str(ROOT / "scripts/office-check.py"), "--pool", str(self.machine.pool), "--adapter", str(self.machine.adapter),
                                 "--office", "panda", "--sudoers", str(self.machine.sudoers)], cwd=ROOT, env=environment, text=True, capture_output=True, timeout=900)
        line = next(line for line in result.stdout.splitlines() if "seats' permissions deny kp and sudo" in line)
        self.assertTrue(line.startswith("ok     seats' permissions deny kp and sudo: "), line)
        self.assertIn("homes built from this checkout's personas and profiles", line)
        self.assertEqual(list(temporary.iterdir()), [])
        # The temporary folder's own time moves: a folder was made in it and removed. Nothing else on the machine moves.
        after = self.machine.snapshot()
        changed = {path for path in set(before) | set(after) if before.get(path) != after.get(path)}
        self.assertEqual(changed, {"tmp"})

    def test_a_loaded_service_is_ok(self):
        self.machine.stub("systemctl", "echo loaded")
        self.assertIn("ok     systemd user service keporkak.service: loaded", self.lines())

    def test_the_swaps_unit_is_ok_when_loaded_and_to_do_when_not(self):
        # S4.26 T5 (Amendment 104): office.swap starts keporkak-swap.service; `just install` writes it beside the daemon's.
        self.machine.stub("systemctl", "echo loaded")
        self.assertIn("ok     systemd user service keporkak-swap.service: loaded; office.swap starts it", self.lines())
        self.machine.stub("systemctl", 'case "$*" in *keporkak-swap*) echo not-found;; *) echo loaded;; esac')
        self.assertIn("to do  systemd user service keporkak-swap.service: just install (office/README.md §3): office.swap cannot swap to the daemon office.build kept", self.lines())

    # S4.1 T8 (contracts.md §9, §12, Amendment 85): the QA seat's cluster tool and its kubeconfig.
    def kubeconfig(self, text=None, mode=0o600):
        """The office names ~/kube/live.yaml as qa.kubeconfig; with [text], the file is there, in [mode]."""
        offices = self.machine.pool / "offices.yaml"
        panda = offices.read_text().split("  dsk:")[0]
        if "kubeconfig: ~/kube/live.yaml" not in panda:
            self.assertEqual(panda.count("qa: {vendor: claude}"), 1)
            offices.write_text(offices.read_text().replace("qa: {vendor: claude}", "qa: {vendor: claude, kubeconfig: ~/kube/live.yaml}", 1))
        if text is not None:
            path = self.machine.home / "kube/live.yaml"
            path.parent.mkdir(exist_ok=True)
            path.write_text(text)
            path.chmod(mode)

    def qa_lines(self):
        return [line for line in self.lines() if line.split(":")[0].endswith(("qa kubeconfig ~/kube/live.yaml", "qa kubeconfig", CLUSTER + " from a seat's side"))]

    def test_the_cluster_tool_is_asked_its_client_version_from_a_seats_side_and_nothing_else(self):
        record = self.machine.base / "cluster-calls"
        self.machine.stub(CLUSTER, f"echo \"$@\" >> '{record}'; echo 'Client Version: v1.34.1'")
        self.kubeconfig(KUBECONFIG.format(context="bp-dsk"))
        self.assertIn(f"ok     {CLUSTER} from a seat's side: Client Version: v1.34.1", self.lines())
        self.assertEqual(set(record.read_text().splitlines()), {"version --client"})
        # A tool a seat cannot run: the stub fails — a host with one of its own in a system folder (CI's) does not reach it first.
        self.machine.stub(CLUSTER, "exit 1")
        self.assertTrue(any(line.startswith(f"to do  {CLUSTER} from a seat's side: a seat does not find {CLUSTER} on its PATH") for line in self.lines()))

    def test_a_kubeconfig_there_the_users_alone_naming_each_live_target_is_ok_and_its_content_is_never_printed(self):
        self.kubeconfig(KUBECONFIG.format(context="bp-dsk"))
        output = self.machine.office_check().stdout
        self.assertIn("ok     qa kubeconfig ~/kube/live.yaml: the office user's alone; names the context bp-dsk", output.splitlines())
        self.assertNotIn(SECRET, output)

    def test_a_kubeconfig_missing_open_to_others_without_the_targets_context_or_unreadable_is_to_do(self):
        self.kubeconfig()
        make = f"mkdir -p ~/kube && (umask 077; {CLUSTER} config view --minify --flatten --context bp-dsk > ~/kube/live.yaml) (office/README.md §9)"
        self.assertIn(f"to do  qa kubeconfig ~/kube/live.yaml: it is not there: {make}", self.lines())
        self.kubeconfig(KUBECONFIG.format(context="bp-dsk"), mode=0o640)
        self.assertIn("to do  qa kubeconfig ~/kube/live.yaml: it is not the office user's alone to read: chmod 0600 ~/kube/live.yaml", self.lines())
        self.kubeconfig(KUBECONFIG.format(context="other"))
        output = self.machine.office_check().stdout
        self.assertIn(f"to do  qa kubeconfig ~/kube/live.yaml: it names no context bp-dsk, as each live target must be named: {make}", output.splitlines())
        self.assertNotIn(SECRET, output)
        self.kubeconfig(f"token: {SECRET}\n  : [unclosed\n")
        output = self.machine.office_check().stdout
        self.assertIn(f"to do  qa kubeconfig ~/kube/live.yaml: it is no kubeconfig this check can read: {make}", output.splitlines())
        self.assertNotIn(SECRET, output)

    def test_an_office_that_stands_a_qa_seat_and_names_no_kubeconfig_is_to_do(self):
        offices = self.machine.pool / "offices.yaml"
        offices.write_text(offices.read_text().replace("    watch: {every: 30s, origin_every: 2m}\n  dsk:", "    watch: {every: 30s, origin_every: 2m}\n    standing:\n      - {seat: qa-1, role: qa}\n  dsk:", 1))
        self.assertIn("to do  qa kubeconfig: the office stands a QA seat and names no qa.kubeconfig: name it in pool/offices.yaml (contracts.md §9, Amendment 85)", self.lines())

    # S4.22 T6 (contracts.md §2.2 "For S4.22", Amendment 93): what a standing QA seat's home leaves writable in the project.
    def qa_home(self, *globs):
        """Panda stands qa-1; with [globs], its home in the seats' root, its `writable` compiled from them as kp-driver's
        Packaging.globs compiles them — `~` the fake home — beside its scratch."""
        offices = self.machine.pool / "offices.yaml"
        if "{seat: qa-1, role: qa}" not in offices.read_text().split("  dsk:")[0]:
            offices.write_text(offices.read_text().replace("    watch: {every: 30s, origin_every: 2m}\n  dsk:", "    watch: {every: 30s, origin_every: 2m}\n    standing:\n      - {seat: qa-1, role: qa}\n  dsk:", 1))
        if not globs:
            return
        def pattern(glob):
            out, i = "", 0
            while i < len(glob):
                if glob.startswith("**", i):
                    out, i = out + ".*", i + 2
                elif glob[i] == "*":
                    out, i = out + "[^/]*", i + 1
                else:
                    out, i = out + ("\\" + glob[i] if glob[i] in "\\^$.|?*+()[]{}" else glob[i]), i + 1
            return out
        whole = [str(self.machine.home / "Dev/_scratch/seats") + "/**"] + [glob.replace("~", str(self.machine.home), 1) for glob in globs]
        seat = self.machine.home / ".local/share/keporkak/seats/qa-1"
        seat.mkdir(parents=True, exist_ok=True)
        (seat / "permissions.json").write_text(json.dumps({"version": 1, "writable": "^(" + "|".join(map(pattern, whole)) + ")$", "rules": []}))

    def qa_writes(self):
        return [line for line in self.lines() if "qa-1 writes in the project" in line]

    def test_a_qa_seats_home_that_leaves_fixtures_of_the_efforts_folders_writable_is_ok_and_names_the_globs(self):
        self.qa_home("~/Dev/keporkak/project/fixtures/**", "~/Dev/keporkak/project/toy/fixtures/**")
        self.assertEqual(self.qa_writes(), ["ok     qa-1 writes in the project: ~/Dev/keporkak/project/fixtures/**, ~/Dev/keporkak/project/toy/fixtures/**"])

    def test_a_qa_seats_home_that_leaves_more_writable_in_the_project_is_to_do_naming_what_is_more(self):
        then = " — just install, then the seat's next re-seat builds its home again (office/README.md §9)"
        for more in ("~/Dev/keporkak/project/STATUS.md", "~/Dev/keporkak/project/tasks-p*-s*-*.md", "~/Dev/keporkak/project/**",
                     "~/Dev/keporkak/project/_closed/fixtures/**", "~/Dev/keporkak/**", "/**"):
            with self.subTest(more=more):
                self.qa_home("~/Dev/keporkak/project/fixtures/**", "~/Dev/keporkak/project/toy/fixtures/**", more)
                result = self.machine.office_check()
                self.assertIn(f"to do  qa-1 writes in the project: its home leaves more than fixtures/** of the efforts' folders writable: {more}{then}",
                              result.stdout.splitlines())
                self.assertEqual(result.returncode, 1)

    def test_a_qa_seat_with_no_home_yet_or_one_that_leaves_nothing_in_the_project_is_ok(self):
        self.qa_home()
        self.assertEqual(self.qa_writes(), ["ok     qa-1 writes in the project: no home yet — the daemon builds it at the seat's start; just office-check again after it"])
        self.qa_home("~/Dev/elsewhere/**")
        self.assertEqual(self.qa_writes(), ["ok     qa-1 writes in the project: nothing"])

    def test_an_office_that_stands_no_qa_seat_says_nothing_of_one(self):
        self.assertEqual(self.qa_writes(), [])
        self.assertEqual([line for line in self.lines() if "kp-cred" in line], [])

    # S4.3 T6 (contracts.md §12 "For S4.3", Amendment 110): kp-cred is on the QA seat's path — Keporkak's tools/.
    def test_an_office_that_stands_a_qa_seat_says_kp_cred_is_on_its_path_or_what_to_do(self):
        self.qa_home()
        self.assertIn(f"ok     kp-cred on the QA seat's path: {ROOT / 'tools' / 'kp-cred'}", self.lines())
        elsewhere = self.machine.base / "keporkak-without-kp-cred"
        (elsewhere / "tools").mkdir(parents=True)
        report = office_check.Report()
        office_check.check_kp_cred(report, {"standing": [{"seat": "qa-1", "role": "qa"}]}, elsewhere)
        self.assertEqual(report.lines, [f"to do  kp-cred on the QA seat's path: {elsewhere}/tools/kp-cred is not there, or not executable: "
                                        f"git -C {elsewhere} pull --ff-only (office/README.md, kp-cred and just as)"])

    # S4.22 T6 (D-249): an office folder reached through a link.
    def link_lines(self):
        return [line for line in self.lines() if "reached through no link" in line]

    def test_an_office_whose_folders_are_reached_through_no_link_says_nothing_of_links(self):
        self.assertEqual(self.link_lines(), [])

    def test_an_office_folder_reached_through_a_link_is_to_do_naming_where_it_leads(self):
        moved = self.machine.base / "elsewhere"
        moved.mkdir()
        for written in ("Dev/keporkak/project", ".local/share/keporkak/seats"):
            target = moved / written.replace("/", "-")
            (self.machine.home / written).rename(target)
            (self.machine.home / written).symlink_to(target)
        # The scratch root itself a link; the worktrees' root left where it is.
        (self.machine.home / "Dev/_scratch").rename(moved / "scratch")
        (self.machine.home / "Dev/_scratch").symlink_to(moved / "scratch")
        then = "and the seats' borders would deny every write: name that folder for it in pool/offices.yaml (office/README.md §9)"
        result = self.machine.office_check()
        self.assertEqual([line for line in result.stdout.splitlines() if "reached through no link" in line], [
            f"to do  project checkout ~/Dev/keporkak/project reached through no link: it leads to {moved}/Dev-keporkak-project, {then}",
            f"to do  root scratch ~/Dev/_scratch reached through no link: it leads to {moved}/scratch, {then}",
            f"to do  root seats ~/.local/share/keporkak/seats reached through no link: it leads to {moved}/.local-share-keporkak-seats, {then}",
        ])
        self.assertEqual(result.returncode, 1)

    # S4.23 T7 (#135): the fourth folder, the worktrees' root, reached through a link — and it alone.
    def test_the_worktrees_root_reached_through_a_link_is_to_do_naming_where_it_leads(self):
        moved = self.machine.base / "elsewhere"
        moved.mkdir()
        (self.machine.home / "Dev/keporkak/_wt").rename(moved / "wt")
        (self.machine.home / "Dev/keporkak/_wt").symlink_to(moved / "wt")
        result = self.machine.office_check()
        self.assertEqual([line for line in result.stdout.splitlines() if "reached through no link" in line], [
            f"to do  root worktrees ~/Dev/keporkak/_wt reached through no link: it leads to {moved}/wt, and the seats' borders would deny every write: "
            "name that folder for it in pool/offices.yaml (office/README.md §9)",
        ])
        self.assertEqual(result.returncode, 1)

    def test_an_unknown_office_is_refused_without_a_report(self):
        result = subprocess.run([sys.executable, "scripts/office-check.py", "--pool", str(self.machine.pool), "--office", "mac"], cwd=ROOT, text=True, capture_output=True)
        self.assertEqual(result.returncode, 2)
        self.assertEqual(result.stdout, "")
        self.assertIn("cannot read office 'mac'", result.stderr)


if __name__ == "__main__":
    unittest.main()
