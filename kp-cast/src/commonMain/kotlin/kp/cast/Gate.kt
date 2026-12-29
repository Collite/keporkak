package kp.cast

import okio.FileSystem
import okio.IOException

/** The rule a cause of `gate` carries, and the rule of a `made_from` line it prints on 0. */
private const val GATE = "gate"
private const val MADE_FROM_LINE = "made-from"

/**
 * `gate [--cast DIR] [--project DIR] [--plan FILE] [--json] [-v] <effort> <id>` (kt/contracts.md §6, §7, §8; architecture §6
 * "A job starts"; KT-a S2.3, flags 3 to 7): whether entry `<id>` of the plan of the design phase may be begun. It writes
 * nothing. The plan is `<effort folder>/design/design-phase-plan.md` under the project — the folder by [effortFolder] —
 * or `--plan FILE`, relative to the project. It fails closed, in this order:
 * - (a) the history is whole and can be read ([wholeHistory], [readHistory]), else exit 2;
 * - the plan is there and bound to the type `plan-of-the-design-phase`, else exit 2;
 * - (b) the plan holds §6 by `artefact-check`'s own function, else its findings, exit 1, and nothing more is judged; its
 *   block's effort is the effort given, else exit 1; `<id>` is in the set, else exit 2;
 * - (c) the section `<plan>#plan` reads `ratified` by §5's [answer], else that one cause, exit 1, nothing more judged;
 * - (d) every cause gathered, none hiding another: for each entry `gated_by` of `<id>` names, each of its paths — there,
 *   and `ratified` as a whole file; a `taken-over` entry instead: its body's hash is its `at`, path for path, and no mark
 *   is asked; an entry with no path yet is a cause — and for each craft of `<id>`'s `by.crafts`, each resource the craft
 *   names [held] by the effort, by the grants file of the effort's folder (none there: nothing is held).
 *
 * Exit 0, the one way, at the end: no cause. Then one `made_from` line, `- {path: <path>, at: <hash>}`, for each path of
 * each gating entry in the order of `gated_by` and of `paths`, the hash that of the body in the working folder. A cause is a line
 * `<path>: gate: <text>` whose path is the gating path, the resource, or the plan.
 */
