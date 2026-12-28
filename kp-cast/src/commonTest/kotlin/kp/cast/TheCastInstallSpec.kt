package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import okio.ForwardingFileSystem
import okio.Path
import okio.Path.Companion.toPath

/**
 * `kp-cast cast-install` (KT-a S3.1; kt/contracts.md §8, §9): the cast made skills. Each case runs on a cast written in a
 * temporary folder of its own — the fixture cast of S1.1, which has a craft with a `references/` folder, changed where a
 * case says — and writes under that folder: `--to` there, or a `HOME` there. None reads the seat's `HOME`.
 */
class TheCastInstallSpec : FunSpec({
    // ---- T1: what is written (flags 1 to 4)

    test("one folder for each personality, craft, lens and title, and no other: no tone, resource, type or markers file is a skill") {
        withCast(fixture()) { folder ->
            install(folder).exit shouldBe 0
            disk.list(folder / "skills").map { it.name } shouldContainExactly
                listOf("craft-planning", "designer", "lens-skeptic", "personality-author", "personality-reviewer")
            files(folder / "skills").keys.toList() shouldContainExactly listOf(
                "craft-planning/SKILL.md", "craft-planning/references/checklist.md", "craft-planning/references/cuts/by-day.txt",
                "designer/SKILL.md", "lens-skeptic/SKILL.md", "personality-author/SKILL.md", "personality-reviewer/SKILL.md",
            )
        }
    }

    test("a skill's file is a front matter of name, description and generated_from, an empty line, then the cast file's body byte for byte") {
        // Blanks at a line's end and no line end at the file's end: both kept.
        val author = "---\nform: 1\nkind: personality\nid: author\nsquads: [design]\n---\n# The author\n\n## How you work\n" +
            "You write.  Then you stop.  \n\n## What you may write\nIt.\n\n## When you stop\nAt the end."
        withCast(fixture() + ("cast/personalities/author.md" to author)) { folder ->
            install(folder).exit shouldBe 0
            text(folder / "skills/personality-author/SKILL.md") shouldBe
                "---\nname: personality-author\ndescription: \"You write.\"\ngenerated_from: \"cast/personalities/author.md\"\n---\n\n" +
                "# The author\n\n## How you work\nYou write.  Then you stop.  \n\n## What you may write\nIt.\n\n## When you stop\nAt the end."
        }
    }

    test("the front matter holds exactly the three fields, in flag 2's order, read back by the program's reader") {
        withCast(fixture()) { folder ->
            val front = frontMatter(text(skillOf(folder, "craft-planning/SKILL.md")!!)).front!!
            front.entries.keys.toList() shouldBe listOf("name", "description", "generated_from")
            front.entries["name"] shouldBe Tree.Scalar("craft-planning")
            front.entries["generated_from"] shouldBe Tree.Scalar("cast/crafts/planning/CRAFT.md")
            front.entries["description"] shouldBe Tree.Scalar("Cut the design into phases, and each phase into stages a coder can finish in a day.")
        }
    }

    test("a line end in the cast file written CRLF is LF in the skill; nothing else of the body changes") {
        val lens = "---\nform: 1\nkind: lens\nid: skeptic\n---\r\n## When you explore\r\nAsk what is not there.\r\n\r\n## When you attack\r\nAsk.\r\n"
        withCast(fixture() + ("cast/lenses/skeptic.md" to lens)) { folder ->
            text(skillOf(folder, "lens-skeptic/SKILL.md")!!) shouldEndWith "---\n\n## When you explore\nAsk what is not there.\n\n## When you attack\nAsk.\n"
        }
    }

    // The description is the body's first sentence: from the first line neither empty nor a heading to the first '. ' or
    // the line's end; written quoted, and read back by the program's own reader as the same text.
    listOf(
        "a first sentence ending in '. '" to ("# A title\n\nThe first sentence. The second one." to "The first sentence."),
        "one ending at the line's end" to ("\nA line with no stop at all\nand its next line. More." to "A line with no stop at all"),
        "one holding a colon, a quote and a '#'" to ("Say: \"it\" — 'so' # no comment, \\ no escape. After." to "Say: \"it\" — 'so' # no comment, \\ no escape."),
        "one beginning with '- ' and holding ': '" to ("- key: value, a list's first line" to "- key: value, a list's first line"),
    ).forEach { (case, given) ->
        val (first, expected) = given
        test("the description: $case") {
            val lens = "---\nform: 1\nkind: lens\nid: skeptic\n---\n$first\n\n## When you explore\nAsk.\n\n## When you attack\nAsk.\n"
            withCast(fixture() + ("cast/lenses/skeptic.md" to lens)) { folder ->
                val written = valueOf(folder, "lens-skeptic/SKILL.md")
                frontMatter(written).front!!.entries["description"] shouldBe Tree.Scalar(expected)
            }
        }
    }

    test("a craft's references folder is copied beside its SKILL.md, a nested file among them, each as its bytes are") {
        withCast(fixture()) { folder ->
            install(folder).exit shouldBe 0
            val from = folder / "cast/crafts/planning/references"
            val to = folder / "skills/craft-planning/references"
            listOf("checklist.md", "cuts/by-day.txt").forEach { file ->
                disk.read(to / file) { readByteString() } shouldBe disk.read(from / file) { readByteString() }
            }
        }
    }

    test("a title's skill names its personality, crafts and lenses by their skills' names, an unwritten craft apart, the default tone by its path, then its own body") {
        withCast(fixture()) { folder ->
            valueOf(folder, "designer/SKILL.md") shouldBe
                "---\nname: designer\ndescription: \"The designer: the author with planning, and a craft not written yet.\"\n" +
                "generated_from: \"cast/titles/designer.md\"\n---\n\n" +
                "Load the skill `personality-author` first, then the skills below.\n\n" +
                "Crafts, a skill each:\n- `craft-planning`\n\n" +
                "Crafts not written yet, with no skill to load:\n- managing-the-design-phase\n\n" +
                "Lenses, a skill each:\n- `lens-skeptic`\n\n" +
                "The tone: `cast/tones/watson.md`.\n\n" +
                "The designer: the author with planning, and a craft not written yet.\n"
        }
    }

    test("a title with no lens says so in its list") {
        val title = text("src/commonTest/fixtures/cast/titles/designer.md".toPath()).replace("lenses: [skeptic]", "lenses: []")
        withCast(fixture() + ("cast/titles/designer.md" to title)) { folder ->
            valueOf(folder, "designer/SKILL.md") shouldContain "Lenses, a skill each:\n- none\n\n"
        }
    }

    // ---- T2: another's folder (flag 5) and where (flag 6)

    test("a folder of another's where a title's skill would go: exit 1, the folder named, nothing written anywhere, that file as it was") {
        withCast(fixture()) { folder ->
            val skills = folder / "skills"
            skills.write("designer/SKILL.md", BORAS)
            val before = files(skills)
            val ran = install(folder)
            ran.exit shouldBe 1
            ran.printed shouldBe listOf("$skills/designer: skill-not-ours: its SKILL.md has no generated_from; this run writes nothing")
            files(skills) shouldBe before
        }
    }

    test("two such folders: both named, nothing written") {
        withCast(fixture()) { folder ->
            val skills = folder / "skills"
            skills.write("designer/SKILL.md", BORAS)
            skills.write("personality-author/notes.md", "no SKILL.md at all")
            val before = files(skills)
            val ran = install(folder)
            ran.exit shouldBe 1
            ran.printed.map { it.substringBefore(": ") } shouldBe listOf("$skills/designer", "$skills/personality-author")
            files(skills) shouldBe before
        }
    }

    test("the program's own folder is written anew: a changed SKILL.md made again, a file beside it that the cast does not give gone") {
        withCast(fixture()) { folder ->
            val skills = folder / "skills"
            install(folder).exit shouldBe 0
            val fresh = files(skills)
            skills.write("personality-author/SKILL.md", text(skills / "personality-author/SKILL.md") + "a line of mine\n")
            skills.write("craft-planning/references/old.md", "gone from the cast")
            install(folder).exit shouldBe 0
            files(skills) shouldBe fresh
        }
    }

    test("its own folder whose cast file is gone is removed, on a line that names it; another's folder beside it stays") {
        withCast(fixture()) { folder ->
            val skills = folder / "skills"
            install(folder).exit shouldBe 0
            skills.write("mine/SKILL.md", BORAS)
            disk.delete(folder / "cast/lenses/skeptic.md")
            folder.write("cast/titles/designer.md", text(folder / "cast/titles/designer.md").replace("lenses: [skeptic]", "lenses: []"))
            val ran = install(folder)
            ran.exit shouldBe 0
            ran.printed shouldContain "$skills/lens-skeptic: removed: its cast file cast/lenses/skeptic.md is gone"
            disk.exists(skills / "lens-skeptic") shouldBe false
            text(skills / "mine/SKILL.md") shouldBe BORAS
        }
    }

    test("a cast that fails cast-check: its findings, exit 1, nothing written — not even the skills folder") {
        val tone = text("src/commonTest/fixtures/cast/tones/watson.md".toPath()).without("default:")
        withCast(fixture() + ("cast/tones/watson.md" to tone)) { folder ->
            val ran = install(folder)
            ran.exit shouldBe 1
            ran.printed.joinToString("\n") shouldContain "tone-default"
            disk.exists(folder / "skills") shouldBe false
        }
    }

    test("no --to and no HOME: exit 2, a line that says so") {
        withCast(fixture()) { folder ->
            val ran = entry(listOf("cast-install", "--cast", "$folder/cast"), disk) { null }
            ran.exit shouldBe 2
            ran.errors.joinToString("\n") shouldContain "HOME"
        }
    }

    test("no --to: the skills are written under the HOME given, in .claude/skills, as --to writes them") {
        withCast(fixture()) { folder ->
            val home = folder / "home"
            entry(listOf("cast-install", "--cast", "$folder/cast"), disk) { if (it == "HOME") "$home" else null }.exit shouldBe 0
            install(folder).exit shouldBe 0
            files(home / ".claude/skills") shouldBe files(folder / "skills")
        }
    }

    test("the cast from KP_CAST when --cast is not given; with neither, exit 2") {
        withCast(fixture()) { folder ->
            entry(listOf("cast-install", "--to", "$folder/skills"), disk) { if (it == "KP_CAST") "$folder/cast" else null }.exit shouldBe 0
            entry(listOf("cast-install", "--to", "$folder/other"), disk) { null }.exit shouldBe 2
            disk.exists(folder / "other") shouldBe false
        }
    }

    // ---- T3: the same on every machine (flag 7)

    test("two runs into two folders give the same tree, byte for byte, and name no folder of the run in any file") {
        withCast(fixture()) { folder ->
            install(folder, "$folder/one").exit shouldBe 0
            install(folder, "$folder/two").exit shouldBe 0
            files(folder / "one") shouldBe files(folder / "two")
            files(folder / "one").values.forEach { it.utf8() shouldNotContain "$folder" }
        }
    }

    test("a run over a tree of its own from before changes no file's bytes") {
        withCast(fixture()) { folder ->
            install(folder).exit shouldBe 0
            val before = files(folder / "skills")
            install(folder).exit shouldBe 0
            files(folder / "skills") shouldBe before
        }
    }

    test("the order in which the file system lists the cast's files shows in no file") {
        withCast(fixture()) { folder ->
            install(folder).exit shouldBe 0
            val reversed = object : ForwardingFileSystem(disk) {
                override fun list(dir: Path): List<Path> = super.list(dir).reversed()
                override fun listOrNull(dir: Path): List<Path>? = super.listOrNull(dir)?.reversed()
            }
            entry(listOf("cast-install", "--cast", "$folder/cast", "--to", "$folder/reversed"), reversed) { null }.exit shouldBe 0
            files(folder / "reversed") shouldBe files(folder / "skills")
        }
    }
})

