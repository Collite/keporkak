set positional-arguments

# Install the fixed Python tool set once, inside ignored build output.
_python-env:
    python3 build-support/bootstrap_python.py

# Build every JVM module (including its checks). It goes on past a module whose specs fail and names each (S3.0 T4).
build: _python-env
    ./gradlew --console=plain --continue build

# Unit/component specs; all collaborators are fixtures. A suite that executes no test fails.
# In `just check` (S4.28 T6) the Kotlin half is not run again: the `build` step before it ran every module's specs, and a
# module whose specs failed there would run them all a second time here — KP_CHECK_BUILT says the build step ran.
test: _python-env
    build/python/bin/python scripts/run-python-tests.py
    if [ -n "${KP_CHECK_BUILT:-}" ]; then echo "test: the Kotlin specs ran in the check's build step — not run again"; else ./gradlew --console=plain --continue test; fi

# S0.1 owns these scripts and generated personas. A spec asserts a refusal by its rule, or the list says why not (S2.8).
rules: _python-env
    build/python/bin/python scripts/check-rules.py --self-test
    build/python/bin/python scripts/check-rules.py
    build/python/bin/python build-support/check_refusal_assertions.py
    build/python/bin/python scripts/render-agents.py

# CI checks the stored schemas; pass contracts.md for the verbatim source comparison.
schema-check contracts="": _python-env
    #!/usr/bin/env sh
    set -eu
    if [ -n "$1" ]; then
        build/python/bin/python build-support/check_schemas.py --contracts "$1"
    else
        build/python/bin/python build-support/check_schemas.py
    fi

# The lints, with no Gradle build of the daemon (S5.1 T4, D-362): `rules`, `changelog`, `schema-check`, and the specs that
# are lints — kp-rules' DecidesNothingSpec, kp-engine's WalksCoveredSpec, kp-mailroom's EveryRobotRuleSpec — in one run of
# `just spec`. Within 90 s warm on a seat (S6.3 T3, #226): the four parts run side by side, and `just spec --cached` lets
# Gradle skip the three specs' tasks — or take their results from the build cache — when nothing they read has changed:
# their sources, the rules, robots, pool and personas, each a declared input of every test task. A change to any of them
# runs them again. `rules` and `specs` each start a Gradle that needs kp-rules built, and two of them building one module
# at a time break each other, so it is built once before the parts start; the last line names it like a part when it fails.
# The part `specs` runs first the lints of the specs (S6.4 T3, T5; D-487), which read the spec and test files and build
# nothing — a case taken out names its issue; a real-time wait outside a bounded poll is a line of
# build-support/allowed-waits.txt (build-support/check_specs.py says what each reads and what it does not see) — then the
# three specs, whatever the lints said; it fails when either does.
# Every part runs, whatever another does; each part's output follows, in this order, with its seconds, and the last line
# names each part that failed — exit 1 when one did. A seat runs it before every push; `just check` runs it first.
lint: _python-env
    #!/usr/bin/env sh
    set -u
    began=$(date +%s)
    mkdir -p build/lint
    failed=""
    if ! ./gradlew --console=plain -q :kp-rules:jar > build/lint/kp-rules.out 2>&1; then
        echo "== lint kp-rules failed: it does not build, see build/lint/kp-rules.out"
        failed=" kp-rules"
    fi
    for part in rules changelog schema-check specs; do
        (
            start=$(date +%s)
            if [ "$part" = specs ]; then
                build/python/bin/python build-support/check_specs.py; lints=$?
                build/python/bin/python build-support/spec.py --cached 'kp-rules:DecidesNothingSpec' 'kp-engine:WalksCoveredSpec' 'kp-mailroom:EveryRobotRuleSpec' && [ "$lints" -eq 0 ]
            else
                "{{just_executable()}}" --justfile "{{justfile()}}" "$part"
            fi > "build/lint/$part.out" 2>&1
            echo "$? $(( $(date +%s) - start ))" > "build/lint/$part.status"
        ) &
    done
    wait
    for part in rules changelog schema-check specs; do
        cat "build/lint/$part.out"
        read -r status seconds < "build/lint/$part.status" || { status=1; seconds=0; }
        if [ "$status" -ne 0 ]; then
            echo "== lint $part failed after $seconds s"
            failed="$failed $part"
        else
            echo "== lint $part: $seconds s"
        fi
    done
    if [ -n "$failed" ]; then
        echo "== just lint failed:$failed — $(( $(date +%s) - began )) s"
        exit 1
    fi
    echo "== just lint: $(( $(date +%s) - began )) s"

