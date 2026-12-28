package kp.cast

import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath

/**
 * `cast-install [--cast DIR] [--project DIR] [--json] [-v] [--to DIR]` (kt/contracts.md §8, §9; KT-a S3.1; S3.2, flags 2
 * and 4): the cast made skills, in the skills folder. In flag 6's order: the arguments — `--project` taken, and nothing
 * read from it; the skills folder — `--to`, else `$HOME/.claude/skills`, else exit 2; the cast — `--cast`, else
 * `$KP_CAST`, else exit 2 — and `cast-check` on it, whose findings make exit 1 with nothing written. Then flag 5's look
 * over every folder the run would write, before the first byte: a folder that is not the program's own refuses the run,
 * exit 1, each named, nothing written. Then the writes, each of the program's own folders written anew; then the
 * removals — a folder of its own whose cast file is gone, said on a line. No other folder is ever removed.
 *
 * Its lines (S3.2 flag 2): what it refused or removed, and one closing line; with `-v` also one `ok` line a folder
 * written, before them; with `--json` each line §8's object.
 */
fun castInstall(options: List<String>, files: FileSystem, environment: (String) -> String?): Ran {
    var cast: String? = null
    var to: String? = null
    var json = false
    var verbose = false
    var at = 0
    while (at < options.size) {
        when (val option = options[at]) {
            "--cast" -> cast = options.getOrNull(++at) ?: return refused("--cast names no folder")
            "--to" -> to = options.getOrNull(++at) ?: return refused("--to names no folder")
            // §8: a command that reads no project takes --project, and reads nothing from it.
            "--project" -> options.getOrNull(++at) ?: return refused("--project names no folder")
            "--json" -> json = true
            "-v" -> verbose = true
            else -> return refused("'$option' is no option; cast-install takes --cast DIR, --project DIR, --json, -v and --to DIR")
        }
        at++
    }
    fun line(level: String, path: String, rule: String, text: String) = if (json) {
        """{"level":${quote(level)},"path":${quote(path)},"rule":${quote(rule)},"text":${quote(text)}}"""
    } else {
        "$path: $rule: $text"
    }
    val target = to ?: environment("HOME")?.takeIf { it.isNotEmpty() }?.let { "${it.trimEnd('/')}/.claude/skills" }
        ?: return refused("no skills folder: give --to DIR, or set HOME")
    val skillsFolder = target.toPath()
    files.metadataOrNull(skillsFolder)?.let { if (!it.isDirectory) return refused("$target is no folder") }
    val named = cast ?: environment("KP_CAST")?.takeIf { it.isNotEmpty() } ?: return refused("no cast: give --cast DIR, or set KP_CAST")
    val castFolder = named.toPath()
    if (files.metadataOrNull(castFolder)?.isDirectory != true) return refused("$named is no folder")

    val checked = checkCast(files, castFolder)
    fun shown(path: String) = "${named.trimEnd('/')}/$path"
    if (checked.unreadable.isNotEmpty()) {
        return Ran(emptyList(), Exit.UNREADABLE, checked.unreadable.map { line("unreadable", shown(it.path), it.rule, it.text) })
    }
    if (checked.findings.isNotEmpty()) {
        return Ran(checked.findings.map { line("fail", shown(it.path), it.rule, it.text) }, Exit.FAILS)
    }

    val made = try {
        skills(checked.cast) { craft -> references(files, castFolder / craft.path.toPath().parent!!) }
    } catch (failed: IOException) {
        return refused("a craft's references cannot be read: ${failed.message}")
    }
    fun show(name: String) = "${target.trimEnd('/')}/$name"
    val names = made.map { it.path.substringBefore('/') }.distinct()
    val from = checked.cast.files.mapNotNull { file -> skillName(file)?.let { it to generatedFrom(file) } }.toMap()

    // Flag 5: the look, over every folder the run would write, before anything is written.
    val notOurs = names.mapNotNull { name -> ownership(files, skillsFolder / name)?.let { show(name) to it } }
    if (notOurs.isNotEmpty()) {
        return Ran(notOurs.sortedBy { it.first }.map { (folder, why) -> line("fail", folder, NOT_OURS, "$why; this run writes nothing") }, Exit.FAILS)
    }
    // The program's own folders this run does not write, whose cast file is gone: removed after the writes. Its mark is
    // `cast/` and the path inside the cast (flag 4), so the cast's own folder name is never part of it.
    val gone = (files.listOrNull(skillsFolder) ?: emptyList()).map { it.name }.filter { it !in names }.sorted().mapNotNull { name ->
        val mark = ownMark(files, skillsFolder / name) ?: return@mapNotNull null
        val inCast = mark.removePrefix(CAST_PREFIX).takeIf { mark.startsWith(CAST_PREFIX) } ?: return@mapNotNull null
        if (files.metadataOrNull(castFolder / inCast)?.isRegularFile == true) null else name to mark
    }

    return try {
        files.createDirectories(skillsFolder)
        for (name in names) {
            if (files.exists(skillsFolder / name)) files.deleteRecursively(skillsFolder / name)
        }
        for (file in made) {
            val path = skillsFolder / file.path
            path.parent?.let(files::createDirectories)
            files.write(path) { write(file.bytes) }
        }
        val removed = gone.map { (name, mark) ->
            files.deleteRecursively(skillsFolder / name)
            line("note", show(name), REMOVED, "its cast file $mark is gone")
        }
        val written = if (!verbose) emptyList() else names.map { line("ok", show(it), WRITTEN, "from ${from.getValue(it)}") }
        val closing = line("note", target.trimEnd('/'), WRITTEN, "${names.size} skills from $CAST_PREFIX")
        Ran(written + removed + closing, Exit.HOLDS)
    } catch (failed: IOException) {
        refused("the skills folder cannot be written: ${failed.message}")
    }
}

/** The rule of a folder that is not the program's own (kt/contracts.md §8's table), and of a folder of its own removed. */
private const val NOT_OURS = "skill-not-ours"
private const val REMOVED = "removed"

/** Why the folder at [folder] is not the program's own (flag 5), or null when it is, or is not there. */
private fun ownership(files: FileSystem, folder: Path): String? {
    val metadata = files.metadataOrNull(folder) ?: return null
    if (!metadata.isDirectory) return "it is no folder"
    if (files.metadataOrNull(folder / "SKILL.md")?.isRegularFile != true) return "it holds no SKILL.md"
    return if (ownMark(files, folder) == null) "its SKILL.md has no generated_from" else null
}

/** The `generated_from` of the SKILL.md in [folder]: the mark of the program's own (flag 2); null when there is none to read. */
private fun ownMark(files: FileSystem, folder: Path): String? = try {
    val front = frontMatter(files.read(folder / "SKILL.md") { readUtf8() }).front
    (front?.entries?.get("generated_from") as? Tree.Scalar)?.text
} catch (_: IOException) {
    null
} catch (_: Unreadable) {
    null
}

/** The files under [craftFolder]`/references`, each its path under that folder and its bytes (flag 3); none when it has none. */
private fun references(files: FileSystem, craftFolder: Path): List<Reference> {
    val root = craftFolder / "references"
    if (files.metadataOrNull(root)?.isDirectory != true) return emptyList()
    return files.listRecursively(root).filter { files.metadataOrNull(it)?.isRegularFile == true }
        .map { Reference(it.relativeTo(root).segments.joinToString("/"), files.read(it) { readByteString() }) }.toList()
}

private fun refused(why: String) = Ran(emptyList(), Exit.UNREADABLE, listOf("kp-cast: cast-install: $why"))
