#!/usr/bin/env python3
"""Keporkak rules: validate the three YAML files against each other and render the catalogue as markdown.

Checks (each a line of output; exit 1 if any FAIL):
  - every transition in stage-lifecycle.yaml names a kind that exists in message-kinds.yaml
  - every kind whose `fires` names a stage transition has that transition in the lifecycle (by from→to)
  - every kind's `from` roles exist in engagement.yaml:roles (or are 'mailroom'/'the asker' forms)
  - every state referenced by a transition exists; every non-terminal state has an exit; every active state is reachable
  - cycles in the stage chart: with the capped edges and the Bora-gate states removed, the graph must be acyclic
  - graduation.never kinds exist
  - P-10: the mailroom sends only declared effects, the daemon sends nothing; every robot rule sends a kind its role may send
  - pool/ (contracts.md §9): the three files' shapes; every level is a line of the order; the review floor is a model of
    it; office and subscription names; every {roster: …}, {office: …} and {budget: …} value the rules use resolves
Usage: python3 scripts/check-rules.py [--pool DIR] [--render out.md] [--self-test] [--trace WALK]
  --trace WALK  also prints the named walk as a `WALK <json>` line and, after each step, a `TRACE <json>` line: whether
                it was refused, the transitions it fired and every stage's state — the engine's second opinion (S1.2).
                WALK is a walk's name in rules/walks/, or the path of a walk file: then that walk alone is run (S2.8)
"""
import sys, re, yaml, pathlib, itertools, subprocess, json, copy, hashlib, shutil, tempfile

# The checkout this script is part of: where kp-rules' loader is built from (KP S5.2 T5). --root names another folder whose
# rule files are checked — a self-test's copy of the checkout's with one edit (rules/fixtures/*.yaml, `given: {edit: …}`).
CHECKOUT = pathlib.Path(__file__).resolve().parents[1]
# Every key a walk's step may expect (KP S5.2 T6): kp-engine's Expectations.KEYS, in its order. `--expects` prints them.
EXPECTS = ("state", "states", "seats", "transitions", "sends", "wakes", "rules", "held", "class", "result",
           "refused", "refusal_contains", "refused_by")
if "--expects" in sys.argv:
    print("\n".join(EXPECTS))
    sys.exit(0)
ROOT = pathlib.Path(sys.argv[sys.argv.index("--root") + 1]).resolve() if "--root" in sys.argv else CHECKOUT

# YAML 1.2 booleans: `on` is a field name and `off` is an office value.
class RulesLoader(yaml.SafeLoader):
    pass
RulesLoader.yaml_implicit_resolvers = {
    key: [(tag, pattern) for tag, pattern in resolvers if tag != "tag:yaml.org,2002:bool"]
    for key, resolvers in yaml.SafeLoader.yaml_implicit_resolvers.items()
}
RulesLoader.add_implicit_resolver("tag:yaml.org,2002:bool", re.compile(r"^(?:true|false)$", re.I), list("tTfF"))
def load_yaml(text):
    return yaml.load(text, Loader=RulesLoader)

# KP S5.9: every walk of rules/walks/ as it is written, a `WALK <json>` line each, and nothing checked — what kp-engine's
# walksThatNeedNoRobot reads of each walk's steps, at once (asked a walk at a time it outran the spec's five minutes).
if "--definitions" in sys.argv:
    for path in sorted((ROOT / "rules/walks").glob("*.yaml")):
        print("WALK "+json.dumps(load_yaml(path.read_text()),sort_keys=True))
    sys.exit(0)

# Exercise the same command-line validator on small, isolated rule documents.
if "--self-test" in sys.argv:
    total = failures = 0
    for fixture in sorted((ROOT / "rules/fixtures").rglob("*.yaml")):
        spec = load_yaml(fixture.read_text())
        for index, scenario in enumerate(spec["scenarios"]):
            total += 1
            if "edit" in scenario["given"]:
                # A scenario that is an edit of the checkout's own rule files (KP S5.2 T5): run whole on a copy, where the
                # loader is asked too — its verdict and this script's are one.
                copied = pathlib.Path(tempfile.mkdtemp(prefix="edit-", dir=(CHECKOUT / "build").resolve()))
                try:
                    for folder in ("rules", "robots", "pool", "agents"):
                        shutil.copytree(CHECKOUT / folder, copied / folder, ignore=shutil.ignore_patterns("fixtures"))
                    for edit in scenario["given"]["edit"]:
                        edited = copied / edit["file"]
                        text = edited.read_text()
                        if edit["replace"] not in text:
                            raise SystemExit(f"FAIL {fixture.name} / {scenario['name']}: {edit['file']} holds no {edit['replace']!r}")
                        edited.write_text(text.replace(edit["replace"], edit["with"], 1))
                    result = subprocess.run([sys.executable, __file__, "--root", str(copied)], text=True, capture_output=True)
                finally:
                    shutil.rmtree(copied, ignore_errors=True)
            else:
                result = subprocess.run(
                    [sys.executable, __file__, "--fixture", str(fixture), "--scenario", str(index)],
                    text=True, capture_output=True,
                )
            output = result.stdout.splitlines()
            actual_failures = [line.removeprefix("FAIL ") for line in output if line.startswith("FAIL ")]
            actual_warnings = [line.removeprefix("WARN ") for line in output if line.startswith("WARN ")]
            expected = scenario["expect"]
            matches = (
                not result.stderr
                and result.returncode == (1 if expected.get("failures") else 0)
                and actual_failures == expected.get("failures", [])
                and actual_warnings == expected.get("warnings", [])
                and all(line in output for line in expected.get("output", []))
            )
            print(("ok   " if matches else "FAIL ") + spec["name"] + " / " + scenario["name"])
            if not matches:
                failures += 1
                print("     expected:", expected)
                print("     observed failures:", actual_failures, "warnings:", actual_warnings)
                if result.stderr:
                    print(result.stderr.rstrip())
    if not total:
        failures += 1
        print("FAIL no self-test fixtures found")
    print(f"SELF-TEST: {'FAIL' if failures else 'PASS'} ({total} scenarios, {failures} failures)")
    sys.exit(1 if failures else 0)

# ---- One validator (KP S5.2 T5; spike 2 §5): kp-rules' loader is asked first, and its problems are this script's.
# What the daemon loads is what passes here: a field, a block or a form the loader refuses fails the check too. The loader is
# kp-rules' `Rules.load`, run on the JVM from the jar `:kp-rules:jar` builds — kp-rules and kp-model, never the daemon (the
# lint builds no daemon, S5.1 T4) — through a Java source file of one class. Its verdict is kept under build/rules-loader/,
# keyed by the rule files' hash and the loader's own sources: a second lint of the same files starts no JVM and no Gradle.
# It is asked where this script checks a checkout's rules whole — `just rules`, an edit scenario of the self-test — and the
# checkout it is part of can build it. It is not asked by --fixture (a partial rule set no loader reads), by --trace (the
# walker's second opinion, run by the specs inside Gradle), nor by --pool (a spec's pool beside master's rules; those specs
# hold the two validators' words side by side), nor in a copy of the scripts with no build beside them: there the checks
# below are this script's alone, and it says so.
#
# What below is the loader's too, and why it stays (S5.2 T5): the form and reference checks of the four rules files, the
# robots and the personas (kp-rules Read.kt, ReadRobots.kt, Check.kt — "in its words"), the chart's exits, reachability and
# capped cycles (Check.kt), P-10 and the blocks (Check.kt), and pool/ (ReadPool.kt) — each says what the loader says, and a
# line the loader said already is said once (`fail`). They stay for the three seams where the loader is not asked: the
# self-test's --fixture scenarios (a partial set), --pool (the specs that hold both validators to the same words, among them
# TheOfficeIsDskSpec, ThePoolsTwoKeysSpec and test_pool_validation.py), and the tests' copies of the scripts. Taking them out is
# a stage of its own: those seams first ask the loader.
# What below is this script's alone — the loader makes none of it: the walker (rules/walks/, `--trace`: the second opinion on
# every walk, the engine's being the first), the warning on overlapping transitions (a satisfiability guess the loader does
# not make: it judges, it does not warn), and the catalogue (`--render`).
LOADER = CHECKOUT / "build/rules-loader"
LOADER_SOURCE = r"""
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** check-rules.py's way to kp-rules' loader (KP S5.2 T5): the files a manifest names, loaded; each problem on a line. */
public class RulesLoader {
    public static void main(String[] args) throws Exception {
        Map<String, String> texts = new LinkedHashMap<>();
        for (String line : Files.readAllLines(Path.of(args[0]))) {
            int tab = line.indexOf('\t');
            texts.put(line.substring(0, tab), Files.readString(Path.of(line.substring(tab + 1))));
        }
        for (Object problem : kp.rules.Rules.INSTANCE.load(texts).getProblems()) System.out.println(problem);
    }
}
"""
LOADER_INIT = r"""
gradle.projectsEvaluated {
    def rules = rootProject.project(':kp-rules')
    rules.tasks.register('rulesLoaderClasspath') {
        dependsOn rules.tasks.named('jar'), rules.configurations.runtimeClasspath
        def out = new File(rootProject.layout.buildDirectory.get().asFile, 'rules-loader/classpath')
        doLast {
            out.parentFile.mkdirs()
            out.text = ([rules.tasks.named('jar').get().archiveFile.get().asFile] + rules.configurations.runtimeClasspath.files).join(File.pathSeparator) + '\n' + System.getProperty('java.home') + '\n'
        }
    }
}
"""

def rule_files(root):
    """The files the daemon reads as the rule set (kp-daemon's RuleFiles), by their path in the checkout."""
    files = [f"rules/{name}.yaml" for name in ("stage-lifecycle", "message-kinds", "engagement", "vocabulary")]
    files += [f"robots/{path.name}" for path in sorted((root / "robots").glob("*.yaml"), key=lambda path: path.name)]
    files += [f"pool/{name}.yaml" for name in ("roster", "offices", "budgets")]
    agents = root / "agents"
    files += [f"agents/{path.name}/AGENT.md" for path in sorted(agents.iterdir(), key=lambda path: path.name) if (path / "AGENT.md").is_file()] if agents.is_dir() else []
    return files

def digest(lines):
    return hashlib.sha256("".join(line + "\n" for line in lines).encode()).hexdigest()

def loader_sources():
    """What the loader's verdict also depends on: its own sources and its build."""
    paths = [path for folder in ("kp-rules/src/main", "kp-model/src/main") for path in sorted((CHECKOUT / folder).rglob("*")) if path.is_file()]
    paths += [CHECKOUT / name for name in ("kp-rules/build.gradle.kts", "kp-model/build.gradle.kts", "gradle/libs.versions.toml")]
    return digest(f"{path.relative_to(CHECKOUT)} {hashlib.sha256(path.read_bytes()).hexdigest()}" for path in paths if path.is_file())

def ask_the_loader(root):
    """The loader's problems with the rule files of [root], each as `Problem.toString()` gives it; a list."""
    files = rule_files(root)
    missing = [name for name in files if not (root / name).is_file()]
    if missing:
        return [f"{name}: missing" for name in missing]
    sources = loader_sources()
    key = digest([f"{name} {hashlib.sha256((root / name).read_bytes()).hexdigest()}" for name in sorted(files)] + [sources])
    verdict = LOADER / "verdicts" / key
    if verdict.is_file():
        return verdict.read_text().splitlines()
    LOADER.mkdir(parents=True, exist_ok=True)
    classpath, built = LOADER / "classpath", LOADER / "classpath.key"
    if not (classpath.is_file() and built.is_file() and built.read_text() == sources):
        (LOADER / "classpath.gradle").write_text(LOADER_INIT)
        made = subprocess.run([str(CHECKOUT / "gradlew"), "--console=plain", "-q", "--init-script", str(LOADER / "classpath.gradle"), ":kp-rules:rulesLoaderClasspath"],
                              cwd=CHECKOUT, text=True, capture_output=True)
        if made.returncode != 0 or not classpath.is_file():
            return [f"the loader could not be built: {(made.stdout + made.stderr).strip().splitlines()[-1:] or ['no output']}"]
        built.write_text(sources)
    jars, java_home = classpath.read_text().splitlines()[:2]
    (LOADER / "RulesLoader.java").write_text(LOADER_SOURCE)
    manifest = LOADER / f"manifest-{key}"
    manifest.write_text("".join(f"{name}\t{root / name}\n" for name in files))
    try:
        asked = subprocess.run([str(pathlib.Path(java_home) / "bin/java"), "-cp", jars, str(LOADER / "RulesLoader.java"), str(manifest)], text=True, capture_output=True)
    finally:
        manifest.unlink(missing_ok=True)
    if asked.returncode != 0:
        return [f"the loader could not be asked: {(asked.stderr.strip().splitlines() or ['exit ' + str(asked.returncode)])[0]}"]
    verdict.parent.mkdir(parents=True, exist_ok=True)
    verdict.write_text(asked.stdout)
    return asked.stdout.splitlines()

LOADER_PROBLEMS = []
if "--fixture" not in sys.argv and "--trace" not in sys.argv and "--pool" not in sys.argv:
    if (CHECKOUT / "gradlew").is_file() and (CHECKOUT / "kp-rules/build.gradle.kts").is_file():
        LOADER_PROBLEMS = ask_the_loader(ROOT)
        for problem in LOADER_PROBLEMS: print("FAIL", problem)
        if not LOADER_PROBLEMS: print("ok   kp-rules' loader takes the rule files")
    else:
        print("ok   kp-rules' loader is not asked: no build beside this copy of the script — the checks below are its own")

L = load_yaml((ROOT / "rules/stage-lifecycle.yaml").read_text())
K = load_yaml((ROOT / "rules/message-kinds.yaml").read_text())["kinds"]
E = load_yaml((ROOT / "rules/engagement.yaml").read_text())

FIXTURE = "--fixture" in sys.argv
TRACE = sys.argv[sys.argv.index("--trace") + 1] if "--trace" in sys.argv else None
W = []
V = load_yaml((ROOT / "rules/vocabulary.yaml").read_text()) if not FIXTURE else {"facts": {}, "operations": {}}
if FIXTURE:
    spec = load_yaml(pathlib.Path(sys.argv[sys.argv.index("--fixture") + 1]).read_text())
    scenario = spec["scenarios"][int(sys.argv[sys.argv.index("--scenario") + 1])]
    given = scenario["given"]
    L = {
        "states": given.get("states", {"planned": {}, "exited": {"terminal": True}}),
        "active_states": ["planned"],
        "counters": given.get("counters", []),
        "transitions": given["transitions"],
    }
    K = given.get("kinds", {"started": {
        "from": "coder", "to": "teamlead", "guard": "-", "args": {},
        "class": {"default": "A"}, "window": "stage", "max_fires": None, "deadline": None, "expiry": [], "require": [],
    }})
    # The roles master's pool names besides — the roster reserves a model for the principal (contracts.md §9).
    E = {"roles": {"coder": {}, "teamlead": {}, "principal": {}}, "graduation": {"never": []},
         "mailroom_declared_effects": given.get("mailroom_declared_effects", []), "caps": given.get("caps", {}),
         "presets": given.get("presets", ["bora"]), "gauges": given.get("gauges", {})}
    if "second_key" in given:
        E["second_key"] = given["second_key"]
    if "stop_gate" in given:
        E["stop_gate"] = given["stop_gate"]
    V = given.get("vocabulary", V)
    W = given.get("walks", [])
def robot_order(robot):
    """A robot file's `order:` when it is a whole number, as the daemon's loader reads it; else None."""
    order=robot.get("order") if isinstance(robot,dict) else None
    if isinstance(order,bool) or not isinstance(order,(int,float)) or order<0 or not float(order).is_integer():return None
    return int(order)
# The active robots are asked the lowest `order:` first (contracts.md §8, Amendment 45; D-118); a fixture's robots in the
# order its scenario lists them. A file whose order is not whole goes last, by name: its FAIL is the walk's verdict.
ROBOTS = ([(f"fixture-{index}.yaml", robot) for index, robot in enumerate(given.get("robots", []))]
          if FIXTURE else sorted(((path.name, load_yaml(path.read_text())) for path in sorted((ROOT / "robots").glob("*.yaml"))),
                                 key=lambda item:(robot_order(item[1]) is None, robot_order(item[1]) or 0, item[0])))
ROBOT_THRESHOLDS = {name:value for _,robot in ROBOTS for name,value in robot.get("thresholds",{}).items()}
# The loader's problems are the check's first failures; a check below that says one in the same words says it once, and one
# that says it at more length ("<the loader's words> — <why>") is printed and counted as the same failure.
fails = list(LOADER_PROBLEMS)
def fail(m):
    if m in LOADER_PROBLEMS: return
    if not any(m.startswith(problem + " — ") for problem in LOADER_PROBLEMS): fails.append(m)
    print("FAIL", m)
def ok(m): print("ok  ", m)

states = set(L["states"])
trans = L["transitions"]
roles = set(E["roles"])
PARTIES = {"bora", "daemon", "mailroom", "ledger", "board"}   # contracts.md §1
RESERVED_STATES = {"*", "*active", "*previous"}             # contracts.md §4.1, and `*` (any state) on master

MISSING = object()
def path_value(root, path):
    value=root
    for part in str(path).split("."):
        if isinstance(value,dict): value=value.get(part,MISSING)
        elif isinstance(value,list) and part.isdigit() and int(part)<len(value): value=value[int(part)]
        else: return MISSING
    return value

PERSONA_FRONTMATTERS = {}

def persona_frontmatter(source):
    """A persona's frontmatter, read once; one without a frontmatter block is a FAIL that names its file, and reads as
    empty, so every other check still runs (S3.11 T8, Collite/keporkak#67, 6)."""
    if source not in PERSONA_FRONTMATTERS:
        found = re.match(r"---\n(.*?)\n---", source.read_text(), re.S)
        if found is None:
            fail(f"{source.relative_to(ROOT)}: no frontmatter — the persona's first line is not '---', or no '---' line closes it")
        PERSONA_FRONTMATTERS[source] = (load_yaml(found.group(1)) if found else {}) or {}
    return PERSONA_FRONTMATTERS[source]

def persona_modes(role):
    source = ROOT / "agents" / role / "AGENT.md"
    if not source.is_file():
        return {}
    return persona_frontmatter(source).get("modes", {}) or {}
ALL_MODES = {mode for persona in sorted((ROOT / "agents").glob("*/AGENT.md")) for mode in persona_modes(persona.parent.name)}

def sender_thresholds(senders):
    """A `{robot: …}` outside a robot names a threshold of the robot file of the kind's own sender (contracts.md §4.1)."""
    names = {part.strip() for part in str(senders or "").split("|")}
    return {name for _, robot in ROBOTS if robot.get("role") in names for name in robot.get("thresholds", {})}

# The blocks of requirements a `{holds: …}` may name (contracts.md §4.1, Amendment 7) — `second_key`. `stop_gate` is
# none (Amendment 19): it is judged only when a turn is about to end, and a rule whose requirement equals its own
# repeats nothing.
BLOCKS = {name: E[name].get("require", []) for name in ("second_key",) if isinstance(E.get(name), dict)}
# KP S5.8 T4: the gauges, by name — a table in the rules, position to values (D-418).
GAUGES = E.get("gauges") if isinstance(E.get("gauges"), dict) else {}

# An attestation is described in prose (contracts.md §4.4): the loader reads its description as text, and so does this.
for name, description in (V.get("attestations") or {}).items():
    if not isinstance(description, str): fail(f"attestations.{name} must be text")

def named_blocks(requirement):
    """The blocks a requirement names with {holds: …}, inside any and not too."""
    if not isinstance(requirement, dict): return
    if isinstance(requirement.get("holds"), str): yield requirement["holds"]
    for item in requirement.get("any", []) if isinstance(requirement.get("any"), list) else []: yield from named_blocks(item)
    if "not" in requirement: yield from named_blocks(requirement["not"])

# One block never names another — itself included — so no evaluation runs in a circle (contracts.md §4.1, Amendment 9).
for name, requirements in BLOCKS.items():
    for named in sorted({block for requirement in requirements or [] for block in named_blocks(requirement)}):
        fail(f"{name}: names the block '{named}' — a block never names a block")

def counted_as(kind_name, kind, by_robot, reply):
    """What a message of [kind] is counted among for its cap, and that cap when it is one of its own: S5.17 T6's robots' sends
    apart from the others'; S5.4 T12's replies to a kind `max_fires_in_reply_to` names, apart from the rest."""
    apart = kind.get("max_fires_in_reply_to") or {}
    replied = reply.get("kind") if isinstance(reply, dict) else None
    if apart:
        return ((kind_name, "re:" + replied), apart[replied]) if replied in apart else ((kind_name, "re:others"), None)
    return (kind_name if "max_fires_by_robots" not in kind else (kind_name, "robots" if by_robot else "others")), None

def manager_of(role):
    """S5.4 T3: a role's manager, as `to: {manager: from}` reads it — its asks_first, else its reports_to; None off the line."""
    place = E.get("roles", {}).get(role) or {}
    return place.get("asks_first") or place.get("reports_to")

def check_destination(to, owner):
    if isinstance(to, str) and to not in roles | PARTIES:
        fail(f"{owner}: unknown destination '{to}'")

