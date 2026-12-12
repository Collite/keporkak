#!/usr/bin/env python3
"""`just try-edit <folder> [--on <ref>]` — a worked rule edit tried on a copy of a ref (S4.20 T5; contracts.md §2.2 "For S4.20",
§12, Amendment 89).

On a copy of <ref> (master unless said) it applies every `*.diff` of <folder>, in the order of their names, and puts its
`*.yaml` walks under `rules/walks/` — those at the folder's top and in a subfolder of it named `walks`, saying how many it
took; a folder that holds a `*.yaml` anywhere else is refused, naming it (S4.23 T3); runs `just check`'s static steps on the copy, in `just check`'s order — `just rules`,
`just changelog`, `just schema-check`, each the copy's own recipe and scripts, never a copy of their logic — and then each
walk the folder brought, by name, on the copy's walker; and prints the rules hash as `just facts` prints it, computed by the
daemon's own `rulesHash` on the copy's rule files. It changes nothing outside the copy: the copy is a clone that borrows
this repository's objects and writes none of them, under `build/try-edit/`, and is removed at the end unless --keep.

The copy runs with this checkout's Python environment (`build/python`), linked into it: the copy's `requirements.txt` is
not installed again. `just changelog` compares the copy with its merge base with master as CI would (`origin/master` of the
clone is this repository's master as `just changelog` finds it: `origin/master`, else `master`), so an edit on an older ref is read against that ref.

Each step prints `ok   <step>` or `FAIL <step> (exit n)` with the lines its output marked FAIL; then the rules hash of the
copy as `rules <hash>` — printed when a step failed too, the copy's rule files being what they are — and a last line that
says whether every step passed.
Exit: 0 every step passed · 1 a step failed · 2 a diff does not apply, or the ref is not a commit · 3 the folder holds no
diff and no walk.
Usage: python3 scripts/try-edit.py [--from DIR] <folder> [--on <ref>] [--keep] [--hasher <command>]
  --hasher: what prints the rules hash for `--root <copy>` (default: this checkout's installed daemon, `kp-daemon rules`)
"""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
PASSED, FAILED, DOES_NOT_APPLY, NOTHING = 0, 1, 2, 3
# `just check`'s static steps, in its order (`justfile`, `check`): the steps that need no build.
STATIC = ("rules", "changelog", "schema-check")
DAEMON = ROOT / "kp-daemon/build/install/kp-daemon/bin/kp-daemon"


def run(command, cwd, env=None):
    return subprocess.run(command, cwd=cwd, env=env, text=True, capture_output=True)


def option(args, name, default=None, flag=False):
    if name not in args:
        return default
    at = args.index(name)
    if flag:
        del args[at]
        return True
    if at + 1 >= len(args):
        raise SystemExit(f"{name} needs a value")
    value = args[at + 1]
    del args[at:at + 2]
    return value


def failed_lines(output):
    return [line for line in output.splitlines() if line.startswith("FAIL") or line.startswith("error")]


def main(argv):
    args = list(argv)
    invoked = Path(option(args, "--from", os.getcwd()))
    ref = option(args, "--on", "master")
    keep = option(args, "--keep", flag=True)
    hasher = option(args, "--hasher")
    if len(args) != 1:
        print("usage: just try-edit <folder> [--on <ref>]", file=sys.stderr)
        return NOTHING
    folder = (invoked / args[0]).resolve()
    diffs = sorted(folder.glob("*.diff"))
    # S4.23 T3: a worked edit keeps its walks at its top or in a subfolder named walks (S4.21's did); a *.yaml anywhere else
    # is no walk try-edit would take, and is refused, named, before anything is tried.
    walks = sorted(folder.glob("*.yaml")) + sorted((folder / "walks").glob("*.yaml"))
    elsewhere = sorted(path for path in folder.rglob("*.yaml") if path.parent not in (folder, folder / "walks"))
    if elsewhere:
        for path in elsewhere:
            print(f"FAIL {path.relative_to(folder)} is a *.yaml neither at the folder's top nor in its walks/: try-edit takes no walk from there")
        return FAILED
    names = [walk.name for walk in walks]
    twice = sorted({name for name in names if names.count(name) > 1})
    if twice:
        print(f"FAIL a walk named twice, at the folder's top and in its walks/: {', '.join(twice)}")
        return FAILED
    if not diffs and not walks:
        print(f"FAIL {folder} holds no *.diff and no *.yaml walk")
        return NOTHING
    print(f"try-edit: took {len(walks)} walk(s)" + (": " + ", ".join(str(walk.relative_to(folder)) for walk in walks) if walks else ""))
    sha = run(["git", "rev-parse", "--verify", "--quiet", ref + "^{commit}"], ROOT).stdout.strip()
    if not sha:
        print(f"FAIL {ref} is no commit of {ROOT}")
        return DOES_NOT_APPLY
    common = Path(run(["git", "rev-parse", "--path-format=absolute", "--git-common-dir"], ROOT).stdout.strip())
    (ROOT / "build/try-edit").mkdir(parents=True, exist_ok=True)
    copy = Path(tempfile.mkdtemp(prefix=folder.name + "-", dir=ROOT / "build/try-edit"))
    print(f"try-edit: {folder} on {ref} ({sha[:12]}), on a copy at {copy}")
    try:
        return tried(folder, diffs, walks, ref, sha, common, copy, hasher)
    finally:
        if keep:
            print(f"try-edit: the copy is kept at {copy}")
        else:
            shutil.rmtree(copy, ignore_errors=True)