# The acceptance specs of phase 1 (S1.6; architecture.md §7, §8): H-1′, H-2′ and H-3 through the real mailroom with seats
# scripted from rules/walks/, and the refusal sweep generated from the rules. Its report ends with the counts; a run that
# leaves no report fails.
hero:
    #!/usr/bin/env sh
    set -u
    ./gradlew --console=plain :kp-daemon:hero
    status=$?
    cat kp-daemon/build/hero/report.txt || status=1
    exit $status

# Engine fences are part of Gradle's check/build. Each step ends with the time it took, and the last line with the
# whole (S2.8) — beside the machine's load and the Gradle daemons at work on another build (S3.0 T4): a slowdown shows
# in the hand-off, and so does whether the machine was busy. The lint runs first (S5.1 T5, D-362) — `rules`, `changelog` and
# `schema-check` are its parts and are not run again — and a red lint ends the check: its last line names it, exit 1, and
# the build, the tests and the hero are not run. After a green lint every step runs, whatever one before it did, and the
# last line names each step that failed — exit 1 when one did (S4.16).
# The front door used by CI.
check:
    #!/usr/bin/env sh
    set -u
    began=$(date +%s)
    busy() {
        load=$(cut -d' ' -f1-3 /proc/loadavg 2>/dev/null || uptime | sed 's/.*average[s]*: //')
        daemons=$(./gradlew --status --console=plain 2>/dev/null | grep -cE '^ *[0-9]+ +BUSY')
        echo "load $load · Gradle daemons busy on another build: $daemons"
    }
    start=$(date +%s)
    if ! "{{just_executable()}}" --justfile "{{justfile()}}" lint; then
        echo "== just lint failed after $(( $(date +%s) - start )) s · $(busy)"
        echo "== just check failed: lint — $(( $(date +%s) - began )) s · $(busy)"
        exit 1
    fi
    echo "== just lint: $(( $(date +%s) - start )) s · $(busy)"
    failed=""
    # One check runs a Kotlin spec once (S4.28 T6): `build` runs every module's specs; `test` then runs the Python suite only.
    export KP_CHECK_BUILT=1
    # `cast` is the cast's check (KT S2.2 T11): the recipe `cast-check`, not `cast`, which links the native program.
    for step in cast build test hero; do
        start=$(date +%s)
        if [ "$step" = cast ]; then
            "{{just_executable()}}" --justfile "{{justfile()}}" cast-check
        else
            "{{just_executable()}}" --justfile "{{justfile()}}" "$step"
        fi
        status=$?
        if [ "$status" -ne 0 ]; then
            echo "== just $step failed after $(( $(date +%s) - start )) s · $(busy)"
            failed="$failed $step"
        else
            echo "== just $step: $(( $(date +%s) - start )) s · $(busy)"
        fi
    done
    if [ -n "$failed" ]; then
        echo "== just check failed:$failed — $(( $(date +%s) - began )) s · $(busy)"
        exit 1
    fi
    echo "== just check: $(( $(date +%s) - began )) s · $(busy)"

# The fast part of the check (KP S5.2 T8; D-453, D-463), a pull request's required check: `just lint`, the compile of every
# module and its specs, and every spec and Python test that is not slow. Slow is named, not guessed: build-support/slow-specs.txt
# lists the slow specs, by the line its own header gives (#245: the number is written there alone) — the heroes are
# `just hero`'s and never here — and a spec not in it runs here. `just check` stays the whole check. After the lint, the step `cast` checks the repository's cast (`just cast-check`, KT S2.2). Each step ends
# with its seconds; a red lint ends the gate, as it ends the check; after it every step runs,
# and the last line names each that failed, with the gate's seconds — exit 1 when one did.
gate: _python-env
    #!/usr/bin/env sh
    set -u
    began=$(date +%s)
    if ! "{{just_executable()}}" --justfile "{{justfile()}}" lint; then
        echo "== just gate failed: lint — $(( $(date +%s) - began )) s"
        exit 1
    fi
    # What the gate leaves out: per module, each slow spec class's files, the class and its nested ones, are no candidate
    # of the test task. Not Gradle's name filter: for a spec with a nested class (a companion) Gradle hands Kotest the spec
    # whatever the filter excludes, and Kotest 6.2 applies no exclusion of its own (`kotest.filter.specs` is read nowhere).
    # Each line of the list is one spec class, by its path in its package (S6.3 T5, #247): `just spec --slow-script` writes
    # the init script, and a line that names no spec class, or a simple name two of its module's spec classes share, fails
    # the step `specs` with the line, before Gradle runs.
    failed=""
    for step in cast compile specs python; do
        start=$(date +%s)
        case "$step" in
            cast) "{{just_executable()}}" --justfile "{{justfile()}}" cast-check ;;
            compile) ./gradlew --console=plain --continue assemble testClasses ;;
            specs) build/python/bin/python build-support/spec.py --slow-script build/gate/slow.gradle && ./gradlew --console=plain --continue --init-script build/gate/slow.gradle test ;;
            python) build/python/bin/python -c 'import pathlib, sys, unittest; root = pathlib.Path("tests").resolve(); slow = {line.split()[0].removeprefix("python:") for line in pathlib.Path("build-support/slow-specs.txt").read_text().splitlines() if line.startswith("python:")}; loader = unittest.defaultTestLoader; suite = unittest.TestSuite(loader.discover(str(root), pattern=path.name, top_level_dir=str(root)) for path in sorted(root.glob("test_*.py")) if path.stem not in slow); result = unittest.TextTestRunner().run(suite); print(f"the Python suite executed {result.testsRun} tests, {len(slow)} slow ones left to just check"); sys.exit(0 if result.wasSuccessful() and result.testsRun else 1)' ;;
        esac
        status=$?
        if [ "$status" -ne 0 ]; then
            echo "== gate $step failed after $(( $(date +%s) - start )) s"
            failed="$failed $step"
        else
            echo "== gate $step: $(( $(date +%s) - start )) s"
        fi
    done
    if [ -n "$failed" ]; then
        echo "== just gate failed:$failed — $(( $(date +%s) - began )) s"
        exit 1
    fi
    echo "== just gate: $(( $(date +%s) - began )) s"

