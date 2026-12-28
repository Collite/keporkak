"""KT S3.1 T7 — `just cast-install` (KT architecture §8; KT contracts §9; the stage list's flag 9): the host's kp-cast put in
`$HOME/.local/bin/kp-cast`, then run as `cast-install --cast cast`, which writes the skills under `$HOME/.claude/skills`.

Every case runs the recipe with a `HOME` in a temporary folder of its own: nothing is written in the seat's `~/.local/bin`
or `~/.claude/skills`. The build the recipe starts is given the Gradle and Kotlin/Native caches it already has
(`GRADLE_USER_HOME`, `KONAN_DATA_DIR`), so that a fresh `HOME` does not fetch the toolchain again; and `just` and the JVM
are found first with the seat's own environment — `just_executable()`, `java.home` — since a tool manager's shims on the
PATH may read their configuration from `HOME`. The program is linked
once for the module by `just cast`; a machine with no target of its own (Linux on ARM64) skips the cases that need it,
as tests/test_kp_cli.py does.
"""
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
TARGETS = {("Linux", "x86_64"): "linuxX64", ("Darwin", "arm64"): "macosArm64"}
TARGET = TARGETS.get((platform.system(), platform.machine()))

# A SKILL.md written by hand: it has no `generated_from`, so it is not the program's (flag 5).
BORAS = "---\nname: designer\ndescription: Bora's own designer.\n---\nWritten by hand.\n"


def caches():
    """Where the build finds what it has fetched: the Gradle user home and the Kotlin/Native toolchain, as set or by default."""
    found = {}
    for name, default in (("GRADLE_USER_HOME", ".gradle"), ("KONAN_DATA_DIR", ".konan")):
        found[name] = os.environ.get(name) or str(Path(os.path.expanduser("~")) / default)
    return found


def tools():
    """The `just` and the JVM home this machine runs, found with the seat's environment: their paths, not a shim's."""
    folder = Path(tempfile.mkdtemp(prefix="kp-cast-tools-"))
    try:
        (folder / "justfile").write_text("executable := just_executable()\n")
        just = subprocess.run([shutil.which("just"), "--justfile", str(folder / "justfile"), "--evaluate", "executable"],
                              capture_output=True, text=True, check=True, timeout=60).stdout.strip()
    finally:
        shutil.rmtree(folder, True)
    settings = subprocess.run(["java", "-XshowSettings:properties", "-version"], capture_output=True, text=True, timeout=60).stderr
    java_home = next(line.split("=", 1)[1].strip() for line in settings.splitlines() if line.strip().startswith("java.home ="))
    return just, java_home


JUST, JAVA_HOME = None, None


def just_cast_install(home, path=None):
    """`just cast-install` with `HOME` at [home], no `KP_CAST`, and `path` before the PATH when given (a fake uname)."""
    global JUST, JAVA_HOME
    if JUST is None:
        JUST, JAVA_HOME = tools()
    environment = {key: value for key, value in os.environ.items() if key not in ("HOME", "KP_CAST")}
    environment.update(caches())
    environment["HOME"] = str(home)
    environment["JAVA_HOME"] = JAVA_HOME
    environment["PATH"] = ":".join(([str(path)] if path else []) + [str(Path(JUST).parent), f"{JAVA_HOME}/bin", environment["PATH"]])
    return subprocess.run([JUST, "cast-install"], cwd=ROOT, env=environment, stdin=subprocess.DEVNULL,
                          capture_output=True, text=True, timeout=900)


def tree(root):
    """Every file under [root], by its path relative to it, and its bytes."""
    return {str(path.relative_to(root)): path.read_bytes() for path in sorted(root.rglob("*")) if path.is_file()}


def expected_skills():
    """The skill folders of the checkout's cast: one per personality, craft and lens, `<kind>-<id>`, and one per title, `<id>`."""
    cast = ROOT / "cast"
    names = {f"personality-{path.stem}" for path in (cast / "personalities").glob("*.md")}
    names |= {f"craft-{path.name}" for path in (cast / "crafts").iterdir() if (path / "CRAFT.md").is_file()}
    names |= {f"lens-{path.stem}" for path in (cast / "lenses").glob("*.md")}
    names |= {path.stem for path in (cast / "titles").glob("*.md")}
    return names


class TheInstalledCast(unittest.TestCase):
    """On a machine where a target builds: the program at `.local/bin/kp-cast`, the skills under `.claude/skills`."""

    @classmethod
    def setUpClass(cls):
        if TARGET is None:
            raise unittest.SkipTest(f"no target of kp-cast builds on {platform.system()} {platform.machine()}")

    def setUp(self):
        self.home = Path(tempfile.mkdtemp(prefix="kp-cast-home-"))
        self.addCleanup(shutil.rmtree, self.home, True)
        self.program = self.home / ".local/bin/kp-cast"
        self.skills = self.home / ".claude/skills"

    def test_the_program_is_put_in_place_and_one_skill_is_written_for_each_file_of_the_four_kinds(self):
        ran = just_cast_install(self.home)
        self.assertEqual(ran.returncode, 0, ran.stdout + ran.stderr)
        linked = ROOT / f"kp-cast/build/bin/{TARGET}/releaseExecutable/kp-cast.kexe"
        self.assertTrue(os.access(self.program, os.X_OK))
        self.assertEqual(self.program.read_bytes(), linked.read_bytes())
        self.assertEqual({path.name for path in self.skills.iterdir()}, expected_skills())
        self.assertEqual(tree(self.skills), tree(ROOT / "renders/skills"))

    def test_a_second_run_changes_nothing(self):
        first = just_cast_install(self.home)
        self.assertEqual(first.returncode, 0, first.stdout + first.stderr)
        before = tree(self.home)
        second = just_cast_install(self.home)
        self.assertEqual(second.returncode, 0, second.stdout + second.stderr)
        self.assertEqual(tree(self.home), before)

    def test_a_skill_of_anothers_refuses_the_run_and_the_program_is_still_put_in_place(self):
        # Built so (flag 9's order): the program is copied first, then run; the refusal is the run's, of the skills alone.
        (self.skills / "designer").mkdir(parents=True)
        (self.skills / "designer/SKILL.md").write_text(BORAS)
        ran = just_cast_install(self.home)
        self.assertEqual(ran.returncode, 1, ran.stdout + ran.stderr)
        self.assertIn(f"{self.skills}/designer: skill-not-ours:", ran.stdout)
        self.assertTrue(os.access(self.program, os.X_OK))
        self.assertEqual(tree(self.skills), {"designer/SKILL.md": BORAS.encode()})


class WhereNoTargetBuilds(unittest.TestCase):
    """Linux on ARM64 has no target: `just cast`'s line and its exit 2, and nothing is written."""

    def test_it_says_cast_has_no_target_exits_2_and_writes_nothing(self):
        home = Path(tempfile.mkdtemp(prefix="kp-cast-home-"))
        self.addCleanup(shutil.rmtree, home, True)
        stubs = Path(tempfile.mkdtemp(prefix="kp-cast-uname-"))
        self.addCleanup(shutil.rmtree, stubs, True)
        (stubs / "uname").write_text('#!/bin/sh\ncase "$1" in -s) echo Linux;; -m) echo aarch64;; esac\n')
        (stubs / "uname").chmod(0o755)
        ran = just_cast_install(home, stubs)
        self.assertEqual(ran.returncode, 2, ran.stdout + ran.stderr)
        self.assertIn("cast: no target builds here — Linux on aarch64", ran.stderr)
        self.assertEqual(list(home.iterdir()), [])


if __name__ == "__main__":
    unittest.main()