# A declared emit carries the args its kind requires (contracts.md §4.2, Amendment 16): every arg it gives is declared,
# every required one is given, and a value written as a literal is of the declared type and in the declared enum.
# A value the mailroom resolves at run time ({arg: …}, {re: …}, {fact: …}) is the engine's to check.
# A boolean is no number, and a number with no fraction is an integer, `1.0` too — as the engine types an arg at run
# time and as JSON Schema reads `integer`; the Kotlin loader reads them so as well (issue #26).
ARG_TYPES = {"string": lambda v: isinstance(v, str), "boolean": lambda v: isinstance(v, bool),
             "integer": lambda v: (isinstance(v, int) and not isinstance(v, bool)) or (isinstance(v, float) and v.is_integer()),
             "number": lambda v: isinstance(v, (int, float)) and not isinstance(v, bool),
             "array": lambda v: False, "object": lambda v: False}
def same_literal(a, b):
    """Two literals of a rules file are the same: a boolean only as a boolean (Python's `True == 1` is not the rules')."""
    return isinstance(a, bool) == isinstance(b, bool) and a == b
def literal_text(value):
    return ("true" if value else "false") if isinstance(value, bool) else str(value)
def filled(args, stage):
    """S5.17 T7: the texts a rule writes for a message it sends, each `{seat}` and `{stage}` filled in — the seat its own args
    name, the stage it is about — as the engine fills them (`filled`, Engine.kt)."""
    seat = args.get("seat") if isinstance(args, dict) else None
    def fill(value):
        if isinstance(value, str):
            if isinstance(seat, str): value = value.replace("{seat}", seat)
            if isinstance(stage, str): value = value.replace("{stage}", stage)
            return value
        if isinstance(value, list): return [fill(item) for item in value]
        return value
    return {name: fill(value) for name, value in args.items()} if isinstance(args, dict) else args

def check_emit_args(effect, owner):
    if not isinstance(effect, dict) or "emit" not in effect or not isinstance(K.get(effect["emit"]), dict):
        return
    kind, declared = effect["emit"], K[effect["emit"]].get("args") or {}
    given = effect.get("args") or {}
    for name in given:
        if name not in declared: fail(f"{owner}: emit '{kind}' gives undeclared arg '{name}'")
    for name, spec in declared.items():
        if isinstance(spec, dict) and spec.get("required") and name not in given:
            fail(f"{owner}: emit '{kind}' lacks required arg '{name}'")
    for name, value in given.items():
        spec = declared.get(name)
        if not isinstance(spec, dict) or not isinstance(value, (str, bool, int, float)):
            continue
        if "enum" in spec and not any(same_literal(value, item) for item in spec["enum"]):
            fail(f"{owner}: emit '{kind}' arg '{name}' is not one of {' | '.join(literal_text(item) for item in spec['enum'])}")
        elif "enum" not in spec and spec.get("type") in ARG_TYPES and not ARG_TYPES[spec["type"]](value):
            fail(f"{owner}: emit '{kind}' arg '{name}' is not {spec['type']}")

# KP S5.5 T3, T6, T8: an effect on a budget — `spend` and `move` on a transition or a kind, `reset: day` on a kind — names a
# budget of engagement.yaml:budgets (a move may name it by an argument); `units` a whole number or a value.
def check_budget_effect(effect, owner):
    if not isinstance(effect, dict): return
    for form in ("spend", "move"):
        if form in effect:
            name = effect[form]
            if isinstance(name, str):
                if name not in (E.get("budgets") or {}): fail(f"{owner}: unknown budget '{name}'")
            elif form == "spend": fail(f"{owner}: spend names its budget")
    if "reset" in effect and effect["reset"] != "day": fail(f"{owner}: reset must be day")

# All executable names are resolved against the closed vocabulary and rule owners (issue #4).
# `{robot: …}` resolves against one robot's thresholds: the robot's own, or — outside a robot — those of the robot
# file of the rule's sender (`thresholds`). A `since:` names a kind or `{wake: <mode>}` of a persona: the robot's own.
def check_references(value, owner, robot=None, thresholds=frozenset()):
    if isinstance(value, dict):
        namespaces = {"fact": V["facts"], "op": V["operations"],
                      "do": V["operations"], "cap": E.get("caps", {}),
                      "kind": K, "emit": K, "attest": V.get("attestations", {}), "counter": L.get("counters", {}), "count": L.get("counters", {}), "robot": robot.get("thresholds",{}) if robot is not None else thresholds,
                      "holds": BLOCKS}
        labels = {"fact": "fact", "op": "operation", "do": "operation",
                  "cap": "cap", "kind": "kind", "emit": "kind", "attest": "attestation", "counter": "counter", "count": "counter", "robot": "robot threshold",
                  "holds": "engagement block"}
        for key, item in value.items():
            if key == "holds" and item == "stop_gate":
                fail(f"{owner}: {{holds: stop_gate}} — stop_gate is no block a {{holds: …}} may name: it is judged only when a turn is about to end")
            elif key in namespaces and isinstance(item, str) and item not in namespaces[key]:
                fail(f"{owner}: unknown {labels[key]} '{item}'")
            if key == "since" and isinstance(item, str) and item not in K:
                fail(f"{owner}: unknown kind '{item}'")
            if key == "since" and isinstance(item, dict) and isinstance(item.get("wake"), str):
                modes = persona_modes(robot["role"]) if robot is not None else ALL_MODES
                if item["wake"] not in modes:
                    fail(f"{owner}: unknown {'own ' if robot is not None else ''}persona mode '{item['wake']}'")
            if key == "engagement" and isinstance(item, str) and path_value(E, item) is MISSING:
                fail(f"{owner}: unknown engagement value '{item}'")
            if key == "fact" and isinstance(item, str) and item.endswith(".state") and item.removesuffix(".state") in machines:
                known = set(machines[item.removesuffix(".state")]["states"])
                for comparison in ("eq", "ne", "in"):
                    compared = value.get(comparison)
                    for state in (compared if isinstance(compared, list) else [compared]):
                        if isinstance(state, str) and state not in known:
                            fail(f"{owner}: unknown state '{state}' in {item.removesuffix('.state')}")
            if key not in ("since",) or not isinstance(item, dict):
                check_references(item, owner, robot, thresholds)
    elif isinstance(value, list):
        for item in value:
            check_references(item, owner, robot, thresholds)

def contains_number(value):
    if isinstance(value, bool):
        return False
    if isinstance(value, (int, float)):
        return value != 0
    if isinstance(value, dict):
        return any(contains_number(item) for item in value.values())
    if isinstance(value, list):
        return any(contains_number(item) for item in value)
    return False

def check_requirement_form(requirement,owner):
    forms={"fact","arg","msg","re","counter","attest","signed","op","holds","any","not","always"}
    if not isinstance(requirement,dict) or len(set(requirement)&forms)!=1:
        fail(f"{owner}: unknown requirement form")
        return
    form=next(iter(set(requirement)&forms))
    if form=="any":
        if not isinstance(requirement[form],list):fail(f"{owner}: any must contain requirements")
        else:
            for item in requirement[form]:check_requirement_form(item,owner)
    elif form=="not":
        if isinstance(requirement[form],dict) and "not" in requirement[form]:fail(f"{owner}: a requirement negates a negation")
        check_requirement_form(requirement[form],owner)
    elif form=="always":
        if not isinstance(requirement[form],bool):fail(f"{owner}: always must be boolean")
    elif not isinstance(requirement[form],str):fail(f"{owner}: requirement name must be a string")
    # S5.6 T11: `thread` too — the loader's MessageField, the engine's and the walker's.
    elif form=="msg" and requirement[form] not in ("by","from","to","stage","thread"):fail(f"{owner}: unknown message field")
    elif form=="re" and requirement[form] not in ("kind","class","from","to"):fail(f"{owner}: unknown reply field")
    elif form=="signed" and requirement[form]!="bora":fail(f"{owner}: unknown signer")
    elif form=="op" and requirement.get("eq") not in ("ok","failed"):fail(f"{owner}: unknown operation result")

def check_requirements(requirements, owner, robot=None, thresholds=frozenset()):
    if not isinstance(requirements,list):
        fail(f"{owner}: require must be a list")
        return
    for requirement in requirements:check_requirement_form(requirement,owner)
    check_references(requirements, owner, robot, thresholds)
    if contains_number(requirements):
        fail(f"{owner}: literal number inside a requirement")

machines = {"stage": L}
for name in ("found_item", "flag_thread", "seat", "phase", "presence"):
    if name in L:
        machines[name] = L[name]
all_transitions = [(name, transition) for name, machine in machines.items() for transition in machine["transitions"]]
# KP S6.7 T5: request.lines_unknown, as the mailroom gives it (kp-mailroom TicketLines.kt) — the walker's own reading of it.
OFFICE_COMMANDS = ("inbox", "status", "seats", "plan", "holds", "budgets", "budget", "gauge", "settings", "messages", "log", "transcript",
                   "view", "feed", "show", "seen", "help", "check", "approve", "decline", "rule", "reverse", "queue", "away", "tell",
                   "break", "reseat", "remove", "as", "stop", "start", "restart", "swap-back")
BY_HAND = re.compile(r"\bgh\s+pr\s+merge\b|\bgit\s+merge\b|\bgit\s+push\b.*\b(master|main)\b")
def outcomes_named(requirement):
    """The outcomes an `arg: outcome` requirement of [requirement] names, at any depth of `any`."""
    if not isinstance(requirement,dict):return []
    if requirement.get("arg")=="outcome":
        value=requirement.get("eq",requirement.get("in"))
        return [value] if isinstance(value,str) else [item for item in value or [] if isinstance(item,str)]
    return [name for item in requirement.get("any",[]) for name in outcomes_named(item)]
def outcomes_followed(stage_state):
    """What a ruling is followed by from where the stage stands: each transition heard by `ruling` — of the stage from its state, of a
    companion machine from any — and each robot rule on a delivered ruling; one that names no outcome follows every one (None)."""
    requires=[]
    for name,machine in machines.items():
        for transition in machine["transitions"]:
            if transition.get("kind")!="ruling":continue
            sources=[part.strip() for part in re.split(r"[|,]",str(transition.get("from","*")))]
            if name=="stage" and "*" not in sources and stage_state is not None and stage_state not in sources:continue
            requires.append(transition.get("require") or [])
    for _,robot in ROBOTS:
        for rule in robot.get("rules",[]):
            if (rule.get("on") or {}).get("delivered")=="ruling":requires.append(rule.get("if") or [])
    followed=set()
    for require in requires:
        named=[name for item in require for name in outcomes_named(item)]
        if not named:return None
        followed.update(named)
    return followed
def lines_unknown(lines, stage_state):
    for line in lines if isinstance(lines,list) else []:
        words=str(line).split()
        rest=words[1:] if words[:1]==["kp"] else words[2:] if words[:2]==["sudo","kp"] else None
        if rest is None:
            if BY_HAND.search(str(line)):return f"'{line}' merges by hand, which no rule follows"
            continue
        if not rest:return f"'{line}' names no command of the office's"
        if rest[0] not in OFFICE_COMMANDS:return f"'{line}': the office has no command '{rest[0]}'"
        if rest[0]!="rule":continue
        tail,at=rest[1:],0
        if not tail:return f"'{line}' names no ticket"
        if tail[0].startswith("<"):
            while at<len(tail) and not tail[at].endswith(">"):at+=1
            if at==len(tail):return f"'{line}': the ticket's '<' is not closed"
        elif not re.match(r"^#?[0-9]+$",tail[0]):return f"'{line}': '{tail[0]}' is no ticket"
        if at+1>=len(tail):return f"'{line}' names no outcome"
        outcome=tail[at+1]
        if not re.match(r"^[a-z][a-z_-]*$",outcome):return f"'{line}': '{outcome}' is no outcome"
        followed=outcomes_followed(stage_state)
        if followed is not None and outcome not in followed:return f"'{line}': no rule follows the outcome '{outcome}'"
    return ""
seen_ids = set()
for machine, transition in all_transitions:
    owner = transition.get("id", f"{transition['from']}→{transition['to']}")
    if "require" not in transition:
        fail(f"{owner}: guard has no machine form")
        continue
    for field in ("id", "on", "effects"):
        if field not in transition:
            fail(f"{owner}: missing {field}")
    if owner in seen_ids:
        fail(f"{owner}: duplicate transition id")
    seen_ids.add(owner)
    event = transition.get("on", "message")
    if event not in ("message", "op-result", "expiry", "fact"):
        fail(f"{owner}: unknown trigger '{event}'")
    if event != "fact" and transition.get("kind") not in K:
        fail(f"{owner}: unknown kind '{transition.get('kind')}'")
    thresholds = sender_thresholds(K.get(transition.get("kind"), {}).get("from"))
    check_requirements(transition["require"], owner, thresholds=thresholds)
    check_references(transition.get("effects", []), owner, thresholds=thresholds)
    for effect in transition.get("effects", []):
        # S5.4 T5, T8: a `hold`, and `wait:` beside `if:`, are the loader's to judge — asked above; no copy of its checks here.
        if not isinstance(effect, dict) or not set(effect) & {"do", "emit", "count", "hold", "spend", "move"}:
            fail(f"{owner}: unknown effect")
        check_budget_effect(effect, owner)
        if "emit" in effect and effect["emit"] not in E["mailroom_declared_effects"]:
            fail(f"{owner}: undeclared mailroom emit '{effect['emit']}'")
        if isinstance(effect, dict) and "emit" in effect:
            check_destination(effect.get("to"), owner)
            check_emit_args(effect, owner)
        if "if" in effect:
            check_requirements([effect["if"]], owner, thresholds=thresholds)
    for requirement in transition["require"]:
        if "op" in requirement and event != "op-result":
            fail(f"{owner}: operation result outside op-result trigger")
    known_states = set(machines[machine]["states"])
    for state in (transition["from"], transition["to"]):
        if state not in known_states and state not in RESERVED_STATES:
            fail(f"{owner}: unknown state '{state}' in {machine}")
if not fails:
    ok(f"every guard has a machine form: {len(all_transitions)} transitions with id, on, require and effects")

# A conservative satisfiability check: unknown relationships warn instead of hiding overlap.
COMPARISONS = {"eq", "ne", "in", "gt", "gte", "lt", "lte"}
class Gauged:
    """KP S5.8 T5: a gauge's limit, whose number the position in force gives at each judgement — a symbol the check compares only
    with itself: `lt` it and `gte` it cannot both hold."""
    def __init__(self, name): self.name = name
    def __eq__(self, other): return isinstance(other, Gauged) and other.name == self.name
    def __hash__(self): return hash(self.name)
# Each comparison with a symbol as the interval of numbers it leaves, as (low, low included, high, high included) against it: -1 below
# every number, 0 the symbol, 1 above every number.
AGAINST_A_SYMBOL = {"lt": (-1, False, 0, False), "lte": (-1, False, 0, True), "eq": (0, True, 0, True), "gte": (0, True, 1, False), "gt": (0, False, 1, False)}
def constant(value):
    if isinstance(value, dict) and set(value) == {"cap"}:
        return E["caps"].get(value["cap"])
    if isinstance(value, dict) and set(value) == {"gauge"}:
        return Gauged(value["gauge"])
    if isinstance(value, (str, int, float, bool, list)) or value is None:
        return value
    return None

def alternatives(requirements):
    result = [[]]
    for requirement in requirements:
        if "any" in requirement:
            branches = [branch for item in requirement["any"] for branch in alternatives([item])]
        elif "not" in requirement:
            inverse = dict(requirement["not"])
            if "eq" in inverse:
                inverse["ne"] = inverse.pop("eq")
                branches = [[inverse]]
            elif not set(inverse) & COMPARISONS:
                branches = [[{**inverse, "eq": False}]]
            else:
                branches = [[]]
        else:
            branches = [[requirement]]
        result = [left + right for left in result for right in branches]
    return result

def can_hold(atoms):
    # An op-result record names one operation.
    if len({atom["op"] for atom in atoms if "op" in atom}) > 1:
        return False
    groups = {}
    for atom in atoms:
        key = json.dumps({k:v for k,v in atom.items() if k not in COMPARISONS}, sort_keys=True)
        group = groups.setdefault(key, [])
        comparison = next((name for name in COMPARISONS if name in atom), "eq")
        value = constant(atom[comparison]) if comparison in atom else True
        if value is not None:
            group.append((comparison, value))
    for constraints in groups.values():
        # KP S5.8 T5: two comparisons with one gauge's limit hold together only where their intervals meet.
        symbolic = [(comparison, value) for comparison, value in constraints if isinstance(value, Gauged) and comparison in AGAINST_A_SYMBOL]
        for (left, one), (right, other) in itertools.combinations(symbolic, 2):
            if one != other: continue
            a, b = AGAINST_A_SYMBOL[left], AGAINST_A_SYMBOL[right]
            low = max((a[0], not a[1]), (b[0], not b[1])); high = min((a[2], a[3]), (b[2], b[3]))
            if low[0] > high[0] or low[0] == high[0] and (low[1] or not high[1]): return False
        constraints = [(comparison, value) for comparison, value in constraints if not isinstance(value, Gauged)]
        equals = [value for comparison,value in constraints if comparison == "eq"]
        if equals and any(value != equals[0] for value in equals):
            return False
        if equals:
            value = equals[0]
            for comparison, bound in constraints:
                try:
                    if comparison == "ne" and value == bound: return False
                    if comparison == "in" and not (set(value) <= set(bound) if isinstance(value,list) else value in bound): return False
                    if comparison == "gt" and not value > bound: return False
                    if comparison == "gte" and not value >= bound: return False
                    if comparison == "lt" and not value < bound: return False
                    if comparison == "lte" and not value <= bound: return False
                except TypeError:
                    pass
        lower = [(v,c=="gte") for c,v in constraints if c in ("gt","gte") and isinstance(v,(int,float))]
        upper = [(v,c=="lte") for c,v in constraints if c in ("lt","lte") and isinstance(v,(int,float))]
        if lower and upper:
            lo,hi = max(lower),min(upper)
            if lo[0] > hi[0] or lo[0] == hi[0] and not (lo[1] and hi[1]): return False
    return True

for machine, definition in machines.items():
    for left,right in itertools.combinations(definition["transitions"], 2):
        identity = lambda t: (t["from"], t.get("kind"), t.get("on", "message"))
        if identity(left) != identity(right) or left.get("on") == "fact":
            continue
        if any(can_hold(a+b) for a in alternatives(left.get("require", [])) for b in alternatives(right.get("require", []))):
            print(f"WARN overlapping transitions {left.get('id')} and {right.get('id')} ({left['from']}, {left.get('kind')}, {left.get('on', 'message')})")

def argument_references(value):
    if isinstance(value, dict):
        if "arg" in value and isinstance(value["arg"],str):
            yield value["arg"]
        for item in value.values():
            yield from argument_references(item)
    elif isinstance(value,list):
        for item in value:
            yield from argument_references(item)

for machine, transition in all_transitions:
    kind = K.get(transition.get("kind"), {})
    if "args" in kind:
        for name in set(argument_references([transition.get("require",[]), transition.get("effects",[])])):
            if name not in kind["args"]:
                fail(f"{transition.get('id')}: undeclared argument '{name}'")

def positive_duration(value):
    """A positive duration as the rules write it (`30m`, `2h`): its seconds, else None."""
    match = re.fullmatch(r"([0-9]+(?:\.[0-9]+)?)(s|m|h|d)", value) if isinstance(value, str) else None
    seconds = float(match[1]) * {"s": 1, "m": 60, "h": 3600, "d": 86400}[match[2]] if match else None
    return seconds if seconds else None

def roles_of(value):
    return [part.strip() for part in value.split("|")] if isinstance(value, str) else []

def opens_problems(name, kind):
    """A kind's `opens` (KP S5.3, Amendment 124): {job: {closes, promised}} — closes a list of kinds, each one the kind's addressee
    sends (its `from` names every role of the kind's `to`, which names roles); promised a positive duration, which a kind with
    no deadline must give. In kp-rules' words (Read.kt `opens`, Rules.kt `jobsCheck`)."""
    opens = kind["opens"]
    job = opens.get("job") if isinstance(opens, dict) else None
    if not isinstance(opens, dict) or set(opens) != {"job"} or not isinstance(job, dict): return ["opens must be {job: {closes, promised}}"]
    problems = [f"opens.job: unknown field '{key}'" for key in sorted(set(job) - {"closes", "promised"})]
    closes = job.get("closes")
    if not isinstance(closes, list) or not closes or not all(isinstance(item, str) for item in closes): return problems + ["opens.job.closes must be a list of kinds"]
    if "promised" in job and positive_duration(job["promised"]) is None: problems.append("opens.job.promised must be a duration such as 30m")
    if "promised" not in job and kind.get("deadline") is None: problems.append("opens.job.promised is needed: the kind has no deadline")
    to = kind.get("to")
    if not isinstance(to, str) or to == "a seat": return problems + ["opens a job for no role: its to must name roles"]
    for closer in closes:
        if closer not in K: problems.append(f"opens.job.closes names unknown kind '{closer}'")
        elif not all(role in roles_of(K[closer].get("from")) for role in roles_of(to)): problems.append(f"opens.job.closes names '{closer}', which {' | '.join(roles_of(to))} does not send")
    return problems

