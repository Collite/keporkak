package kp.cast

import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * `walk [--cast DIR] <type>… [--title <id>]…` (kt/contracts.md §8; architecture §4, FC-15): the closure of the types asked
 * by `requires`, predecessors first — each type after the ones it requires, in the order they are written — one type a
 * line with its crafts, or with its personality when it is one's own. With `--title`, each line says per title whether
 * its crafts make the type. It reads the cast alone: no project and no state.
 *
 * Exit 1, each cause a line after the closure: an id that is no type (`walk-type`); a type's craft not in the cast, or
 * only under a title's `unwritten` (`walk-craft`); a title that is not there (`walk-title`); a title that does not make a
 * type, said on the type's line. A cycle of `requires` — `cast-check` fails it, and `walk` may be run on such a cast — ends
 * the walk: its one line names the cycle (`walk-cycle`). Exit 2: the cast cannot be read, or the command line.
 */
fun walk(options: List<String>, files: FileSystem, environment: (String) -> String?): Ran {
    var cast: String? = null
    val titles = mutableListOf<String>()
    val asked = mutableListOf<String>()
    var at = 0
    while (at < options.size) {
        when (val option = options[at]) {
            "--cast" -> cast = options.getOrNull(++at) ?: return refused("--cast names no folder")
            "--title" -> titles += options.getOrNull(++at) ?: return refused("--title names no title")
            else -> if (option.startsWith("-")) {
                return refused("'$option' is no option; walk takes --cast DIR, <type>… and --title <id>…")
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
    if (read.unreadable.isNotEmpty()) {
        return Ran(emptyList(), Exit.UNREADABLE, read.unreadable.map { "${shown(it.path)}: unreadable: ${it.text}" })
    }
    val types = read.cast
    val typeForm = FORMS.first { it.kind == "type" }
    val problems = mutableListOf<String>()
    fun problem(path: String, rule: String, text: String) = problems.add("${shown(path)}: $rule: $text")

    // The closure, depth first: a type after what it requires. A way back to a type on the way is a cycle, and the end.
    val closure = mutableListOf<CastFile>()
    val way = mutableListOf<String>()
    var cycle: String? = null
    fun visit(id: String, from: CastFile?) {
        if (cycle != null || closure.any { it.name == id }) return
        if (id in way) {
            val loop = way.drop(way.indexOf(id)) + id
            cycle = "${shown(typeForm.place(id))}: walk-cycle: ${loop.joinToString(" → ")}"
            return
        }
        val type = types.find("type", id) ?: run {
            if (from == null) problem(typeForm.place(id), "walk-type", "'$id' is no type of the cast")
            else problem(from.path, "walk-type", "requires names the type '$id', and ${typeForm.place(id)} is not there")
            return
        }
        way += id
        type.list("requires").forEach { visit(it, type) }
        way.removeAt(way.lastIndex)
        if (cycle == null) closure += type
    }
    asked.forEach { visit(it, null) }
    cycle?.let { return Ran(listOf(it), Exit.FAILS) }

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
        val said = if (crafts.isEmpty() && owner != null) "own type of the personality $owner" else "crafts ${crafts.joinToString(", ").ifEmpty { "none" }}"
        val made = asTitles.map { title -> " · ${title.name}: " + (makes(title, type, types) ?: "made").also { if (it != "made") unmade = true } }
        "${type.name}: $said${made.joinToString("")}"
    }
    return Ran(lines + problems, if (problems.isEmpty() && !unmade) Exit.HOLDS else Exit.FAILS)
}

/**
 * Whether [title] makes [type]: an own type when the title's personality is the type's; any other when every craft of
 * the type is a craft of the title that the cast holds and is not under its `unwritten` (D-19: all of one worker's).
 * Null when it does; else why not.
 */
private fun makes(title: CastFile, type: CastFile, cast: Cast): String? {
    val crafts = type.list("crafts")
    val owner = type.text("personality")
    if (crafts.isEmpty() && owner != null) {
        return if (title.text("personality") == owner) null else "not made, it is the $owner's own"
    }
    val unwritten = title.list("unwritten")
    val lacking = crafts.filter { it !in title.list("crafts") || it in unwritten || cast.find("craft", it) == null }
    if (lacking.isEmpty()) return null
    return "not made, it lacks " + lacking.joinToString(" and ") { "the craft '$it'" + if (it in unwritten) " (unwritten)" else "" }
}

private fun refused(why: String) = Ran(emptyList(), Exit.UNREADABLE, listOf("kp-cast: walk: $why"))
