package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.model.Held
import kp.model.Op
import kp.model.Record
import kp.model.plain
import kp.model.Released
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P5/S5.7 T1, T3 — a `tell` has a reply and a deadline (contracts.md §4 "For S5.7", Amendment 134; D-426): the seat's `tell-answer`, in
 * reply to it, is a message to the Admin — no ticket, told to him (`notify.bora`, its item the answer) — and closes the tell's wait. No
 * answer by the deadline is a hold of the Admin's on the tell's thread (FLAG_THREAD-09, S5.6's effect `hold`), released by the seat's
 * answer (FLAG_THREAD-11) or by his ruling `done` (FLAG_THREAD-03). The walker plays no expiry: this is where the deadline passes.
 */
class ATellHasAnAnswerSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }
    fun Office.tell(): Answer = bora("""{"kind": "tell", "to": "coder-1", "subject": "a word", "args": {"seat": "coder-1"}, "body": "where are you?"}""")
    fun Office.answer(re: String): Answer = send("coder-1", """{"kind": "tell-answer", "re": "$re", "subject": "an answer", "body": "at T4, the specs are red\nI mend them next"}""")
    fun Office.waits(): List<String> = mailroom.open("coder-1")
    fun Office.delivered(id: String): Record = readBack().lines.filterIsInstance<Record>().single { it.event == "delivered" && it.plain()["id"] == id }

    "a tell waits two hours for its answer; the seat's answer is told to the Admin, no ticket, and ends the wait" {
        val office = Office(walk = "H-2-prime")
        val tell = office.tell()
        tell.status shouldBe Status.DELIVERED
        office.delivered(tell.id).plain()["deadline"] shouldBe office.clock.now().plusSeconds(2 * 3600).toString()
        office.waits() shouldBe listOf(tell.id)

        office.clock.advance(10.minutes)
        val answer = office.answer(tell.id)

        answer.status shouldBe Status.DELIVERED
        answer.transition shouldBe "FLAG_THREAD-10"
        office.delivered(answer.id).plain()["ticket"] shouldBe null
        office.readBack().lines.filterIsInstance<Op>().filter { it.op == "notify.bora" && it.phase == "requested" }.map { it.cause } shouldBe listOf("#${answer.id}")
        office.waits() shouldBe emptyList()
        office.clock.advance(3.hours)
        office.mailroom.tick()
        office.readBack().records<Held>() shouldBe emptyList()
    }

    "no answer by the deadline is a hold of the Admin's on the tell's thread; the seat's answer after it releases the hold" {
        val office = Office(walk = "H-2-prime")
        val tell = office.tell()
        office.clock.advance(2.hours)
        office.mailroom.tick()

        val held = office.readBack().records<Held>().single()
        listOf(held.id, held.by, held.source, held.owner, held.what) shouldBe
            listOf(tell.id, "FLAG_THREAD-09", "effect", "bora", "the answer of coder-1 to the Admin's tell")

        val answer = office.answer(tell.id)

        answer.transition shouldBe "FLAG_THREAD-11"
        val released = office.readBack().records<Released>().single()
        listOf(released.held, released.solved) shouldBe listOf(held.seq.toLong(), "coder-1")
        office.mailroom.state.holds shouldBe emptyMap()
    }

    "no answer by the deadline: the Admin's ruling done releases the hold, the seat's answer left unsaid" {
        val office = Office(walk = "H-2-prime")
        val tell = office.tell()
        office.clock.advance(2.hours)
        office.mailroom.tick()
        val held = office.readBack().records<Held>().single()

        office.bora("""{"kind": "ruling", "re": "${tell.id}", "subject": "done", "args": {"outcome": "done"}}""").status shouldBe Status.DELIVERED

        val released = office.readBack().records<Released>().single()
        listOf(released.held, released.solved) shouldBe listOf(held.seq.toLong(), "bora")
        office.mailroom.state.holds shouldBe emptyMap()
        // His ruling goes back to him (`to: {re: from}`): read as it is delivered, told to nobody — no ticket, no notify.bora (§2.2).
        office.mailroom.state.unread("bora") shouldBe emptyList()
    }
})
