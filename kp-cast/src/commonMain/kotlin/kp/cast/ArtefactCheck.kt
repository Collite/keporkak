package kp.cast

import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath

/**
 * `artefact-check [--cast DIR] [--project DIR] [--json] [-v] <file>…` (kt/contracts.md §2.7, §3, §4, §8): each file is
 * bound to the type its `type:` names and keeps that type's `check`. The cast is found as `cast-check` finds it; its own
 * breaches are `cast-check`'s and not repeated here. The project is `--project`, else `$KP_PROJECT`, else the git work
 * tree of the working folder (S2.1's flag 1, which replaces S1.3's flag 3); it is handed to a check command and read for
 * nothing else. A file is named as it was given.
 *
 * Levels: `fail` (exit 1), `note` (`no-artefact`, `older-than-type`: exit 0, flags 2 and 4), `ok` with `-v`, and
 * `unreadable` on the errors (exit 2): a file, the cast, a check command that is not there or cannot be started. Every
 * file is judged and every line printed; the exit is the worst.
 */
fun artefactCheck(options: List<String>, files: FileSystem, environment: (String) -> String?, run: Runner): Ran {
    var cast: String? = null
    var project: String? = null
    var json = false
    var verbose = false
    val paths = mutableListOf<String>()
    var at = 0
    while (at < options.size) {
        when (val option = options[at]) {
            "--cast" -> cast = options.getOrNull(++at) ?: return refused("--cast names no folder")
            "--project" -> project = options.getOrNull(++at) ?: return refused("--project names no folder")
            "--json" -> json = true
            "-v" -> verbose = true
            else -> if (option.startsWith("-")) {
                return refused("'$option' is no option; artefact-check takes --cast DIR, --project DIR, --json, -v and <file>…")
            } else {
                paths += option
            }
        }
        at++
    }
    if (paths.isEmpty()) return refused("no file named; artefact-check takes <file>…")
    val named = cast ?: environment("KP_CAST")?.takeIf { it.isNotEmpty() } ?: return refused("no cast: give --cast DIR, or set KP_CAST")
    val folder = named.toPath()
    if (files.metadataOrNull(folder)?.isDirectory != true) return refused("$named is no folder")

    fun line(level: String, finding: Finding) = if (json) {
        """{"level":${quote(level)},"path":${quote(finding.path)},"rule":${quote(finding.rule)},"text":${quote(finding.text)}}"""
    } else {
        "${finding.path}: ${finding.rule}: ${finding.text}"
    }
    val read = readCast(files, folder)
    if (read.unreadable.isNotEmpty()) {
        return Ran(emptyList(), Exit.UNREADABLE, read.unreadable.map { line("unreadable", it.copy(path = "${named.trimEnd('/')}/${it.path}")) })
    }
    val here = files.canonicalize(".".toPath())
    val held = Holder(
        cast = read.cast,
        checkout = files.canonicalize(folder).parent ?: return refused("$named has no parent folder to run a check command in"),
        project = lazy { projectRoot(project, files, environment, run) },
        files = files,
        runner = run,
    )
    val judged = paths.map { held.judge(it, (here / it).normalized()) }
    val printed = judged.flatMap { verdict ->
        val lines = verdict.lines.map { (level, finding) -> line(level, finding) }
        if (verbose && verdict.unreadable.isEmpty() && verdict.lines.none { it.first == FAIL } && verdict.type != null) {
            lines + line("ok", Finding(verdict.path, "ok", "the ${verdict.type} holds"))
        } else {
            lines
        }
    }
    val errors = judged.flatMap { verdict -> verdict.unreadable.map { line("unreadable", it) } }
    val exit = when {
        errors.isNotEmpty() -> Exit.UNREADABLE
        judged.any { verdict -> verdict.lines.any { it.first == FAIL } } -> Exit.FAILS
        else -> Exit.HOLDS
    }
    return Ran(printed, exit, errors)
}

