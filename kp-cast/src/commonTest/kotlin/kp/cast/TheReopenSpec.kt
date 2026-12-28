package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith

/**
 * `reopen` (KT-a S2.2 T2; kt/contracts.md §5, §8; the list's flag 2): files only, each tracked; its text is not judged.
 * One commit, one `Reopened: <path>` trailer per path, no file changed.
 */
class TheReopenSpec : FunSpec({
    val design = Writes.design
    val h = hashOf(design)

    test("one commit, one trailer a path; marks reads reopened whatever the text; a ratify after it reads ratified again") {
        withProject { repo, folder ->
            repo.write("kt/design.md", design)
            repo.write("kt/notes.md", "# Notes, no artefact\n")
            repo.commit()
            command(folder, "ratify", "kt/design.md").exit shouldBe 0
            val ratified = repo.git("rev-parse", "HEAD").trim()

            val ran = command(folder, "reopen", "kt/design.md", "kt/notes.md")
            ran.exit shouldBe 0
            val reopened = repo.git("rev-parse", "HEAD").trim()
            repo.written() shouldBe Written(ratified, "Reopened: 2 path(s)\n\nReopened: kt/design.md\nReopened: kt/notes.md", emptyList(), Repos.OWNER)
            ran.printed.last() shouldContain "kp-cast marks"
            command(folder, "marks", "kt/design.md") shouldBe Ran(listOf("kt/design.md $h reopened ${reopened.take(12)}"), 1)
            command(folder, "marks", "kt/design.md#frame").printed.single() shouldBe "kt/design.md#frame ${hashOf(design, "frame")} reopened ${reopened.take(12)}"

            // Whatever the text: a change not committed is reopened all the same.
            repo.write("kt/design.md", "$design\nA change.\n")
            command(folder, "reopen", "kt/design.md").exit shouldBe 0
            repo.write("kt/design.md", design)

            command(folder, "ratify", "kt/design.md").exit shouldBe 0
            val again = repo.git("rev-parse", "HEAD").trim()
            command(folder, "marks", "kt/design.md").printed.single() shouldStartWith "kt/design.md $h ratified ${again.take(12)}"
        }
    }

    test("a section given is exit 2, nothing written: a Reopened: names a file and reopens each of its sections") {
        withProject { repo, folder ->
            repo.write("kt/design.md", design)
            repo.commit()
            val ran = repo.unchangedBy { command(folder, "reopen", "kt/design.md", "kt/design.md#frame") }
            ran.exit shouldBe 2
            ran.errors.single() shouldContain "kt/design.md#frame"
        }
    }

    test("a path not tracked is refused, nothing written; so is one outside the project") {
        withProject { repo, folder ->
            repo.write("kt/design.md", design)
            repo.commit()
            repo.write("kt/new.md", design)
            repo.unchangedBy { command(folder, "reopen", "kt/design.md", "kt/new.md") }.let {
                it.exit shouldBe 1
                it.printed.single() shouldStartWith "kt/new.md: refused: "
                it.printed.single() shouldContain "not tracked"
            }
            repo.unchangedBy { command(folder, "reopen", "../cast/markers.yaml") }.exit shouldBe 1
        }
    }

    test("no identity in git: exit 2, nothing written") {
        withProject { repo, folder ->
            repo.write("kt/design.md", design)
            repo.commit()
            repo.git("config", "--unset", "user.email")
            repo.unchangedBy { command(folder, "reopen", "kt/design.md") }.exit shouldBe 2
        }
    }
})