# S2.8, the retro of P1's candidate 8: rules/walks/ and fixtures are exempt; CI's checkout reaches the merge base.
# A change to rules/*.yaml, robots/, pool/ or docs/wow/ since the merge base with master names its decision in docs/wow/CHANGELOG.md.
changelog: _python-env
    build/python/bin/python build-support/check_changelog.py

# What the rulebook is owed (D-90 (4), S3.0 T2): each decision of <log> marked "→ rulebook" that no line of
# docs/wow/CHANGELOG.md names, with its line; exits 1 when it lists one. From P3's exit a phase does not exit while it does.
owed log *args: _python-env
    build/python/bin/python build-support/owed.py --from "{{invocation_directory()}}" "$@"

# Runs the specs each <filter> names and no other, in the working tree (S3.0 T4; several filters in one run, S4.17 T6):
# `just mutant`'s narrowing without a patch. `<module>:*` runs one module's specs; `<module>:<Spec>/<case>` the cases of that
# spec whose name matches, as `just many` reads it, and runs alone (S5.1 T6).
# Prints each case that ran, passed or failed with its whole message; exit 0 every case passed · 1 one failed · 3 the
# filter names no spec — a bare module's name is refused, its spec classes printed — or a filter reached its task and ran
# no case · 4 the build failed first. KP_SPEC_TIMEOUT sets a spec's default timeout (5m). Stopped, or with
# `just` gone, it stops its Gradle run and waits for the run's test workers to end (S3.8 T6).
spec +filters: _python-env
    exec build/python/bin/python build-support/spec.py "$@"

# Does a spec pass every time, or only by chance? (S3.10 T1) Runs <spec> <times> times alone, then <times> times in its
# module's whole run, a second build busy beside each run, on a throwaway copy of the working tree — each [patch] applied to
# the copy in the order given (S3.11: a wait taken out, and the slowed agent). <spec>: `<module>:<SpecClass>[/<case>]`, or
# a test of the Python suite, `python:<module>.<Class>.<test>`.
# Prints each run as it ends and the counts. Exit 0 every run passed · 1 one failed · 2 a patch does not apply · 3 it
# names no spec · 4 the copy does not build.
many spec times *patch: _python-env
    build/python/bin/python build-support/many.py --from "{{invocation_directory()}}" "$@"

# Applies <patch> to a throwaway copy of the working tree, runs the specs each <filter> names there (several, S4.17 T6) with a forced rerun, and
# prints `red` and the specs that failed, or `green`; the working tree stays as it was (S2.8; architecture.md §7).
# Exit 0 red · 1 green · 2 the patch does not apply · 3 the filter runs no spec · 4 the patched copy does not build.
# Killed, it stops its run and removes its copy (S3.0 T4).
# Can a spec fail? `just mutant <patch> <spec filter>…` — red or green, on a throwaway copy.
mutant patch +filters: _python-env
    build/python/bin/python build-support/mutant.py --from "{{invocation_directory()}}" "$@"

# Record one carried message (contracts.md §12): a kind and its flags, or one complete message on stdin.
# Only the project's mail/<effort>/_hand/ is written; what `kp check` would call a slip is refused, and nothing is written.
record *args: _python-env
    build/python/bin/python scripts/kp-record.py "$@"

# What the office has and what Bora must still do (contracts.md §12); reads and reports, changes nothing.
office-check *args: _python-env
    build/python/bin/python scripts/office-check.py "$@"