for name, kind in K.items():
    for field in ("args", "class", "window", "max_fires", "deadline", "expiry"):
        if field not in kind:
            fail(f"{name}: missing {field}")
    if "require" not in kind:
        fail(f"{name}: guard has no machine form")
    # A cap is a whole number, or null for the default, as the daemon's loader reads it (`Doc.whole`; S4.17 T4): 2.5, -1,
    # "3" or true would be counted against by the walker and refused by the loader.
    maximum = kind.get("max_fires")
    # KP S5.8 T5: or the cap read through its gauge, `{gauge: <name>}`, a gauge of a limit.
    if isinstance(maximum, dict):
        if set(maximum) != {"gauge"} or not isinstance(maximum["gauge"], str):
            fail(f"{name}: max_fires must be a whole number, null or {{gauge: <name>}}")
        elif not isinstance((GAUGES.get(maximum["gauge"]) or {}).get("limits"), str):
            fail(f"rules/message-kinds.yaml: {name}: max_fires names unknown gauge '{maximum['gauge']}': no gauge sets a limit by that name")
    elif maximum is not None and (isinstance(maximum, bool) or not isinstance(maximum, (int, float)) or maximum < 0 or not float(maximum).is_integer()):
        fail(f"{name}: max_fires must be a whole number")
    # S5.17 T6: a robot's sends of the kind have a cap of their own, a whole number as max_fires is.
    robots = kind.get("max_fires_by_robots")
    if "max_fires_by_robots" in kind and (isinstance(robots, bool) or not isinstance(robots, (int, float)) or robots < 0 or not float(robots).is_integer()):
        fail(f"{name}: max_fires_by_robots must be a whole number")
    if kind.get("window") not in ("stage","day","return","session"):
        fail(f"{name}: invalid window")
    classification = kind.get("class")
    if not isinstance(classification,dict) or classification.get("default") not in ("A","B","C"):
        fail(f"{name}: invalid class")
    elif any(case.get("class") not in ("A","B","C") or "if" not in case for case in classification.get("cases",[])):
        fail(f"{name}: invalid class case")
    for argument in set(argument_references([kind.get("require",[]),kind.get("class",{}),kind.get("expiry",[])])):
        if argument not in kind.get("args",{}):
            fail(f"{name}: undeclared argument '{argument}'")
    for argument, definition in kind.get("args",{}).items():
        if not isinstance(definition,dict) or not set(definition)&{"type","enum"}:
            fail(f"{name}: untyped argument '{argument}'")
    # The kinds that answer this one (contracts.md §4.2): each is a kind.
    if "replies" in kind:
        if not isinstance(kind["replies"], list):
            fail(f"{name}: replies must be a list")
        else:
            for reply in kind["replies"]:
                if not isinstance(reply, str): fail(f"{name}: replies's item must be text")
                elif reply not in K: fail(f"{name}: unknown kind '{reply}'")
    # The roles whose copy wakes no seat (contracts.md §2.2, Amendment 61): each is one the kind copies.
    if "quiet" in kind:
        if not isinstance(kind["quiet"], list):
            fail(f"{name}: quiet must be a list")
        else:
            for role in kind["quiet"]:
                if not isinstance(role, str): fail(f"{name}: quiet's item must be text")
                elif role not in (kind.get("cc") or []): fail(f"{name}: quiet names '{role}', which is not in its cc")
    # KP S5.5 T3, T6, T8: what its delivery does to a budget — spend, move or reset, each with an optional if.
    for effect in kind.get("effects") or []:
        if not isinstance(effect, dict) or len(set(effect) & {"spend", "move", "reset"}) != 1:
            fail(f"{name}: invalid effect of a kind: spend, move or reset"); continue
        check_budget_effect(effect, name)
        check_references({key: value for key, value in effect.items() if key not in ("spend", "move", "reset")}, name)
    # The job its delivery asks of its addressee (contracts.md §4.2, §9 "For S5.3", Amendment 124), as the loader reads it.
    if "opens" in kind:
        for problem in opens_problems(name, kind): fail(f"rules/message-kinds.yaml: {name}: {problem}")
    thresholds = sender_thresholds(kind.get("from"))
    check_requirements(kind.get("require", []), name, thresholds=thresholds)
    for effect in kind.get("expiry",[]):
        check_references(effect,name,thresholds=thresholds)
        if isinstance(effect, dict) and "emit" in effect:
            check_destination(effect.get("to"), name)
            check_emit_args(effect, name)
        if not isinstance(effect,dict) or not set(effect)&{"emit","report","transition","do","wait"}:
            fail(f"{name}: invalid expiry effect")
        # The wait goes on only under a cap (contracts.md §4.2): `{wait: again}`'s if is a counter compared with {cap: …} —
        # `lt`, on a counter an `on: expiry` transition of the kind moves, or the wait never ends (issue #18).
        if isinstance(effect, dict) and "wait" in effect:
            if effect["wait"] != "again": fail(f"{name}: wait must be again")
            condition = effect.get("if")
            if not (isinstance(condition, dict) and isinstance(condition.get("counter"), str)
                    and any(isinstance(condition.get(operator), dict) and set(condition[operator]) == {"cap"} for operator in COMPARISONS)):
                fail(f"{name}: {{wait: again}} has no if that reads a counter against a cap")
            elif not (isinstance(condition.get("lt"), dict) and any(
                    t.get("kind") == name and t.get("on") == "expiry"
                    and any(isinstance(e, dict) and e.get("count") == condition["counter"] for e in t.get("effects") or [])
                    for _, t in all_transitions)):
                fail(f"{name}: {{wait: again}}'s if is not lt a cap on a counter an on: expiry transition of the kind moves")
        if "transition" in effect and effect["transition"] not in seen_ids:
            fail(f"{name}: expiry names unknown transition '{effect['transition']}'")
        if "emit" in effect and effect["emit"] not in E["mailroom_declared_effects"]:
            fail(f"{name}: undeclared expiry emit '{effect['emit']}'")
        if "if" in effect:
            check_requirements([effect["if"]],name,thresholds=thresholds)
    if kind.get("to")=="daemon" and not any(t.get("kind")==name and any("do" in effect for effect in t.get("effects",[])) for _,t in all_transitions):
        fail(f"{name}: daemon request has no operation binding")
    for case in (kind.get("class", {}).get("cases", []) if isinstance(kind.get("class"), dict) else []):
        check_requirements([case["if"]], name, thresholds=thresholds)
if not fails:
    ok(f"{len(K)} kinds with typed args, class cases, window, expiry and require")
ok(f"closed vocabulary loaded: {len(V['facts'])} facts, {len(V['operations'])} operations")
if not fails:
    ok("no unknown fact, operation, kind or cap; no literal number inside a requirement")

# Engagement requirements use the same closed language, with no hidden guards.
for section in ("second_key", "stop_gate"):
    if section in E:
        check_requirements(E[section].get("require", []), section)
        check_references(E[section],section)
# In the stop gate, {trigger: seat} is the seat whose turn is ending (contracts.md §4.1); nothing else triggers it.
def trigger_paths(value):
    if isinstance(value, dict):
        found = [value["trigger"]] if set(value) == {"trigger"} else []
        return found + [path for item in value.values() for path in trigger_paths(item)]
    if isinstance(value, list):
        return [path for item in value for path in trigger_paths(item)]
    return []
if isinstance(E.get("stop_gate"), dict):
    for path in dict.fromkeys(trigger_paths(E["stop_gate"].get("require", []))):
        if path != "seat":
            fail(f"stop_gate: {{trigger: {path}}} names nothing here — in stop_gate, {{trigger: seat}} is the seat whose turn is ending")
if not fails:
    ok("engagement second key, cap references and the v1 stop gate checked")

# What a request no deny: word covers gets (contracts.md §4.3, §10; D-18 (4)): these keys and these values, no other —
# as kp-rules reads them.
PERMISSIONS = {"write_inside": ("allow", "deny"), "write_outside": ("allow", "deny"), "read": ("allow", "deny"), "lifetime": ("once",)}
if "permissions" in E:
    permissions = E["permissions"] if isinstance(E["permissions"], dict) else {}
    if not isinstance(E["permissions"], dict): fail("permissions must be a mapping")
    for key in permissions:
        if key not in PERMISSIONS: fail(f"permissions: unknown key '{key}'")
    for key, values in PERMISSIONS.items():
        if key not in permissions: fail(f"permissions: missing {key}")
        elif permissions[key] not in values: fail(f"permissions.{key} must be {' or '.join(values)}")
    if not fails:
        ok(f"engagement permissions: {', '.join(PERMISSIONS)}")

# KP S5.5 T1 (D-407, D-415): the budgets — each by its name, as kp-rules reads them: per, roles, owner, allotment, window, tops_up,
# from. A budget said of a cap or a kind's max_fires names one that exists; from names a budget. budget_light: quarter, last.
BUDGET_FIELDS = {"per", "roles", "owner", "allotment", "window", "tops_up", "from"}
def check_engagement_budgets():
    budgets = E.get("budgets") or {}
    if not isinstance(budgets, dict): fail("rules/engagement.yaml: budgets must be a mapping"); return
    known = set(roles) | {"bora"}
    for name, budget in budgets.items():
        label = f"rules/engagement.yaml: budgets.{name}"
        if not isinstance(budget, dict): fail(f"{label} must be a mapping"); continue
        for key in budget:
            if key not in BUDGET_FIELDS: fail(f"{label}: unknown field '{key}'")
        per = budget.get("per")
        if per not in ("stage", "seat", "office", "phase"): fail(f"{label}: per must be stage, seat, office or phase")
        spenders = budget.get("roles") or []
        for role in spenders:
            if role not in roles: fail(f"{label}: roles names unknown role '{role}'")
        if per in ("stage", "seat") and not spenders: fail(f"{label}: a budget of a {per} names the roles that spend it")
        handover = isinstance(budget.get("allotment"), dict) and len(budget["allotment"]) == 1 and "handover" in budget["allotment"]
        owner = budget.get("owner")
        if owner is None: fail(f"{label}: missing owner")
        elif owner != "reports_to" and owner not in known: fail(f"{label}: owner names unknown role '{owner}'")
        allotment = budget.get("allotment")
        if allotment is not None:
            if isinstance(allotment, dict) and len(allotment) == 1 and "cap" in allotment:
                if allotment["cap"] not in E.get("caps", {}): fail(f"{label}: allotment {{cap: {allotment['cap']}}} is no cap")
            elif isinstance(allotment, dict) and len(allotment) == 1 and "max_fires" in allotment:
                if not isinstance(K.get(allotment["max_fires"], {}).get("max_fires"), (int, dict)):
                    fail(f"{label}: allotment {{max_fires: {allotment['max_fires']}}} names no kind with max_fires")
            elif isinstance(allotment, dict) and len(allotment) == 1 and "gauge" in allotment:
                # KP S5.8 T11: a budget whose limit a gauge sets starts at the value of the position in force.
                if (GAUGES.get(allotment["gauge"]) or {}).get("limits") != name:
                    fail(f"{label}: allotment {{gauge: {allotment['gauge']}}} names no gauge of its limit")
            elif handover:
                # KP S5.9 T5: a phase's budget starts at the number its hand-over gives for one of its four parts — as kp-rules' Read.kt.
                if allotment["handover"] not in ("stages", "reserve", "tokens", "days"):
                    fail(f"{label}: allotment {{handover: {allotment['handover']}}} is no part of a hand-over's budget: stages, reserve, tokens or days")
            elif not (isinstance(allotment, int) and not isinstance(allotment, bool) and allotment > 0):
                fail(f"{label}: allotment must be a whole number above zero, {{cap: …}}, {{max_fires: …}}, {{gauge: …}} or {{handover: …}}")
        if per == "phase":
            if budget.get("window") != "phase": fail(f"{label}: a budget of a phase has the window phase")
            if not handover: fail(f"{label}: a budget of a phase starts at its hand-over's number: allotment {{handover: stages | reserve | tokens | days}}")
        else:
            if budget.get("window") not in ("stage", "day"): fail(f"{label}: window must be stage or day")
            if handover: fail(f"{label}: allotment {{handover: …}} is a phase's budget's only")
        for role in budget.get("tops_up") or []:
            if role != "reports_to" and role not in roles: fail(f"{label}: tops_up names unknown role '{role}'")
        source = budget.get("from")
        if source is not None and source not in budgets: fail(f"{label}: from names unknown budget '{source}'")
        if source is not None and not budget.get("tops_up"): fail(f"{label}: from names the budget a top-up gives from, and nobody but the Admin tops it up")
    # KP S5.5 T9: where a turn is booked — default, wake and each budget of kinds name a budget; each kind is a kind.
    turns = E.get("turns")
    if turns is not None:
        if not isinstance(turns, dict) or "default" not in turns or set(turns) - {"default", "wake", "kinds"}:
            fail("rules/engagement.yaml: turns: a default budget, the stage's")
        else:
            named = [turns["default"]] + ([turns["wake"]] if "wake" in turns else []) + list((turns.get("kinds") or {}).keys())
            for name in dict.fromkeys(named):
                if name not in budgets: fail(f"rules/engagement.yaml: turns: '{name}' is no budget")
            for kinds in (turns.get("kinds") or {}).values():
                for kind in kinds or []:
                    if kind not in K: fail(f"rules/engagement.yaml: turns: unknown kind '{kind}'")
    light = E.get("budget_light")
    if light is not None:
        quarter, last = (light or {}).get("quarter"), (light or {}).get("last")
        if not (isinstance(quarter, (int, float)) and not isinstance(quarter, bool) and 0 < quarter < 1 and isinstance(last, int) and not isinstance(last, bool) and last >= 0) or set(light) != {"quarter", "last"}:
            fail("rules/engagement.yaml: budget_light: quarter, a fraction between 0 and 1, and last, a whole number")
    if budgets and not fails:
        ok(f"{len(budgets)} budgets: {', '.join(budgets)}")
check_engagement_budgets()

# KP S5.11 T6 (contracts.md §7 "For S5.11", Amendment 133; D-450): the office's gate is never named on the repository that
# builds the office — `repos.keporkak` of the pool, the checkout the daemon's rules are read from and it is installed from.
# There the required check stays GitHub's own, on its own trigger, so the office can be mended without the office. What names
# the gate: a `stage.office_gate` fact's `repos` anywhere in the rules, and the repository a robot's `nightly-run` names.
THE_OFFICES_OWN = "keporkak"
def check_the_offices_gate():
    named = []
    def visit(value, where):
        if isinstance(value, dict):
            if value.get("fact") == "stage.office_gate":
                repos = value.get("repos", [])
                named.extend((where, repo) for repo in (repos if isinstance(repos, list) else [repos]))
            for item in value.values(): visit(item, where)
        elif isinstance(value, list):
            for item in value: visit(item, where)
    for name, kind in K.items(): visit(kind, f"rules/message-kinds.yaml: {name}")
    for machine, block in L.items():
        if isinstance(block, dict) or isinstance(block, list): visit(block, f"rules/stage-lifecycle.yaml: {machine}")
    for filename, robot in ROBOTS:
        for rule in robot.get("rules", []) or []:
            visit(rule, f"robots/{filename}: {rule.get('id')}")
            for action in rule.get("then", []) or []:
                if isinstance(action, dict) and action.get("send") == "nightly-run":
                    named.append((f"robots/{filename}: {rule.get('id')}", (action.get("args") or {}).get("repo")))
    refused = [(where, repo) for where, repo in named if repo == THE_OFFICES_OWN]
    for where, repo in refused:
        fail(f"{where}: gives the office's gate to {repo}, the repository that builds the office — its required check stays GitHub's own (D-450)")
    if named and not refused:
        ok(f"the office's gate names {', '.join(sorted({str(repo) for _, repo in named}))}, never {THE_OFFICES_OWN} (D-450)")
check_the_offices_gate()

# 1. transitions → kinds (each transition's kind and states are checked above, with its id)
ok(f"{len(trans)} stage transitions checked against {len(K)} kinds")

# 2. kinds → transitions (only those that name a stage transition 'a→b')
pairs = {(t["from"], t["to"]) for t in trans}
for name, k in K.items():
    f = str(k.get("fires", "-")); src = None
    for tok in [t.strip() for t in f.split("|")]:
        if "→" in tok:
            src, dst = [x.strip() for x in tok.split("→", 1)]
        else:
            dst = tok
        if not src or not dst or ":" in tok or " " in dst: continue   # companion-machine notes, prose
        if src.startswith("*") or dst.startswith("*"): continue
        if src not in states or dst not in states: continue  # companion machines use other state names
        if (src, dst) not in pairs: fail(f"kind '{name}' fires {src}→{dst} which the lifecycle does not have")
ok("kinds' `fires` cross-checked")

# 3. roles
for name, k in K.items():
    for r in re.split(r"\s*\|\s*", str(k["from"])):
        if r not in roles and r not in ("mailroom",): fail(f"kind '{name}' from unknown role '{r}'")
ok("sender roles exist")

# 4. states: exits and reachability
non_terminal = [s for s, d in L["states"].items() if not d.get("terminal") and not d.get("overlay")]
for s in non_terminal:
    if not any(t["from"] == s for t in trans): fail(f"state '{s}' has no exit")
reach = {"planned"}; frontier = ["planned"]
while frontier:
    s = frontier.pop()
    for t in trans:
        if t["from"] == s and not t["to"].startswith("*") and t["to"] not in reach: reach.add(t["to"]); frontier.append(t["to"])
for s in L["active_states"]:
    if s not in reach: fail(f"active state '{s}' unreachable from planned")
ok(f"{len(reach)} states reachable; all non-terminal states have an exit")

# 5. cycles must be capped (the known cycles and the counter that caps each)
# Every result/expiry is tied to its capped request. Daily/session caps alone do not prove a stage cycle finite.
capped = set()
for transition in trans:
    kind = K.get(transition.get("kind"), {})
    maximum = kind.get("max_fires")
    if kind.get("window", "stage") == "stage" and isinstance(maximum, int) and not isinstance(maximum,bool) and maximum > 0:
        capped.add((transition["from"],transition["to"]))
# sound and deterministic: remove every capped edge and every Bora-gate state; what remains must be acyclic
gate = {n for n, d in L["states"].items() if d.get("bora_gate")}
g = {}
for t in trans:
    a, b = t["from"], t["to"]
    if a.startswith("*") or b.startswith("*") or (a, b) in capped or a in gate or b in gate: continue
    g.setdefault(a, set()).add(b)
WHITE, GREY, BLACK = 0, 1, 2
colour = {}; loops = []
def visit(n, path):
    colour[n] = GREY
    for m in sorted(g.get(n, ())):
        if colour.get(m, WHITE) == GREY: loops.append(path[path.index(m):] + [m])
        elif colour.get(m, WHITE) == WHITE: visit(m, path + [m])
    colour[n] = BLACK
for n in sorted(states):
    if colour.get(n, WHITE) == WHITE: visit(n, [n])
for c in loops: fail(f"uncapped cycle without a Bora gate: {' → '.join(c)}")
ok(f"no cycle survives once the {len(capped)} capped edges and {len(gate)} Bora-gate states are removed")

# 6. engagement references; KP S5.8 T4 (D-418, D-457): the presets are the columns of every gauge's table — each a position built —
# and a position that is no preset is named `not built`; a gauge sets the classes or a budget's limit.
PRESETS = E.get("presets") or []
if "presets" not in E: fail("missing presets")
if "gauges" not in E: fail("missing gauges")
for gname, gauge in GAUGES.items():
    label = f"gauges.{gname}"
    sets, limits = (gauge or {}).get("sets"), (gauge or {}).get("limits")
    if not ((sets == "class" and limits is None) or (sets is None and isinstance(limits, str))): fail(f"{label}: sets: class, or limits: <a budget>"); continue
    if limits is not None and limits not in (E.get("budgets") or {}): fail(f"{label}: sets the limit of unknown budget '{limits}'")
    positions = (gauge or {}).get("positions") or {}
    for preset in PRESETS:
        if positions.get(preset) in (None, "not built"): fail(f"{label}: the preset '{preset}' is a column of every table: a position built")
    for position, values in positions.items():
        if position not in PRESETS and values != "not built": fail(f"{label}: '{position}' is no preset: named, it is not built")
        elif values != "not built" and limits is not None and not (isinstance(values, dict) and set(values) == {"value", "decides"}
                and isinstance(values["value"], int) and not isinstance(values["value"], bool) and values["value"] > 0 and values["decides"] in ("cap", "budget")):
            fail(f"rules/engagement.yaml: {label}.positions.{position}: {{value: <a whole number above zero>, decides: cap | budget}}")
for kname in E["graduation"]["never"]:
    if kname not in K: fail(f"graduation.never names unknown kind '{kname}'")
ok("engagement.yaml references resolve")

# 7. P-10: the mailroom sends only declared effects; robots are entities in the matrix
declared = set(E["mailroom_declared_effects"])
for name, k in K.items():
    senders = {x.strip() for x in str(k["from"]).split("|")}
    if "mailroom" in senders and name not in declared: fail(f"kind '{name}' is sent by the mailroom but is not a declared effect (P-10)")
    if "daemon" in senders: fail(f"kind '{name}' is sent by the daemon — the daemon decides nothing (P-10)")
for d in declared:
    if d not in K: fail(f"declared effect '{d}' is not a kind")