private const val FAIL = "fail"
private const val NOTE = "note"

private fun refused(why: String) = Ran(emptyList(), Exit.UNREADABLE, listOf("kp-cast: artefact-check: $why"))

/** One file judged: its lines with their levels, what could not be read, and its type when it is bound to one. */
private class Verdict(val path: String, val lines: List<Pair<String, Finding>>, val unreadable: List<Finding>, val type: String?)

/** The states §3 allows. */
private val STATES = Shape.OneOf(listOf("draft", "checked"))

/** [project] is found the first time a check command is to run, and once (S2.1, flag 1): a file with no command needs none. */
private class Holder(val cast: Cast, val checkout: Path, val project: Lazy<Path>, val files: FileSystem, val runner: Runner) {
    /** The file given as [shown], at [path]: held to the type its `type:` names. */
    fun judge(shown: String, path: Path): Verdict {
        val lines = mutableListOf<Pair<String, Finding>>()
        fun fail(rule: String, text: String) = lines.add(FAIL to Finding(shown, rule, text))
        fun cannot(text: String) = Verdict(shown, lines, listOf(Finding(shown, "unreadable", text)), null)

        val text = try {
            files.read(path) { readUtf8() }
        } catch (failed: IOException) {
            return cannot("the file cannot be read: ${failed.message}")
        }
        val split = try {
            frontMatter(text)
        } catch (refused: Unreadable) {
            return cannot("the front matter is not YAML that the program reads: ${refused.message}")
        }
        val front = split.front?.entries ?: run {
            lines += NOTE to Finding(shown, "no-artefact", "no artefact: it has no front matter (kt/contracts.md §3)")
            return Verdict(shown, lines, emptyList(), null)
        }
        val id = when (val named = front["type"]) {
            null -> null.also { fail("artefact-type", "has front matter and no type: — which type is it?") }
            is Tree.Scalar -> named.text
            else -> null.also { fail("artefact-type", "type is ${show(named)}, not the id of a type") }
        } ?: return Verdict(shown, lines, emptyList(), null)
        val type = cast.find("type", id) ?: run {
            fail("artefact-type", "type is '$id', and the cast holds no ${FORMS.first { it.kind == "type" }.place(id)}")
            return Verdict(shown, lines, emptyList(), null)
        }
        val check = type.fields["check"] as? Tree.Mapping
        fun texts(field: String) = ((check?.entries?.get(field) as? Tree.Sequence)?.items ?: emptyList()).mapNotNull { (it as? Tree.Scalar)?.text }

        // §2.7's check.front_matter, then §3's fields where they stand.
        texts("front_matter").filter { it !in front }.forEach { fail("field-missing", "$it is missing; the type '$id' requires it in check.front_matter") }
        front["effort"]?.let { value -> holdShape(Shape.Text, value, "effort").forEach { fail(it.rule, it.text) } }
        front["state"]?.let { value -> holdShape(STATES, value, "state").forEach { fail(it.rule, it.text) } }
        front["made_from"]?.let { value -> madeFrom(value).forEach { fail("field-shape", it) } }
        front["date"]?.let { value -> holdShape(Shape.Day, value, "date").forEach { fail(it.rule, it.text) } }

        // §2.7's headings and sections, and §4's line end, over one reading of the body.
        val body = readBody(split.body, split.bodyLine)
        holdArtefactHeadings(texts("headings"), body.headings.map { it.title }).forEach { fail(it.rule, it.text) }
        texts("sections").forEach { section ->
            val found = body.sections(section)
            when {
                found.isEmpty() -> fail("section-missing", "no heading '## … {#$section}'; the type '$id' requires the section $section")
                found.size > 1 -> fail("section-twice", "the section $section stands at lines ${spoken(found.map { it.first.toString() })}; an id stands once")
            }
        }
        // §4's last point holds for the whole artefact: the front matter's lines, from the opening --- to the closing one,
        // are no code block, and a YAML block scalar keeps blanks the hash drops (review-004 B1).
        val head = text.split("\n").take(split.bodyLine - 1).mapIndexed { at, line -> BodyLine(at + 1, line.removeSuffix("\r"), false) }
        (head + body.lines).filter { !it.code && it.text.endsWith("  ") }.forEach {
            fail("line-break", "line ${it.number} ends in two blanks, a line break the hash does not see (kt/contracts.md §4)")
        }

        // Flag 2: older than its type is a note; the checks above ran by today's form all the same.
        val date = (front["date"] as? Tree.Scalar)?.text
        val since = ((type.fields["instance"] as? Tree.Mapping)?.entries?.get("since") as? Tree.Scalar)?.text
        val dated = day(date)
        val holds = day(since)
        if (dated != null && holds != null && dated < holds) {
            lines += NOTE to Finding(shown, "older-than-type", "dated $date, older than its type: the type '$id' holds since $since")
        }

        // Flag 1: <command> --project <project> <file>, the command under the cast's checkout, run there.
        val command = (check?.entries?.get("command") as? Tree.Scalar)?.text
        if (command != null) {
            val program = (checkout / command).normalized()
            if (files.metadataOrNull(program) == null) return cannot("the check command of the type '$id' is not there: $program")
            val root = try {
                project.value
            } catch (refused: Unreadable) {
                return cannot("the check command $command needs the project: ${refused.message}")
            }
            val output = try {
                runner(Call("$program", listOf("--project", "$root", "${files.canonicalize(path)}"), "$checkout"))
            } catch (refused: Unstartable) {
                return cannot("the check command $command cannot be started: ${refused.message}")
            }
            if (output.exit != 0) {
                val last = lastLine(output.out) ?: lastLine(output.err)
                fail("check-command", if (last == null) "$command exits ${output.exit} and prints nothing" else "$command exits ${output.exit}: $last")
            }
        }

        // KT-a S2.3, flags 1 and 2: a plan of the design phase holds §6 after its type's own check. A section the type
        // requires is named by the type's check above, once.
        if (id == PLAN_TYPE) {
            val read = try {
                readPlan(text)
            } catch (refused: Unreadable) {
                return cannot(refused.message ?: "the block of the section $PLAN_SECTION cannot be read")
            }
            read.breaches.filterNot { it.rule.startsWith("section-") && PLAN_SECTION in texts("sections") }.forEach { fail(it.rule, it.text) }
            read.plan?.let { plan ->
                planRules(plan, cast) { name -> files.metadataOrNull(checkout / "docs" / "profiles" / "$name.md")?.isRegularFile == true }.forEach { fail(it.rule, it.text) }
            }
        }
        return Verdict(shown, lines, emptyList(), id)
    }
}

/** §3's `made_from`: a list whose each entry is a path, or a mapping of `path` and `at`, both scalars. */
private fun madeFrom(value: Tree): List<String> {
    val entries = (value as? Tree.Sequence)?.items ?: return listOf("made_from is ${show(value)}, not a list")
    val form = "an entry is a path, or a mapping of path and at"
    return entries.withIndex().mapNotNull { (at, entry) ->
        val where = "made_from[$at]"
        when (entry) {
            is Tree.Scalar -> null
            is Tree.Mapping -> {
                val other = entry.entries.keys.filter { it != "path" && it != "at" }
                val lacking = listOf("path", "at").filter { entry.entries[it] !is Tree.Scalar }
                when {
                    other.isNotEmpty() -> "$where has ${other.joinToString(", ")}; $form"
                    lacking.isNotEmpty() -> "$where is a mapping without ${lacking.joinToString(" and ")}; $form"
                    else -> null
                }
            }
            else -> "$where is ${show(entry)}; $form"
        }
    }
}

/** [items] as words: `a`, `a and b`, `a, b and c`. */
private fun spoken(items: List<String>): String = if (items.size < 2) items.joinToString() else items.dropLast(1).joinToString(", ") + " and " + items.last()
