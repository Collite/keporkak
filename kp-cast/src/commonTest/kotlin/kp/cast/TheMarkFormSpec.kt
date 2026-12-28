package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import okio.Path

/**
 * Flag 7 (KT-a S2.2 T3; `Collite/keporkak#240`): a trailer for a path whose value is not of its key's form marks nothing,
 * and `marks` prints it as a note naming the commit — never dropped without a word. A `Reopened:` whose value is more
 * than the path, and a `Ratified:` or an `Audited:` whose value is not `<path> <12 hex digits>`: one rule. No note
 * changes an answer.
 */
class TheMarkFormSpec : FunSpec({
    val text = "# Design\nPlan.\n"
    val h = hash(text)

    fun marks(folder: Path, vararg arguments: String): Ran =
        entry(listOf("marks", "--cast", "$folder/cast", "--project", "$folder/project") + arguments, disk, { null }, Repos.runner)

    fun day(n: Int) = "2026-12-${n.toString().padStart(2, '0')}"
    fun more(key: String, commit: String, value: String) = "  note: $key in ${commit.take(12)}: '$value' is more than a path: it reopens nothing"
    fun form(key: String, commit: String, value: String) = "  note: $key in ${commit.take(12)}: '$value' is not '<path> <12 hex digits>': it marks nothing"

    test("#240: a Reopened: whose value is the path and more reopens nothing, and is a note naming its commit") {
        withRepo { repo, folder ->
            repo.write("a.md", text)
            val ratified = repo.commit("Ratified: a.md $h")
            val hashed = repo.commit("Reopened: a.md $h")
            val worded = repo.commit("Reopened: a.md because it changed")
            marks(folder, "a.md") shouldBe Ran(listOf(
                "a.md $h ratified ${ratified.take(12)} ${day(1)}",
                more("Reopened", worded, "a.md because it changed"),
                more("Reopened", hashed, "a.md $h"),
            ), 0)
        }
    }

    test("a section: a Reopened: of its file and more is a note too, and the section stays ratified") {
        withRepo { repo, folder ->
            val plan = "---\ntype: plan\n---\n# The plan\n## 1. Phases {#plan}\nOne phase.\n"
            repo.write("p.md", plan)
            val section = hashOf(plan, "plan")
            val ratified = repo.commit("Ratified: p.md#plan $section")
            val reason = repo.commit("Reopened: p.md for a reason")
            marks(folder, "p.md#plan") shouldBe Ran(listOf(
                "p.md#plan $section ratified ${ratified.take(12)} ${day(1)}",
                more("Reopened", reason, "p.md for a reason"),
            ), 0)
        }
    }

    test("its siblings: a Ratified: or an Audited: without a hash, with a hash in capitals, with a word after the hash") {
        withRepo { repo, folder ->
            repo.write("a.md", text)
            val bare = repo.commit("Ratified: a.md")
            val capitals = repo.commit("Ratified: a.md ${h.uppercase()}")
            val after = repo.commit("Ratified: a.md $h at last")
            val audited = repo.commit("Audited: a.md")
            marks(folder, "a.md") shouldBe Ran(listOf(
                "a.md $h not ratified",
                form("Audited", audited, "a.md"),
                form("Ratified", after, "a.md $h at last"),
                form("Ratified", capitals, "a.md ${h.uppercase()}"),
                form("Ratified", bare, "a.md"),
            ), 1)

            val ratified = repo.commit("Ratified: a.md $h")
            marks(folder, "a.md").let {
                it.printed.first() shouldBe "a.md $h ratified ${ratified.take(12)} ${day(5)}"
                it.printed.size shouldBe 5
                it.exit shouldBe 0
            }
        }
    }

    test("a trailer of another path, however it is written, is no note for this one") {
        withRepo { repo, folder ->
            repo.write("a.md", text)
            repo.commit("Reopened: b.md for a reason", "Reopened: a.mdx", "Ratified: a.md.bak", "Ratified: b.md")
            marks(folder, "a.md") shouldBe Ran(listOf("a.md $h not ratified"), 1)
        }
    }

    // review-005 F3, S2.4 flag 7: a Reopened: value, whole and trimmed, is one path, blanks in it included. The note "more
    // than a path" stands for a target only when the value begins with its path and a blank and is no file of the project.
    test("F3: Reopened: kt/my design.md reopens that file, and is no note under the target kt/my") {
        withRepo { repo, folder ->
            repo.write("kt/my", text)
            repo.write("kt/my design.md", text)
            val ratified = repo.commit("Ratified: kt/my $h", "Ratified: kt/my design.md $h")
            val reopened = repo.commit("Reopened: kt/my design.md")
            marks(folder, "kt/my") shouldBe Ran(listOf("kt/my $h ratified ${ratified.take(12)} ${day(1)}"), 0)
            marks(folder, "kt/my design.md") shouldBe Ran(listOf("kt/my design.md $h reopened ${reopened.take(12)}"), 1)
        }
    }

    test("F3: a Reopened: of two files on one line is no file: still a note under the path it begins with, and reopens neither") {
        withRepo { repo, folder ->
            repo.write("a.md", text)
            repo.write("b.md", text)
            val ratified = repo.commit("Ratified: a.md $h", "Ratified: b.md $h")
            val both = repo.commit("Reopened: a.md b.md")
            marks(folder, "a.md", "b.md") shouldBe Ran(listOf(
                "a.md $h ratified ${ratified.take(12)} ${day(1)}",
                more("Reopened", both, "a.md b.md"),
                "b.md $h ratified ${ratified.take(12)} ${day(1)}",
            ), 0)
        }
    }

    test("--json: a note of level note, rule mark-form") {
        withRepo { repo, folder ->
            repo.write("a.md", text)
            val worded = repo.commit("Reopened: a.md because")
            marks(folder, "--json", "a.md").printed shouldBe listOf(
                """{"level":"fail","path":"a.md","rule":"marks","text":"$h not ratified"}""",
                """{"level":"note","path":"a.md","rule":"mark-form","text":"Reopened in ${worded.take(12)}: 'a.md because' is more than a path: it reopens nothing"}""",
            )
        }
    }
})