executed = persona = 0
robot_ids = set()
for filename, robot in ROBOTS:
    # A robot file states its order, whole and its own (Amendment 45): a fixture's robots are ordered by their place.
    if not FIXTURE:
        if "order" not in robot:fail(f"{filename}: a robot file states its order: a whole number")
        elif robot_order(robot) is None:fail(f"{filename}: order must be a whole number")
        else:
            same=[other for other,others in ROBOTS if other!=filename and robot_order(others)==robot_order(robot)]
            if same:fail(f"{filename}: order {robot_order(robot)} is also {', '.join(same)}'s: each robot's order is its own")
    role = robot["role"]
    if role not in roles:
        fail(f"{filename}: unknown role '{role}'")
        continue
    may = {name for name,kind in K.items() if role in {part.strip() for part in kind["from"].split("|")}}
    check_requirements([robot.get("active_when",{})],filename,robot)
    for intercepted in robot.get("intercepts",[]):
        if isinstance(intercepted,str):
            if intercepted not in K: fail(f"{filename}: unknown intercepted kind '{intercepted}'")
        elif not isinstance(intercepted,dict) or intercepted.get("class") not in E.get("classes", {"A":{},"B":{},"C":{}}) or intercepted.get("to") not in roles:
            fail(f"{filename}: invalid class intercept")
    if "queue" in robot:
        queue=robot["queue"]
        queue_id=queue.get("id")
        if not isinstance(queue_id,str): fail(f"{filename}: a queue has an id")
        elif re.fullmatch(r"[A-Z]+-[0-9]+",queue_id) is None: fail(f"{filename}: a queue's id must match [A-Z]+-[0-9]+")
        elif queue_id in robot_ids: fail(f"{queue_id}: duplicate robot rule id")
        else: robot_ids.add(queue_id)
        if queue.get("one_at_a_time") is not True or queue.get("then")!="fifo":
            fail(f"{filename}: invalid queue discipline")
        for kind in queue.get("order",[]):
            if kind not in K: fail(f"{filename}: unknown queued kind '{kind}'")
        check_requirements([queue.get("next_when",{})],filename,robot)
    for rule in robot["rules"]:
        owner=rule["id"]
        if not isinstance(owner,str) or re.fullmatch(r"[A-Z]+-[0-9]+",owner) is None:
            fail(f"{owner}: robot rule id must match [A-Z]+-[0-9]+")
            continue
        if owner in robot_ids: fail(f"{owner}: duplicate robot rule id")
        robot_ids.add(owner)
        if rule.get("for")=="persona":
            persona+=1
            if "on" in rule or "then" in rule: fail(f"{owner}: persona rule must not execute")
            continue
        executed+=1
        if not {"on","if","then"} <= set(rule):
            fail(f"{owner}: guard has no machine form")
            continue
        trigger=rule["on"]
        if not isinstance(trigger,dict) or not set(trigger)&{"fact","delivered","arrives","expired","presence","op"}:
            fail(f"{owner}: invalid robot trigger")
        elif "presence" in trigger and trigger["presence"] not in ("present","absent"):
            fail(f"{owner}: presence is present or absent")
        check_references(trigger,owner,robot)
        for field in ("delivered","arrives","expired"):
            if field in trigger and trigger[field] not in K: fail(f"{owner}: unknown trigger kind '{trigger[field]}'")
        check_requirements(rule["if"],owner,robot)
        for action in rule["then"]:
            # KP S5.5 T3: besides a send and a wake, a rule spends one unit of a budget when it acts.
            if not isinstance(action,dict) or len(set(action)&{"send","wake","spend"})!=1 or set(action)-{"send","wake","spend","to","args"}:
                fail(f"{owner}: robot then must only send, wake or spend")
                continue
            if "spend" in action:
                if action["spend"] not in (E.get("budgets") or {}): fail(f"{owner}: unknown budget '{action['spend']}'")
                continue
            check_references(action.get("args",{}),owner,robot)
            check_references(action.get("to"),owner,robot)
            if "send" in action:
                check_destination(action.get("to"), owner)
                kind=action["send"]
                if kind not in K: fail(f"{owner}: unknown send kind '{kind}'")
                elif kind not in may: fail(f"{owner}: role '{role}' may not send '{kind}'")
                else:
                    for name in action.get("args",{}):
                        if name not in K[kind].get("args",{}): fail(f"{owner}: unknown send argument '{name}'")
                    for name,definition in K[kind].get("args",{}).items():
                        if definition.get("required") and name not in action.get("args",{}): fail(f"{owner}: missing send argument '{name}'")
            if "wake" in action:
                if action["wake"] not in persona_modes(role): fail(f"{owner}: unknown own persona mode '{action['wake']}'")
if not fails:
    ok(f"mailroom sends only its {len(declared)} declared effects; {len(ROBOTS)} robots checked against the matrix")
    ok(f"{executed} robot rules with on/if/then; {persona} persona rules; queue and named thresholds checked")
    if not FIXTURE:ok("the robots are asked in their order: "+", ".join(f"{filename} {robot_order(robot)}" for filename,robot in ROBOTS))

# A rule that needs a block's requirements refers to it with `{holds: …}`; it never repeats them (contracts.md §4.1).
def requirement_parts(requirement):
    if not isinstance(requirement, dict):
        return
    yield requirement
    if isinstance(requirement.get("any"), list):
        for item in requirement["any"]:
            yield from requirement_parts(item)
    elif "not" in requirement:
        yield from requirement_parts(requirement["not"])

def conditions(effects):
    return [effect["if"] for effect in effects or [] if isinstance(effect, dict) and "if" in effect]

def class_cases(kind):
    classification = kind.get("class")
    return [case["if"] for case in classification.get("cases", []) if isinstance(case, dict) and "if" in case] if isinstance(classification, dict) else []

RULE_REQUIREMENTS = [(transition.get("id"), list(transition.get("require") or []) + conditions(transition.get("effects"))) for _, transition in all_transitions]
RULE_REQUIREMENTS += [(name, list(kind.get("require") or []) + class_cases(kind) + conditions(kind.get("expiry"))) for name, kind in K.items()]
for filename, robot in ROBOTS:
    RULE_REQUIREMENTS.append((filename, [robot.get("active_when"), robot.get("queue", {}).get("next_when")]))
    RULE_REQUIREMENTS += [(rule.get("id"), list(rule.get("if") or [])) for rule in robot.get("rules", []) if rule.get("for") != "persona"]
for owner, requirements in RULE_REQUIREMENTS:
    parts = [part for requirement in requirements for part in requirement_parts(requirement)]
    for block, block_requirements in BLOCKS.items():
        if block_requirements and all(item in parts for item in block_requirements):
            fail(f"{owner}: repeats the requirements of '{block}' — refer to the block with {{holds: {block}}}")
if not fails:
    ok(f"every {{holds: …}} names a block of engagement.yaml ({', '.join(BLOCKS)}); no rule repeats a block's requirements")

# Walk the public rules, using supplied observations and fake operation results only.
# There is no I/O or action execution here: do/send/wake are checked and recorded.

def comparable(value):
    if isinstance(value,str):
        match=re.fullmatch(r"([0-9]+(?:\.[0-9]+)?)(s|m|h|d)",value)
        if match: return float(match[1])*{"s":1,"m":60,"h":3600,"d":86400}[match[2]]
    return value

def compare(actual, operator, expected):
    if actual is MISSING or expected is MISSING: return False
    if operator in ("eq","ne"):
        if isinstance(actual,list) and isinstance(expected,list):
            same={json.dumps(item,sort_keys=True) for item in actual}=={json.dumps(item,sort_keys=True) for item in expected}
        else:
            same=actual==expected
            # A duration is the same as another of its length, or as a number of seconds: `0s` is `0` (contracts.md §4.4).
            left,right=comparable(actual),comparable(expected)
            if not same and (isinstance(actual,str) or isinstance(expected,str)) and all(isinstance(side,(int,float)) and not isinstance(side,bool) for side in (left,right)):
                same=left==right
        return same if operator=="eq" else not same
    if operator=="in":
        try: return all(item in expected for item in actual) if isinstance(actual,list) else actual in expected
        except TypeError: return False
    actual,expected=comparable(actual),comparable(expected)
    try:
        return {"gt":lambda:actual>expected,"gte":lambda:actual>=expected,"lt":lambda:actual<expected,"lte":lambda:actual<=expected}[operator]()
    except (TypeError,KeyError): return False

class WalkError(Exception):
    pass

class Kept(Exception):
    """S5.6 T2 (architecture.md §10.2, source 1): a `wait:` that fails keeps its rule back — the engine's HOLD. Nothing of the
    judgement is done; [rule] names the rule kept back and [failed] the requirement that failed."""
    def __init__(self,rule,failed):
        super().__init__(f"{rule}: a wait: keeps it back ({failed})");self.rule=rule;self.failed=failed
class Refusal(WalkError):
    """A step the rules refuse, and the rule that refuses it — the id the engine gives (contracts.md §2.2): the kind for
    what every kind is held to and for its own requirements, the stage's first candidate transition when no arrow fires."""
    def __init__(self, rule, text):
        super().__init__(text)
        self.rule=rule

def fires_key(kind, window, stage, sender, session, seat=None, day=None):
    """The window a message of [kind] from [sender] about [stage] is counted in (contracts.md §4.2): a stage's — for a
    message about no stage, the sender's day (Amendment 58); the walker has no clock and keeps one day — the sender's
    session, or the sender's own day or return. Amendment 120 (S4.33): a message about no stage whose `seat` argument
    names a seat is counted in that seat's day of the sender's — [fires_in] counts one that names none as before."""
    if window == "stage" and stage is not None:
        return (kind, stage)
    if window == "stage" and isinstance(seat, str):
        return (kind, (sender, "day", seat))
    # KP S5.5 T8: a window of a day is the company's local day of the step's `now` in its `clock.zone`, when the walk gives a now.
    if window == "day" and day is not None:
        return (kind, (sender, "day", None, day))
    return (kind, (sender, session)) if window == "session" else (kind, (sender, "day" if window == "stage" else window))

def fires_in(fires, window, key):
    """How many of the deliveries [fires] counts are in [key]'s window (contracts.md §4.2): a message about no stage that
    names no seat counts, as before Amendment 120, every one of the sender's deliveries of the kind about no stage that day —
    those that named a seat among them; any other window, its own count."""
    kind, where = key
    if window == "stage" and isinstance(where, tuple) and len(where) == 2 and where[1] == "day":
        return sum(count for (named, counted), count in fires.items() if named == kind and isinstance(counted, tuple) and counted[:2] == where)
    return fires.get(key, 0)

