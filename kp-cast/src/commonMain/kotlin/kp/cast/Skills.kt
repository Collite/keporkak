package kp.cast

import okio.ByteString
import okio.ByteString.Companion.encodeUtf8

/** One file a run of `cast-install` writes: its path under the skills folder, with `/`, and its bytes. */
data class SkillFile(val path: String, val bytes: ByteString)

/** A file of a craft's `references/` folder: its path under that folder, with `/`, and its bytes. */
data class Reference(val path: String, val bytes: ByteString)

/** The kinds that make a skill named `<kind>-<id>` (KT-a S3.1, flag 1); a title makes one named `<id>`. */
val SKILL_KINDS: List<String> = listOf("personality", "craft", "lens")

/** The folder of the skill [file] makes, under the skills folder; null for a file of a kind that makes none (flag 1). */
fun skillName(file: CastFile): String? = when (file.kind) {
    in SKILL_KINDS -> "${file.kind}-${file.id ?: file.name}"
    "title" -> file.id ?: file.name
    else -> null
}

/**
 * What `generated_from` begins with (kt/contracts.md §9; KT-a S3.2, flag 4): `cast/`, whatever the cast's folder is called
 * and however `--cast` names it — so the same cast gives the same bytes from any folder.
 */
const val CAST_PREFIX = "cast/"

/** The `generated_from` of the skill [file] of the cast makes: [CAST_PREFIX] and its path inside the cast. */
fun generatedFrom(file: CastFile): String = "$CAST_PREFIX${file.path}"

/**
 * The files a run of `cast-install` writes for [cast] (kt/contracts.md §9; KT-a S3.1, flags 1 to 4 and 7; S3.2, flags 1,
 * 3 and 4), as values: no file is read or written here. [references] gives a craft's `references/` files. Sorted by
 * path, as text: the order of a folder's listing shows nowhere.
 */
fun skills(cast: Cast, references: (CastFile) -> List<Reference> = { emptyList() }): List<SkillFile> {
    val tone = cast.ofKind("tone").firstOrNull { it.text("default") == "true" }
    val made = mutableListOf<SkillFile>()
    for (file in cast.files) {
        val name = skillName(file) ?: continue
        val body = if (file.kind == "title") titleBody(file, tone) + file.body else file.body
        made += SkillFile("$name/SKILL.md", skillText(name, description(file.body), generatedFrom(file), body).encodeUtf8())
        if (file.kind == "craft") references(file).forEach { made += SkillFile("$name/references/${it.path}", it.bytes) }
    }
    return made.sortedBy { it.path }
}

/** A skill's file (flag 2): the front matter of exactly `name`, `description` and `generated_from`, an empty line, the body. */
private fun skillText(name: String, description: String, generatedFrom: String, body: String): String =
    "---\nname: $name\ndescription: ${quote(description)}\ngenerated_from: ${quote(generatedFrom)}\n---\n\n$body"

private val heading = Regex("""^ {0,3}#{1,6}(\s.*)?$""")

/**
 * The body's first sentence (kt/contracts.md §9; KT-a S3.2, flag 1): its first paragraph that is no heading — lines that
 * are neither empty nor a heading, in a row; an empty line or a heading ends it — its lines, each trimmed, joined by one
 * blank, up to and with the first `.` that a blank follows, or the paragraph's end. Markdown in it is kept as written.
 * Empty when every line is empty or a heading.
 */
fun description(body: String): String {
    val lines = body.split("\n").map { it.trim() }
    val start = lines.indexOfFirst { it.isNotEmpty() && !heading.matches(it) }
    if (start < 0) return ""
    val paragraph = lines.drop(start).takeWhile { it.isNotEmpty() && !heading.matches(it) }.joinToString(" ")
    val stop = paragraph.indexOf(". ")
    return if (stop < 0) paragraph else paragraph.substring(0, stop + 1)
}

/**
 * What a title's skill says before the title's own body (S3.1 flag 4; S3.2 flag 3): the personality's skill on one line,
 * the crafts' skills and the lenses' each in a list; an `unwritten` id that the title names among its lenses apart, as a
 * lens not written yet, every other `unwritten` id apart as a craft not written yet — no skill named for either; and the
 * default tone by its path (FC-6), not as a skill.
 */
private fun titleBody(title: CastFile, tone: CastFile?): String {
    val unwritten = title.list("unwritten")
    val lenses = title.list("lenses")
    val unwrittenLenses = unwritten.filter { it in lenses }
    val unwrittenCrafts = unwritten.filter { it !in lenses }
    fun items(names: List<String>) = if (names.isEmpty()) "- none\n" else names.joinToString("") { "- $it\n" }
    val personality = title.text("personality")
    return buildString {
        append("Load the skill `personality-$personality` first, then the skills below.\n\n")
        append("Crafts, a skill each:\n").append(items(title.list("crafts").filter { it !in unwritten }.map { "`craft-$it`" })).append("\n")
        if (unwrittenCrafts.isNotEmpty()) append("Crafts not written yet, with no skill to load:\n").append(items(unwrittenCrafts)).append("\n")
        append("Lenses, a skill each:\n").append(items(lenses.filter { it !in unwritten }.map { "`lens-$it`" })).append("\n")
        if (unwrittenLenses.isNotEmpty()) append("Lenses not written yet, with no skill to load:\n").append(items(unwrittenLenses)).append("\n")
        if (tone != null) append("The tone: `${generatedFrom(tone)}`.\n\n")
    }
}
