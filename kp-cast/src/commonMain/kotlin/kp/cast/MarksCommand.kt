package kp.cast

import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath

/**
 * `marks [--cast DIR] [--project DIR] [--json] [-v] <path>[#id]…` (kt/contracts.md §5, §8; KT-a S2.1): for each, its
 * hash, §5's answer, the trailers for it that do not count, and how each thing it was made from stands. It writes
 * nothing. The cast is found as `cast-check` finds it (flag 4); the project is `--project`, else `$KP_PROJECT`, else
 * the git work tree of the working folder (flag 1). A path is relative to the project's root, with `/` (flag 2).
 *
 * Exit: 0 when every answer is `ratified` and every `made_from` entry in the project `same` (AF-21); 1 else; 2 when the cast, the
 * history or a path cannot be read — every other path is still answered.
 */
fun marks(options: List<String>, files: FileSystem, environment: (String) -> String?, run: Runner): Ran {
    var cast: String? = null
    var project: String? = null
    var json = false
    val targets = mutableListOf<String>()
    var at = 0
    while (at < options.size) {
        when (val option = options[at]) {
            "--cast" -> cast = options.getOrNull(++at) ?: return refused("--cast names no folder")
            "--project" -> project = options.getOrNull(++at) ?: return refused("--project names no folder")
            "--json" -> json = true
            // Every answer is printed already, a `ratified` one too (flag 6): -v is taken, as every command takes it, and adds nothing.
            "-v" -> {}
            else -> if (option.startsWith("-")) {
                return refused("'$option' is no option; marks takes --cast DIR, --project DIR, --json, -v and <path>[#id]…")
            } else {
                targets += option
            }
        }
        at++
    }
    if (targets.isEmpty()) return refused("no path named; marks takes <path>[#id]…")
    val named = cast ?: environment("KP_CAST")?.takeIf { it.isNotEmpty() } ?: return refused("no cast: give --cast DIR, or set KP_CAST")
    if (files.metadataOrNull(named.toPath())?.isDirectory != true) return refused("$named is no folder")

    fun line(level: String, path: String, rule: String, text: String) = if (json) {
        """{"level":${quote(level)},"path":${quote(path)},"rule":${quote(rule)},"text":${quote(text)}}"""
    } else {
        when (rule) {
            ANSWER -> "$path $text"
            NOT_COUNTED, MARK_FORM -> "  note: $text"
            MADE_FROM -> "  $text"
            else -> "$path: $rule: $text"
        }
    }

    val read = readCast(files, named.toPath())
    if (read.unreadable.isNotEmpty()) {
        return Ran(emptyList(), Exit.UNREADABLE, read.unreadable.map { line("unreadable", "${named.trimEnd('/')}/${it.path}", it.rule, it.text) })
    }
    val markers = Markers.of(read.cast)
    val root = try {
        projectRoot(project, files, environment, run)
    } catch (refused: Unreadable) {
        return refused(refused.message ?: "no project")
    }
    val history = try {
        wholeHistory("$root", run)
        readHistory("$root", run)
    } catch (refused: Unreadable) {
        return Ran(emptyList(), Exit.UNREADABLE, listOf(line("unreadable", "$root", "unreadable", refused.message ?: "the history cannot be read")))
    }

    val printed = mutableListOf<String>()
    val errors = mutableListOf<String>()
    var holds = true
    for (target in targets) {
        val looked = try {
            look(target, root, files)
        } catch (refused: Unreadable) {
            errors += line("unreadable", target, "unreadable", refused.message ?: "cannot be read")
            continue
        }
        val reading = answer(looked.target, looked.hash, history, markers) { value ->
            plainPath(value)?.let { files.metadataOrNull(inside(root, it))?.isRegularFile } == true
        }
        if (reading.answer !is Answer.Ratified) holds = false
        printed += line(if (reading.answer is Answer.Ratified) "ok" else "fail", looked.target, ANSWER, "${looked.hash} ${spoken(reading.answer)}")
        reading.uncounted.forEach { printed += line("note", looked.target, NOT_COUNTED, "${it.key} in ${it.commit.take(12)}: written by ${it.email}, not counted") }
        reading.malformed.forEach { printed += line("note", looked.target, MARK_FORM, "${it.key} in ${it.commit.take(12)}: '${it.value}' ${it.why()}") }
        val entries = try {
            madeFrom(looked.text).map { stand(it, root, files) }
        } catch (refused: Unreadable) {
            errors += line("unreadable", looked.target, "unreadable", "its made_from cannot be read: ${refused.message}")
            continue
        }
        entries.forEach { (level, text) ->
            if (level == "fail") holds = false
            printed += line(level, looked.target, MADE_FROM, text)
        }
    }
    val exit = when {
        errors.isNotEmpty() -> Exit.UNREADABLE
        holds -> Exit.HOLDS
        else -> Exit.FAILS
    }
    return Ran(printed, exit, errors)
}