class Walk:
    def walk_day(self):
        """KP S5.5 T8: the company's local day of the walk's `now` in its `clock.zone` (UTC when it names none); None when the walk
        gives no now — the walker then keeps one day, as before."""
        import datetime, zoneinfo
        facts=self.current["facts"] if getattr(self,"current",None) else {}
        now,zone=facts.get("now"),facts.get("clock.zone")
        if not isinstance(now,str):return None
        moment=datetime.datetime.fromisoformat(now.replace("Z","+00:00"))
        if isinstance(zone,str):moment=moment.astimezone(zoneinfo.ZoneInfo(zone))
        return moment.date().isoformat()
    def __init__(self, definition):
        self.definition=definition
        self.name=definition["name"]
        self.stage=definition.get("stage","fixture-stage")
        self.contexts={}
        self.shared={"presence":"present"}
        # KP S5.9 T3: each phase's state, as the engine keeps one per phase — by the phase a message names in `args.phase`, else its
        # stage's (`P<n>` of `S<n.m>`); a phase no step has moved is `open`, or what the walk's `phases:` starts it in.
        self.phases=dict(definition.get("phases",{}) or {})
        # KP S5.9 T4: each phase's last hand-over — its time (the walk's `now` then) and the positions it carried — as kp-engine's
        # handedOverOf reads it from the state.
        self.handed={}
        self.history=[]
        self.messages={}
        self.pending={}
        self.used_operations={}
        self.kind_fires={}
        self.thread_hops={}
        # A flag thread per message thread, as the engine keeps one (contracts.md §2.2, D-124): by the thread's first message,
        # the stage it was moved in and its state. A thread no step has moved is `asked`.
        self.flag_threads={}
        self.shared_counters={}
        self.ctx={}
        self.robot=None
        self.index=0
        self.emissions=[]
        # A state per seat, as the engine keeps one per seat it moved (S3.6 T2, D-81): `seat.state`, the seat machine's
        # transitions and a robot's trigger are that seat's. A seat is bound to the stage of the message that last moved it
        # (contracts.md §2.2, Amendment 29); a seat transition that names no seat moves each seat bound to the stage, in the
        # order they were first moved. `subject` is the seat a seat transition is read for, while it is read.
        self.seats={}
        self.bound={}
        self.first_moved=[]
        self.subject=None
        # Every operation requested, as `<operation> (<kind of the message that asked> <its seat>)`: part of a walk's end (T3).
        self.requested=[]
        # While an unordered step's events are played (T3): what the robots and the mailroom send is judged as it is sent,
        # as the daemon judges it, each named `<the step's id>/<kind>` (then `/2`, `/3`); `in_group` says so.
        self.in_group=False
        self.group_sent={}
        # S5.6 (architecture.md §10.2): what a `wait:` keeps back, and an operation whose performer answered `waiting` — each tried
        # again after every step; `held_now` and `released_now` are what the step kept and let go, which its `expect:` reads.
        self.held_back=[]
        self.held_now=[];self.released_now=[]
        # KP S5.8 T6: the settings the walk's rules are read with — `settings: {company: …, project: …}`, as the two files write them;
        # none, every gauge at the first preset. T11: each budget's ceiling and what is left of it, by (budget, subject, day).
        self.settings=definition.get("settings",{}) or {}
        self.books={}
        self.set_stage(self.stage)
    def set_stage(self, stage):
        self.stage=stage
        if stage not in self.contexts:
            setting=self.definition.get("stages",{}).get(stage,{})
            initial=setting.get("initial",self.definition.get("initial","planned"))
            self.contexts[stage]={"states":{"stage":initial,"seat":"ready","found_item":"found",**setting.get("machines",{})},"previous":None,"found_items":{},"counters":{},"facts":{**self.definition.get("facts",{}),**setting.get("facts",{})}}
        self.current=self.contexts[stage]
    def seat_default(self,seat):
        """The state a seat no step has moved is in (S3.6 T2): a stage's `machines: seat:` is that stage's coder's — the seat
        its table names for `coder`, as the harness seeds it — or, when the table names none, any seat first met there;
        every other seat is `ready`, as the harness seeds a walk's seats — or as the walk's `seats_start` says (S3.5)."""
        settings=self.definition.get("stages",{})
        for stage,setting in settings.items():
            names={**self.definition.get("facts",{}),**setting.get("facts",{})}.get("seat.name")
            if "seat" in setting.get("machines",{}) and isinstance(names,dict) and names.get("coder")==seat:return setting["machines"]["seat"]
        here=settings.get(self.stage,{})
        names=self.current["facts"].get("seat.name")
        if "seat" in here.get("machines",{}) and not (isinstance(names,dict) and "coder" in names):return here["machines"]["seat"]
        # A walk whose seats are asked for on the way (`seats_start`, S3.5) starts them there: provisioned, not seeded.
        return self.definition.get("seats_start","ready")
    def seat_state(self,seat):
        if not isinstance(seat,str):return MISSING
        if seat not in self.seats:self.seats[seat]=self.seat_default(seat)
        return self.seats[seat]
    def seats_of(self,stage):
        return [seat for seat in self.first_moved if self.bound.get(seat)==stage]
    def subjects(self,machine):
        """Whom a machine's transition moves (contracts.md §2.2): the seat the message names (`args.seat`), else each seat
        bound to its stage; one subject for every other machine."""
        if machine!="seat":return [None]
        seat=self.ctx.get("args",{}).get("seat")
        return [seat] if isinstance(seat,str) else self.seats_of(self.ctx.get("stage",self.stage))
    def state(self,machine):
        if machine=="found_item":return self.current["found_items"].get(self.ctx.get("args",{}).get("found","default"),"found")
        if machine=="seat":return self.seat_state(self.subject) if self.subject is not None else None
        if machine=="flag_thread":return self.flag_threads.get(self.thread_key(),{}).get("state","asked")
        if machine=="phase":return self.phases.get(self.phase_key(),"open")
        return self.shared[machine] if machine in self.shared else self.current["states"].get(machine)
    def phase_key(self,named=None):
        """KP S5.9 T3: the phase a message is about, as kp-engine's Machines reads it — the phase its `args.phase` names, else its
        stage's: `<effort>/P<n>` of a whole id, `P<n>` of a walk's `S<n.m>`."""
        phase=named if named is not None else self.ctx.get("args",{}).get("phase",self.ctx.get("trigger",{}).get("phase"))
        if isinstance(phase,str) and re.match(r"^([A-Z][A-Z0-9-]*/)?P[0-9]+$",phase):return phase
        stage=str(self.ctx.get("stage",self.stage))
        if "/" in stage:return stage.rsplit("/",1)[0]
        match=re.match(r"^S([0-9]+)\.",stage)
        return f"P{match.group(1)}" if match else stage
    def thread_key(self):
        """The thread of the message being read: the first message of its chain of replies, as the mailroom gives a reply its
        reply's thread (contracts.md §2.1, §2.2) — a message that answers none is its own."""
        key=self.ctx.get("reply_id");seen=set()
        while isinstance(key,str) and key not in seen:
            seen.add(key);parent=self.messages.get(key,{}).get("reply_id")
            if not isinstance(parent,str):return key
            key=parent
        return self.ctx.get("id")
    def set_state(self,machine,state):
        if machine=="flag_thread":
            self.flag_threads[self.thread_key()]={"stage":self.ctx.get("stage",self.stage),"state":state}
            return
        if machine=="found_item":
            self.current["found_items"][self.ctx.get("args",{}).get("found","default")]=state
            return
        if machine=="seat":
            self.seats[self.subject]=state
            self.bound[self.subject]=self.ctx.get("stage",self.stage)
            if self.subject not in self.first_moved:self.first_moved.append(self.subject)
            return
        if machine=="phase":
            self.phases[self.phase_key()]=state
            if self.ctx.get("kind")=="hand-over":
                positions=self.ctx.get("args",{}).get("positions");budget=self.ctx.get("args",{}).get("budget")
                self.handed[self.phase_key()]={"at":self.current["facts"].get("now"),"positions":positions if isinstance(positions,dict) else {},
                                               "budget":budget if isinstance(budget,dict) else {}}
            return
        if machine in self.shared:self.shared[machine]=state
        else:self.current["states"][machine]=state
    def counter(self,name):
        declaration=L.get("counters",{}).get(name,{}) if isinstance(L.get("counters"),dict) else {}
        return (self.shared_counters if declaration.get("scope")=="effort" else self.current["counters"]).get(name,0)
    # KP S5.8 T5, T6, T11: a gauge's position in force, its limit, and the budgets it sets — as kp-engine's Gauges and Budgeting read them.
    def position(self,gauge):
        """The position of [gauge] at this step, as kp-engine's positionOf reads it (KP S5.8 T6; S5.9 T4): the phase's own — the latest of
        its move said --now and, for a phase handed over, the position its hand-over set and a move of its own said without --now before
        it — unless a later --now of the project or the company; else the project's, else the company's, each said --now or, for a phase
        handed over at or after it, without; else the first preset. A gauge of a budget kept for a seat or the office reads no phase."""
        company=self.settings.get("company") or {};project=self.settings.get("project") or {}
        budget=E.get("budgets",{}).get(GAUGES.get(gauge,{}).get("limits"))
        phase=None if budget is not None and budget.get("per")!="stage" else self.stage_phase()
        handed=self.handed.get(phase) if phase in self.phases else None
        start=handed.get("at") if handed else None
        def later(move,than):
            at=move.get("at") if move else None
            if not at:return False
            return not than.get("at") or str(at)>str(than.get("at"))
        candidates=[]
        own=((project.get("phases") or {}).get(phase) or {}).get(gauge) if phase else None
        if own and own.get("now"):candidates.append(own)
        if handed and gauge in handed["positions"]:candidates.append({"position":handed["positions"][gauge],"at":start,"now":True})
        waited=((project.get("waiting") or {}).get(phase) or {}).get(gauge) if phase else None
        if waited and start is not None and not later(waited,{"at":start}):candidates.append({**waited,"at":start,"now":True})
        chosen=None
        for candidate in candidates:
            if chosen is None or later(candidate,chosen):chosen=candidate
        if chosen:
            wider=[entry for entry in ((project.get("gauges") or {}).get(gauge),(company.get("gauges") or {}).get(gauge)) if entry]
            if not any(entry.get("now") and later(entry,chosen) for entry in wider):return chosen["position"]
        for scope in (project,company):
            entry=(scope.get("gauges") or {}).get(gauge)
            if entry and (entry.get("now") or start is not None and not later(entry,{"at":start})):return entry["position"]
        return (E.get("presets") or [None])[0]
    def stage_phase(self):
        """The phase of the stage being played, as kp-engine's phaseOf: `<effort>/P<n>` of a whole id, `P<n>` of a walk's `S<n.m>`."""
        stage=str(self.stage)
        if "/" in stage:return stage.rsplit("/",1)[0]
        match=re.match(r"^S([0-9]+)\.",stage)
        return f"P{match.group(1)}" if match else None
    def limit(self,gauge):
        """The limit of [gauge] in the position in force: {value, decides}; None for a gauge of classes or none."""
        position=(GAUGES.get(gauge,{}).get("positions") or {}).get(self.position(gauge))
        return position if isinstance(position,dict) and "value" in position else None
    def budget_subject(self,budget):
        per=E.get("budgets",{}).get(budget,{}).get("per")
        if per=="stage":return self.stage
        # KP S5.9 T5: a phase's budget is kept for the stage's phase, or the phase a message names.
        if per=="phase":return self.stage_phase() if self.ctx.get("stage") is not None or "phase" not in self.ctx.get("args",{}) else self.phase_key()
        if per=="seat":return self.ctx.get("args",{}).get("seat",self.ctx.get("trigger",{}).get("seat",self.ctx.get("from")))
        return "office"
    def book(self,budget,subject):
        """The ceiling and what is left of [budget] for [subject] in its window — the stage's, or the walk's day — from its start."""
        definition=E.get("budgets",{}).get(budget,{})
        key=(budget,subject,self.walk_day() if definition.get("window")=="day" else None)
        if key not in self.books:
            start=self.allotment(budget,subject)
            self.books[key]=[start,start]
        return self.books[key]
    def allotment(self,budget,subject=None):
        set_by=((self.settings.get("company") or {}).get("allotments") or {}).get(budget)
        if set_by:return set_by["units"]
        allotment=E.get("budgets",{}).get(budget,{}).get("allotment")
        # KP S5.9 T5: a phase's budget starts at the number its hand-over carried for the part.
        if isinstance(allotment,dict) and "handover" in allotment:
            number=str(((self.handed.get(subject) or {}).get("budget") or {}).get(allotment["handover"],""))
            return int(number) if number.isdigit() else None
        if isinstance(allotment,dict) and "gauge" in allotment:return (self.limit(allotment["gauge"]) or {}).get("value")
        if isinstance(allotment,dict) and "cap" in allotment:return E.get("caps",{}).get(allotment["cap"])
        if isinstance(allotment,dict) and "max_fires" in allotment:return K.get(allotment["max_fires"],{}).get("max_fires")
        return allotment
    def gauge_of(self,budget):
        return next((name for name,gauge in GAUGES.items() if gauge.get("limits")==budget),None)
    def gauge_value(self,gauge):
        """`{gauge: …}`: where the cap decides, the table's value; where the budget does, its ceiling for the judgement's subject."""
        limit=self.limit(gauge)
        if limit is None:return MISSING
        if limit.get("decides")=="cap":return limit["value"]
        budget=GAUGES[gauge]["limits"]
        ceiling=self.book(budget,self.budget_subject(budget))[0]
        return limit["value"] if ceiling is None else ceiling
    def budget_left(self,budget):
        """The fact `budget.left`: where a gauge's cap decides, its value less what was spent; else what is left of the budget."""
        if budget not in E.get("budgets",{}):return MISSING
        ceiling,left=self.book(budget,self.budget_subject(budget))
        gauge=self.gauge_of(budget);limit=self.limit(gauge) if gauge else None
        if limit is not None and limit.get("decides")=="cap":return limit["value"]-((ceiling-left) if ceiling is not None and left is not None else 0)
        return MISSING if left is None else left
    def spend(self,budget,units):
        if budget not in E.get("budgets",{}):return
        # KP S5.9 T5: a phase's budget is spent only for a phase handed over, as kp-engine's Budgeting.
        if E["budgets"][budget].get("per")=="phase" and self.budget_subject(budget) not in self.handed:return
        entry=self.book(budget,self.budget_subject(budget))
        if entry[1] is not None:entry[1]-=units
    def move(self,budget,units):
        """Units added to [budget]: given from the sender's own of its `from` — none when the Admin signs, who adds from nothing."""
        definition=E.get("budgets",{}).get(budget)
        if definition is None:return
        giver=None if self.ctx.get("signed")=="bora" and self.ctx.get("role")=="bora" else self.ctx.get("from")
        source=definition.get("from") if giver is not None else None
        if source in E.get("budgets",{}):
            per=E["budgets"][source].get("per")
            entry=self.book(source,self.stage if per=="stage" else giver if per=="seat" else "office")
            entry[0]=None if entry[0] is None else entry[0]-units;entry[1]=None if entry[1] is None else entry[1]-units
        entry=self.book(budget,self.budget_subject(budget))
        entry[0]=None if entry[0] is None else entry[0]+units;entry[1]=None if entry[1] is None else entry[1]+units
    def units(self,effect):
        units=self.value(effect.get("units",1))
        return units if isinstance(units,int) and not isinstance(units,bool) else 0
    def fact(self, ref):
        name=ref["fact"]
        params={key:self.value(value) for key,value in ref.items() if key not in COMPARISONS|{"fact"}}
        if name=="stage.state":return self.state("stage")
        if name=="phase.state":return self.phases.get(self.phase_key(params.get("phase")),"open")
        # KP S5.9 T11: the sender holds the role named; the phase named, else the stage's, was handed over — as kp-engine's Answers.
        if name=="sender.holds":
            sender=self.ctx.get("from")
            return isinstance(sender,str) and (sender==params.get("role") or sender.startswith(f"{params.get('role')}-") or self.ctx.get("role")==params.get("role"))
        if name=="phase.handed_over":return self.phase_key(params.get("phase") if params.get("phase") is not None else self.stage_phase()) in self.handed
        # KP S5.9 T10: the copy the message answers was delivered on the walk's day of now, and no other message of its kind answered it.
        if name=="standing.open":
            copy=self.messages.get(self.ctx.get("reply_id")) if isinstance(self.ctx.get("reply_id"),str) else None
            if copy is None:return MISSING
            answered=any(record.get("reply_id")==self.ctx.get("reply_id") and record.get("kind")==self.ctx.get("kind") and record.get("status")=="delivered" for record in self.history)
            return copy.get("day")==self.walk_day() and not answered
        # KP S5.9 T3: the phase before the one named has exited — `P0` has none before it — as kp-engine's Answers says it.
        if name=="phase.before_exited":
            phase=params.get("phase")
            match=re.match(r"^(.*?)P([0-9]+)$",phase) if isinstance(phase,str) else None
            if match is None:return MISSING
            n=int(match.group(2))
            return n==0 or self.phases.get(f"{match.group(1)}P{n-1}","open")=="exited"
        if name=="budget.left":return self.budget_left(params.get("budget"))
        # KP S5.8 T11: whether the sender may add to the budget, as kp-engine's Answers says it — the Admin any the rules name; another
        # sender when its role is one the budget's tops_up names (`reports_to`: the manager of the budget's first role).
        if name=="budget.may_top_up":
            budget=E.get("budgets",{}).get(params.get("budget"))
            if budget is None:return False
            if params.get("sender")=="bora":return True
            manager=(E.get("roles",{}).get((budget.get("roles") or [None])[0]) or {}).get("reports_to")
            return self.ctx.get("role") in [manager if role=="reports_to" else role for role in budget.get("tops_up") or []]
        if name=="bora.present":return self.state("presence")=="present"
        if name=="thread.state":return self.state("flag_thread")
        # The seat machine answers a seat's state, as the engine answers it from the log (D-81): the state of the seat asked about.
        if name=="seat.state":return self.seat_state(params.get("seat"))
        if name=="thread.open":return self.state("flag_thread") in ("asked","held")
        # The last signed delivery that carries `stages` (contracts.md §4.4, Amendment 12): the wave was checked when it
        # was delivered and is not checked again.
        if name=="queue.names":
            queues=[record for record in self.history if record.get("signed")=="bora" and record.get("status")=="delivered" and isinstance(record.get("args",{}).get("stages"),list)]
            return bool(queues) and self.stage in queues[-1]["args"]["stages"]
        if name=="log.count":
            kind=params.get("kind");scope=params.get("scope","stage");records=list(self.history)
            if scope=="stage":records=[record for record in records if record.get("stage")==self.stage]
            if scope=="seat":
                seat=self.ctx.get("args",{}).get("seat",self.ctx.get("trigger",{}).get("seat",self.ctx.get("from")))
                records=[record for record in records if record.get("args",{}).get("seat")==seat or record.get("from")==seat or record.get("to")==seat]
            since=params.get("since")
            if since is not None:
                cut=-1
                for index,record in enumerate(records):
                    if isinstance(since,dict) and "wake" in since:
                        matches=record.get("operation")=="seat.wake" and record.get("mode")==since["wake"] and (self.robot is None or record.get("role")==self.robot["role"])
                    else:matches=record.get("kind")==since and record.get("status")=="delivered"
                    if matches:cut=index
                records=records[cut+1:]
            window=params.get("window")
            if window is not None:
                duration=comparable(window)
                records=[record for record in records if isinstance(duration,(int,float)) and self.index-record.get("tick",0)<=duration]
            where=params.get("where",{})
            return sum(record.get("kind")==kind and record.get("status")=="delivered" and all(record.get("args",{}).get(key,MISSING)==value for key,value in where.items()) for record in records)
        if name=="request.lines_unknown":return lines_unknown(params.get("lines"),self.state("stage"))
        if name=="request.open":
            kind=params.get("kind")
            replies=set(K.get(kind,{}).get("replies",[]))
            return any(record.get("kind")==kind and record.get("stage")==self.stage and record.get("status")=="delivered" and not any(reply.get("reply_id")==record.get("id") and reply.get("status")=="delivered" and reply.get("kind") in replies for reply in self.history) for record in self.history)
        if name=="review.open_blockers":
            verdicts=[record for record in self.history if record.get("stage")==self.stage and record.get("kind") in ("verdict","re-verdict") and record.get("status")=="delivered"]
            if verdicts:return [item["id"] for item in verdicts[-1]["args"].get("blockers",[])]
        observed=self.current["facts"].get(name,MISSING)
        if isinstance(observed,dict):
            key=next((params[field] for field in ("of","seat","id","dimension","subscription","pointer","name","phase","stage") if field in params),None)
            return observed.get(str(key),MISSING)
        return observed
    def value(self,value):
        if isinstance(value,list):return [self.value(item) for item in value]
        if not isinstance(value,dict):return value
        if "fact" in value:return self.fact(value)
        if set(value)=={"arg"}:return path_value(self.ctx.get("args",{}),value["arg"])
        # KP S5.9 T7: `{msg: thread}` is the message's thread, as the engine reads it — the first message of its chain of replies.
        if set(value)=={"msg"}:return self.thread_key() if value["msg"]=="thread" and "thread" not in self.ctx else self.ctx.get(value["msg"],MISSING)
        if set(value)=={"trigger"}:return path_value(self.ctx.get("trigger",{}),value["trigger"])
        if set(value)=={"cap"}:return E["caps"].get(value["cap"],MISSING)
        if set(value)=={"gauge"}:return self.gauge_value(value["gauge"])
        if set(value)=={"engagement"}:return path_value(E,value["engagement"])
        if set(value)=={"robot"}:return (self.robot.get("thresholds",{}) if self.robot else ROBOT_THRESHOLDS).get(value["robot"],MISSING)
        for namespace in ("roster","office","budget"):
            if set(value)=={namespace}:return path_value(self.definition.get("configuration",{}).get(namespace,{}),value[namespace])
        return {key:self.value(item) for key,item in value.items()}
    def holds(self, requirement, blocks=True):
        if "always" in requirement:return requirement["always"] is True
        # A block named inside a block is reported, and never followed (Amendment 9).
        if "holds" in requirement:return blocks and requirement["holds"] in BLOCKS and all(self.holds(item,False) for item in BLOCKS[requirement["holds"]])
        if "any" in requirement:return any(self.holds(item,blocks) for item in requirement["any"])
        if "not" in requirement:return not self.holds(requirement["not"],blocks)
        if "attest" in requirement:return requirement["attest"] in self.ctx.get("args",{}).get("attest",[])
        # KP S5.10 T5: the Deputy's act for the Admin, admitted by for_the_admin, stands over {signed: bora}.
        if "signed" in requirement:return requirement["signed"]=="bora" and ((self.ctx.get("signed")=="bora" and self.ctx.get("role")=="bora") or bool(self.ctx.get("for_the_admin")))
        if "fact" in requirement:actual=self.fact(requirement)
        elif "arg" in requirement:actual=path_value(self.ctx.get("args",{}),requirement["arg"])
        elif "msg" in requirement:actual=self.ctx.get(requirement["msg"],MISSING)
        elif "re" in requirement:actual=self.ctx.get("re",{}).get(requirement["re"],MISSING)
        elif "counter" in requirement:actual=self.counter(requirement["counter"])
        elif "op" in requirement:actual=self.ctx.get("result",MISSING) if self.ctx.get("operation")==requirement["op"] else MISSING
        else:return False
        operator=next((key for key in requirement if key in COMPARISONS),None)
        if operator is None:return actual is not MISSING and bool(actual)
        return compare(actual,operator,self.value(requirement[operator]))
    def require(self, requirements):
        return next((item for item in requirements if not self.holds(item)),None)
    def typed(self,value,definition):
        """An arg against its declaration as both validators and the engine type it (issue #26): an enum holds a
        boolean only as a boolean, a boolean is no number, and a number with no fraction is an integer, `1.0` too."""
        if "enum" in definition and not any(same_literal(value,item) for item in definition["enum"]):return False
        typename=definition.get("type")
        containers={"array":list,"object":dict}
        if typename and not (isinstance(value,containers[typename]) if typename in containers else typename in ARG_TYPES and ARG_TYPES[typename](value)):return False
        if isinstance(value,list) and "items" in definition and not all(self.typed(item,definition["items"]) for item in value):return False
        if isinstance(value,dict) and not all(field in value for field in definition.get("required_fields",[])):return False
        return True
    def arguments(self, kind, args):
        for name in args:
            if name not in kind.get("args",{}):return f"unknown argument '{name}'"
        for name,definition in kind.get("args",{}).items():
            if name not in args:
                if definition.get("required"):return f"missing argument '{name}'"
            elif not self.typed(args[name],definition):return f"invalid argument '{name}'"
        return None
    def classification(self,kind):
        definition=kind["class"]
        case=next((case["class"] for case in definition.get("cases",[]) if self.holds(case["if"])),None)
        if case is not None:return case
        # KP S5.8 T4, T6: else the class the gauge of classes gives the kind in the position in force — what the Admin approves.
        gauge=next((name for name,item in GAUGES.items() if (item or {}).get("sets")=="class"),None)
        values=((GAUGES[gauge].get("positions") or {}).get(self.position(gauge)) if gauge else None) or {}
        preset=values.get(self.ctx.get("kind")) if isinstance(values,dict) else None
        return preset if preset in ("A","B","C") else definition["default"]
    def effects(self, effects, request_id, rule=None):
        for effect in effects:
            if "if" in effect and not self.holds(effect["if"]):continue
            self.waited(effect.get("wait"),rule or self.ctx.get("kind"))
            if "count" in effect:
                name=effect["count"]
                declaration=L.get("counters",{}).get(name,{}) if isinstance(L.get("counters"),dict) else {}
                values=self.shared_counters if declaration.get("scope")=="effort" else self.current["counters"]
                values[name]=values.get(name,0)+1
            elif "do" in effect:
                operation=effect["do"]
                if operation in self.used_operations.setdefault(request_id,set()):raise WalkError(f"operation '{operation}' requested twice")
                self.used_operations[request_id].add(operation)
                self.pending.setdefault(request_id,set()).add(operation)
                seat=self.ctx.get("args",{}).get("seat")
                self.requested.append(f"{operation} ({self.ctx.get('kind')}{' '+seat if isinstance(seat,str) else ''})")
            elif "emit" in effect:
                self.emissions.append({"kind":effect["emit"],"from":"mailroom","to":self.value(effect["to"]),"args":filled(self.value(effect.get("args",{})),self.stage)})
            # KP S5.8 T11: a budget spent or moved, followed where a gauge's budget decides; the day's budgets begun anew.
            elif "spend" in effect:self.spend(self.value(effect["spend"]),self.units(effect))
            elif "move" in effect:self.move(self.value(effect["move"]),self.units(effect))
            elif "reset" in effect:
                for key in [key for key in self.books if key[2] is not None]:del self.books[key]
    def waited(self,wait,owner):
        """S5.4 T5, S5.6 T2: a `wait:` that fails keeps its rule back — the engine's HOLD: [Kept] is raised, and the judgement
        that met it undoes itself ([transitions]). A wait that holds changes nothing."""
        failed=self.require(wait or [])
        if failed is not None:raise Kept(owner,failed)
    def matches(self,transition,machine,event,kind):
        if transition.get("on","message")!=event:return False
        src=transition["from"];state=self.state(machine)
        if not (src==state or src=="*" or src=="*active" and state in L["active_states"]):return False
        if event=="fact":
            return transition.get("kind") is None and any(item.get("fact")==kind for item in transition["require"])
        return transition.get("kind")==kind
    def transitions(self,event,kind,request_id):
        """Each machine in turn, and each subject it moves in turn (contracts.md §2.2, §4.1): the first candidate whose
        requirements hold fires. `first_candidate` is the first candidate of all, which names a refusal. S5.6 T2: an effect whose
        `wait:` fails keeps the whole judgement back, as the engine's HOLD does — nothing of it stays, and [Kept] says which rule."""
        snapshot=copy.deepcopy(self.__dict__)
        try:return self.moved(event,kind,request_id)
        except Kept:
            self.__dict__.clear();self.__dict__.update(snapshot)
            raise
    def moved(self,event,kind,request_id):
        fired=[];self.first_candidate=None
        for machine,definition in machines.items():
            for self.subject in self.subjects(machine):
                candidates=[t for t in definition["transitions"] if self.matches(t,machine,event,kind)]
                if self.first_candidate is None and candidates:self.first_candidate=candidates[0]["id"]
                selected=next((t for t in candidates if self.require(t["require"]) is None),None)
                if selected is None:continue
                src=self.state(machine);dst=selected["to"]
                # `*previous` is the state before the present one: a move to the same state keeps it, as the engine does (D-81).
                if machine=="stage" and dst=="paused" and src!=dst:self.current["previous"]=src
                if dst=="*previous":dst=self.current["previous"]
                # S5.6 T5: `to: '*'` stays where it is, as the engine reads it.
                if dst=="*":dst=src
                self.set_state(machine,dst)
                self.effects(selected["effects"],request_id,selected["id"])
                fired.append(selected["id"])
        self.subject=None
        return fired
    def robot_rules(self, event, name, record=True):
        sends=[];wakes=[];rules=[]
        for _,robot in ROBOTS:
            self.robot=robot
            # The return edge is received by the Deputy while its pre-edge state is absent.
            if not self.holds(robot["active_when"]):continue
            for rule in robot["rules"]:
                if rule.get("for")=="persona":continue
                trigger=rule["on"]
                if trigger.get(event)!=name:continue
                if event=="op" and trigger.get("eq")!=self.ctx.get("result"):continue
                if self.require(rule["if"]) is not None:continue
                # S5.6 T2: a robot's rule kept back by its wait: — held, nothing of it done; the walker does not try a robot's rule again.
                try:self.waited(rule.get("wait"),rule["id"])
                except Kept:
                    if record:self.held_now.append(rule["id"]);self.held_back.append({"rule":rule["id"],"robot":True,"stage":self.stage})
                    continue
                rules.append(rule["id"])
                for action in rule["then"]:
                    if "send" in action:
                        message={"kind":action["send"],"from":robot["role"],"to":self.value(action["to"]),"args":filled(self.value(action.get("args",{})),self.stage),"by":"robot:"+rule["id"]}
                        error=self.arguments(K[message["kind"]],message["args"])
                        if error:raise WalkError(f"{rule['id']}: {error}")
                        sends.append(message)
                    elif "spend" in action:
                        # KP S5.8 T11: a wake spends its budget — what the gauge's wait reads next time.
                        if record:self.spend(action["spend"],1)
                    else:
                        wakes.append(action["wake"])
                        if record:self.history.append({"operation":"seat.wake","mode":action["wake"],"role":robot["role"],"rule":rule["id"],"stage":self.stage,"tick":self.index})
        self.robot=None
        self.emissions.extend(sends)
        return {"rules":rules,"sends":[message["kind"] for message in sends],"wakes":wakes}
    def check_expectation(self,step,actual):
        expected=step.get("expect",{})
        for key,value in expected.items():
            if key=="state":observed=self.state("stage")
            elif key=="states":observed={name:self.seat_state(self.step_seat(step)) if name=="seat" else self.state(name) for name in value}
            elif key=="seats":observed={seat:self.seat_state(seat) for seat in value}
            else:observed=actual.get(key)
            if observed!=value:raise WalkError(f"expected {key} {value!r}, observed {observed!r}")
    def step_seat(self,step):
        """The seat a step speaks of, as the harness reads it: the one its args or trigger name, else its stage's coder (its
        table's `seat.name` for `coder`), else the first seat bound to its stage."""
        named=step.get("args",{}).get("seat") or step.get("trigger",{}).get("seat")
        if isinstance(named,str):return named
        names=self.current["facts"].get("seat.name")
        if isinstance(names,dict) and isinstance(names.get("coder"),str):return names["coder"]
        return next(iter(self.seats_of(self.stage)),None)
    def execute_step(self,step):
        self.set_stage(step.get("stage",self.stage))
        for name in step.get("facts",{}):
            if name not in V["facts"]:raise WalkError(f"unknown observed fact '{name}'")
        self.current["facts"].update(step.get("facts",{}))
        self.ctx={"args":{},"trigger":step.get("trigger",{}),"stage":self.stage}
        if "event" in step:
            event=step["event"];field=next(key for key in event if key!="eq")
            self.ctx.update(result=event.get("eq"),operation=event.get("op"))
            previous_presence=self.state("presence")
            # KP S6.7 T8: what an observation's arrows ask is named by the step's id, as a message's, else by its place.
            fired=self.kept_back("fact",event[field],step.get("id",str(self.index))) if field=="fact" else []
            actual=self.robot_rules(field,event[field])
            current_presence=self.state("presence")
            if current_presence!=previous_presence:
                self.shared["presence"]=previous_presence
                try:edge=self.robot_rules("presence",current_presence)
                finally:self.shared["presence"]=current_presence
                actual={key:actual[key]+edge[key] for key in ("rules","sends","wakes")}
            self.fired=fired
            # An event whose order the world does not fix may find nothing to do: the order before it did it (T3).
            # KP S5.8 T11: a robot's rule its wait: kept back is what the observation did — a hold.
            # KP S6.7 T4: a step that expects `rules: []` says the robots hear it and none acts — an answered alarm's silence.
            silent=step.get("expect",{}).get("rules")==[]
            if not actual["rules"] and not fired and not self.in_group and not self.held_now and not silent:raise WalkError("observation has no robot or lifecycle arrow")
            self.observed=self.observed_add(self.observed,actual)
            self.try_again()
            self.check_expectation(step,{**actual,"transitions":self.fired,"held":bool(self.held_now)})
            return
        operation=step.get("operation")
        event="op-result" if operation else step.get("on","message")
        if operation:
            request_id=step["request"]
            if operation not in self.pending.get(request_id,set()):raise WalkError(f"operation result '{operation}' has no pending request")
            # S5.6 T4 (architecture.md §10.2, source 3): a performer that answers `waiting` gives no result — the request stays pending, held
            # until the result it gives when it is tried again, which lets it go.
            if step.get("result")=="waiting":
                if not any(hold.get("operation")==operation and hold["request"]==request_id for hold in self.held_back):
                    self.held_back.append({"rule":operation,"operation":operation,"request":request_id,"stage":self.stage})
                self.held_now.append(operation)
                self.history.append({"operation":operation,"result":"waiting","stage":self.stage,"tick":self.index})
                self.fired=[]
                self.check_expectation(step,{"transitions":[],"held":True,"result":"waiting"})
                return
            waited=next((hold for hold in self.held_back if hold.get("operation")==operation and hold["request"]==request_id),None)
            if waited is not None:self.held_back.remove(waited);self.released_now.append(operation)
            self.pending[request_id].remove(operation)
            # The result played: the step's `result:`, else the one its `expect:` names — the form the player reads on the office
            # (`expect: {result: failed}`, S3.16) — else `ok` (S4.0; Collite/keporkak#83, item 1).
            # KP S6.7 T8: an operation a fact's arrow asked (T-128's run again) answers no message: its result is judged with no kind,
            # as the engine judges it — no arrow heard on a kind's result hears it.
            self.ctx=copy.deepcopy(self.messages.get(request_id,{"kind":None,"args":{},"stage":self.stage}));self.ctx.update(operation=operation,result=step.get("result",step.get("expect",{}).get("result","ok")))
            self.ctx["trigger"]={"seat":self.ctx.get("args",{}).get("seat"),"args":self.ctx.get("args",{}),"stage":self.stage}
            # S5.17 T3: a failed result's `reason:` is what `{trigger: reason}` reads, as the engine gives it.
            if self.ctx["result"]=="failed" and "reason" in step:self.ctx["trigger"]["reason"]=step["reason"]
            kind_name=self.ctx["kind"]
        else:
            kind_name=step["kind"]
            if kind_name not in K:raise WalkError(f"unknown kind '{kind_name}'")
            kind=K[kind_name];who=step.get("who",kind["from"].split("|")[0].strip());role=self.definition.get("seats",{}).get(who,who)
            senders={part.strip() for part in kind["from"].split("|")}
            # KP S5.10 T5 (D-432): a step that names a delegation (`under`) is the Deputy's act for the Admin — of a kind he sends, from a
            # seat of for_the_admin's role; its requirements are judged first, as the engine judges them, and it then stands over who
            # may send and over {signed: bora}. Only that role's seat names a delegation.
            under=step.get("under");block=E.get("for_the_admin") or {};for_the_admin=False
            if under is not None:
                if role!=block.get("role"):raise Refusal(kind_name,f"under: only {block.get('role') or 'no role'}'s seat names a delegation")
                if "bora" in senders:
                    reply_id=step.get("re");reply=self.messages.get(reply_id,{}) if isinstance(reply_id,str) else (reply_id or {})
                    self.ctx={"from":who,"kind":kind_name,"role":role,"by":step.get("by",who),"args":step.get("args",{}),"signed":None,"stage":self.stage,"re":reply,"reply_id":reply_id,"under":under,"trigger":{"args":step.get("args",{}),"from":who,"stage":self.stage}}
                    failure=self.require(block.get("require",[]))
                    if failure is not None:raise Refusal("for_the_admin",f"for_the_admin requirement failed: {failure}")
                    for_the_admin=True
            if not for_the_admin and role not in senders:raise Refusal(kind_name,f"role '{role}' may not send '{kind_name}'")
            args=step.get("args",{})
            # S5.17 T7: a robot's send step names the args it checks; the texts of the rule's send it leaves out are the rule's.
            if str(step.get("by",who)).startswith("robot:"):
                emitted=next((item for item in self.emissions if item.get("by")==step.get("by") and item["kind"]==kind_name and all(item["args"].get(name)==value for name,value in args.items())),None)
                if emitted is not None:args={**emitted["args"],**args}
            error=self.arguments(kind,args)
            if error:raise Refusal(kind_name,error)
            reply_id=step.get("re")
            reply=self.messages.get(reply_id,{}) if isinstance(reply_id,str) else (reply_id or {})
            self.ctx={"kind":kind_name,"from":who,"role":role,"by":step.get("by",who),"args":args,"signed":step.get("signed"),"stage":self.stage,"re":reply,"reply_id":reply_id,"trigger":{"args":args,"from":who,"stage":self.stage},
                      "day":self.walk_day(),
                      **({"under":under,"for_the_admin":True} if for_the_admin else {"under":under} if under is not None else {})}
            destination=kind["to"]
            # S5.4 T3: `to: {manager: from}` is the sender's manager — its role's asks_first, else its reports_to.
            if isinstance(destination,dict) and destination.get("manager")=="from":default=manager_of(role)
            else:default=reply.get("from") if isinstance(destination,dict) else destination.split("|")[0].strip()
            self.ctx["to"]=step.get("to",default)
            self.ctx["class"]=self.classification(kind)
            request_id=step.get("id",str(self.index))
            if str(self.ctx["by"]).startswith("robot:"):
                match=next((item for item in self.emissions if item.get("by")==self.ctx["by"] and item["kind"]==kind_name and item["args"]==args),None)
                if match is None:raise WalkError("robot send has no matching rule output")
                self.emissions.remove(match)
            arrivals=self.robot_rules("arrives",kind_name)
            intercepted=any(K[message["kind"]] and message["kind"]=="hold" for message in self.emissions if message.get("by") in {"robot:"+name for name in arrivals["rules"]})
            if intercepted:
                holders=[message["by"] for message in self.emissions if message["kind"]=="hold" and message.get("by") in {"robot:"+name for name in arrivals["rules"]}]
                self.ctx.update(id=request_id,status="held",tick=self.index,held_by=holders)
                self.messages[request_id]=copy.deepcopy(self.ctx)
                self.history.append(copy.deepcopy(self.ctx))
                self.observed=self.observed_add(self.observed,arrivals)
                self.check_expectation(step,{**arrivals,"held":True,"class":self.ctx["class"]})
                if not step.get("expect",{}).get("held"):raise WalkError("message was held")
                return
            failure=self.require(kind["require"])
            if failure is not None:raise Refusal(kind_name,f"kind {kind_name} requirement failed: {failure}")
            window=kind.get("window","stage")
            # S5.17 T6: a robot's send of a kind with `max_fires_by_robots` is counted among the robots' sends, against that cap.
            by_robot="max_fires_by_robots" in kind and str(self.ctx["by"]).startswith("robot:")
            counted,apart=counted_as(kind_name,kind,by_robot,reply)
            key=fires_key(counted,window,self.stage,who,step.get("session","default"),args.get("seat"),self.walk_day())
            maximum=apart if apart is not None else kind["max_fires_by_robots"] if by_robot else kind.get("max_fires")
            # KP S5.8 T5: the cap read through its gauge.
            if isinstance(maximum,dict) and "gauge" in maximum:maximum=self.gauge_value(maximum["gauge"])
            # `max_fires: null` is caps.max_fires_default: no kind is without a cap (contracts.md §4.2).
            if maximum is None:maximum=E.get("caps",{}).get("max_fires_default")
            if isinstance(maximum,int) and fires_in(self.kind_fires,window,key)>=maximum:raise Refusal(kind_name,f"kind {kind_name} cap exhausted")
            self.kind_fires[key]=self.kind_fires.get(key,0)+1
            if len(step.get("body","").splitlines())>E.get("caps",{}).get("body_lines",float("inf")):raise Refusal(kind_name,"body line cap exhausted")
            self.ctx.update(id=request_id,status="delivered",tick=self.index)
            self.messages[request_id]=copy.deepcopy(self.ctx)
        fired=self.kept_back(event,kind_name,request_id,None if operation else key)
        self.fired=fired
        if request_id in self.messages and self.messages[request_id].get("status")=="waits":
            self.observed=self.observed_add(self.observed,arrivals)
            self.try_again()
            self.check_expectation(step,{**arrivals,"transitions":self.fired,"held":True,"class":self.ctx.get("class")})
            return
        if not fired and not operation and any(t.get("kind")==kind_name and t.get("on","message")==event for _,t in all_transitions):
            # The rule that refuses: the first candidate of the machines in their order, and of their subjects, as the engine
            # names it; the kind when none leaves the state.
            raise Refusal(self.first_candidate or kind_name,f"no arrow from {self.state('stage')} for {kind_name}")
        # KP S5.8 T11: what the kind's delivery does to a budget, after its arrows — as the engine spends it.
        if not operation and self.messages.get(request_id,{}).get("status")=="delivered":self.effects(K[kind_name].get("effects",[]),request_id,kind_name)
        if not operation:self.history.append(copy.deepcopy(self.ctx))
        else:self.history.append({"operation":operation,"result":self.ctx["result"],"stage":self.stage,"tick":self.index})
        observed=self.robot_rules("op" if operation else "delivered",operation or kind_name)
        if not operation:
            observed={key:arrivals[key]+observed[key] for key in ("rules","sends","wakes")}
        self.observed=self.observed_add(self.observed,observed)
        self.try_again()
        # S5.6: `held` is whether the step's judgement was kept back — a robot's hold of a message above, or a `wait:` here.
        self.check_expectation(step,{**observed,"transitions":self.fired,"held":bool(self.held_now),"class":self.ctx.get("class"),**({"result":self.ctx.get("result")} if operation else {})})
    def kept_back(self,event,kind_name,request_id,fires=None):
        """S5.6 T2: the transitions [event] fires — or, when a `wait:` keeps them back, none: a hold. A seat's message so kept is
        refused and nothing of it waits; Bora's, a robot's or the mailroom's waits, and is judged again after each step ([try_again]),
        its count of fires given back; a result or a fact waits as well."""
        try:return self.transitions(event,kind_name,request_id)
        except Kept as kept:
            seat=event=="message" and self.ctx.get("from") not in ("bora","mailroom") and not str(self.ctx.get("by","")).startswith("robot:")
            if seat:raise Refusal(kept.rule,str(kept))
            if event=="message":
                if fires is not None:self.kind_fires[fires]=self.kind_fires[fires]-1
                self.ctx.update(status="waits")
                self.messages[request_id]=copy.deepcopy(self.ctx)
            self.held_now.append(kept.rule)
            self.held_back.append({"rule":kept.rule,"event":event,"kind":kind_name,"request":request_id,"ctx":copy.deepcopy(self.ctx),"stage":self.stage,"fires":fires})
            return []
    def try_again(self):
        """S5.6 T7 (architecture.md §10.2): what a `wait:` keeps back is judged again after each step, in the order it was kept; one
        whose rule now fires is let go — its transitions join the step's — and one still kept stays. A message so let go is delivered,
        counted then. A robot's rule and a waiting operation are not tried here: the operation's result lets it go."""
        here=self.stage;ctx=self.ctx
        for hold in [hold for hold in self.held_back if "event" in hold]:
            self.held_back.remove(hold)
            self.set_stage(hold["stage"]);self.ctx=copy.deepcopy(hold["ctx"])
            try:fired=self.transitions(hold["event"],hold["kind"],hold["request"])
            except Kept:
                self.held_back.append(hold)
                continue
            self.released_now.append(hold["rule"])
            self.fired=self.fired+fired
            if hold["event"]=="message":
                if hold["fires"] is not None:self.kind_fires[hold["fires"]]=self.kind_fires.get(hold["fires"],0)+1
                self.ctx.update(status="delivered",tick=self.index)
                self.messages[hold["request"]]=copy.deepcopy(self.ctx)
                self.history.append(copy.deepcopy(self.ctx))
        self.set_stage(here);self.ctx=ctx
    def seat_states(self):
        """Every seat the walk names or a step moved, with its state — what a seat no step moved starts in, for those."""
        return {seat:self.seats[seat] if seat in self.seats else self.seat_default(seat) for seat in sorted(set(self.definition.get("seats",{}))|set(self.seats))}
    def let_go(self):
        # A message a robot holds is let go, in the order held, once that robot is no longer active, and judged then as on
        # arrival — its requirement, its cap, its arrows and what they request (contracts.md §8; the engine's release).
        here=self.stage
        def robot_of(by):return next(robot for _,robot in ROBOTS if any("robot:"+rule["id"]==by for rule in robot["rules"]))
        def active(by):
            self.robot=robot_of(by)
            # KP S5.10 T4: what keeps what the robot intercepts — its intercept_when, else its active_when.
            try:return self.holds(self.robot.get("intercept_when",self.robot["active_when"]))
            finally:self.robot=None
        for request_id,held in sorted(((key,message) for key,message in self.messages.items() if message.get("status")=="held"),key=lambda item:item[1]["tick"]):
            if any(active(by) for by in held.get("held_by",[])):continue
            self.set_stage(held["stage"])
            self.ctx=copy.deepcopy(held);kind_name=held["kind"];kind=K[kind_name]
            window=kind.get("window","stage")
            by_robot="max_fires_by_robots" in kind and str(held.get("by","")).startswith("robot:")
            counted,apart=counted_as(kind_name,kind,by_robot,held.get("re") or {})
            key=fires_key(counted,window,self.stage,held["from"],"default",held.get("args",{}).get("seat"),self.walk_day())
            maximum=apart if apart is not None else kind["max_fires_by_robots"] if by_robot else kind.get("max_fires")
            if isinstance(maximum,dict) and "gauge" in maximum:maximum=self.gauge_value(maximum["gauge"])
            if maximum is None:maximum=E.get("caps",{}).get("max_fires_default")
            if self.require(kind["require"]) is not None or (isinstance(maximum,int) and fires_in(self.kind_fires,window,key)>=maximum):
                self.ctx.update(status="refused",tick=self.index)
                self.messages[request_id]=copy.deepcopy(self.ctx)
                continue
            self.kind_fires[key]=self.kind_fires.get(key,0)+1
            self.ctx.update(status="delivered",tick=self.index)
            self.messages[request_id]=copy.deepcopy(self.ctx)
            self.fired=self.fired+self.transitions("message",kind_name,request_id)
            self.history.append(copy.deepcopy(self.ctx))
            self.robot_rules("delivered",kind_name)
        self.set_stage(here)
    def step(self,step):
        expected=step.get("expect",{})
        if not expected.get("refused"):
            return self.execute_step(step)
        snapshot=copy.deepcopy(self.__dict__)
        attempt=copy.deepcopy(step)
        attempt["expect"]={key:value for key,value in expected.items() if key not in ("refused","refusal_contains","refused_by")}
        try:
            self.execute_step(attempt)
        except Refusal as refusal:
            text=str(refusal)
            if expected.get("refusal_contains","") not in text:
                raise WalkError(f"wrong refusal: {text}")
            # A refused step names the rule that refuses it, and another rule refusing it is a failure (S2.8; the retro of P1).
            if expected.get("refused_by")!=refusal.rule:
                raise WalkError(f"refused by {refusal.rule}, the walk names {expected.get('refused_by') or 'no rule'}")
            self.__dict__.clear();self.__dict__.update(snapshot)
            self.current["facts"].update(step.get("facts",{}))
            return
        raise WalkError("expected refusal, but the message was delivered")
    def run(self):
        """Plays the walk; a walk whose steps mark events as unordered, in every order of them (S3.6 T3). Each order ends with
        its end — everything the walk keeps but what [LEFT_OUT] names ([ended]) — and the walk fails, naming two orders
        and their ends, unless every order ends alike. `--trace` prints `LEAVES` with what an end leaves out, `ORDER` as
        an order of a step's events begins and `END` with each order's end."""
        if TRACE:
            print("WALK "+json.dumps(self.definition,sort_keys=True))
            print("LEAVES "+json.dumps({"walk":self.LEFT_OUT,"stage":self.LEFT_OUT_OF_A_STAGE,"record":self.LEFT_OUT_OF_A_RECORD},sort_keys=True))
        ends=[]
        self.play(0,[],ends)
        first=ends[0]
        other=next((each for each in ends if each[1]!=first[1]),None)
        if other is not None:
            fail(f"walk {self.name}: its orders end apart — in the order {self.shown(first[0])} it ends {json.dumps(first[1],sort_keys=True)}; "
                 f"in the order {self.shown(other[0])} it ends {json.dumps(other[1],sort_keys=True)}")
            return
        passed,text=first[2]
        (ok if passed else fail)(text)
    def play(self,start,order,ends):
        """The steps from [start] to the walk's end, in [order]; an unordered step plays each order of its events, and the
        steps after it in each. Each end reached goes to [ends], with the order and the walk's verdict on it."""
        steps=self.definition["steps"]
        for at in range(start,len(steps)):
            self.index=at+1;step=steps[at]
            if "unordered" in step:
                self.unordered(at,step,order,ends)
                return
            self.fired=[];self.observed={};self.held_now=[];self.released_now=[]
            try:
                self.step(step)
                self.let_go()
            except WalkError as error:
                ends.append(self.ended(order,f"step {self.index}: {error}"))
                return
            self.trace(step)
        ends.append(self.ended(order,None))
    def unordered(self,at,step,order,ends):
        """An unordered step (T3): its events in every order, each order played from the state before the step to the walk's end."""
        events=step["unordered"]
        group=step.get("id",f"step-{at+1}")
        if not isinstance(events,list) or len(events)<2 or any(not isinstance(event,dict) or "unordered" in event or "expect" in event for event in events):
            ends.append(self.ended(order,f"step {at+1}: an unordered step holds two events or more, none of them unordered itself and none with an expect — what they do is read at the walk's end"))
            return
        labels=[str(event.get("id",f"{group}.{number}")) for number,event in enumerate(events,1)]
        snapshot=copy.deepcopy(self.__dict__)
        for permutation in itertools.permutations(range(len(events))):
            self.__dict__.clear();self.__dict__.update(copy.deepcopy(snapshot))
            names=[labels[number] for number in permutation]
            if TRACE:print("ORDER "+json.dumps({"step":at+1,"events":names}))
            self.group_sent={}
            error=None
            for number in permutation:
                self.index=at+1;self.observed={};self.held_now=[];self.released_now=[]
                try:
                    self.happen({**events[number],"id":labels[number]},group)
                    self.let_go()
                except WalkError as failure:
                    error=f"step {at+1} ({labels[number]}): {failure}"
                    break
                self.trace(events[number],labels[number])
            if error is not None:ends.append(self.ended(order+[[at+1,names]],error))
            else:self.play(at+1,order+[[at+1,names]],ends)
    def happen(self,event,group):
        """One unordered event, then what it made the robots and the mailroom send, each judged as it is sent — and what
        that sends in turn. A message refused here is an outcome of the order, counted at its end, not a failure."""
        start=len(self.emissions);fired=[]
        self.in_group=True
        try:
            self.fired=[]
            try:self.execute_step(event)
            except Refusal:self.history.append({"kind":event.get("kind"),"status":"refused","stage":self.stage,"tick":self.index})
            fired+=self.fired
            while len(self.emissions)>start:
                sent=self.emissions[start]
                count=self.group_sent[sent["kind"]]=self.group_sent.get(sent["kind"],0)+1
                message={"id":f"{group}/{sent['kind']}"+(f"/{count}" if count>1 else ""),"who":sent["from"],"kind":sent["kind"],"args":sent["args"],"to":sent["to"]}
                if str(sent.get("by","")).startswith("robot:"):message["by"]=sent["by"]
                else:self.emissions.pop(start)
                self.fired=[]
                try:self.execute_step(message)
                except Refusal:self.history.append({"kind":sent["kind"],"status":"refused","stage":self.stage,"tick":self.index})
                if len(self.emissions)>start and self.emissions[start] is sent:self.emissions.pop(start)
                fired+=self.fired
        finally:
            self.in_group=False
        self.fired=fired
    @staticmethod
    def observed_add(before,more):
        """What a step's robots did — the rules that fired, the kinds they sent, the modes they woke — with [more] added (S4.16)."""
        return {key:list(before.get(key,[]))+list(more.get(key,[])) for key in ("rules","sends","wakes")}
    def trace(self,step,event=None):
        observed=getattr(self,"observed",{}) or {}
        if TRACE:print("TRACE "+json.dumps({"step":self.index,**({"event":event} if event is not None else {}),"refused":bool(step.get("expect",{}).get("refused")),"fired":self.fired,"held":self.held_now,"released":self.released_now,
            "rules":observed.get("rules",[]),"sends":observed.get("sends",[]),"wakes":observed.get("wakes",[]),
            "stages":{stage:context["states"]["stage"] for stage,context in self.contexts.items()},"seats":self.seat_states()},sort_keys=True))
    # What an order's end leaves out of what the walk keeps, each with its reason (architecture.md §8; review-027 B2).
    # `ended` holds the rest, and refuses to end a walk that keeps anything it neither holds nor names here.
    LEFT_OUT={
        "definition":"the walk as written: the same in every order",
        "name":"the walk's name: the same in every order",
        "index":"the tick, a step's place in the walk: the same in every order, as an unordered step's events all take the step's own",
        "stage":"the stage of the last step or event played, which a step that names none is played in: where the walk's text has got to",
        "current":"the stage being played's own part of `contexts`, which the end holds with the rest of it",
        "ctx":"the message read while one step is played",
        "robot":"the robot read while one step is played",
        "subject":"the seat a seat transition is read for while it is read",
        "fired":"the rules the last step fired, which `TRACE` prints after each step; what they did is held",
        "observed":"what the robots did on the last step — rules, sends, wakes — which `TRACE` prints after each step (S4.16); what they sent is held",
        "first_candidate":"the first candidate of the last transitions read, which names a refusal",
        "settings":"the walk's settings as written (S5.8): the same in every order",
        "books":"each budget's ceiling and what is left of it (S5.8), which a requirement reads through `{gauge: …}` and `budget.left`: what it decided is in the states, the refusals and the holds the end holds",
        "held_now":"what the last step kept back (S5.6), which `TRACE` prints after each step; what still waits is held in `held_back`",
        "released_now":"what the last step let go (S5.6), which `TRACE` prints after each step; what it did is held",
        "in_group":"whether an unordered step's events are being played: never, at an end",
        "group_sent":"how many of each kind the robots and the mailroom sent in the last unordered step, which numbers those messages' ids",
        "first_moved":"the order the seats were first moved, in which a seat transition that names no seat moves them: the order played, "
                      "which the orders vary on purpose; where each seat ends, and the stage it is bound to, are held",
        "used_operations":"the operations each request asked for, by its id: `operations` holds each, named by the kind and seat of the message that asked",
        "thread_hops":"never written: the walker counts no thread's hops",
        "history's order":"the order the walk kept its messages, results and wakes in: the order played, which the orders vary on "
                          "purpose; `log` holds them as a set, though what a later step reads as the last of a kind "
                          "(`log.count … since:`, `review.open_blockers`) follows that order",
    }
    # Of a stage's machines: the two the walk keeps elsewhere.
    LEFT_OUT_OF_A_STAGE={
        "seat":"its entry is set once from the walk and never read: `seats` holds each seat's state",
        "found_item":"its entry is set once from the walk and never read: `found` holds each Found line's state",
    }
    # Of a message, refusal, operation's result or wake the walk keeps. Every record the end holds is held through one filter,
    # which leaves out these fields and no other: the end rebuilds no record field by field (review-027 B2, round 2).
    LEFT_OUT_OF_A_RECORD={
        "id":"a message's request id: what the robots and the mailroom send in an unordered step is numbered in the order sent",
        "re":"a copy of the message a reply answers, which `reply_id` names",
        "by":"which robot rule sent a message — the robot is `from`: two rules may send one message for one cause, as POOL-1 and "
             "POOL-12 each send a seat's one seat-gone when its first end report comes (D-85; the walk a-killed-seats-ends); "
             "no rule reads it, though a requirement `msg: by` could",
        "rule":"which robot rule woke a seat, as `by` — the robot is the wake's `role`, which is held",
    }
    HELD={"contexts","shared","phases","handed","shared_counters","seats","bound","history","messages","pending","requested","kind_fires","emissions","flag_threads","held_back"}
    def ended(self,order,error):
        """An order's end, printed as `END` with the order, and the walk's verdict on it: (passed, the line to print). The
        end holds everything the walk keeps but what LEFT_OUT and the two lists after it name, each with its reason
        (review-027 B1, B2): of each stage, its state (`stages`), the state it returns to from a pause (`returns`), the
        states of the flag threads moved in it, sorted — a thread's name is an unordered step's numbering, which the
        orders vary (`threads`; D-124), Found lines (`found`), other machines (`machines`), facts (`facts`) and counters
        (`counters`, with the effort's); each seat's state (`seats`) and the stage it is bound to (`bound`); Bora's
        presence and the phase; how often each kind fired in its window (`fires`); every message, refusal, operation's
        result and robot's wake (an op `seat.wake`, contracts.md §4.4) the walk keeps (`log`), and each message's present
        status (`messages`); what a robot or the mailroom sent that no step delivered (`unsent`); the operations a
        transition's `do:` requested (`operations`), and those still waiting, each with the message that asked it
        (`waiting`). A record is held whole but for the fields LEFT_OUT_OF_A_RECORD names."""
        unnamed=sorted(set(self.__dict__)-self.HELD-set(self.LEFT_OUT))
        unnamed+=sorted({f"contexts.{key}" for context in self.contexts.values() for key in context if key not in ("states","previous","found_items","counters","facts")})
        unnamed+=sorted(f"shared.{key}" for key in self.shared if key not in ("presence",))
        if unnamed:raise RuntimeError(f"walk {self.name}: its end neither holds nor leaves out {', '.join(unnamed)}")
        counters={stage:{name:value for name,value in sorted(context["counters"].items()) if value} for stage,context in self.contexts.items()}
        counters={stage:values for stage,values in counters.items() if values}
        if any(self.shared_counters.values()):counters["effort"]={name:value for name,value in sorted(self.shared_counters.items()) if value}
        def described(record):
            return json.dumps({key:value for key,value in record.items() if key not in self.LEFT_OUT_OF_A_RECORD},sort_keys=True)
        def asked(request_id,operation):
            # An event's request has no message: its id is its tick, the same in every order.
            message=self.messages.get(request_id)
            return json.dumps({"operation":operation,"asked by":described(message) if message is not None else request_id},sort_keys=True)
        others={stage:{machine:state for machine,state in sorted(context["states"].items()) if machine not in ("stage",*self.LEFT_OUT_OF_A_STAGE)}
                for stage,context in self.contexts.items()}
        end={"stages":{stage:context["states"]["stage"] for stage,context in self.contexts.items()},
             "returns":{stage:context["previous"] for stage,context in self.contexts.items()},
             "seats":self.seat_states(),"bound":dict(sorted(self.bound.items())),
             "threads":{stage:sorted(thread["state"] for thread in self.flag_threads.values() if thread["stage"]==stage)
                        for stage in self.contexts if any(thread["stage"]==stage for thread in self.flag_threads.values())},
             "found":{stage:dict(sorted(context["found_items"].items())) for stage,context in self.contexts.items() if context["found_items"]},
             **({"machines":{stage:states for stage,states in others.items() if states}} if any(others.values()) else {}),
             "facts":{stage:context["facts"] for stage,context in self.contexts.items()},
             "presence":self.shared["presence"],"phases":dict(sorted(self.phases.items())),"handed":dict(sorted(self.handed.items())),"counters":counters,
             "fires":{json.dumps(key):count for key,count in sorted(self.kind_fires.items(),key=lambda item:json.dumps(item[0]))},
             "log":sorted(described(record) for record in self.history),
             "messages":sorted(described(message) for message in self.messages.values()),
             "unsent":sorted(described(sent) for sent in self.emissions),
             "operations":sorted(self.requested),
             "waiting":sorted(asked(request_id,operation) for request_id,operations in self.pending.items() for operation in operations)}
        if error is not None:end["error"]=error
        if TRACE:print("END "+json.dumps({"orders":order,"end":end},sort_keys=True))
        return order,end,((False,f"walk {self.name} {error}") if error is not None else self.verdict())
    def verdict(self):
        expected=self.definition["final"]
        actual={stage:context["states"]["stage"] for stage,context in self.contexts.items()} if isinstance(expected,dict) else self.state("stage")
        if actual!=expected:return False,f"walk {self.name}: expected final {expected!r}, observed {actual!r}"
        if any(self.pending.values()):return False,f"walk {self.name}: operation results are missing"
        for kind,expected_count in self.definition.get("expected_counts",{}).items():
            actual_count=sum(record.get("kind")==kind and record.get("status")=="delivered" for record in self.history)
            if actual_count!=expected_count:return False,f"walk {self.name}: expected {expected_count} {kind} deliveries, observed {actual_count}"
        return True,f"walk {self.name} reached {expected}"
    @staticmethod
    def shown(order):
        return ", ".join(label for _,labels in order for label in labels) or "of its steps"

