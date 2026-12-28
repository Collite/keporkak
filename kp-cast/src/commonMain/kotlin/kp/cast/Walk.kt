package kp.cast

import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * `walk [--cast DIR] [--project DIR] [--json] [-v] <type>… [--title <id>]…` (kt/contracts.md §8; architecture §4, FC-15): the closure of the types asked
 * by `requires`, predecessors first — each type after the ones it requires, in the order they are written — one type a
 * line with its crafts, or with its personality when it is one's own. With `--title`, each line says per title whether
 * its crafts make the type. It reads the cast alone: no project and no state.
 *
 * Exit 1, each cause a line after the closure: an id that is no type (`walk-type`); a type's craft not in the cast, or
 * only under a title's `unwritten` (`walk-craft`); a title that is not there (`walk-title`); a type of the closure that none
 * of the titles named makes, said on the type's line — a personality's own type is never counted (AF-25). A cycle of `requires` — `cast-check` fails it, and `walk` may be run on such a cast — ends
 * the walk: its one line names the cycle (`walk-cycle`). Exit 2: the cast cannot be read, or the command line.
 *
 * KT-a S3.2 flag 5: `--project` is taken and nothing is read from it; `-v` is taken, and the closure's lines — level `ok`,
 * or `fail` on a type none of the titles named makes — are printed without it too: they are what `walk` is asked for.
 * With `--json` each line is §8's object: a closure's line has the rule `walk`, the type's file as its path, and the
 * line as its text.
 */
fun walk(options: List<String>, files: FileSystem, environment: (String) -> String?): Ran {
    var cast: String? = null
    var json = false
    val titles = mutableListOf<String>()
    val asked = mutableListOf<String>()
    var at = 0
    while (at < options.size) {
        when (val option = options[at]) {
            "--cast" -> cast = options.getOrNull(++at) ?: return refused("--cast names no folder")
            "--title" -> titles += options.getOrNull(++at) ?: return refused("--title names no title")
            "--project" -> options.getOrNull(++at) ?: return refused("--project names no folder")
            "--json" -> json = true
            "-v" -> {}
            else -> if (option.startsWith("-")) {
                return refused("'$option' is no option; walk takes --cast DIR, --project DIR, --json, -v, <type>… and --title <id>…")
            } else {
                asked += option
            }
        }
        at++
    }
    if (asked.isEmpty()) return refused("no type named; walk takes <type>… [--title <id>]…")
    val named = cast ?: environment("KP_CAST")?.takeIf { it.isNotEmpty() } ?: return refused("no cast: give --cast DIR, or set KP_CAST")
    if (files.metadataOrNull(named.toPath())?.isDirectory != true) return refused("$named is no folder")
    val read = readCast(files, named.toPath())
    fun shown(path: String) = "${named.trimEnd('/')}/$path"
    fun line(level: String, path: String, rule: String, text: String) = if (json) {
        """{"level":${quote(level)},"path":${quote(shown(path))},"rule":${quote(rule)},"text":${quote(text)}}"""
    } else if (rule == CLOSURE) {
        text
    } else {
        "${shown(path)}: $rule: $text"
    }
    if (read.unreadable.isNotEmpty()) {
        return Ran(emptyList(), Exit.UNREADABLE, read.unreadable.map { line("unreadable", it.path, "unreadable", it.text) })
    }
    val types = read.cast
    val typeForm = FORMS.first { it.kind == "type" }
    val problems = mutableListOf<String>()
    fun problem(path: String, rule: String, text: String) = problems.add(line("fail", path, rule, text))

    val walked = closure(types, asked)
    walked.missing.forEach { (id, from) ->
        if (from == null) problem(typeForm.place(id), "walk-type", "'$id' is no type of the cast")
        else problem(from.path, "walk-type", "requires names the type '$id', and ${typeForm.place(id)} is not there")
    }
    walked.cycle?.let { loop -> return Ran(listOf(line("fail", typeForm.place(loop.first()), "walk-cycle", loop.joinToString(" → "))), Exit.FAILS) }
    val closure = walked.types

    // Each type's crafts: in the cast, or not — and then unwritten under a title, or nowhere.
    for (type in closure) {
        for (craft in type.list("crafts").filter { types.find("craft", it) == null }) {
            val unwritten = types.ofKind("title").filter { craft in it.list("unwritten") }.map { it.path }.sorted()
            problem(
                type.path, "walk-craft",
                "the type '${type.name}' names the craft '$craft', and " +
                    if (unwritten.isEmpty()) "crafts/$craft/CRAFT.md is not there" else "it is unwritten (${unwritten.joinToString(", ")})",
            )
        }
    }

    val asTitles = titles.mapNotNull { id ->
        types.find("title", id) ?: null.also { problem("titles/$id.md", "walk-title", "'$id' is no title of the cast") }
    }
    var unmade = false
    val lines = closure.map { type ->
        val crafts = type.list("crafts")
        val owner = type.text("personality")
        val own = crafts.isEmpty() && owner != null
        val said = if (own) "own type of the personality $owner" else "crafts ${crafts.joinToString(", ").ifEmpty { "none" }}"
        val why = asTitles.map { title -> title.name to makes(title, type, types) }
        // AF-25: a type made by none of the titles named; a personality's own type is never counted.
        val none = !own && why.isNotEmpty() && why.none { it.second == null }
        if (none) unmade = true
        line(if (none) "fail" else "ok", type.path, CLOSURE, "${type.name}: $said${why.joinToString("") { (title, not) -> " · $title: ${not ?: "made"}" }}")
    }
    return Ran(lines + problems, if (problems.isEmpty() && !unmade) Exit.HOLDS else Exit.FAILS)
}

