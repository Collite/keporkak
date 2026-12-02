package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.jsonPrimitive
import kp.model.Delivered
import kp.model.Op

private const val RETIRE = """{"kind": "retire", "stage": "$STAGE", "args": {"seat": "coder-1"}}"""
private const val KILL = """{"kind": "kill", "stage": "$STAGE", "args": {"seat": "coder-1"}}"""

/**
 * KP/P3/S3.16 T1 — a delivery wakes no seat its own judgement ends (contracts.md §4.4, Amendment 51). Bora reads these,
 * with the rest of the stage's T1 in kp-daemon (`carried/TheCarriedStageEndsCleanSpec`). The seam: the real mailroom and
 * robots on H-1′'s stage, building, with S1.3's fake seats — every seat idle, so every seat a message is delivered to is
 * woken unless its judgement ends it. A `retire` and a `kill` go to coder-1 and copy the TeamLead (`message-kinds.yaml`).
 */
class ADeliveryWakesNoSeatItEndsSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    // [Mailroom.settle · SEAT-11, the `delivered` record, `seat.wake` requested, the unread mail]
    "a retire to an idle seat requests no wake of it and names it in no woke; the TeamLead it copies quietly is not woken either (S4.8); the retire stays unread" {
        // coder-1 idle, and a slot of the office over its limit: the Pool Manager may retire it.
        val office = Office(seed = "building", robots = true, seatStates = mapOf("coder-1" to "idle"))
        office.facts.set("budget.slots_over", mapOf("office" to 1))

        val retire = office.send("pool", RETIRE)

        retire.status shouldBe Status.DELIVERED
        office.requested(retire.id) shouldBe listOf("seat.retire coder-1")
        office.woke(retire.id) shouldBe emptyList()
        office.seats.woken shouldBe emptyList()
        office.mailroom.state.unread("coder-1") shouldBe listOf(retire.id)
        office.mailroom.state.unread("teamlead") shouldBe listOf(retire.id)
    }

    // [Mailroom.settle · SEAT-29, the `delivered` record, `seat.wake` requested, the unread mail]
    "a kill requests no wake of the seat it kills and names it in no woke; the TeamLead it copies quietly is not woken either (S4.8); the kill stays unread" {
        // coder-1 silent past the watchdog, with no tool call open: the Pool Manager may kill it.
        val office = Office(seed = "building", robots = true)
        office.facts.set("seat.silent_for", mapOf("coder-1" to "6m"))

        val kill = office.send("pool", KILL)

        kill.status shouldBe Status.DELIVERED
        office.requested(kill.id) shouldBe listOf("seat.kill coder-1")
        office.woke(kill.id) shouldBe emptyList()
        office.seats.woken shouldBe emptyList()
        office.mailroom.state.unread("coder-1") shouldBe listOf(kill.id)
        office.mailroom.state.unread("teamlead") shouldBe listOf(kill.id)
    }
})

/** The operations a message's judgement requested, in order, each with the seat it names. */
private fun Office.requested(cause: String): List<String> = readBack().lines.filterIsInstance<Op>()
    .filter { it.cause == cause && it.phase == "requested" }.map { "${it.op} ${it.with?.get("seat")?.jsonPrimitive?.content}" }

/** The seats the `delivered` record of [id] says the delivery woke. */
private fun Office.woke(id: String): List<String> = readBack().lines.filterIsInstance<Delivered>().single { it.id == id }.woke.orEmpty()
