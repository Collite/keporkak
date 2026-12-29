package kp.cast

import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath

/*
 * The marks, written (KT-a S2.2; kt/contracts.md §5, §7, §8): `ratify`, `reopen` and `grant` each judge everything
 * first and write once — one commit that holds only what the contract names — or refuse, changing nothing.
 * Exit (flag 8): 0 written · 1 refused, each cause named, nothing changed · 2 it could not be read, or git failed.
 */

/** A writing command's options: `[--cast DIR] [--project DIR] [--json] [-v]` and its words. */
internal class Given(val cast: String?, val project: String?, val json: Boolean, val words: List<String>)

/** A writing command's early end: its run. */
internal class Stop(val ran: Ran) : Exception()

/** Runs [body], a writing command; a [Stop] is its run. */
internal inline fun writing(body: () -> Ran): Ran = try {
    body()
} catch (stop: Stop) {
    stop.ran
}

/** A command line the program cannot read, or no cast, no project: exit 2 and why. */
internal fun usage(command: String, why: String): Nothing = throw Stop(Ran(emptyList(), Exit.UNREADABLE, listOf("kp-cast: $command: $why")))

/** The options of [command], which takes [takes] after them. */
internal fun given(command: String, options: List<String>, takes: String): Given {
    var cast: String? = null
    var project: String? = null
    var json = false
    val words = mutableListOf<String>()
    var at = 0
    while (at < options.size) {
        when (val option = options[at]) {
            "--cast" -> cast = options.getOrNull(++at) ?: usage(command, "--cast names no folder")
            "--project" -> project = options.getOrNull(++at) ?: usage(command, "--project names no folder")
            "--json" -> json = true
            "-v" -> {}
            else -> if (option.startsWith("-")) usage(command, "'$option' is no option; $command takes --cast DIR, --project DIR, --json, -v and $takes") else words += option
        }
        at++
    }
    return Given(cast, project, json, words)
}

internal const val REFUSED = "refused"
internal const val WRITTEN = "written"
internal const val NEXT = "next"

/** A line of a writing command's output: `<path>: refused: <cause>`, a written trailer, the next step; or one JSON object (§8). */
internal fun line(json: Boolean, level: String, path: String, rule: String, text: String): String = if (json) {
    """{"level":${quote(level)},"path":${quote(path)},"rule":${quote(rule)},"text":${quote(text)}}"""
} else {
    when (rule) {
        REFUSED -> "$path: refused: $text"
        WRITTEN, NEXT -> text
        else -> "$path: $rule: $text"
    }
}

/** What could not be read, or git's failure: exit 2, on the errors. */
internal fun unreadable(json: Boolean, path: String, text: String): Nothing =
    throw Stop(Ran(emptyList(), Exit.UNREADABLE, listOf(line(json, "unreadable", path, "unreadable", text))))

/** The cast named, else `$KP_CAST` (S1.1's flag 2), read whole; exit 2 when there is none or it cannot be read. */
internal fun castOf(command: String, given: Given, files: FileSystem, environment: (String) -> String?): Pair<String, Cast> {
    val named = given.cast ?: environment("KP_CAST")?.takeIf { it.isNotEmpty() } ?: usage(command, "no cast: give --cast DIR, or set KP_CAST")
    if (files.metadataOrNull(named.toPath())?.isDirectory != true) usage(command, "$named is no folder")
    val read = readCast(files, named.toPath())
    if (read.unreadable.isNotEmpty()) {
        throw Stop(Ran(emptyList(), Exit.UNREADABLE, read.unreadable.map { line(given.json, "unreadable", "${named.trimEnd('/')}/${it.path}", it.rule, it.text) }))
    }
    return named to read.cast
}

/**
 * The project's root (S2.1's flag 1), which must be the root of its work tree (Where it breaks: a mark is never written
 * into the repository above a folder); exit 2 when it is not, or git cannot say.
 */