private const val ANSWER = "marks"
private const val NOT_COUNTED = "not-counted"
private const val MADE_FROM = "made-from"
private const val MARK_FORM = "mark-form"

/** Why a [Malformed] trailer marks nothing (flag 7). */
private fun Malformed.why(): String =
    if (key == REOPENED) "is more than a path: it reopens nothing" else "is not '<path> <12 hex digits>': it marks nothing"

private fun refused(why: String) = Ran(emptyList(), Exit.UNREADABLE, listOf("kp-cast: marks: $why"))

/** §5's answer in words; a commit by its first twelve digits. */
internal fun spoken(answer: Answer): String = when (answer) {
    is Answer.Reopened -> "reopened ${answer.commit.take(12)}"
    is Answer.Ratified -> "ratified ${answer.commit.take(12)} ${answer.date}"
    is Answer.ClaimedSince -> "claimed since ${answer.commit.take(12)}"
    Answer.NotRatified -> "not ratified"
}

/** A `path[#id]` looked at: as the trailers name it, its file's text and its hash. */
private class Looked(val target: String, val text: String, val hash: String)

internal val sectionOf = Regex("#([a-z0-9-]+)$")

/**
 * [given], `path` or `path#id`, read in the working folder of [root] (flags 2, 3): its path made plain — `./` and `..`
 * walked — and held inside the root; its text as it is on the disk, committed or not; its hash, or its section's.
 */
private fun look(given: String, root: Path, files: FileSystem): Looked {
    val id = sectionOf.find(given)?.groupValues?.get(1)
    val written = if (id == null) given else given.removeSuffix("#$id")
    val plain = plainPath(written) ?: throw Unreadable("$written leaves the project's root $root, or is no path relative to it")
    val file = inside(root, plain)
    if (files.metadataOrNull(file)?.isRegularFile != true) throw Unreadable("$plain is not in the working folder of $root: there is no body to hash")
    val text = try {
        files.read(file) { readUtf8() }
    } catch (failed: IOException) {
        throw Unreadable("$plain cannot be read: ${failed.message}")
    }
    val target = if (id == null) plain else "$plain#$id"
    return Looked(target, text, hashOf(text, id))
}

/**
 * [written], relative to the project's root with `/` (kt/contracts.md §1), made plain — `.` and empty segments dropped,
 * `..` walked — as a trailer names it; null when it is absolute, names the root itself, or leaves it.
 */
internal fun plainPath(written: String): String? {
    if (written.startsWith("/")) return null
    val segments = mutableListOf<String>()
    for (segment in written.split("/")) {
        when (segment) {
            "", "." -> {}
            ".." -> segments.removeLastOrNull() ?: return null
            else -> segments += segment
        }
    }
    return segments.joinToString("/").ifEmpty { null }
}

/**
 * The file [plain] under [root], joined as text: okio reads a name that begins with a letter and a colon, `a:b.md`, as
 * a Windows volume and would drop the root before it.
 */
internal fun inside(root: Path, plain: String): Path = "${root.toString().trimEnd('/')}/$plain".toPath()

/** One entry of §3's `made_from`: its [path] as written, and its [at] when it has one. Null for an entry of another shape, with what it is. */
private class Source(val path: String?, val at: String?, val shown: String)

/** The `made_from` entries of the file [text]: none when it has no front matter or no `made_from`. */
private fun madeFrom(text: String): List<Source> {
    val front = frontMatter(text.removePrefix("\uFEFF")).front ?: return emptyList()
    val listed = front.entries["made_from"] ?: return emptyList()
    val items = (listed as? Tree.Sequence)?.items ?: return listOf(Source(null, null, "made_from is ${show(listed)}, not a list"))
    return items.mapIndexed { at, item ->
        when {
            item is Tree.Scalar -> Source(item.text, null, item.text)
            item is Tree.Mapping && item.entries["path"] is Tree.Scalar -> {
                val path = (item.entries["path"] as Tree.Scalar).text
                Source(path, (item.entries["at"] as? Tree.Scalar)?.text, path)
            }
            else -> Source(null, null, "made_from[$at] is ${show(item)}, not a path nor a mapping of path and at")
        }
    }
}

