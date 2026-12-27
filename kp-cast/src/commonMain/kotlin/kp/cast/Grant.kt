package kp.cast

import okio.FileSystem
import okio.IOException

const val GRANTED = "Granted"

/** One line of a grants file (kt/contracts.md §7): the resource granted and the day. */
data class GrantLine(val resource: String, val date: String)

/** A grants file read: its `form`, its `effort` and its lines, in their order. */
data class Grants(val form: String?, val effort: String?, val lines: List<GrantLine>)

/**
 * The grants file [text] (kt/contracts.md §7), read by the cast's reader: a mapping of `form`, `effort` and `grants`, a
 * list of `{resource, date}`; no `grants`, or an empty one, holds no line. [Unreadable] when it is no YAML or not that shape.
 */
fun readGrants(text: String): Grants {
    val read = readYaml(text) as? Tree.Mapping ?: throw Unreadable("it is no mapping of form, effort and grants")
    fun scalar(field: String): String? = when (val value = read.entries[field]) {
        null, Tree.Null -> null
        is Tree.Scalar -> value.text
        else -> throw Unreadable("$field is ${show(value)}, not a scalar")
    }
    val lines = when (val listed = read.entries["grants"]) {
        null, Tree.Null -> emptyList()
        is Tree.Sequence -> listed.items.mapIndexed { at, item ->
            val entries = (item as? Tree.Mapping)?.entries ?: throw Unreadable("grants[$at] is ${show(item)}, not a mapping of resource and date")
            val resource = (entries["resource"] as? Tree.Scalar)?.text ?: throw Unreadable("grants[$at] has no resource")
            GrantLine(resource, (entries["date"] as? Tree.Scalar)?.text ?: throw Unreadable("grants[$at] has no date"))
        }
        else -> throw Unreadable("grants is ${show(listed)}, not a list")
    }
    return Grants(scalar("form"), scalar("effort"), lines)
}

/**
 * Whether [effort] holds [resource] (kt/contracts.md §7; what `gate` asks, S2.3): the effort's [grants] file holds a line
 * of the resource **and** the [history] holds a counted `Granted: <effort> <resource>` — counted when its author is an
 * identity of the role the markers file names for `Granted:`; `by-resource`, the role the resource's `granted_by` names.
 * A line without its trailer, a trailer without its line, or a file of another effort: not held.
 */
fun held(effort: String, resource: String, grants: Grants?, history: List<Commit>, cast: Cast): Boolean {
    if (grants == null || grants.effort != effort || grants.lines.none { it.resource == resource }) return false
    val markers = Markers.of(cast)
    val granted = cast.find("resource", resource)
    return history.any { commit ->
        commit.trailers.any { it.key == GRANTED && it.value.trim().split(blanks) == listOf(effort, resource) && markers.countsGrant(granted, commit.email) }
    }
}

private val blanks = Regex("\\s+")

/** An effort's id as §1 writes it: letters and digits, then `-` and more (`KT-a`). */
internal val effortId = Regex("[A-Za-z0-9]+(-[A-Za-z0-9-]*)?")

/** The folder of [effort] in the project (kt/contracts.md §8): its id, lower case, up to its first `-` (`KT-a` → `kt`). */
fun effortFolder(effort: String): String = effort.substringBefore('-').lowercase()

/**
 * [text], a grants file there already, with [line] appended as text (the list's T9: a file rewritten by a serialiser loses
 * its comments and order): under the list `grants:` ends, at its items' indent; or a `grants:` begun at the end.
 */
private fun appended(text: String, resource: String, date: String): String {
    val ended = if (text.isEmpty() || text.endsWith("\n")) text else "$text\n"
    val lines = ended.lines()
    val key = lines.indexOfFirst { it.startsWith("grants:") }
    if (key < 0) return "${ended}grants:\n  - {resource: $resource, date: $date}\n"
    val indent = lines.drop(key + 1).firstNotNullOfOrNull { Regex("^( *)- ").find(it)?.groupValues?.get(1) } ?: "  "
    return "$ended$indent- {resource: $resource, date: $date}\n"
}

/**
 * `grant [--cast DIR] [--project DIR] [--json] [-v] <effort> <resource>` (kt/contracts.md §7, §8; the list's flags 3 to 5):
 * the resource is one of the cast; the effort's folder — its id, lower case, up to its first `-` — is there. Its
 * `grants.yaml` gains the line `{resource, date}` of [today] — made with `form: 1` and `effort` when it is not there,
 * appended as text when it is, and read back through the reader — and one commit holds that file and the trailer
 * `Granted: <effort> <resource>`, nothing else that was staged. A grant already held is refused; so is a grants file with
 * changes not committed, or of another effort. A line there without its trailer gets the trailer, and the file stays.
 */