internal fun rootOf(command: String, given: Given, files: FileSystem, environment: (String) -> String?, run: Runner): Path {
    val root = try {
        projectRoot(given.project, files, environment, run)
    } catch (refused: Unreadable) {
        usage(command, refused.message ?: "no project")
    }
    if (files.metadataOrNull(root)?.isDirectory != true) unreadable(given.json, "$root", "the project $root is no folder")
    val top = try {
        WorkTree("$root", run).topLevel()
    } catch (failed: GitFailed) {
        unreadable(given.json, "$root", failed.message ?: "$root is in no git work tree")
    }
    val canonical = try {
        files.canonicalize(root) to files.canonicalize(top.toPath())
    } catch (failed: IOException) {
        unreadable(given.json, "$root", "the project's root cannot be read: ${failed.message}")
    }
    if (canonical.first != canonical.second) {
        unreadable(given.json, "$root", "$root is not the root of a work tree: its work tree's root is $top, and a mark is written from the root only")
    }
    return root
}

/** [word], a path relative to the project's root, made plain as a trailer names it; null with why when it cannot stand in a trailer. */
internal fun trailerPath(word: String, root: Path): Pair<String?, String> {
    val plain = plainPath(word) ?: return null to "not in the project: a path is relative to its root $root, and stays inside it"
    if (plain.any { it < ' ' || it == '\u007f' }) return null to "a path with a line end or a control character cannot stand in a trailer"
    return plain to ""
}

/** Why [changes] refuse a mark (flag 1): the change staged, not committed, and the one in the working folder, not staged. */
internal fun refusal(changes: List<Change>): String {
    val staged = changes.any { it.staged != ' ' }
    val unstaged = changes.any { it.unstaged != ' ' }
    val what = listOfNotNull(
        "a change staged, not committed".takeIf { staged },
        "a change in the working folder, not staged".takeIf { unstaged },
    ).joinToString(" and ")
    return "has changes that are not committed — $what (${changes.joinToString(", ") { "${it.staged}${it.unstaged}".trim() }}): commit them first, then mark"
}

/** The line that ends a written mark (flag 4): `marks` says whether it counts. */
private fun next(json: Boolean, targets: List<String>, key: String): String = line(
    json, "note", targets.joinToString(" "), NEXT,
    "next: run kp-cast marks ${targets.joinToString(" ")} — a $key: counts only when its commit's author is an identity cast/markers.yaml lists for it",
)

/**
 * `ratify [--cast DIR] [--project DIR] [--json] [-v] <path>[#id]…` (kt/contracts.md §8; the list's flag 1): every target
 * judged before anything is written, and one refusal refuses all — the path is in the project and tracked · it has no
 * change that is not committed · `artefact-check` holds for the file, which has front matter · a section is there once.
 * Then one commit of no file whose message is `Ratified: <n> path(s)` and one `Ratified: <path[#id]> <hash>` per target,
 * in the order given: the hash is §4's of the body — or the section — committed and unchanged.
 */
