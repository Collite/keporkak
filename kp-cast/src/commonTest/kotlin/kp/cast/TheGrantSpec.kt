package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import okio.Path

/**
 * `grant` (KT-a S2.2 T2; kt/contracts.md §7, §8; the list's flags 3 to 5): the effort's grants file gains the line — made
 * with `form` and `effort` when it is not there, appended as text when it is — and one commit holds that file and the
 * trailer `Granted: <effort> <resource>`, nothing else that was staged. And [held], what `gate` will ask (S2.3): the
 * line and a counted trailer, both.
 */
class TheGrantSpec : FunSpec({
    val line = "  - {resource: project-repo, date: ${Writes.TODAY}}"

    fun read(folder: Path, path: String) = disk.read(folder / "project" / path) { readUtf8() }

    test("the grants file made when absent: form, effort, the line; one commit, the file and the trailer") {
        withProject { repo, folder ->
            repo.write("kt/design.md", Writes.design)
            val before = repo.commit()
            val ran = command(folder, "grant", "KT-a", "project-repo")
            ran.exit shouldBe 0
            read(folder, "kt/grants.yaml") shouldBe "form: 1\neffort: KT-a\ngrants:\n$line\n"
            repo.written() shouldBe Written(before, "Granted: KT-a project-repo\n\nGranted: KT-a project-repo", listOf("kt/grants.yaml"), Repos.OWNER)
            ran.printed.last() shouldContain "the role project-owner"
            repo.git("status", "--porcelain=v1") shouldBe ""
        }
    }

    test("a line added when the file is there: what was written stays, its comments and order too; nothing else staged is in the commit") {
        withProject { repo, folder ->
            val kept = "# Bora's grants for KT-a.\nform: 1\neffort: KT-a   # the effort\ngrants:\n  - {resource: code-repo, date: 2026-12-20}  # read only\n"
            repo.write("kt/grants.yaml", kept)
            repo.write("kt/staged.md", "before\n")
            repo.commit()
            repo.write("kt/staged.md", "after\n")
            repo.git("add", "kt/staged.md")
            val index = repo.git("diff", "--cached")

            command(folder, "grant", "KT-a", "project-repo").exit shouldBe 0
            read(folder, "kt/grants.yaml") shouldBe "$kept$line\n"
            repo.written().changed shouldBe listOf("kt/grants.yaml")
            repo.written().message shouldBe "Granted: KT-a project-repo\n\nGranted: KT-a project-repo"
            repo.git("diff", "--cached") shouldBe index
            repo.git("status", "--porcelain=v1").lines().filter { it.isNotEmpty() } shouldContainExactly listOf("M  kt/staged.md")
        }
    }

    /** `grant` [arguments] refused in a repository [setup] built: exit 1, its cause holding [cause], nothing changed. */
    fun refused(cause: String, vararg arguments: String, setup: (Repo, Path) -> Unit = { _, _ -> }) = withProject { repo, folder ->
        repo.write("kt/design.md", Writes.design)
        repo.commit()
        setup(repo, folder)
        val ran = repo.unchangedBy { command(folder, "grant", *arguments) }
        ran.exit shouldBe 1
        ran.printed.single() shouldStartWith "grant: refused: "
        ran.printed.single() shouldContain cause
    }

    test("refused: a resource not in the cast") {
        refused("no resource 'nowhere-repo'", "KT-a", "nowhere-repo")
    }

    test("refused: an effort with no folder") {
        refused("no folder ab/", "AB-1", "project-repo")
    }

    test("refused: a grant already held, its line and its counted trailer") {
        refused("already held", "KT-a", "project-repo") { _, folder -> command(folder, "grant", "KT-a", "project-repo").exit shouldBe 0 }
    }

    test("refused: a grants file with changes not committed, or of another effort") {
        refused("not committed", "KT-a", "project-repo") { repo, _ ->
            repo.write("kt/grants.yaml", "form: 1\neffort: KT-a\ngrants: []\n")
            repo.commit()
            repo.write("kt/grants.yaml", "form: 1\neffort: KT-a\ngrants:\n  - {resource: code-repo, date: 2026-12-20}\n")
        }
        refused("effort", "KT-a", "project-repo") { repo, _ ->
            repo.write("kt/grants.yaml", "form: 1\neffort: KT-b\ngrants:\n  - {resource: code-repo, date: 2026-12-20}\n")
            repo.commit()
        }
    }

    test("no identity in git: exit 2, nothing written — the new grants file neither") {
        withProject { repo, folder ->
            repo.write("kt/design.md", Writes.design)
            repo.commit()
            repo.git("config", "--unset", "user.email")
            repo.unchangedBy { command(folder, "grant", "KT-a", "project-repo") }.exit shouldBe 2
        }
    }

    test("held: the line and a counted trailer; a line without its trailer, a trailer without its line, an uncounted one — not held") {
        withProject { repo, folder ->
            val cast = readCast(disk, folder / "cast").cast
            fun held(file: String?): Boolean =
                held("KT-a", "project-repo", file?.let(::readGrants), readHistory("${repo.folder}", Writes.runner()), cast)
            val granted = "form: 1\neffort: KT-a\ngrants:\n$line\n"
            val other = "form: 1\neffort: KT-a\ngrants:\n  - {resource: code-repo, date: 2026-12-20}\n"

            repo.write("kt/grants.yaml", granted)
            repo.commit()
            held(granted) shouldBe false

            repo.commit("Granted: KT-a project-repo", email = Repos.OTHER)
            held(granted) shouldBe false

            repo.commit("Granted: KT-a project-repo")
            held(granted) shouldBe true
            held(other) shouldBe false
            held(null) shouldBe false
            held("KT-b", "project-repo", readGrants(granted.replace("KT-a", "KT-b")), readHistory("${repo.folder}", Writes.runner()), cast) shouldBe false
        }
    }
})
