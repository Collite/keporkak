# Keporkak

A rules-driven office for coding stages. S0.2 provides the build and wire models; the daemon and later-stage modules have no runtime behavior yet.

Requires JDK 21, `just`, and Python 3.11–3.14. The Gradle wrapper downloads its fixed, checksum-verified distribution. `just` creates an isolated Python environment under `build/python` from `requirements.txt`; use `KP_PYTHON=/path/to/python` to choose an interpreter before the first run.

```sh
just build          # build all eleven JVM modules and run their checks
just test           # Python checks and Kotlin unit/component specs
just rules          # check S0.1 rules and regenerate the seat personas
just check          # all of the above plus schema and version checks; CI entry point
just schema-check /path/to/project/contracts.md
just office-check   # on the office: what it has, and what Bora must still do (reads only)
```

Before a push, `just lint` (S5.1): the rule, changelog and schema checks and the three specs that are lints, with no build
of the daemon; `just check` runs it first and ends at a red one. `just spec <module>:<Spec>[/<case>]` runs specs by name and
refuses a filter that ran nothing (`office/README.md` §24).

The office is described in `pool/` (roster, offices, budgets; `check-rules.py` validates them), Bora's install steps
and templates are in `office/`, and the ecosystem profiles in `docs/profiles/`.

CI sees the two checked-in schemas. The last command additionally compares their bytes with the JSON blocks in the supplied contracts file and fails even on whitespace drift. Schema/model conformance uses one shared set of 265 examples with Draft 2020-12 validation and date-time format assertions enabled. Messages reject extra fields; records retain the extensions allowed by their schema. Wire models preserve absent fields separately from explicit nulls and retain integral JSON numbers without narrowing them to a machine integer.

The engine's build checks its declared production and test classpath dependencies against `kp-model`, `kp-rules` and the Kotlin standard library. A private decision constructor and module-internal factory are backed by class-file checks on compile tasks and builds, which reject construction references from other modules, including Java factory calls and Kotlin calls that suppress visibility checks. Negative tests inject forbidden dependencies and compile external Kotlin/Java callers in an ignored copy under `build/engine-fixture`, leaving normal build outputs alone.

All modules are in one Gradle build: `kp-model`, `kp-rules`, `kp-engine`, `kp-log`, `kp-facts`, `kp-ops`, `kp-driver`, `kp-seat-api`, `kp-mailroom`, `kp-board`, and `kp-daemon`. Only the model and the decision construction boundary have code in S0.2. The Python `kp` client, agent sessions, log, engine behavior and mailroom belong to later stages.

Beside them, `kp-cast` is KT-a's program (project `kt/architecture.md` §3): one Kotlin Multiplatform module, which reads the cast and an effort's artefacts and marks, depends on no other module, and is left out of the JVM convention and the construction check by name. It has four targets: `macosArm64` (the Mac), `linuxX64` (dsk), `linuxArm64` (a cloud thread's machine, which runs what a Mac built), and `jvm`, which runs its specs. A Mac builds all four; dsk and CI build the two Linux programs and the JVM one, and `just build` links them. `just cast` links the host's program and prints its path on the last line; on Linux on ARM64 it exits 2. The first native build fetches the compiler's toolchain into `~/.konan` (about 2 GB, kept between CI runs). On the Mac, the module's macOS binaries are compiled with `-Xoverride-konan-properties=ignoreXcodeVersionCheck=true`, because the default link asks for full Xcode and the Command Line Tools link this program once that check is skipped (AF-17). No Linux target sees the flag.

`kp-cast cast-check [--cast DIR] [--json] [-v]` is its first command (KT-a S1.1; project `kt/contracts.md` §2, §5, §8): it reads a cast folder — `personalities/<id>.md`, `crafts/<id>/CRAFT.md`, `lenses/<id>.md`, `resources/<id>.md`, `tones/<id>.md`, `types/<id>/TYPE.md` with `template.md` beside it, `titles/<id>.md`, and `markers.yaml` — holds each file to its kind's form and the cast to its rules across files, and names every breach in one run, sorted, one a line: `<path>: <rule>: <text>`, or with `--json` one object a line with `level`, `path`, `rule` and `text`; `ok` lines only with `-v`. The cast is `--cast`, else `$KP_CAST`; with neither it exits 2 and names both (the contract's third place, the checkout the program was built from, is not built). It reads no profile. Exit 0: it holds · 1: it does not, each cause named · 2: it could not be read — a `form` other than 1, a file that cannot be opened, YAML that cannot be read (an anchor, an alias, a key written twice and a tag among it), or a cast folder that is not there; those lines go to standard error, the findings to standard output. The rule ids: of a form — `front-matter`, `field-missing`, `field-unknown`, `field-shape`, `heading-missing`, `heading-order`, `id-name`, `kind-folder`, `type-template`, `place`, `markers-missing`; across files — `id-missing`, `makes-crafts`, `requires-cycle`, `own-type`, `tone-default`, `granted-by`, `id-unique`, `marks-role`, `personality-names`; what could not be read — `form`, `unreadable`. A fixture cast that keeps every form and rule is `kp-cast/src/commonTest/fixtures/cast/`: `just cast`, then the printed program with `cast-check --cast kp-cast/src/commonTest/fixtures/cast`, exits 0.

Library versions and their verification sources are recorded in `gradle/libs.versions.toml`; Python tooling versions and sources are in `requirements.txt`. The SDK API compilation spec checks both ACP 0.34.0 and MCP 0.16.0 with the selected Kotlin compiler. No check starts an agent or reaches a live target.

To record a message carried by Bora before the daemon exists (contracts.md §3, §12):

```sh
just record review-request --from coder --to teamlead --stage KP/P0/S0.3
just record verdict --from reviewer --to coder --stage KP/P0/S0.3 --args verdict=PASS --re m-hand-000004
# One complete message, with its own ids, sequence and timestamps, is a second way in:
just record < message.json
```

From the command line the recorder assigns what the mailroom would: the id `m-hand-<6 digits>` (unique across the project's hand logs), the thread (its own id, or that of the message `--re` answers, which must be in the same hand log), the sequence number (running per hand log), `at`, `created`, and `by: "hand:<the sender's role>"`; the subject is the kind and the stage. An `--args` value is JSON when it parses as JSON, otherwise a string. The project checkout defaults to the office's in `pool/offices.yaml` (`--project` overrides it). Either way the message is validated before any path is created. Stage traffic goes to `mail/<effort>/_hand/p<n>-s<n.m>.jsonl`; unscoped traffic (`--effort` instead of `--stage`) to `mail/<effort>/_hand/office-<office>-<yyyy>-<mm>.jsonl`. The recorder appends one UTF-8 JSON line under a lock and syncs it to disk; it never writes the daemon's log. Invalid input leaves existing log bytes unchanged.