# The rules data reads clean (issues #5, #6): no counter that nothing reads, no anchor, the comments a round trip loses.
def counter_reads(value):
    if isinstance(value, dict):
        if isinstance(value.get("counter"), str):
            yield value["counter"]
        for item in value.values():
            yield from counter_reads(item)
    elif isinstance(value, list):
        for item in value:
            yield from counter_reads(item)
read_counters = set(counter_reads([L, K, E] + [robot for _, robot in ROBOTS]))

# Either reader, given the scalar plain: PyYAML with the rules' YAML 1.2 booleans, or the Kotlin loader's resolver.
LOADER_SCALARS = re.compile(r"-?(0|[1-9][0-9]*)(\.[0-9]+([eE][-+]?[0-9]+)?)?|(?i:true|false)|~|null|Null|NULL")
def reads_as_number_boolean_or_null(value):
    if value == "": return False  # '' is text to both readers
    tag = RulesLoader("").resolve(yaml.ScalarNode, value, (True, False))
    return tag in ("tag:yaml.org,2002:int", "tag:yaml.org,2002:float", "tag:yaml.org,2002:bool", "tag:yaml.org,2002:null") or LOADER_SCALARS.fullmatch(value) is not None
for name in L.get("counters", {}):
    if name not in read_counters: fail(f"counter '{name}' is declared but nothing reads it")