fun grant(options: List<String>, files: FileSystem, environment: (String) -> String?, run: Runner, today: () -> String): Ran = writing {
    val given = given("grant", options, "<effort> <resource>")
    if (given.words.size != 2) usage("grant", "grant takes <effort> <resource>, and was given ${given.words.size} word(s)")
    val (effort, resource) = given.words
    val json = given.json
    val (_, cast) = castOf("grant", given, files, environment)
    val root = rootOf("grant", given, files, environment, run)
    fun refused(cause: String) = Ran(listOf(line(json, "fail", "grant", REFUSED, cause)), Exit.FAILS)

    val granted = cast.find("resource", resource)
        ?: return@writing refused("no resource '$resource' in the cast: its resources are ${cast.ofKind("resource").mapNotNull { it.id }.sorted().joinToString(", ")}")
    if (!effortId.matches(effort)) return@writing refused("'$effort' is no effort's id: letters and digits, then a '-' and more (kt/contracts.md §1)")
    val folder = effortFolder(effort)
    if (files.metadataOrNull(inside(root, folder))?.isDirectory != true) {
        return@writing refused("no folder $folder/ in the project: the effort $effort's folder is its id, lower case, up to its first '-' (kt/contracts.md §8)")
    }
    val path = "$folder/grants.yaml"
    val file = inside(root, path)
    val tree = WorkTree("$root", run)
    try {
        val old = if (files.metadataOrNull(file) == null) {
            null
        } else {
            try {
                readBytes(files, file)
            } catch (failed: IOException) {
                unreadable(json, path, "the grants file cannot be read: ${failed.message}")
            }
        }
        val kept = old?.decodeToString()
        if (old != null && !tree.isTracked(path)) return@writing refused("$path is there and not tracked: commit it first, or move it away")
        tree.changes(path).takeIf { it.isNotEmpty() }?.let { return@writing refused("$path ${refusal(it)}") }
        val grants = kept?.let {
            try {
                readGrants(it)
            } catch (broken: Unreadable) {
                unreadable(json, path, "the grants file cannot be read: ${broken.message}")
            }
        }
        if (grants != null && grants.form != FORM) unreadable(json, path, "form ${grants.form} is no form this program reads; it reads form $FORM")
        if (grants != null && grants.effort != effort) return@writing refused("$path is the grants file of the effort ${grants.effort}, not of $effort")
        val history = try {
            readHistory("$root", run)
        } catch (broken: Unreadable) {
            unreadable(json, "$root", broken.message ?: "the history cannot be read")
        }
        if (held(effort, resource, grants, history, cast)) {
            return@writing refused("$effort's grant of $resource is already held: its line in $path and a counted $GRANTED: trailer")
        }

        val day = today()
        val text = when {
            kept == null -> "form: $FORM\neffort: $effort\ngrants:\n  - {resource: $resource, date: $day}\n"
            grants!!.lines.any { it.resource == resource } -> kept
            else -> appended(kept, resource, day)
        }
        if (text != kept) {
            val back = try {
                readGrants(text)
            } catch (broken: Unreadable) {
                null
            }
            if (back != Grants(FORM, effort, (grants?.lines ?: emptyList()) + GrantLine(resource, day))) {
                return@writing refused("$path cannot take the line as text where its list ends: add '- {resource: $resource, date: $day}' under grants: by hand, commit it, then grant")
            }
        }
        tree.identity()
        val trailer = "$GRANTED: $effort $resource"
        val commit = try {
            if (text != kept) files.write(file) { writeUtf8(text) }
            if (old == null) git(run, "$root", "the grants file could not be staged", "add", "--", path)
            tree.commit(trailer, listOf(trailer), listOf(path))
        } catch (failed: GitFailed) {
            // Nothing was committed: the index and the file are put back as they were, by git and by the bytes kept.
            runCatching { git(run, "$root", "the grants file could not be unstaged", "reset", "-q", "--", path) }
            if (old == null) files.delete(file) else files.write(file) { write(old) }
            throw failed
        }
        val role = granted.text("granted_by") ?: "none"
        Ran(listOf(
            line(json, "ok", path, WRITTEN, "$trailer — written in ${commit.take(12)}, with its line in $path"),
            line(json, "note", path, NEXT, "next: the grant counts when its commit's author is an identity of the role $role in cast/markers.yaml; kp-cast marks reads no grant, kp-cast gate will"),
        ), Exit.HOLDS)
    } catch (failed: GitFailed) {
        Ran(emptyList(), Exit.UNREADABLE, listOf(line(json, "unreadable", "$root", "unreadable", failed.message ?: "git failed")))
    }
}