/** A hash of §4: 12 hex digits, lower case. */
private val versionHash = Regex("[0-9a-f]{12}")

/**
 * The shape of a path outside the project repo (kt/contracts.md §3; KT-a S3.2 flag 6): `<owner>/<repo>:<path>` — one
 * name, `/`, one name, `:`. The shape alone says an entry is outside; a path of the project of that shape is written
 * otherwise, `./` before it.
 */
private val elsewhere = Regex("^[^/:#\\s]+/[^/:#\\s]+:")

/** A commit's whole id (kt/contracts.md §3): 40 hex digits, lower case — the `at` of an entry outside the project. */
private val commitWhole = Regex("[0-9a-f]{40}")

/**
 * How [entry] stands (flag 5), as a level and a line: `same` when the hash of its file — or of its section — now equals
 * its `at`, else `changed since` (and a file that is not there is gone); `no version recorded` with no `at`. Outside the
 * project — the shape of [elsewhere] — with a commit's whole id as its `at`: printed with it and never compared; with any
 * other `at`, or none, `no version recorded` (S3.2 flag 6: it fails closed, and says how a path of the project is written).
 * `changed since` and `no version recorded` fail (AF-21, kt/contracts.md §8); an entry outside the project never does.
 */
private fun stand(entry: Source, root: Path, files: FileSystem): Pair<String, String> {
    val path = entry.path ?: return "fail" to entry.shown
    if (elsewhere.containsMatchIn(path)) {
        val at = entry.at
        if (at != null && commitWhole.matches(at)) return "note" to "$path at $at: outside the project, not compared"
        val how = "a path of the shape <owner>/<repo>:<path> is outside the project, with a commit's whole id, 40 hex digits, as its at; " +
            "a file of the project is written ./$path"
        return "fail" to (if (at == null) "$path no version recorded: $how" else "$path no version recorded: at is '$at', and $how")
    }
    val at = entry.at ?: return "fail" to "$path no version recorded"
    // §3: an `at` that is no hash of §4 is free text, and marks compares only hashes.
    if (!versionHash.matches(at)) return "fail" to "$path no version recorded: at is '$at', no hash"
    val id = sectionOf.find(path)?.groupValues?.get(1)
    val plain = plainPath(if (id == null) path else path.removeSuffix("#$id"))
    val file = plain?.let { inside(root, it) }
    if (file == null || files.metadataOrNull(file)?.isRegularFile != true) return "fail" to "$path changed since $at: it is gone"
    val now = try {
        hashOf(files.read(file) { readUtf8() }, id)
    } catch (failed: Unreadable) {
        return "fail" to "$path changed since $at: ${failed.message}"
    } catch (failed: IOException) {
        return "fail" to "$path changed since $at: it cannot be read: ${failed.message}"
    }
    return if (now == at) "ok" to "$path same" else "fail" to "$path changed since $at"
}

/**
 * The project's root (flag 1): `--project`, else `$KP_PROJECT`, each from the working folder; else the git work tree of
 * the working folder, as `git rev-parse --show-toplevel` run there says. [Unreadable] when it is in none.
 */
internal fun projectRoot(given: String?, files: FileSystem, environment: (String) -> String?, run: Runner): Path {
    val here = files.canonicalize(".".toPath())
    val named = given ?: environment("KP_PROJECT")?.takeIf { it.isNotEmpty() }
    if (named != null) return (here / named).normalized()
    val output = try {
        run(gitCall("$here", listOf("rev-parse", "--show-toplevel")))
    } catch (refused: Unstartable) {
        throw Unreadable("no project: git cannot be started to find the work tree of $here (${refused.message}); give --project DIR or set KP_PROJECT")
    }
    val top = lastLine(output.out)
    if (output.exit != 0 || top == null) {
        throw Unreadable("no project: $here is in no git work tree" + (lastLine(output.err)?.let { " ($it)" } ?: "") + "; give --project DIR or set KP_PROJECT")
    }
    return top.toPath()
}
