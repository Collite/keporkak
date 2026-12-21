package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.engine.Datum
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.34 T6 — a list may begin with front matter (contracts.md §2.2 "For S4.34", Amendment 121; KT's lists). The title is the
 * first line of the head that begins `# ` ([listTitle]): `worktree.create` and the board read the repository and `(PR: <branch>)`
 * from it, not from line 1. The seam: the daemon's performers on an office on disk ([OfficeOnDisk]), its stage's list as a case
 * rewrites it; and [listTitle] itself, which the board reads the branch with.
 */
class AListsTitleSpec : StringSpec({
    "a list that opens with a --- block gets its worktree: the repository and the branch read from its title" {
        Titled(FRONT).use { t ->
            val made = t.create() as OperationResult.Ok
            (made.result as Datum.Fields).fields.filterKeys { it in setOf("repository", "branch") } shouldBe
                mapOf("repository" to Datum.Text("keporkak"), "branch" to Datum.Text(OFFICE_BRANCH))
        }
    }

    "a list without one as before" {
        Titled("").use { t -> (t.create() as OperationResult.Ok).result.let { (it as Datum.Fields).fields["branch"] } shouldBe Datum.Text(OFFICE_BRANCH) }
    }

    "a head with no title line is missing, with the file named; nothing is made" {
        Titled(FRONT, title = false).use { t ->
            val failed = t.create() as OperationResult.Failed
            failed.reason shouldContain "tasks-p3-s3.3-operations-on-the-office.md has no title: no line of its head begins '# '"
            t.disk.worktrees.toFile().list().orEmpty().toList() shouldBe emptyList()
        }
    }

    "the title is the first `# ` line of the head — front matter before it, none past the first section" {
        listTitle(listOf("---", "effort: KT", "---", "# KT-keporkak-P0 · S0.1 — a (PR: feat/a)", "rolls: none")) shouldBe IndexedValue(3, "# KT-keporkak-P0 · S0.1 — a (PR: feat/a)")
        listTitle(listOf("# KP-keporkak-P4 · S4.34 (PR: feat/b)", "## Scope fence")) shouldBe IndexedValue(0, "# KP-keporkak-P4 · S4.34 (PR: feat/b)")
        listTitle(listOf("---", "---", "rolls: none", "## Tasks", "# under a section")) shouldBe null
    }
})

private const val FRONT = "---\neffort: KP\ncut: 2026-12-21\n---\n"

/** The office on disk, its stage `assigned`, its list beginning with [front] and — unless not [title] — its title line after it. */
private class Titled(front: String, title: Boolean = true) : AutoCloseable {
    val disk = OfficeOnDisk(mapOf(OFFICE_STAGE to "assigned"))

    init {
        val list = disk.project.resolve("tasks-p3-s3.3-operations-on-the-office.md")
        val text = list.readText()
        check(text.startsWith("# KP-keporkak-P3")) { "the fixture's list does not begin with its title" }
        list.writeText(front + if (title) text else text.removePrefix("# "))
    }

    fun create(): OperationResult {
        val answered = CompletableFuture<OperationResult>()
        disk.operations.perform(OperationRequest("worktree.create", "m-panda-000001", Datum.Fields(mapOf("stage" to Datum.Text(OFFICE_STAGE))))) { answered.complete(it) }
        return answered.get(60, TimeUnit.SECONDS)
    }

    override fun close() = disk.close()
}