def tried(folder, diffs, walks, ref, sha, common, copy, hasher):
    # A clone that borrows this repository's objects (`--shared`): nothing is written to this repository.
    cloned = run(["git", "clone", "--quiet", "--shared", "--no-checkout", str(common), str(copy)], ROOT)
    if cloned.returncode != 0:
        print(f"FAIL the copy of {ref} could not be made: {cloned.stderr.strip()}")
        return DOES_NOT_APPLY
    checked = run(["git", "checkout", "--quiet", "--detach", sha], copy)
    if checked.returncode != 0:
        print(f"FAIL {ref} could not be checked out on the copy: {checked.stderr.strip()}")
        return DOES_NOT_APPLY
    # The copy's `origin/master` is this repository's master as `just changelog` finds it here — `origin/master`, else
    # `master`: a clone takes only local branches, and CI's checkout has no local `master`.
    for name in ("origin/master", "master"):
        master = run(["git", "rev-parse", "--verify", "--quiet", name + "^{commit}"], ROOT).stdout.strip()
        if master:
            run(["git", "update-ref", "refs/remotes/origin/master", master], copy)
            break
    for diff in diffs:
        applied = run(["git", "apply", "--whitespace=nowarn", str(diff)], copy)
        if applied.returncode != 0:
            print(f"FAIL the diff {diff.name} does not apply on {ref} ({sha[:12]}): " + " ".join(applied.stderr.split()))
            return DOES_NOT_APPLY
        print(f"ok   the diff {diff.name} applies")
    for walk in walks:
        shutil.copy(walk, copy / "rules/walks" / walk.name)
        print(f"ok   the walk {walk.name} is under rules/walks/")
    # This checkout's Python environment, linked: `just`'s `_python-env` finds it made and its requirements met. A ref whose
    # requirements differ would have it install into this checkout's environment: that is refused, not done.
    if (copy / "requirements.txt").read_bytes() != (ROOT / "requirements.txt").read_bytes():
        print(f"FAIL requirements.txt on {ref} is not this checkout's: try-edit runs the copy with this checkout's Python environment")
        return FAILED
    (copy / "build").mkdir(exist_ok=True)
    (copy / "build/python").symlink_to(ROOT / "build/python")
    python = str(ROOT / "build/python/bin/python")
    just = os.environ.get("JUST") or shutil.which("just") or "just"
    failures = []
    for step in STATIC:
        done = run([just, "--justfile", str(copy / "justfile"), "--working-directory", str(copy), step], copy)
        report(f"just {step}", done, failures)
    for walk in walks:
        done = run([python, str(copy / "scripts/check-rules.py"), "--trace", str(copy / "rules/walks" / walk.name)], copy)
        report(f"the walk {walk.name}", done, failures)
    command = (hasher.split() if hasher else [str(DAEMON), "rules"]) + ["--root", str(copy)]
    hashed = run(command, copy)
    line = next((line for line in hashed.stdout.splitlines() if line.startswith("rules ")), None)
    if hashed.returncode != 0 or line is None:
        failures.append("the rules hash")
        print(f"FAIL the rules hash (exit {hashed.returncode}): " + " ".join((hashed.stdout + hashed.stderr).split())[:400])
    else:
        print(line)
    if failures:
        print(f"try-edit: failed on {ref} ({sha[:12]}) — {', '.join(failures)}")
        return FAILED
    print(f"try-edit: every step passed on {ref} ({sha[:12]}) with {len(diffs)} diff(s) and {len(walks)} walk(s)")
    return PASSED


def report(step, done, failures):
    if done.returncode == 0:
        print(f"ok   {step}")
        return
    failures.append(step)
    print(f"FAIL {step} (exit {done.returncode})")
    for line in (failed_lines(done.stdout + "\n" + done.stderr) or (done.stdout + done.stderr).strip().splitlines()[-5:]):
        print("     " + line)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