# The office's new daemon (S4.26, `office.build`; contracts.md §7, Amendment 104): the launcher of this checkout built —
# `./gradlew :kp-daemon:installDist`, no spec run — and copied whole into <folder>, which must not be there yet: what
# `scripts/install.py --dist <folder>` installs. The daemon runs it in a detached worktree at a carried stage's merge.
launcher folder:
    #!/usr/bin/env sh
    set -eu
    [ ! -e "$1" ] || { echo "launcher: $1 is there already" >&2; exit 2; }
    ./gradlew --console=plain -q :kp-daemon:installDist
    cp -R kp-daemon/build/install/kp-daemon "$1"
    echo "launcher: $1/bin/kp-daemon"

# The host's kp-cast (KT-a S0.1; KT architecture §3, §8): the native program of the machine it runs on — `linuxX64` on dsk,
# `macosArm64` on the Mac — linked by `:kp-cast:linkReleaseExecutable<target>`; the last line is its path under
# kp-cast/build/. Linux on ARM64 has no target of its own: it says so and exits 2 — a Mac builds that program. The first
# build fetches the compiler's toolchain into ~/.konan. No step of `just check`; `just cast-install` is later's.
cast:
    #!/usr/bin/env sh
    set -eu
    case "$(uname -s) $(uname -m)" in
        "Linux x86_64") target=linuxX64; task=LinuxX64 ;;
        "Darwin arm64") target=macosArm64; task=MacosArm64 ;;
        *) echo "cast: no target builds here — $(uname -s) on $(uname -m); a Mac builds this machine's program (KT architecture §3)" >&2; exit 2 ;;
    esac
    ./gradlew --console=plain -q ":kp-cast:linkReleaseExecutable$task"
    program="$PWD/kp-cast/build/bin/$target/releaseExecutable/kp-cast.kexe"
    [ -x "$program" ] || { echo "cast: $program was not linked" >&2; exit 1; }
    echo "$program"

# The cast's check in the fast check (KT-a S2.2 T11; KT contracts §8): `kp-cast cast-check --cast cast` from the repo's root,
# run by the JVM program (`:kp-cast:castCheck`) — no native link. Exit 1 names each breach; `just check` and `just gate` run
# it as their step `cast`, after `lint`.
cast-check:
    ./gradlew --console=plain -q :kp-cast:castCheck
    ./gradlew --console=plain -q :kp-cast:castDrift

# The cast on this machine (KT-a S3.1, flag 9; KT architecture §4, §8): `just cast` links the host's kp-cast, which is
# copied to $HOME/.local/bin/kp-cast — the folder made when it is not there — and then run as `cast-install --cast cast`:
# a skill for each personality, craft, lens and title under $HOME/.claude/skills. A folder there that is not the program's
# own refuses the run, each named, and the program stays in place. Where no target builds: `just cast`'s line, exit 2,
# nothing written.
cast-install:
    #!/usr/bin/env sh
    set -eu
    linked=$("{{just_executable()}}" --justfile "{{justfile()}}" cast) || exit $?
    program=$(printf '%s\n' "$linked" | tail -n 1)
    mkdir -p "$HOME/.local/bin"
    cp "$program" "$HOME/.local/bin/kp-cast.new"
    mv -f "$HOME/.local/bin/kp-cast.new" "$HOME/.local/bin/kp-cast"
    echo "cast-install: $HOME/.local/bin/kp-cast"
    exec "$HOME/.local/bin/kp-cast" cast-install --cast cast

# The host's kp (KP S5.15 T8; contracts.md §6, Amendment 126): kp-cli's native program of the machine it runs on —
# `linuxX64` on dsk, `macosArm64` on the Mac — linked by `:kp-cli:linkReleaseExecutable<target>`; the last line is its path
# under kp-cli/build/, the file `just install` then names in the Admin's one root step. Linux on ARM64 has no target: it
# says so and exits 2, and scripts/kp stays that machine's client. It installs nothing.
kp-cli:
    #!/usr/bin/env sh
    set -eu
    case "$(uname -s) $(uname -m)" in
        "Linux x86_64") target=linuxX64; task=LinuxX64 ;;
        "Darwin arm64") target=macosArm64; task=MacosArm64 ;;
        *) echo "kp-cli: no target builds here — $(uname -s) on $(uname -m); scripts/kp is this machine's client" >&2; exit 2 ;;
    esac
    ./gradlew --console=plain -q ":kp-cli:linkReleaseExecutable$task"
    program="$PWD/kp-cli/build/bin/$target/releaseExecutable/kp.kexe"
    [ -x "$program" ] || { echo "kp-cli: $program was not linked" >&2; exit 1; }
    echo "$program"

