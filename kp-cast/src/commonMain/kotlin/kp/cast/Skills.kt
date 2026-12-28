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
 * The files a run of `cast-install` writes for [cast] (kt/contracts.md §9; KT-a S3.1, flags 1 to 4 and 7), as values: no
 * file is read or written here. [castName] is the cast folder's own name, the first segment of each `generated_from`;
 * [references] gives a craft's `references/` files. Sorted by path, as text: the order of a folder's listing shows nowhere.
 */
fun skills(cast: Cast, castName: String, references: (CastFile) -> List<Reference> = { emptyList() }): List<SkillFile> {
    val tone = cast.ofKind("tone").firstOrNull { it.text("default") == "true" }
    val made = mutableListOf<SkillFile>()
    for (file in cast.files) {
        val name = skillName(file) ?: continue
        val body = if (file.kind == "title") titleBody(file, tone, castName) + file.body else file.body
        made += SkillFile("$name/SKILL.md", skillText(name, description(file.body), "$castName/${file.path}", body).encodeUtf8())
        if (file.kind == "craft") references(file).forEach { made += SkillFile("$name/references/${it.path}", it.bytes) }
    }
    return made.sortedBy { it.path }
}

/** A skill's file (flag 2): the front matter of exactly `name`, `description` and `generated_from`, an empty line, the body. */
private fun skillText(name: String, description: String, generatedFrom: String, body: String): String =
    "---\nname: $name\ndescription: ${quote(description)}\ngenerated_from: ${quote(generatedFrom)}\n---\n\n$body"

private val heading = Regex("""^ {0,3}#{1,6}(\s.*)?$""")

/**
 * The body's first sentence (flag 2): from its first line that is neither empty nor a heading, to the first `. ` — the
 * stop kept — or that line's end; blanks around it dropped. Empty when every line is empty or a heading.
 */
fun description(body: String): String {
    val line = body.split("\n").map { it.trim() }.firstOrNull { it.isNotEmpty() && !heading.matches(it) } ?: return ""
    val stop = line.indexOf(". ")
    return if (stop < 0) line else line.substring(0, stop + 1)
}

/**
 * What a title's skill says before the title's own body (flag 4): the personality's skill on one line, the crafts' skills
 * and the lenses' each in a list, a craft under `unwritten` apart with no skill named, and the default tone by its path
 * (FC-6), not as a skill.
 */
private fun titleBody(title: CastFile, tone: CastFile?, castName: String): String {
    val unwritten = title.list("unwritten")
    fun items(names: List<String>) = if (names.isEmpty()) "- none\n" else names.joinToString("") { "- $it\n" }
    val personality = title.text("personality")
    return buildString {
        append("Load the skill `personality-$personality` first, then the skills below.\n\n")
        append("Crafts, a skill each:\n").append(items(title.list("crafts").filter { it !in unwritten }.map { "`craft-$it`" })).append("\n")
        if (unwritten.isNotEmpty()) append("Crafts not written yet, with no skill to load:\n").append(items(unwritten)).append("\n")
        append("Lenses, a skill each:\n").append(items(title.list("lenses").filter { it !in unwritten }.map { "`lens-$it`" })).append("\n")
        if (tone != null) append("The tone: `$castName/${tone.path}`.\n\n")
    }
}