if not FIXTURE:
    RULE_FILES = [ROOT / "rules" / name for name in ("stage-lifecycle.yaml", "message-kinds.yaml", "engagement.yaml", "vocabulary.yaml")]
    RULE_FILES += sorted((ROOT / "robots").glob("*.yaml")) + sorted((ROOT / "pool").glob("*.yaml"))
    for path in RULE_FILES:
        text = path.read_text()
        label = path.relative_to(ROOT)
        if any(isinstance(event, yaml.AliasEvent) or getattr(event, "anchor", None) for event in yaml.parse(text, Loader=RulesLoader)):
            fail(f"{label}: a YAML anchor or alias — every rule is written out")
        if not text.startswith("#"):
            fail(f"{label}: the header comment is gone")
        for event in yaml.parse(text, Loader=RulesLoader):
            if isinstance(event, yaml.ScalarEvent) and event.style in ("'", '"') and reads_as_number_boolean_or_null(event.value):
                fail(f"{label}: the quoted scalar '{event.value}' (line {event.start_mark.line + 1}) would read as a number, a boolean or null — the loader resolves a scalar by its text, not its quotes")
    # What S0.1's round trip lost and S1.0 put back: a YAML dump drops comments, so edit these files as text.
    KEPT = {"rules/stage-lifecycle.yaml": ["# Guards: `observed` = the daemon checks the world"],
            "rules/message-kinds.yaml": ["# Fields: from/to (roles;", "  # ---- the start gate"],
            "rules/engagement.yaml": ["# Default deny:"] + [f"  {cap}: " for cap in ("refusals_per_seat_per_day",
                "resumes_per_stage", "seat_gone_events_per_stage", "proposals_per_stage", "tail_retries", "qa_requests_per_stage")]}
    for name, kept in KEPT.items():
        lines = (ROOT / name).read_text().splitlines()
        for start in kept:
            if not any(line.startswith(start) and "#" in line for line in lines):
                fail(f"{name}: the comment on '{start.strip()}' is gone — edit the rules as text, never by a YAML round trip")
if not fails:
    ok("every counter is read; no anchor or alias; no quoted number, boolean or null; the legends and the caps' sources are comments")

def tabled(path):
    """A walk as the walker plays it (S3.5): a walk that gives no fact — one played on the office, where every fact is read
    and every operation performed as the service does (contracts.md §12, Amendment 46) — is walked with the table kept
    beside it, `<walk>/table.yaml`: its `facts`, the walk's; under `steps`, by a step's id, the `facts` that step changes."""
    walk=load_yaml(path.read_text())
    table=path.with_suffix("") / "table.yaml"
    if not table.is_file():return walk
    given=load_yaml(table.read_text()) or {}
    if walk.get("facts"):fail(f"{path.name}: it gives facts and has a table beside it, {table.relative_to(ROOT) if table.is_relative_to(ROOT) else table}: one of the two")
    walk["facts"]=given.get("facts",{})
    ids={step.get("id") for step in walk.get("steps",[])}
    for step_id,changes in (given.get("steps") or {}).items():
        if step_id not in ids:fail(f"{table.name}: names the step '{step_id}', which {path.name} does not hold")
    for step in walk.get("steps",[]):
        changes=(given.get("steps") or {}).get(step.get("id"))
        if changes:step["facts"]={**step.get("facts",{}),**changes.get("facts",{})}
    return walk

if not FIXTURE:
    W=[tabled(path) for path in sorted((ROOT / "rules/walks").glob("*.yaml"))]
    # A walk file named by its path — a spec's fixture (S2.8) — is the one walk run.
    if TRACE is not None and TRACE.endswith(".yaml") and pathlib.Path(TRACE).is_file():
        W=[tabled(pathlib.Path(TRACE))]
        TRACE=W[0]["name"]
# What a step may expect is one list for both players of a walk (KP S5.2 T6): the daemon's harness reads a step's `expect:`
# with kp-engine's Expectations, whose KEYS this list is — a spec holds the two to each other (`--expects`). A key outside it
# fails the walk's loading here, as it does there: a key one player reads and the other leaves out is never silence.
def unjudged(walk):
    """The first key a step of [walk] expects that no player judges, with its step; None when there is none."""
    for at,step in enumerate(walk.get("steps") or [],1):
        events=[(f"{at}",step)]+[(f"{at}.{number}",event) for number,event in enumerate(step.get("unordered") or [],1) if isinstance(step,dict)]
        for label,event in events:
            for key in ((event.get("expect") or {}) if isinstance(event,dict) else {}):
                if key not in EXPECTS:return label,key
    return None
for walk in W:
    found=unjudged(walk)
    if found:fail(f"{walk.get('name')}: step {found[0]} expects '{found[1]}', which no player of a walk judges")
W=[walk for walk in W if not unjudged(walk)]
for walk in W:
    if TRACE is None or walk["name"]==TRACE:Walk(walk).run()
if W and not fails:ok(f"the walks pass ({len(W)} walks)")

# 8. pool/: the office's three files (contracts.md §9) and every pool value the rules use
POOL = pathlib.Path(sys.argv[sys.argv.index("--pool") + 1]) if "--pool" in sys.argv else ROOT / "pool"
COMPUTER_USE = ("A", "B", "C", "off")
ROOTS = ("worktrees", "scratch", "seats", "secrets")
SIZES = ("S", "M", "L", "XL")
LISTENER = re.compile(r"^127\.0\.0\.1:([1-9][0-9]{0,4})$")

# A pool file that is missing or not version 1 is one line; nothing is checked in it, or against it (issue #8).
def pool_file(name):
    path = POOL / name
    if not path.is_file():
        fail(f"pool/{name}: missing")
        return None
    data = load_yaml(path.read_text())
    if not isinstance(data, dict) or data.get("version") != 1:
        fail(f"pool/{name}: version must be 1")
        return None
    return data

def positive(value):
    return isinstance(value, int) and not isinstance(value, bool) and value > 0

def text(value):
    return isinstance(value, str) and value.strip() != ""

def check_roster(roster):
    if roster is None:
        return None
    label = "pool/roster.yaml"
    vendors = roster.get("vendors") if isinstance(roster.get("vendors"), dict) else {}
    if not vendors: fail(f"{label}: vendors must name at least one vendor")
    # The SDK's pin lives in the version catalog only (contracts.md §9, Amendment 10): a vendor names its adapter and its pin.
    for name, vendor in vendors.items():
        vendor = vendor if isinstance(vendor, dict) else {}
        if not text(vendor.get("adapter")): fail(f"{label}: vendor '{name}' has no adapter")
        if vendor.get("adapter_version") is not None and not text(vendor.get("adapter_version")): fail(f"{label}: vendor '{name}' adapter_version must be a version or null")
        for key in vendor:
            if key not in ("adapter", "adapter_version"): fail(f"{label}: unknown field '{key}'")
    order = roster.get("order") if isinstance(roster.get("order"), list) else []
    if not order: fail(f"{label}: order must list (model, effort) pairs")
    pairs, models = [], []
    for index, line in enumerate(order):
        if not isinstance(line, dict) or set(line) != {"vendor", "model", "effort"} or not all(text(line[key]) for key in line):
            fail(f"{label}: order line {index} must be {{vendor, model, effort}}")
            continue
        if line["vendor"] not in vendors: fail(f"{label}: order line {index} names unknown vendor '{line['vendor']}'")
        pair = (line["vendor"], line["model"], line["effort"])
        if pair in pairs: fail(f"{label}: order line {index} repeats ({line['model']}, {line['effort']})")
        pairs.append(pair)
        if line["model"] in models and models[-1] != line["model"]: fail(f"{label}: order line {index}: model before effort — {line['model']}'s pairs must be adjacent")
        if not models or models[-1] != line["model"]: models.append(line["model"])
    levels = roster.get("levels") if isinstance(roster.get("levels"), dict) else {}
    for skill in ("junior", "senior"):
        if skill not in levels: fail(f"{label}: levels lack '{skill}'")
    for skill, sizes in levels.items():
        sizes = sizes if isinstance(sizes, dict) else {}
        if set(sizes) != set(SIZES): fail(f"{label}: level {skill} must map exactly {', '.join(SIZES)}")
        for size, line in sizes.items():
            if not isinstance(line, dict) or (line.get("vendor"), line.get("model"), line.get("effort")) not in pairs or len(line) != 3:
                fail(f"{label}: level {skill} {size} is not a line of the order")
    floor = (roster.get("review") or {}).get("floor") if isinstance(roster.get("review"), dict) else None
    if floor not in models: fail(f"{label}: review floor '{floor}' is not a model of the order")
    # A reserved model is in the order like any other; no level points at it, and a role runs it only through
    # role_models — and only a role it is reserved for (contracts.md §9, D-53).
    reserved = roster.get("reserved") if isinstance(roster.get("reserved"), dict) else {}
    if "reserved" in roster and not isinstance(roster.get("reserved"), dict): fail(f"{label}: reserved must be a map")
    roles_known = set(E.get("roles", {}))
    for model, allowed in reserved.items():
        if model not in models: fail(f"{label}: reserved model '{model}' is not a model of the order")
        if not isinstance(allowed, list) or not all(text(role) for role in allowed):
            fail(f"{label}: reserved {model} must be a list of roles")
            continue
        for role in allowed:
            if role not in roles_known: fail(f"{label}: reserved model '{model}' names unknown role '{role}'")
    for skill, sizes in levels.items():
        for size, line in (sizes if isinstance(sizes, dict) else {}).items():
            if isinstance(line, dict) and line.get("model") in reserved: fail(f"{label}: level {skill} {size} points at {line['model']}, which is reserved")
    role_models = roster.get("role_models") if isinstance(roster.get("role_models"), dict) else {}
    if "role_models" in roster and not isinstance(roster.get("role_models"), dict): fail(f"{label}: role_models must be a map")
    for role, line in role_models.items():
        if not isinstance(line, dict) or set(line) != {"model", "effort"} or not all(text(line[key]) for key in line):
            fail(f"{label}: role_models {role} must be {{model, effort}}")
            continue
        if not any(pair[1] == line["model"] and pair[2] == line["effort"] for pair in pairs): fail(f"{label}: role_models {role} is not a line of the order")
        allowed = reserved.get(line["model"])
        if isinstance(allowed, list) and role not in allowed: fail(f"{label}: role_models {role} runs {line['model']}, which is reserved for {', '.join(allowed)}")
        if role not in roles_known: fail(f"{label}: role_models names unknown role '{role}'")
    kept = "; ".join(model + " for " + ", ".join(map(str, roles)) for model, roles in reserved.items() if isinstance(roles, list)) or "none"
    ok(f"{label}: {len(pairs)} (model, effort) pairs of {len(models)} models; {len(levels)} levels × {len(SIZES)} sizes on the order; review floor {floor}; reserved {kept}")
    return vendors

def relative_folder(value):
    """A folder of the project checkout, written relative to it: not absolute, not from home, never above it."""
    return text(value) and not value.startswith(("/", "~")) and ".." not in value.split("/")

def gitops_problems(office):
    """What is wrong with an office's `gitops` (Amendment 99), in the loader's words — `just office-check` says the same."""
    gitops = office.get("gitops")
    if not isinstance(gitops, dict): return ["gitops must map live targets to {repo, branch}"]
    targets = office.get("live_targets") if isinstance(office.get("live_targets"), list) else []
    repos = office.get("repos") if isinstance(office.get("repos"), dict) else {}
    problems = []
    for target, entry in gitops.items():
        if not isinstance(entry, dict):
            problems.append(f"gitops.{target} must be {{repo, branch}}")
            continue
        if target not in targets: problems.append(f"gitops: '{target}' is not one of the office's live_targets")
        repo = entry.get("repo")
        if not text(repo) or repo not in repos: problems.append(f"gitops.{target}: repo '{repo if text(repo) else ''}' is not one of the office's repos")
        if not text(entry.get("branch")): problems.append(f"gitops.{target}: branch must not be empty")
        for key in sorted(set(entry) - {"repo", "branch"}): problems.append(f"gitops.{target}: unknown field '{key}'")
    return problems

def fence_problems(office):
    """What is wrong with an office's `fence` (Amendment 108), in the loader's words — `just office-check` says the same:
    `{reads: […], writes: […]}`, each a list of paths — a folder or a file — absolute or `~/…`, none holding ':'; either
    may be left out; nothing else beside them. Not `/`, not `~` alone, none holding `..` (Amendment 109)."""
    fence = office.get("fence")
    if not isinstance(fence, dict): return ["fence must be {reads, writes}"]
    problems = [f"fence: unknown field '{key}'" for key in sorted(set(fence) - {"reads", "writes"}, key=str)]
    for key in ("reads", "writes"):
        if key not in fence: continue
        paths = fence[key]
        if not isinstance(paths, list) or not all(text(path) for path in paths):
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