fun ratify(options: List<String>, files: FileSystem, environment: (String) -> String?, run: Runner): Ran = writing {
    val given = given("ratify", options, "<path>[#id]…")
    if (given.words.isEmpty()) usage("ratify", "no path named; ratify takes <path>[#id]…")
    val (named, _) = castOf("ratify", given, files, environment)
    val root = rootOf("ratify", given, files, environment, run)
    val tree = WorkTree("$root", run)
    val json = given.json

    val refused = mutableListOf<String>()
    val errors = mutableListOf<String>()
    val marks = mutableListOf<Pair<String, String>>()
    try {
        for (word in given.words) {
            fun refuse(cause: String) = refused.add(line(json, "fail", word, REFUSED, cause))
            val id = sectionOf.find(word)?.groupValues?.get(1)
            val (plain, why) = trailerPath(if (id == null) word else word.removeSuffix("#$id"), root)
            if (plain == null) {
                refuse(why)
                continue
            }
            if (!tree.isTracked(plain)) {
                refuse("not tracked: git does not know $plain — commit it first, then ratify it")
                continue
            }
            if (tree.isLink(plain)) {
                refuse("a symbolic link: git holds the name of what it points at, not a text — ratify the file it points at")
                continue
            }
            val changes = tree.changes(plain)
            if (changes.isNotEmpty()) {
                refuse(refusal(changes))
                continue
            }
            val file = inside(root, plain)
            val text = try {
                files.read(file) { readUtf8() }
            } catch (failed: IOException) {
                errors += line(json, "unreadable", word, "unreadable", "$plain cannot be read: ${failed.message}")
                continue
            }
            val front = try {
                frontMatter(text.removePrefix("\uFEFF")).front
            } catch (refusedYaml: Unreadable) {
                errors += line(json, "unreadable", word, "unreadable", "its front matter cannot be read: ${refusedYaml.message}")
                continue
            }
            if (front == null) {
                refuse("no artefact: it has no front matter, and a mark needs a type (kt/contracts.md §3)")
                continue
            }
            val checked = artefactCheck(listOf("--cast", named, "--project", "$root", "$file"), files, environment, run)
            when (checked.exit) {
                Exit.HOLDS -> {}
                Exit.FAILS -> {
                    refuse("artefact-check fails: " + checked.printed.joinToString("; ") { it.removePrefix("$file: ") })
                    continue
                }
                else -> {
                    errors += checked.errors.map { it.replace("$file", plain) }
                    continue
                }
            }
            val hash = try {
                hashOf(text, id)
            } catch (noSection: Unreadable) {
                refuse(noSection.message ?: "no section {#$id}")
                continue
            }
            marks += (if (id == null) plain else "$plain#$id") to hash
        }
        if (errors.isNotEmpty()) return@writing Ran(refused, Exit.UNREADABLE, errors)
        if (refused.isNotEmpty()) return@writing Ran(refused, Exit.FAILS)
        tree.identity()
        val trailers = marks.map { (target, hash) -> "$RATIFIED: $target $hash" }
        val commit = tree.commit("$RATIFIED: ${marks.size} path(s)", trailers)
        val written = marks.zip(trailers).map { (mark, trailer) -> line(json, "ok", mark.first, WRITTEN, "$trailer — written in ${commit.take(12)}") }
        Ran(written + next(json, marks.map { it.first }, RATIFIED), Exit.HOLDS)
    } catch (failed: GitFailed) {
        Ran(refused, Exit.UNREADABLE, listOf(line(json, "unreadable", "$root", "unreadable", failed.message ?: "git failed")))
    }
}

/**
 * `reopen [--project DIR] [--json] [-v] <path>…` (kt/contracts.md §5, §8; the list's flag 2): files only — a `#id` is
 * exit 2, since a `Reopened: path` reopens the file and each of its sections. Each path is in the project and tracked;
 * its text is not judged. One commit of no file, one `Reopened: <path>` per path, in the order given.
 */
fun reopen(options: List<String>, files: FileSystem, environment: (String) -> String?, run: Runner): Ran = writing {
    val given = given("reopen", options, "<path>…")
    if (given.words.isEmpty()) usage("reopen", "no path named; reopen takes <path>…")
    val sections = given.words.filter { sectionOf.containsMatchIn(it) }
    if (sections.isNotEmpty()) {
        return@writing Ran(emptyList(), Exit.UNREADABLE, sections.map {
            line(given.json, "unreadable", it, "unreadable", "reopen takes files only: a Reopened: names a file and reopens each of its sections (kt/contracts.md §5)")
        })
    }
    val root = rootOf("reopen", given, files, environment, run)
    val tree = WorkTree("$root", run)
    val json = given.json
    val refused = mutableListOf<String>()
    val paths = mutableListOf<String>()
    try {
        for (word in given.words) {
            val (plain, why) = trailerPath(word, root)
            when {
                plain == null -> refused += line(json, "fail", word, REFUSED, why)
                !tree.isTracked(plain) -> refused += line(json, "fail", word, REFUSED, "not tracked: git does not know $plain, and there is no mark of it to reopen")
                else -> paths += plain
            }
        }
        if (refused.isNotEmpty()) return@writing Ran(refused, Exit.FAILS)
        tree.identity()
        val trailers = paths.map { "$REOPENED: $it" }
        val commit = tree.commit("$REOPENED: ${paths.size} path(s)", trailers)
        val written = paths.zip(trailers).map { (path, trailer) -> line(json, "ok", path, WRITTEN, "$trailer — written in ${commit.take(12)}") }
        Ran(written + next(json, paths, REOPENED), Exit.HOLDS)
    } catch (failed: GitFailed) {
        Ran(emptyList(), Exit.UNREADABLE, listOf(line(json, "unreadable", "$root", "unreadable", failed.message ?: "git failed")))
    }
}