fun gate(options: List<String>, files: FileSystem, environment: (String) -> String?, run: Runner): Ran = writing {
    var planned: String? = null
    val rest = mutableListOf<String>()
    var at = 0
    while (at < options.size) {
        if (options[at] == "--plan") planned = options.getOrNull(++at) ?: usage("gate", "--plan names no file") else rest += options[at]
        at++
    }
    val given = given("gate", rest, "--plan FILE and <effort> <id>")
    if (given.words.size != 2) usage("gate", "gate takes <effort> <id>, and was given ${given.words.size} word(s)")
    val (effort, id) = given.words
    val json = given.json
    if (!effortId.matches(effort)) usage("gate", "'$effort' is no effort's id: letters and digits, then a '-' and more (kt/contracts.md §1)")
    val (named, cast) = castOf("gate", given, files, environment)
    val root = try {
        projectRoot(given.project, files, environment, run)
    } catch (refused: Unreadable) {
        usage("gate", refused.message ?: "no project")
    }
    fun cause(path: String, text: String) = line(json, "fail", path, GATE, text)

    // (a) The history, whole and read — before anything is judged.
    val history = try {
        wholeHistory("$root", run)
        readHistory("$root", run)
    } catch (refused: Unreadable) {
        unreadable(json, "$root", refused.message ?: "the history cannot be read")
    }

    // The plan: there, and bound to its type.
    val plan = planned?.let { plainPath(it) ?: unreadable(json, it, "the plan leaves the project's root $root, or is no path relative to it") }
        ?: "${effortFolder(effort)}/design/design-phase-plan.md"
    val file = inside(root, plan)
    if (files.metadataOrNull(file)?.isRegularFile != true) unreadable(json, plan, "no plan of the design phase: $plan is not in the working folder of $root")
    val text = try {
        files.read(file) { readUtf8() }
    } catch (failed: IOException) {
        unreadable(json, plan, "the plan cannot be read: ${failed.message}")
    }
    val front = try {
        frontMatter(text.removePrefix("\uFEFF")).front
    } catch (refused: Unreadable) {
        unreadable(json, plan, "its front matter cannot be read: ${refused.message}")
    }
    when (val type = front?.entries?.get("type")) {
        Tree.Scalar(PLAN_TYPE) -> {}
        null -> unreadable(json, plan, "it has no type: it is no plan of the design phase, a file of the type $PLAN_TYPE")
        else -> unreadable(json, plan, "its type is ${show(type)}: it is no plan of the design phase, a file of the type $PLAN_TYPE")
    }

    // (b) §6, by artefact-check's own function; its lines name the plan as the project names it.
    val checked = artefactCheck(listOf("--cast", named, "--project", "$root") + (if (json) listOf("--json") else emptyList()) + "$file", files, environment, run)
    when (checked.exit) {
        Exit.HOLDS -> {}
        Exit.FAILS -> return@writing Ran(checked.printed.map { it.replace("$file", plan) }, Exit.FAILS)
        else -> return@writing Ran(checked.printed.map { it.replace("$file", plan) }, Exit.UNREADABLE, checked.errors.map { it.replace("$file", plan) })
    }
    val read = try {
        readPlan(text).plan
    } catch (refused: Unreadable) {
        null
    } ?: unreadable(json, plan, "the plan's block cannot be read, though artefact-check holds it")
    if (read.effort != effort) return@writing Ran(listOf(cause(plan, "the plan is the effort ${read.effort}'s, not $effort's")), Exit.FAILS)
    val entry = read.set.firstOrNull { it.id == id }
        ?: unreadable(json, plan, "no entry $id in the set: its ids are ${read.set.joinToString(", ") { it.id }}")

    // (c) The plan's own mark: a plan nobody ratified says nothing of its gates.
    val markers = Markers.of(cast)
    val section = "$plan#$PLAN_SECTION"
    val marked = answer(section, hashOf(text, PLAN_SECTION), history, markers).answer
    if (marked !is Answer.Ratified) {
        return@writing Ran(listOf(cause(section, "the plan is ${spoken(marked)}: a plan nobody ratified says nothing of its gates — ratify $section")), Exit.FAILS)
    }

    // (d) Every cause, gathered.
    val causes = mutableListOf<String>()
    val made = mutableListOf<String>()
    val byId = read.set.associateBy { it.id }
    for (gating in entry.gatedBy) {
        val gate = byId[gating]
        if (gate == null) {
            causes += cause(plan, "entry $id is gated by '$gating', which is no entry of the set")
            continue
        }
        if (gate.paths.isEmpty()) causes += cause(plan, "entry ${gate.id} gates $id and has no path yet")
        gate.paths.forEachIndexed { number, path ->
            val plain = plainPath(path)
            val there = plain?.let { inside(root, it) }
            if (plain == null || there == null) {
                causes += cause(path, "entry ${gate.id} gates $id and its path leaves the project's root")
                return@forEachIndexed
            }
            if (files.metadataOrNull(there)?.isRegularFile != true) {
                causes += cause(path, "entry ${gate.id} gates $id and its file is gone: it is not in the working folder")
                return@forEachIndexed
            }
            val now = try {
                hashOf(files.read(there) { readUtf8() })
            } catch (failed: IOException) {
                unreadable(json, path, "a gating file cannot be read: ${failed.message}")
            }
            if (gate.why == TAKEN_OVER) {
                val taken = gate.at?.getOrNull(number)
                if (taken != now) causes += cause(path, "entry ${gate.id} gates $id and is taken over at $taken, and its body now hashes to $now")
            } else {
                val reading = answer(plain, now, history, markers).answer
                if (reading !is Answer.Ratified) causes += cause(path, "entry ${gate.id} gates $id and is ${spoken(reading)}")
            }
            made += if (json) line(true, "ok", path, MADE_FROM_LINE, "- {path: $path, at: $now}") else "- {path: $path, at: $now}"
        }
    }

    val grantsPath = "${effortFolder(effort)}/grants.yaml"
    val grantsFile = inside(root, grantsPath)
    val grants = if (files.metadataOrNull(grantsFile) == null) {
        null
    } else {
        try {
            readGrants(files.read(grantsFile) { readUtf8() })
        } catch (broken: Unreadable) {
            unreadable(json, grantsPath, "the grants file cannot be read: ${broken.message}")
        } catch (failed: IOException) {
            unreadable(json, grantsPath, "the grants file cannot be read: ${failed.message}")
        }
    }
    if (grants != null && grants.form != FORM) unreadable(json, grantsPath, "form ${grants.form} is no form this program reads; it reads form $FORM")
    val asked = mutableSetOf<String>()
    for (craftId in entry.crafts) {
        val craft = cast.find("craft", craftId)
        if (craft == null) {
            causes += cause(craftId, "entry $id names the craft $craftId, and the cast holds none: its resources cannot be told")
            continue
        }
        for (resource in craft.list("resources").filter { asked.add(it) }) {
            if (!held(effort, resource, grants, history, cast)) {
                causes += cause(resource, "$effort holds no grant of $resource, which the craft $craftId names: its line in $grantsPath and a counted $GRANTED: $effort $resource, both")
            }
        }
    }

    if (causes.isNotEmpty()) Ran(causes, Exit.FAILS) else Ran(made, Exit.HOLDS)
}