def scheduled_problems(office):
    """An office's `scheduled` (Amendment 119): {linger, seats} — linger a positive duration, seats a list of {seat, role}, each
    role one a persona declares, no seat twice nor one of the office's standing seats."""
    problems = []
    block = office.get("scheduled")
    if not isinstance(block, dict): return ["scheduled must be {linger, seats}"]
    for key in sorted(set(block) - {"linger", "seats"}): problems.append(f"scheduled: unknown field '{key}'")
    linger = comparable(block.get("linger")) if isinstance(block.get("linger"), str) else None
    if not isinstance(linger, float) or linger <= 0: problems.append("scheduled.linger must be a duration such as 10m")
    seats = block.get("seats")
    if not isinstance(seats, list): return problems + ["scheduled.seats must be a list of {seat, role}"]
    standing = office.get("standing") if isinstance(office.get("standing"), list) else []
    standing = {entry.get("seat") for entry in standing if isinstance(entry, dict)}
    seen = set()
    for number, entry in enumerate(seats, start=1):
        if not isinstance(entry, dict) or set(entry) not in ({"seat", "role"}, {"seat", "role", "job"}) or not all(text(entry.get(key)) for key in ("seat", "role")):
            problems.append(f"scheduled entry {number} must be {{seat, role}}")
            continue
        if entry["role"] not in PERSONA_ROLES: problems.append(f"scheduled seat '{entry['seat']}' names role '{entry['role']}', which no persona declares")
        if entry["seat"] in seen: problems.append(f"scheduled names seat '{entry['seat']}' twice")
        if entry["seat"] in standing: problems.append(f"seat '{entry['seat']}' is both standing and scheduled")
        seen.add(entry["seat"])
        if "job" in entry: problems += seat_job_problems(entry["seat"], entry["role"], entry["job"])
    return problems

def notes_path(path):
    """A seat's notes (D-435): a relative path under the project checkout's notes/, a file in it, never out of it by `..`."""
    return isinstance(path, str) and path.startswith("notes/") and len(path) > len("notes/") and not path.endswith("/") and "\\" not in path \
        and all(part not in ("..", ".", "") for part in path.split("/"))

def seat_job_problems(seat, role, job):
    """A scheduled seat's `job` (KP S5.3, Amendment 124; D-434, D-435): {closes, promised, notes} — closes a list of kinds its role
    sends, promised a positive duration, notes a path under notes/. In kp-rules' words (ReadPool.kt `seatJob`, Rules.kt `jobsCheck`)."""
    label = f"scheduled seat '{seat}'"
    if not isinstance(job, dict): return [f"{label}: job must be {{closes, promised, notes}}"]
    problems = [f"{label}: job: unknown field '{key}'" for key in sorted(set(job) - {"closes", "promised", "notes"})]
    closes = job.get("closes")
    good = isinstance(closes, list) and closes and all(isinstance(item, str) for item in closes)
    if not good: problems.append(f"{label}: job.closes must be a list of kinds")
    if positive_duration(job.get("promised")) is None: problems.append(f"{label}: job.promised must be a duration such as 30m")
    if not notes_path(job.get("notes")): problems.append(f"{label}: job.notes must be a path under notes/")
    for closer in closes if good else []:
        if closer not in K: problems.append(f"{label}: job.closes names unknown kind '{closer}'")
        elif role not in roles_of(K[closer].get("from")): problems.append(f"{label}: job.closes names '{closer}', which {role} does not send")
    return problems

def schedule_problems(office):
    """An office's `schedule` (Amendment 119): a name to a time of day, "HH:MM" from 00:00 to 23:59."""
    block = office.get("schedule")
    if not isinstance(block, dict): return ["schedule must map names to times of day"]
    return [f'schedule.{name} must be a time of day, "HH:MM"' for name, time in block.items()
            if not (isinstance(time, str) and re.fullmatch(r"([01][0-9]|2[0-3]):[0-5][0-9]", time))]

def check_offices(offices, vendors):
    if offices is None:
        return None
    label = "pool/offices.yaml"
    entries = offices.get("offices") if isinstance(offices.get("offices"), dict) else {}
    if not entries: fail(f"{label}: offices must name at least one office")
    for name, office in entries.items():
        if not re.fullmatch(r"[a-z][a-z0-9]*", str(name)) or name == "hand": fail(f"{label}: '{name}' is not an office name (lower-case; 'hand' is reserved)")
        office = office if isinstance(office, dict) else {}
        for key in ("os", "user"):
            if not text(office.get(key)): fail(f"{label}: {name}: {key} missing")
        roots = office.get("roots") if isinstance(office.get("roots"), dict) else {}
        for root in ROOTS:
            if not text(roots.get(root)): fail(f"{label}: {name}: roots lack '{root}'")
        for root in sorted(set(roots) - set(ROOTS)): fail(f"{label}: {name}: unknown root '{root}'")
        project = office.get("project") if isinstance(office.get("project"), dict) else {}
        efforts = project.get("efforts") if isinstance(project.get("efforts"), dict) else {}
        if not text(project.get("checkout")) or not efforts: fail(f"{label}: {name}: project must name a checkout and a folder per effort")
        for key in sorted(set(project) - {"checkout", "efforts"}): fail(f"{label}: {name}: unknown field 'project.{key}'")
        for effort, folder in efforts.items():
            if not re.fullmatch(r"[A-Z][A-Z0-9-]*", str(effort)) or not relative_folder(folder):
                fail(f"{label}: {name}: project effort '{effort}' must be an effort id with a folder inside the checkout")
        repos = office.get("repos") if isinstance(office.get("repos"), dict) else {}
        if not repos or not all(text(path) for path in repos.values()): fail(f"{label}: {name}: repos must map repo names to checkouts")
        targets = office.get("live_targets")
        if not isinstance(targets, list) or not all(text(target) for target in targets): fail(f"{label}: {name}: live_targets must be a list of names")
        if office.get("computer_use") not in COMPUTER_USE: fail(f"{label}: {name}: unknown computer_use class '{office.get('computer_use')}'")
        qa = office.get("qa") if isinstance(office.get("qa"), dict) else {}
        if vendors is not None and qa.get("vendor") not in vendors: fail(f"{label}: {name}: qa vendor '{qa.get('vendor')}' is not a roster vendor")
        # As the daemon's loader reads it (ReadPool.kt; S4.18 T7, Amendment 87): `vendor`, and the file a QA seat is given as
        # KUBECONFIG — a path, absolute or `~/…`, holding no ':' (contracts.md §9, Amendment 85) — and no other key. The
        # file itself is not read here.
        for key in sorted(set(qa) - {"vendor", "kubeconfig"}): fail(f"{label}: {name}: unknown field 'qa.{key}'")
        if "kubeconfig" in qa:
            path = qa.get("kubeconfig")
            if not (isinstance(path, str) and (path.startswith("/") or path.startswith("~/")) and ":" not in path):
                fail(f"{label}: {name}: qa.kubeconfig must be a path, absolute or ~/…, holding no ':'")
        listen = office.get("listen") if isinstance(office.get("listen"), dict) else {}
        ports = []
        for listener in ("mcp", "board"):
            match = LISTENER.fullmatch(str(listen.get(listener, "")))
            if not match or int(match.group(1)) > 65535: fail(f"{label}: {name}: listen.{listener} must be 127.0.0.1:<port>")
            else: ports.append(match.group(1))
        if len(ports) == 2 and ports[0] == ports[1]: fail(f"{label}: {name}: mcp and board listen on one port")
        # How often the daemon reports its seats' facts (contracts.md §9, Amendment 22): a positive duration.
        watch = office.get("watch") if isinstance(office.get("watch"), dict) else {}
        every = comparable(watch.get("every")) if isinstance(watch.get("every"), str) else None
        if not isinstance(every, float) or every <= 0: fail(f"{label}: {name}: watch.every must be a duration such as 30s")
        for key in sorted(set(watch) - {"every", "origin_every"}): fail(f"{label}: {name}: unknown field 'watch.{key}'")
        # The folders of the office's build tools, on every seat's PATH (contracts.md §9, Amendment 54): a list of folders,
        # each absolute or `~/…` — the office user's home — and none holding ':'. An office may leave the key out.
        if "seat_path" in office:
            folders = office.get("seat_path")
            if not isinstance(folders, list) or not all(isinstance(folder, str) for folder in folders):
                fail(f"{label}: {name}: seat_path must be a list of folders")
            else:
                for folder in folders:
                    if not (folder.startswith("/") or folder.startswith("~/")): fail(f"{label}: {name}: seat_path: '{folder}' is neither absolute nor ~/…")
                    elif ":" in folder: fail(f"{label}: {name}: seat_path: '{folder}' holds ':'")
        # The seats the office keeps for as long as it works (contracts.md §9, Amendment 56): a list of {seat, role}, each role
        # one a persona declares, no seat named twice, nothing else. An office may leave the key out.
        if "standing" in office:
            standing = office.get("standing")
            if not isinstance(standing, list):
                fail(f"{label}: {name}: standing must be a list of {{seat, role}}")
            else:
                seen = set()
                for number, entry in enumerate(standing, start=1):
                    if not isinstance(entry, dict) or set(entry) != {"seat", "role"} or not all(text(entry.get(key)) for key in ("seat", "role")):
                        fail(f"{label}: {name}: standing entry {number} must be {{seat, role}}")
                        continue
                    if entry["role"] not in PERSONA_ROLES: fail(f"{label}: {name}: standing seat '{entry['seat']}' names role '{entry['role']}', which no persona declares")
                    if entry["seat"] in seen: fail(f"{label}: {name}: standing names seat '{entry['seat']}' twice")
                    seen.add(entry["seat"])
        # The seats that live for one job and the office's schedule (contracts.md §9 "For S4.6", Amendment 119), as the daemon's
        # loader reads them (ReadPool.kt). An office may leave either key out.
        if "scheduled" in office:
            for problem in scheduled_problems(office): fail(f"{label}: {name}: {problem}")
        if "schedule" in office:
            for problem in schedule_problems(office): fail(f"{label}: {name}: {problem}")
        # Per live target, its GitOps repository and branch (contracts.md §9, §7 "For S4.2", Amendment 99), as the daemon's
        # loader reads it (ReadPool.kt): the target one of live_targets, the repo one of repos, the branch not empty, nothing
        # else. An office may leave the key out; none names one before P6.
        if "gitops" in office:
            for problem in gitops_problems(office): fail(f"{label}: {name}: {problem}")
        # Whether the office keeps a stage's run at its exit (contracts.md §9, Amendment 104), as the daemon's loader reads it
        # (ReadPool.kt): true or false. An office may leave the key out, and then keeps none.
        if "keep_runs" in office and not isinstance(office.get("keep_runs"), bool):
            fail(f"{label}: {name}: keep_runs must be true or false")
        # The effort whose stages build the office (contracts.md §9 "For S4.34", Amendment 121), as the daemon's loader reads
        # it (ReadPool.kt): one of project.efforts. An office may leave the key out; the repository alone then decides.
        if "installs" in office and not (isinstance(office.get("installs"), str) and office.get("installs") in efforts):
            fail(f"{label}: {name}: installs must name an effort of project.efforts")
        # KP S5.8 T3 (D-421): the folder of the company's settings, as the daemon's loader reads it (ReadPool.kt): a path, absolute or
        # ~/…, holding no ':'. An office may leave the key out.
        company = office.get("company")
        if "company" in office and not (isinstance(company, str) and (company.startswith("/") or company.startswith("~/")) and ":" not in company):
            fail(f"{label}: {name}: company must be the company's folder, absolute or ~/…, holding no ':'")
        # What a recipe the daemon runs for a repository may reach (contracts.md §9, §7 "For S4.28", Amendment 108), as the
        # daemon's loader reads it (ReadPool.kt): {reads, writes}, each a list of paths. An office may leave the key out.
        if "fence" in office:
            for problem in fence_problems(office): fail(f"{label}: {name}: {problem}")
    ok(f"{label}: {len(entries)} office(s) ({', '.join(entries)}) with roots, computer use, listeners, the watch period, the tool folders, the standing and the scheduled seats, the schedule, keep_runs, installs and the fence checked")
    return entries

# The block `github:` (contracts.md §9, Amendment 33; S3.2): the organization, each App's id and its installation's id, and
# for each role the App it acts as and what its token may do — `read` or `write` — each role one a persona declares
# (Amendment 38, S3.10: a role misspelled there would get no token, and nobody would be told). Each failure names its line.
PERMISSION_LEVELS = ("read", "write")
PERSONA_ROLES = {persona_frontmatter(persona).get("role") for persona in sorted((ROOT / "agents").glob("*/AGENT.md"))}

def yaml_lines(path):
    """Each node of the YAML file at [path] by its path of keys, with the line it starts on (from 1)."""
    lines = {}
    def walk(node, at):
        lines[at] = node.start_mark.line + 1
        if isinstance(node, yaml.MappingNode):
            for key, value in node.value:
                walk(value, at + (key.value,))
    root = yaml.compose(path.read_text(), Loader=RulesLoader)
    if root is not None:
        walk(root, ())
    return lines

def check_github(offices):
    if offices is None or "github" not in offices:
        return
    label = "pool/offices.yaml: github"
    lines = yaml_lines(POOL / "offices.yaml")
    def at(*path):
        while path not in lines and path:
            path = path[:-1]
        return f"(line {lines.get(path, 1)})"
    block = offices.get("github")
    if not isinstance(block, dict):
        fail(f"{label} must be a map {at('github')}")
        return
    for key in sorted(set(block) - {"organization", "apps", "seats"}): fail(f"{label}: unknown field '{key}' {at('github', key)}")
    if not text(block.get("organization")): fail(f"{label}: organization must be a name {at('github', 'organization')}")
    apps = block.get("apps") if isinstance(block.get("apps"), dict) else {}
    if not apps: fail(f"{label}: apps must name each App's id and its installation's id {at('github', 'apps')}")
    for identity, app in apps.items():
        where = at("github", "apps", identity)
        if not isinstance(app, dict):
            fail(f"{label}: apps.{identity} must be {{app: <id>, installation: <id>}} {where}")
            continue
        if not positive(app.get("app")): fail(f"{label}: apps.{identity} has no app id {where}")
        if not positive(app.get("installation")): fail(f"{label}: apps.{identity} has no installation id {where}")
        for key in sorted(set(app) - {"app", "installation"}): fail(f"{label}: apps.{identity}: unknown field '{key}' {where}")
    seats = block.get("seats") if isinstance(block.get("seats"), dict) else {}
    if "seats" in block and not isinstance(block.get("seats"), dict): fail(f"{label}: seats must map roles to an App and its permissions {at('github', 'seats')}")
    for role, seat in seats.items():
        where = at("github", "seats", role)
        if role not in PERSONA_ROLES: fail(f"{label}: seats.{role}: no persona declares the role '{role}' {where}")
        if not isinstance(seat, dict):
            fail(f"{label}: seats.{role} must be {{app: <identity>, permissions: {{…}}}} {where}")
            continue
        if seat.get("app") not in apps: fail(f"{label}: seats.{role} names the App '{seat.get('app')}', which github.apps does not hold {at('github', 'seats', role, 'app')}")
        permissions = seat.get("permissions")
        if not isinstance(permissions, dict) or not permissions:
            fail(f"{label}: seats.{role} must give its permissions, each read or write {at('github', 'seats', role, 'permissions')}")
            permissions = {}
        for name, level in permissions.items():
            if level not in PERMISSION_LEVELS: fail(f"{label}: seats.{role} gives {name} '{level}', which is neither read nor write {at('github', 'seats', role, 'permissions', name)}")
        for key in sorted(set(seat) - {"app", "permissions"}): fail(f"{label}: seats.{role}: unknown field '{key}' {where}")
    ok(f"{label}: organization {block.get('organization')}; {len(apps)} App(s); {len(seats)} role(s), each a persona's, with an App of the block and permissions read or write")

def check_budgets(budgets, vendors, entries):
    if budgets is None:
        return
    label = "pool/budgets.yaml"
    slots = budgets.get("slots") if isinstance(budgets.get("slots"), dict) else {}
    for key in ("total", "stages_in_flight_per_effort"):
        if not positive(slots.get(key)): fail(f"{label}: slots.{key} must be a positive integer")
    for key, known, noun in (("per_subscription", vendors, "subscription"), ("per_office", entries, "office")):
        limits = slots.get(key) if isinstance(slots.get(key), dict) else {}
        if not limits: fail(f"{label}: slots.{key} must name at least one {noun}")
        for name, limit in limits.items():
            if known is not None and name not in known: fail(f"{label}: {key} names unknown {noun} '{name}'")
            if not positive(limit): fail(f"{label}: {key}.{name} must be a positive integer")
    warn = budgets.get("warn")
    if not isinstance(warn, list) or not warn or not all(isinstance(value, (int, float)) and not isinstance(value, bool) and 0 < value < 1 for value in warn) or warn != sorted(set(warn)):
        fail(f"{label}: warn must be ascending fractions between 0 and 1")
    if budgets.get("on_cap") != "pause_provisioning": fail(f"{label}: on_cap must be pause_provisioning (a running seat is never stopped)")
    ok(f"{label}: slot limits name known subscriptions and offices; warnings at {warn}")
    check_usage(budgets.get("usage"), label)

USAGE_PARTS = ("input", "output", "cache_write", "cache_read")

def check_usage(usage, label):
    """The block `usage:` (contracts.md §9, Amendment 44): each part of a turn's tokens weighted against an input token — all
    four, none negative — and DEP-6's baseline, the daily median over `median.days` days, with at least `median.least`."""
    if not isinstance(usage, dict):
        fail(f"{label}: usage must say how a turn's tokens are counted: its weights and its median")
        return
    for key in sorted(set(usage) - {"weights", "median"}): fail(f"{label}: unknown field 'usage.{key}'")
    weights = usage.get("weights") if isinstance(usage.get("weights"), dict) else {}
    for key in sorted(set(weights) - set(USAGE_PARTS)): fail(f"{label}: unknown field 'usage.weights.{key}'")
    for part in USAGE_PARTS:
        value = weights.get(part)
        if not (isinstance(value, (int, float)) and not isinstance(value, bool) and value >= 0): fail(f"{label}: usage.weights.{part} must be a number, not negative")
    median = usage.get("median") if isinstance(usage.get("median"), dict) else {}
    for key in sorted(set(median) - {"days", "least"}): fail(f"{label}: unknown field 'usage.median.{key}'")
    days, least = median.get("days"), median.get("least")
    if not positive(days): fail(f"{label}: usage.median.days must be a positive integer")
    if not positive(least) or (positive(days) and least > days): fail(f"{label}: usage.median.least must be a positive integer at most usage.median.days")
    if all(isinstance(weights.get(part), (int, float)) for part in USAGE_PARTS) and positive(days) and positive(least):
        ok(f"{label}: a turn counts its parts weighted {', '.join(f'{part} {weights[part]}' for part in USAGE_PARTS)}; the daily median over {days} days, at least {least}")

def pool_values(value, found):
    if isinstance(value, dict):
        if len(value) == 1 and next(iter(value)) in ("roster", "office", "budget"):
            found.append(value)
        for item in value.values(): pool_values(item, found)
    elif isinstance(value, list):
        for item in value: pool_values(item, found)
    return found

if not FIXTURE:
    roster_data, offices_data, budgets_data = pool_file("roster.yaml"), pool_file("offices.yaml"), pool_file("budgets.yaml")
    pool_vendors = check_roster(roster_data)
    pool_offices = check_offices(offices_data, pool_vendors)
    check_github(offices_data)
    check_budgets(budgets_data, pool_vendors, pool_offices)
    used = pool_values([L, K, E] + [robot for _, robot in ROBOTS], [])
    for value in used:
        namespace, path = next(iter(value.items()))
        sources = {"roster": roster_data and [roster_data], "budget": budgets_data and [budgets_data], "office": pool_offices and list(pool_offices.values())}[namespace]
        if sources is None:
            continue
        if not sources or any(path_value(source, path) is MISSING for source in sources):
            fail(f"pool: {{{namespace}: {path}}} used by the rules does not resolve")
    ok(f"pool values the rules use resolve: {len(used)} ({', '.join('{' + next(iter(v)) + ': ' + str(next(iter(v.values()))) + '}' for v in used) or 'none'})")

# render
if "--render" in sys.argv:
    out = pathlib.Path(sys.argv[sys.argv.index("--render") + 1])
    rows = ["| kind | from → to (cc) | fires | guard | class | max | deadline | on expiry | reply |", "|---|---|---|---|---|---|---|---|---|"]
    for name, k in K.items():
        cc = f" (cc {', '.join(k['cc'])})" if k.get("cc") else ""
        rows.append(f"| `{name}` | {k['from']} → {k['to']}{cc} | {k.get('fires','-')} | {k.get('guard','-')} | {k.get('class','-')} | {k.get('max_fires','-')} | {k.get('deadline','-')} | {k.get('on_expiry','-')} | {k.get('reply','-')} |")
    out.write_text("\n".join(rows) + "\n")
    print("rendered", out, len(K), "rows")

print("RESULT:", "FAIL" if fails else "PASS", f"({len(fails)} failures)")
sys.exit(1 if fails else 0)