# The host's kp-tui (KB S0.1; project kb/architecture.md §9): the Admin's board on a terminal, the native program of the
# machine it runs on — `macosArm64` on the Mac, `linuxX64` on dsk — linked by `:kp-tui:linkReleaseExecutable<target>`; the
# last line is its path under kp-tui/build/. Linux on ARM64 has no target: it says so and exits 2. No step of `just check`.
tui:
    #!/usr/bin/env sh
    set -eu
    case "$(uname -s) $(uname -m)" in
        "Linux x86_64") target=linuxX64; task=LinuxX64 ;;
        "Darwin arm64") target=macosArm64; task=MacosArm64 ;;
        *) echo "tui: no target builds here — $(uname -s) on $(uname -m); kp-tui is built on the Mac and on dsk" >&2; exit 2 ;;
    esac
    ./gradlew --console=plain -q ":kp-tui:linkReleaseExecutable$task"
    program="$PWD/kp-tui/build/bin/$target/releaseExecutable/kp-tui.kexe"
    [ -x "$program" ] || { echo "tui: $program was not linked" >&2; exit 1; }
    echo "$program"

# Links it and puts it at ~/.local/bin/kp-tui: a user's tool, which holds no right and needs no root. The new file takes the
# old one's place by a rename, so one that runs is not written over.
tui-install:
    #!/usr/bin/env sh
    set -eu
    linked=$("{{just_executable()}}" --justfile "{{justfile()}}" tui)
    program=$(printf '%s\n' "$linked" | tail -n 1)
    mkdir -p "$HOME/.local/bin"
    cp "$program" "$HOME/.local/bin/.kp-tui.new"
    mv -f "$HOME/.local/bin/.kp-tui.new" "$HOME/.local/bin/kp-tui"
    echo "tui-install: $HOME/.local/bin/kp-tui"

# The office daemon (S1.5; architecture.md §4, §7). `just install` builds it, installs it and its systemd user unit for
# the office user, and prints the one step that is Bora's, with sudo — it runs none (office/README.md).
install: _python-env
    build/python/bin/python scripts/install.py

# What GitHub says of each App of pool/offices.yaml's block `github:` (contracts.md §12, Amendment 33): the name it shows,
# the repositories its installation reaches, and for each role whether its permissions can be minted. Run on the office,
# where the Apps' keys are; it prints no token, no key and no claim, and changes nothing on GitHub.
# `just apps prove` (Amendment 35) is the live proof of a seat's GitHub identity on Collite/kp-toy, with no agent: from
# homes built for the coder and the reviewer it pushes a branch, is refused a push to master, opens a pull request,
# reviews it, is refused the coder's approval of its own, then closes the pull request and deletes the branch. It prints
# each step's outcome and never a token, and leaves nothing on GitHub (office/README.md).
# `just apps merge` (Amendment 37) is the live proof of the operations on GitHub, on Collite/kp-toy: what a merge into
# the default branch must be refused, that pull request closed unmerged; a conflict and a merge between two branches of
# its own; an issue filed and closed; its branches deleted. It never moves the default branch (office/README.md).
# `just apps --check` (S4.20 T6, Amendment 89) compares each App's permissions and each ruleset's options on GitHub with what
# pool/ names, both ways: one GitHub grants or holds and pool/ does not name fails it, and so does one pool/ names and GitHub
# lacks. It reads with the Apps' claims and one token of metadata: read for each App, and changes nothing.
apps *args:
    ./gradlew --console=plain -q :kp-daemon:installDist
    kp-daemon/build/install/kp-daemon/bin/kp-daemon apps "$@" --root "$PWD"

# <command…> as a seat of <role> would run it (contracts.md §12, Amendment 54): in the environment a seat of this office is
# started with — the role's App as its git identity, the office's seat_path, node's folder and the system's — in a home of
# its own, thrown away after it; in --in <folder>, else this checkout. It prints the PATH it runs with and exits as the
# command did; it asks the daemon for nothing and no token is in it. A stage's Pre-flight from a seat's side, before a seat
# is given the stage: `just as-seat coder --in <the repository's checkout> -- just check`.
as-seat role *args:
    ./gradlew --console=plain -q :kp-daemon:installDist
    kp-daemon/build/install/kp-daemon/bin/kp-daemon as-seat --root "$PWD" "$@"

# `just as <identity> <recipe…>` — a recipe run as a declared identity (contracts.md §12, Amendment 110; SE-14): it calls
# `kp-cred run <identity>@$KP_LIVE_TARGET -- just <recipe…>`, which mints the identity's token and hands it to the recipe
# as TTR_BEARER, and filters it from what the recipe prints. A QA seat's alone: without KP_LIVE_TARGET it refuses.
[positional-arguments]
as identity +recipe:
    #!/usr/bin/env sh
    set -eu
    if [ -z "${KP_LIVE_TARGET:-}" ]; then
        echo "just as: refused — no KP_LIVE_TARGET: only a QA seat, given the office's live target, runs a recipe as an identity" >&2
        exit 2
    fi
    identity="$1"
    shift
    exec kp-cred run "$identity@$KP_LIVE_TARGET" -- just "$@"