/** A SKILL.md of Bora's own, written by hand: no `generated_from`. */
private const val BORAS = "---\nname: designer\ndescription: Bora's own designer.\n---\nWritten by hand.\n"

private val FIXTURE = "src/commonTest/fixtures/cast".toPath()

/** The fixture cast as a spec's cast: each file under `cast/`, its text. */
private fun fixture(): Map<String, String> = disk.listRecursively(FIXTURE).filter { disk.metadata(it).isRegularFile }
    .associate { "cast/" + it.relativeTo(FIXTURE).segments.joinToString("/") to text(it) }

private fun text(path: Path): String = disk.read(path) { readUtf8() }

/** `cast-install --cast <folder>/cast --to <to>`, with no environment. */
private fun install(folder: Path, to: String = "$folder/skills"): Ran =
    entry(listOf("cast-install", "--cast", "$folder/cast", "--to", to), disk) { null }

/** Every file under [root], by its path relative to it with `/`, sorted, and its bytes. */
private fun files(root: Path): Map<String, okio.ByteString> = disk.listRecursively(root).filter { disk.metadata(it).isRegularFile }
    .map { it.relativeTo(root).segments.joinToString("/") to disk.read(it) { readByteString() } }.sortedBy { it.first }.toMap()

/** The file at [path] under the skills a run writes into `<folder>/skills`, or null. */
private fun skillOf(folder: Path, path: String): Path? {
    install(folder).exit shouldBe 0
    return (folder / "skills" / path).takeIf { disk.exists(it) }
}

/** The text of the file at [path] among the skills [skills] gives for the cast in `<folder>/cast` — the values, nothing written. */
private fun valueOf(folder: Path, path: String): String {
    val read = readCast(disk, folder / "cast")
    val made = skills(read.cast, "cast")
    made.map { it.path } shouldContain path
    return made.single { it.path == path }.bytes.utf8()
}
