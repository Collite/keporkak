package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Delivered
import kp.model.Message
import kp.model.Op
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.21 T3 — an exit's tail that fails before the push tells the TeamLead, and wakes it (D-241; contracts.md §2.2 "For
 * S4.21", Amendment 91). S4.20's worktree could not be removed at its exit; the stage stood at `merged` and nobody was told.
 * The seam: S3.5's fixture office started as the service starts ([Serviced]) — the real mailroom, seats, facts and
 * operations, S2.1's fake agent as every seat, S4.0's fake standing seats — its coder leaving a file of no commit in the
 * stage's worktree, so that `worktree.remove` fails at the exit as it fails on an office. The fake TeamLead does what its
 * persona says (`## exit`): on `T-93`'s nudge it asks Bora; on his ruling it sends `stage-exit` once more.
 */
class AnExitsTailThatFailsOnTheOfficeSpec : StringSpec({
    // [T-93 · the nudge delivered and its wake · the TeamLead's ruling-request · kp rule · stage-exit again · T-45]
    "the worktree's removal fails at the exit: the stage stays merged, T-93's nudge wakes the TeamLead, which asks Bora; the file gone and his ruling given, it sends stage-exit once more and the stage exits".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, markers, leaves = "notes.md"))).use { s ->
            s.start()
            s.until("the TeamLead's ruling-request about the exit delivered", seconds = 300) {
                s.messages().any { it.kind == "ruling-request" && it.from.value == "teamlead-1" && s.delivered(it) }
            }

            s.fold().stage(CARRIED) shouldBe "merged"
            val removal = s.lines().filterIsInstance<Op>().single { it.op == "worktree.remove" && it.phase == "failed" }
            removal.reason!! shouldContain "notes.md"
            val nudge = s.messages().single { it.kind == "nudge" && it.arg("rule") == "T-93" }
            (nudge.to.value to s.delivered(nudge)) shouldBe ("teamlead" to true)
            s.prompts("teamlead-1").any { "Mail ${nudge.id.value}: nudge" in it } shouldBe true
            val request = s.messages().single { it.kind == "ruling-request" && it.from.value == "teamlead-1" }
            (request.seq.toLong() > nudge.seq.toLong()) shouldBe true
            listOf(request.to.value, request.arg("citation")) shouldBe listOf("bora", "T-93")
            request.body!! shouldContain "worktree.remove failed"

            // Bora mends the cause with the service running, and answers the ticket.
            office.worktrees.resolve("toy-p0-s0.2").resolve("notes.md").deleteExisting()
            val ticket = s.fold().tickets.entries.single { it.value.item == request.id.value }.key
            s.kp("rule", ticket.toString(), "proceed", "removed", "the", "note", root = true).text shouldContain "delivered"

            s.until("the toy's stage exited", seconds = 300) { s.fold().stage(CARRIED) == "exited" }
            val exits = s.messages().filter { it.kind == "stage-exit" }
            exits.size shouldBe 2
            (exits.last().seq.toLong() > request.seq.toLong()) shouldBe true
            s.messages().filter { it.kind == "nudge" && it.to.value == "teamlead" }.mapNotNull { it.arg("rule") }.filter { it.startsWith("T-") } shouldBe listOf("T-36", "T-93", "T-45")
        }
    }
})

private fun Serviced.delivered(message: Message): Boolean = lines().any { it is Delivered && it.id == message.id.value }

/** Every prompt [seat]'s fake agent was given, in order. */
private fun Serviced.prompts(seat: String): List<String> =
    agents.received(seat).filter { (it["event"] as? JsonPrimitive)?.contentOrNull == "session/prompt" }.mapNotNull { (it["text"] as? JsonPrimitive)?.contentOrNull }

/** An argument of a message, as text. */
private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull
