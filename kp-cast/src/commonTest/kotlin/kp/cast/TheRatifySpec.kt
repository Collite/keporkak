package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import okio.Path

/**
 * `ratify` (KT-a S2.2 T1; kt/contracts.md §5, §8; the list's flags 1, 4, 5 and 8): each case builds a repository in its
 * temporary folder with real `git`. A ratification is one new commit, empty of file changes, whose message is its subject
 * and one `Ratified: <path[#id]> <hash>` trailer per target; a refusal is exit 1, each cause named, and nothing changed.
 */
class TheRatifySpec : FunSpec({
    val design = Writes.design
    val h = hashOf(design)

    fun marks(folder: Path, vararg targets: String) = command(folder, "marks", *targets)

    test("a tracked, committed artefact is ratified: one new commit, no file changed, the one trailer; marks then reads ratified") {
        withProject { repo, folder ->
            repo.write("kt/design.md", design)
            val before = repo.commit()
            val ran = command(folder, "ratify", "kt/design.md")
            ran.exit shouldBe 0
            val head = repo.git("rev-parse", "HEAD").trim()
            repo.written() shouldBe Written(before, "Ratified: 1 path(s)\n\nRatified: kt/design.md $h", emptyList(), Repos.OWNER)
            ran.printed.first() shouldBe "Ratified: kt/design.md $h — written in ${head.take(12)}"
            ran.printed.last() shouldContain "kp-cast marks"
            val day = repo.git("log", "-1", "--format=%as").trim()
            marks(folder, "kt/design.md") shouldBe Ran(listOf("kt/design.md $h ratified ${head.take(12)} $day"), 0)
        }
    }

    test("several targets, a file and a section among them: one commit, the trailers in the order given") {
        withProject { repo, folder ->
            repo.write("kt/design.md", design)
            repo.write("kt/other.md", design.replace("A frame.", "Another frame."))
            val before = repo.commit()
            val other = hashOf(design.replace("A frame.", "Another frame."))
            command(folder, "ratify", "kt/other.md", "kt/design.md#frame", "./kt/design.md").exit shouldBe 0
            repo.written() shouldBe Written(
                before,
                "Ratified: 3 path(s)\n\nRatified: kt/other.md $other\nRatified: kt/design.md#frame ${hashOf(design, "frame")}\nRatified: kt/design.md $h",
                emptyList(),
                Repos.OWNER,
            )
            marks(folder, "kt/design.md#frame", "kt/design.md", "kt/other.md").exit shouldBe 0
        }
    }

    /** A repository with `kt/design.md` committed, then [change]d; `ratify` [target] is refused, its cause holding [cause], nothing changed. */
    fun refused(target: String, cause: String, change: (Repo) -> Unit) = withProject { repo, folder ->
        repo.write("kt/design.md", design)
        repo.commit()
        change(repo)
        val ran = repo.unchangedBy { command(folder, "ratify", target) }
        ran.exit shouldBe 1
        ran.printed.single() shouldStartWith "$target: refused: "
        ran.printed.single() shouldContain cause
    }

    test("refused: a path that is not tracked") {
        refused("kt/new.md", "not tracked") { it.write("kt/new.md", design) }
    }

    test("refused: a path with a staged change") {
        refused("kt/design.md", "staged, not committed") { repo ->
            repo.write("kt/design.md", "$design\nMore.\n")
            repo.git("add", "kt/design.md")
        }
    }

    test("refused: a path with a change not staged") {
        refused("kt/design.md", "not staged") { it.write("kt/design.md", "$design\nMore.\n") }
    }

    test("refused: a path deleted from the working folder, and one whose mode changed, staged or not") {
        refused("kt/design.md", "not committed") { disk.delete(it.folder / "kt/design.md") }
        refused("kt/design.md", "staged, not committed") { it.git("update-index", "--chmod=+x", "kt/design.md") }
        refused("kt/design.md", "not staged") { repo ->
            runProgram(Call("chmod", listOf("+x", "kt/design.md"), "${repo.folder}")).exit shouldBe 0
        }
    }

    test("refused: an artefact artefact-check fails") {
        refused("kt/plan.md", "artefact-check") { repo ->
            repo.write("kt/plan.md", "---\ntype: plan\n---\n# A plan with no fields\n")
            repo.commit()
        }
    }

    test("refused: a file with no front matter is no artefact, and a mark needs a type") {
        refused("kt/notes.md", "no artefact") { repo ->
            repo.write("kt/notes.md", "# Notes\nNo front matter.\n")
            repo.commit()
        }
    }

    test("refused: a section that is not there, and one that is there twice") {
        refused("kt/design.md#nowhere", "{#nowhere}") {}
        refused("kt/twice.md#frame", "2 times") { repo ->
            repo.write("kt/twice.md", design + "\n## Again {#frame}\nAgain.\n")
            repo.commit()
        }
    }

    // review-005 F2, S2.4 flag 6: a target git's index holds as a symbolic link (mode 120000) is refused, by the index, never
    // by following the link — git's blob is the name of what it points at, not the text a read through it would hash.
    fun link(repo: Repo) {
        runProgram(Call("ln", listOf("-s", "design.md", "kt/link.md"), "${repo.folder}")).exit shouldBe 0
        repo.commit()
    }

    test("refused: a target that is a symbolic link in git's index, though it points at an artefact") {
        refused("kt/link.md", "symbolic link") { link(it) }
    }

    test("a symbolic link among three targets refuses all three: only its cause is named, nothing is written") {
        withProject { repo, folder ->
            repo.write("kt/design.md", design)
            repo.write("kt/other.md", design)
            repo.commit()
            link(repo)
            val ran = repo.unchangedBy { command(folder, "ratify", "kt/design.md", "kt/link.md", "kt/other.md") }
            ran.exit shouldBe 1
            ran.printed.single() shouldStartWith "kt/link.md: refused: "
            ran.printed.single() shouldContain "symbolic link"
        }
    }

    test("one bad target among three refuses all three: only its cause is named, nothing is written") {
        withProject { repo, folder ->
            repo.write("kt/design.md", design)
            repo.write("kt/other.md", design)
            repo.commit()
            repo.write("kt/other.md", "$design\nChanged.\n")
            val ran = repo.unchangedBy { command(folder, "ratify", "kt/design.md", "kt/other.md", "kt/design.md#frame") }
            ran.exit shouldBe 1
            ran.printed.single() shouldStartWith "kt/other.md: refused: "
        }
    }

    test("another file staged before: still staged afterwards, and not in the commit") {
        withProject { repo, folder ->
            repo.write("kt/design.md", design)
            repo.write("kt/staged.md", "before\n")
            repo.commit()
            repo.write("kt/staged.md", "after\n")
            repo.git("add", "kt/staged.md")
            val index = repo.git("diff", "--cached")
            command(folder, "ratify", "kt/design.md").exit shouldBe 0
            repo.written().changed shouldBe emptyList()
            repo.git("diff", "--cached") shouldBe index
            repo.git("status", "--porcelain=v1").lines().filter { it.isNotEmpty() } shouldContainExactly listOf("M  kt/staged.md")
        }
    }

    test("no identity in git: exit 2 with git's line, nothing written") {
        withProject { repo, folder ->
            repo.write("kt/design.md", design)
            repo.commit()
            repo.git("config", "--unset", "user.email")
            repo.git("config", "--unset", "user.name")
            val ran = repo.unchangedBy { command(folder, "ratify", "kt/design.md") }
            ran.exit shouldBe 2
            ran.errors.single() shouldContain "fatal:"

            // An e-mail git would take from $EMAIL, outside its configuration, is not taken: no identity is guessed (flag 4).
            val email = Runner { call ->
                if (call.program == "git") runProgram(Call("/usr/bin/env", Writes.environment() + "EMAIL=${Repos.OTHER}" + "git" + call.arguments, call.folder)) else runProgram(call)
            }
            repo.unchangedBy { command(folder, "ratify", "kt/design.md", runner = email) }.exit shouldBe 2
        }
    }

    test("a project that is not the root of a work tree is refused: nothing is written in the repository above it") {
        withProject { repo, folder ->
            repo.write("kt/design.md", design)
            repo.commit()
            val ran = repo.unchangedBy {
                entry(listOf("ratify", "--cast", "$folder/cast", "--project", "$folder/project/kt", "design.md"), disk, { null }, Writes.runner()) { Writes.TODAY }
            }
            ran.exit shouldBe 2
            ran.errors.single() shouldContain "not the root of a work tree"
        }
    }
})
