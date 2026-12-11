package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.mailroom.Status
import kp.model.Delivered
import kp.model.Message
import kp.model.Op
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.deleteRecursively
import kotlin.io.path.writeText

/**
 * KP/P4/S4.21 T3 — a step of an exit's tail that fails before the push tells the TeamLead (D-241; contracts.md §2.2 "For
 * S4.21", Amendment 91). S4.20's exit stood at `merged` with no rule to answer a failed `worktree.remove`. The seam, as
 * [ThePushMendsItselfSpec]'s: an office in this process on the real rules, its performers the service's ([OfficeOnDisk]) —
 * the project checkout, the stage's worktree in the keporkak checkout — and a stage `merged` that the TeamLead's
 * `stage-exit` takes through its tail. What fails is what fails on an office: the worktree holds a file of no commit, or
 * `REGISTER.md` is a folder the register cannot be written over.
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class AnExitsTailThatFailsSpec : FreeSpec({
    /** A `stage-exit` of the office's stage. */
    fun exit() = """{"kind": "stage-exit", "stage": "$OFFICE_STAGE", "subject": "S3.3 exits", "args": {}}"""

    /** Each nudge on the log as `<to> <rule>: <its failed_guard>`, and whether it was delivered. */
    fun OfficeOnDisk.nudges(): List<String> {
        val lines = office.lines().map { it.entry }
        val delivered = lines.filterIsInstance<Delivered>().map { it.id }.toSet()
        return lines.filterIsInstance<Message>().filter { it.kind == "nudge" }.map { nudge ->
            fun arg(name: String) = (nudge.args?.get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
            "${nudge.to.value} ${arg("rule")}: ${arg("failed_guard")}${if (nudge.id.value in delivered) "" else " (not delivered)"}"
        }
    }

    /** The last record of [op] for [cause]. */
    fun OfficeOnDisk.record(cause: String, op: String): Op = office.lines().map { it.entry }.filterIsInstance<Op>().last { it.cause == cause && it.op == op }

    /** The stage's worktree, with a file of no commit in it: `worktree.remove` does not remove it (contracts.md §7). */
    fun OfficeOnDisk.aNoteOfNoCommit() = worktrees.resolve(OFFICE_WORKTREE).resolve("notes.md").apply { writeText("a note of no commit\n") }

    /** `REGISTER.md` a folder with a file in it: the register is not written over it. */
    fun OfficeOnDisk.aFolderForTheRegister() = project.resolve("REGISTER.md").createDirectories().also { it.resolve("kept").writeText("x\n") }

    val told = "teamlead T-93: the exit's tail failed before the push — the worktree's removal or REGISTER: the stage is not exited; ask Bora " +
        "with what the operation's record says, and send stage-exit once more when he has answered"

    "a worktree.remove that fails: the stage stays merged, the record keeps why, T-93 nudges the TeamLead; sent again with the file gone, it exits" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "merged"), worktree = true).use { office ->
            val note = office.aNoteOfNoCommit()

            val first = office.send("teamlead", exit())

            office.ops(first.id).filterNot { it.startsWith("seat.wake") }.map { it.substringBefore(" ") + " " + it.substringAfter(" ").substringBefore(" ") } shouldBe
                listOf("worktree.remove requested", "worktree.remove failed")
            office.record(first.id, "worktree.remove").reason!! shouldContain "notes.md"
            office.office.state.stage(OFFICE_STAGE) shouldBe "merged"
            office.nudges() shouldBe listOf(told)

            note.deleteExisting()
            val again = office.send("teamlead", exit())

            office.ops(again.id).last { it.startsWith("project.commit_push") } shouldBe "project.commit_push ok"
            office.office.state.stage(OFFICE_STAGE) shouldBe "exited"
            office.nudges().map { it.substringBefore(":") } shouldBe listOf("teamlead T-93", "teamlead T-45")
        }
    }

    "a register.rebuild that fails: the stage stays merged, the record keeps why, T-93 nudges the TeamLead; sent again with the folder gone, it exits" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "merged"), worktree = true).use { office ->
            val folder = office.aFolderForTheRegister()

            val first = office.send("teamlead", exit())

            office.ops(first.id).filterNot { it.startsWith("seat.wake") }.map { it.substringBefore(" ") + " " + it.substringAfter(" ").substringBefore(" ") } shouldBe
                listOf("worktree.remove requested", "worktree.remove ok", "register.rebuild requested", "register.rebuild failed")
            office.record(first.id, "register.rebuild").reason!! shouldContain "build-register.py failed"
            office.office.state.stage(OFFICE_STAGE) shouldBe "merged"
            office.nudges() shouldBe listOf(told)

            folder.deleteRecursively()
            val again = office.send("teamlead", exit())

            office.ops(again.id).last { it.startsWith("project.commit_push") } shouldBe "project.commit_push ok"
            office.office.state.stage(OFFICE_STAGE) shouldBe "exited"
            office.nudges().map { it.substringBefore(":") } shouldBe listOf("teamlead T-93", "teamlead T-45")
        }
    }

    "a tail that fails at three exits keeps the stage merged, T-93 each time; a fourth stage-exit is refused by its cap, as before" {
        OfficeOnDisk(mapOf(OFFICE_STAGE to "merged"), worktree = true).use { office ->
            office.aNoteOfNoCommit()

            repeat(3) { office.send("teamlead", exit()).status shouldBe Status.DELIVERED }
            val fourth = office.send("teamlead", exit())

            fourth should refusedBy("stage-exit", "max_fires: 3, window: stage")
            office.office.state.stage(OFFICE_STAGE) shouldBe "merged"
            office.nudges().map { it.substringBefore(":") } shouldBe List(3) { "teamlead T-93" }
            office.office.lines().map { it.entry }.filterIsInstance<Op>().count { it.op == "worktree.remove" && it.phase == "failed" } shouldBe 3
        }
    }
})