/** An id `requires` or the asker names that is no type of the cast, and the type that names it — none when it was asked. */
data class Missing(val id: String, val from: CastFile?)

/** The closure of types: its [types], predecessors first; each id that is no type; and the [cycle] that ended it, if one did. */
class Closure(val types: List<CastFile>, val missing: List<Missing>, val cycle: List<String>?)

/**
 * The closure of [asked] by `requires` in [cast] (architecture §4; what `walk` prints and §6's rules read), depth first:
 * a type after the ones it requires, in the order they are written. An id that is no type is [Closure.missing] and the
 * walk goes on; a way back to a type on the way is a cycle, and the walk's end.
 */
fun closure(cast: Cast, asked: List<String>): Closure {
    val types = mutableListOf<CastFile>()
    val missing = mutableListOf<Missing>()
    val way = mutableListOf<String>()
    var cycle: List<String>? = null
    fun visit(id: String, from: CastFile?) {
        if (cycle != null || types.any { it.name == id }) return
        if (id in way) {
            cycle = way.drop(way.indexOf(id)) + id
            return
        }
        val type = cast.find("type", id) ?: run {
            missing += Missing(id, from)
            return
        }
        way += id
        type.list("requires").forEach { visit(it, type) }
        way.removeAt(way.lastIndex)
        if (cycle == null) types += type
    }
    asked.forEach { visit(it, null) }
    return Closure(types, missing, cycle)
}

/**
 * Whether [title] makes [type]: an own type when the title's personality is the type's; any other when every craft of
 * the type is a craft of the title that the cast holds — one under `unwritten` is not in it (D-19: all of one worker's).
 * Null when it does; else why not.
 */
private fun makes(title: CastFile, type: CastFile, cast: Cast): String? {
    val crafts = type.list("crafts")
    val owner = type.text("personality")
    if (crafts.isEmpty() && owner != null) {
        return if (title.text("personality") == owner) null else "not made, it is the $owner's own"
    }
    val unwritten = title.list("unwritten")
    val lacking = crafts.filter { it !in title.list("crafts") || cast.find("craft", it) == null }
    if (lacking.isEmpty()) return null
    return "not made, it lacks " + lacking.joinToString(" and ") { "the craft '$it'" + if (it in unwritten) " (unwritten)" else "" }
}

/** The rule of a line of the closure, with `--json` (S3.2 flag 5): no finding's id, the command's own. */
private const val CLOSURE = "walk"

private fun refused(why: String) = Ran(emptyList(), Exit.UNREADABLE, listOf("kp-cast: walk: $why"))