# The daemon as the systemd user service: start, stop, and follow its journal.
run:
    systemctl --user start keporkak.service

# `just stop` (S4.19 T6; S4.17's run, finding 6): prints what `kp status` shows in flight, and stops the service only when
# that is none — a stop cancels an operation in flight, a standing seat's compaction among them. When `kp status` cannot
# say, it does not stop either. `just stop now` stops it whatever is in flight.
stop *now:
    #!/usr/bin/env sh
    set -u
    case "$*" in
        ""|now) ;;
        *) echo "usage: just stop [now]" >&2; exit 2;;
    esac
    status=$(kp status 2>&1); asked=$?
    flight=""
    while IFS= read -r line; do
        case "$line" in "operations in flight: "*) flight=$line;; esac
    done <<EOF
    $status
    EOF
    if [ "$asked" -ne 0 ] || [ -z "$flight" ]; then
        echo "kp status could not say what is in flight:"
        printf '%s\n' "$status"
    else
        echo "$flight"
    fi
    if [ "$*" != now ] && { [ "$asked" -ne 0 ] || [ "$flight" != "operations in flight: none" ]; }; then
        echo "just stop: the service is not stopped — wait until kp status shows operations in flight: none, or run just stop now" >&2
        exit 1
    fi
    systemctl --user stop keporkak.service

logs:
    journalctl --user --unit keporkak.service --lines 100 --follow

# `just board [office]` — on the Mac (S4.4 T8; contracts.md §13, Amendment 117): an ssh forward of the office's
# `listen.board` — the port read from pool/offices.yaml, the office as ~/.ssh/config names it, dsk unless given — and the
# browser opened on it once it answers. It reads the board and writes nothing; Ctrl-C ends the forward. KP_POOL names
# another pool folder (a spec's).
board office="dsk":
    #!/usr/bin/env sh
    set -eu
    office="$1"
    pool="${KP_POOL:-pool}/offices.yaml"
    port=$(awk -v office="$office" '
        /^  [A-Za-z0-9_-]+:/ { inside = ($1 == office ":") }
        inside && /^    listen:/ && match($0, /board: *"127\.0\.0\.1:[0-9]+"/) { s = substr($0, RSTART, RLENGTH); sub(/^.*:/, "", s); gsub(/"/, "", s); print s; exit }
    ' "$pool")
    if [ -z "$port" ]; then
        echo "just board: $pool gives office $office no listen.board" >&2
        exit 2
    fi
    url="http://127.0.0.1:$port/"
    echo "just board: 127.0.0.1:$port here forwarded to $office's 127.0.0.1:$port over ssh — Ctrl-C ends it"
    ssh -N -o ExitOnForwardFailure=yes -L "127.0.0.1:$port:127.0.0.1:$port" "$office" &
    forward=$!
    trap 'kill "$forward" 2>/dev/null || true; echo; echo "just board: the forward ended"; exit 0' INT TERM
    tries=0
    until curl -s -o /dev/null "$url"; do
        if ! kill -0 "$forward" 2>/dev/null; then
            echo "just board: ssh $office ended before the board answered — is the port taken here, or the daemon down there (kp status: board)?" >&2
            exit 1
        fi
        tries=$((tries + 1))
        if [ "$tries" -ge 150 ]; then
            kill "$forward" 2>/dev/null || true
            echo "just board: the board did not answer on $url in 30 s — on the office, kp status says whether it is served" >&2
            exit 1
        fi
        sleep 0.2
    done
    if command -v open >/dev/null 2>&1; then open "$url"; elif command -v xdg-open >/dev/null 2>&1; then xdg-open "$url"; else echo "just board: open $url in a browser"; fi
    echo "just board: the board is on $url — Ctrl-C ends the forward"
    wait "$forward"

# The daemon on a throwaway project under build/rehearsal/: the seats scripted and the facts tabled from
# rules/walks/<walk>.yaml, pausing where the walk needs Bora — who answers with the real `kp` (`sudo kp approve <ticket>`).
# It listens on a socket of its own beside the office's, `<runtime folder>/keporkak/rehearse.sock`, and plays beside the
# running service; each `kp` command it prints names that socket, a ruling with its step's arguments. It says what it waits
# for while it waits, and ends when its walk has ended — exit 0 when the walk was played to its end (S4.16). Ctrl-C ends it. `just rehearse <walk> --seats
# fake` plays the walk's seats with S2.1's fake agent: processes the daemon starts, wakes, re-seats and watches through
# the driver and the seat API, each with a pane in the tmux session `kp` (`tmux attach -t kp`). `--seats real` (S2.5) runs
# Claude seats on the adapter `just adapter` installed and the office's token: a walk that names `claude_seats` has their
# steps waited for, ends once the seats the last message woke have ended that turn, and leaves its evidence under the
# office's scratch root (`rehearsals/`). It spends tokens: run it on demand (office/README.md); CI never runs it.
# `--world office` (contracts.md §12, Amendment 46; S3.5) plays the walk where the service would run — the office's project
# checkout and its log, its main checkouts, GitHub — every fact read and every operation performed as the service does;
# it starts only on a stopped service, clean checkouts, a stage with a list and Bora present. `--world office --check`
# reads those and the walk's way against the office as it is, and changes nothing (office/README.md, "Carrying a stage").
rehearse walk *args:
    #!/usr/bin/env sh
    set -eu
    walk="$1"
    shift
    ./gradlew --console=plain -q :kp-daemon:installDist
    case " $* " in *" --seats fake "*)
        ./gradlew --console=plain -q :kp-driver:fakeClasspath
        set -- "$@" --fake-classpath "$(cat kp-driver/build/fake.classpath)";;
    esac
    exec kp-daemon/build/install/kp-daemon/bin/kp-daemon rehearse "rules/walks/$walk.yaml" --root "$PWD" "$@"

# Every fact of the project and of git for <stage>, its phase and its effort (contracts.md §12, Amendment 34; S3.8 T5): each
# with its value and evidence, or unknown and what is missing — read by the daemon's own world on the office's project
# checkout and main checkouts (pool/offices.yaml), with the log's word for a stage the log knows. It writes nothing and
# needs no running daemon. `--project DIR` reads another checkout of the project; `--office NAME` another office's entry.
facts stage *args:
    #!/usr/bin/env sh
    set -eu
    ./gradlew --console=plain -q :kp-daemon:installDist
    exec kp-daemon/build/install/kp-daemon/bin/kp-daemon facts "$@" --root "$PWD"

# Folds the office's log of <project> as a start would, with no socket, no seat and no write (KP S5.2 T4; Amendment 122 §2.2):
# prints the last seq, the rules in force and what it passed over — events and fields this daemon does not know — and ends 0;
# on the first line it cannot read it prints that line's place and why, and ends 1. Before a swap back, after a hand edit of a
# log (office/README.md). Try it on a copy of a log. `--office NAME` reads another office's files (default: the host's).
fold-check project *args:
    #!/usr/bin/env sh
    set -eu
    ./gradlew --console=plain -q :kp-daemon:installDist
    exec kp-daemon/build/install/kp-daemon/bin/kp-daemon fold --check "$@"

# A worked rule edit tried before it is proposed (S4.20 T5; contracts.md §12, Amendment 89): `just try-edit <folder> [--on <ref>]`
# applies every *.diff of <folder> to a copy of <ref> (master unless said), puts its *.yaml walks under rules/walks/, runs
# `just check`'s static steps there in their order — rules, changelog, schema-check — and each walk by name, and prints the
# rules hash as `just facts` would. It changes nothing outside the copy, under build/try-edit/, removed at the end unless
# --keep. Exit 0 every step passed · 1 a step failed · 2 a diff does not apply · 3 the folder holds no diff and no walk.
try-edit folder *args: _python-env
    ./gradlew --console=plain -q :kp-daemon:installDist
    build/python/bin/python scripts/try-edit.py --from "{{invocation_directory()}}" "$@"

# A stage's list read before it is proposed (S4.20 T5; contracts.md §12, Amendment 89): `just list-check <list> [--on <ref>]`
# — what `assignment-proposal` asks of a list (the fence's three header values and its stop conditions, the tasks within the
# caps, the lines within the cap), and every `path` and `path` (`:line`) the list cites, against <ref> (master unless said);
# a path under `project/` against the project checkout ($KP_PROJECT, ~/Dev/keporkak/project). It writes nothing.
# Exit 0 the list passes · 1 it does not · 2 the list or the ref cannot be read.
list-check list *args: _python-env
    build/python/bin/python scripts/list-check.py --from "{{invocation_directory()}}" "$@"

# A phase's hand-over read before the Admin hands it over (S5.9 T2; architecture.md §10.12): `just handover-check <file> [--on <ref>]`
# — `phase-p<n>.md`'s front matter as the office reads it, and what the guard of `hand-over` refuses: a part that cannot be read
# (a `done` sentence without an id, a budget without a number), a first stage that is no row of the phase in `plan.md` beside it,
# a position whose gauge <ref>'s rules do not name or whose table does not build it. It writes nothing.
# Exit 0 the hand-over passes · 1 it does not · 2 the file or the ref cannot be read.
handover-check file *args: _python-env
    build/python/bin/python scripts/handover-check.py --from "{{invocation_directory()}}" "$@"

# What a carried stage took (S4.12 T6): `just times <stage> [from seq] [bound] [seat …]` — the stage state by state, where
# it waited on Bora, its refusals, its messages by kind, the operations over 5 s, each seat's tokens as the daemon counted
# them with its share of the stage's `seat.cost` beside them — right within a dollar at each end (S4.16) — and for each seat
# named where it sat quiet. Read from the project's logs
# ($KP_PROJECT, ~/Dev/keporkak/project) and the seats' transcripts ($KP_TRANSCRIPTS); it writes nothing.
times stage *args: _python-env
    build/python/bin/python scripts/kp-times.py "$@"

# What a run of a stage left, in one text file whose path it prints (S4.12 T6): `just grab <stage> [--since <seq>] [--keep]`
# — the stage's and the office's records since <seq>, the last 60 lines of each of the stage's seats' transcripts without
# their `agent:` lines — a seat started for the stage that sent nothing among them (S4.19) — `kp status`, `kp inbox`. With --keep, also the run's folder `rehearsals/<s4.nn>-run/` in the
# project, every file `.txt` — `kp status` among them, and `just times` with the stage's seats named (S4.16). The file is written under build/grab/.
grab stage *args: _python-env
    build/python/bin/python scripts/kp-grab.py "$@"

# Install the Claude adapter the roster pins, from office/adapter/package-lock.json and nothing else (contracts.md §9).
adapter:
    cd office/adapter && npm ci --ignore-scripts --no-audit --no-fund

# The adapter contract test (S2.1): the driver against the pinned adapter, on the office. It spends tokens: run it on
# demand, not as a habit; it is no part of `check`, and CI never runs it. Its evidence file is named on its last line.
# `just handshake models` runs only its models step — every roster model set and read back — and spends no tokens.
# `just handshake hooks` (S2.2) runs a seat the builder made for the coder's persona through its hooks and borders,
# with a poisoned HOME beside it: one prompt. `just handshake tools` (S2.3) runs a seat the builder made for the coder's
# persona in front of the seat API and a mailroom on a throwaway log, through the five tools and the stop gate: two
# prompts. None of them is part of `check`, and CI never runs them. `just handshake --personas coder,reviewer,teamlead,principal`
# (S3.6, D-96) also gives a seat of each persona named two prompts that ask for nothing, and reports each turn's usage by
# its parts. Each one's evidence goes to the office's scratch root, `handshakes/` — `just handshake tools`' too (S3.10).
handshake *args:
    #!/usr/bin/env sh
    set -eu
    if [ "${1:-}" = tools ]; then
        shift
        ./gradlew --console=plain -q :kp-seat-api:handshakeClasspath
        exec java -cp "$(cat kp-seat-api/build/handshake.classpath)" kp.seatapi.handshake.ToolsHandshakeKt --root "$PWD" "$@"
    fi
    ./gradlew --console=plain -q :kp-driver:handshakeClasspath
    exec java -cp "$(cat kp-driver/build/handshake.classpath)" kp.driver.handshake.HandshakeKt --root "$PWD" "$@"


# The adapter's conformance (S4.5; contracts.md §7, §12 "For S4.5", Amendment 118): one program, three parts, one report —
# (a) the handshake's steps models, hooks and tools, as `just handshake` runs them; (b) the fence's probe, as the office check
# runs it; (c) the permission probe: a seat of the coder's persona behind the fence asked to write outside its worktree, to
# read the secrets folder and to run the office's command line. Only (a) blocks: the probes are allowed to fail and report.
# `--adapter <folder>` and `--roster <file>` say which adapter and roster are tried; without them the office's own. The report
# goes to the office's scratch root, `handshakes/`, named on its last line. It spends tokens: no part of `check`, and CI never
# runs it. Exit 0 all passed · 1 the handshake failed · 3 only a probe failed · 2 it could not be tried.
conformance *args: _python-env
    #!/usr/bin/env sh
    set -u
    ./gradlew --console=plain -q :kp-driver:handshakeClasspath :kp-seat-api:handshakeClasspath :kp-driver:probeClasspath :kp-driver:fakeClasspath :kp-daemon:installDist \
        || { echo "conformance: it could not be tried — the build failed" >&2; exit 2; }
    exec java -cp "$(cat kp-driver/build/probe.classpath)" kp.driver.probe.ConformanceKt --root "$PWD" \
        --handshake kp-driver/build/handshake.classpath --tools kp-seat-api/build/handshake.classpath --fake kp-driver/build/fake.classpath \
        --daemon kp-daemon/build/install/kp-daemon --python build/python/bin/python "$@"

git-it:
    git -C ../project add .
    git -C ../project  commit -am "messages"
    git -C ../project  pull 
    git -C ../project  push 
    
