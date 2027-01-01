package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.model.Delivered
import kp.model.Fact
import kp.model.Message

/**
 * KP/P5/S5.5 T5 (D-416; contracts.md §4 "For S5.5", Amendment 131) — the light's trigger is fired once, when the light turns on, and
 * the rules answer it: POOL-25 tells the budget's owner, in the name of the seat whose budget it is; the Admin's own light is a line
 * of his inbox with the line to type. A judgement after it, the light still on, fires nothing: an owner is not woken all day.
 * The seam: the mailroom with its robots, on master's rules, its log read back.
 */
class TheLightIsToldOnceSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    val report = """{"kind": "status-report", "subject": "where I stand", "args": {"doing_now": "in review", "after_approval": "the exit"}}"""

    "the TeamLead's fifth status report of a day turns its light on: one budget.lit, one budget-light to the Admin with the line to type — the sixth, none" {
        val office = Office(robots = true)

        repeat(6) { office.send("teamlead", report) }

        val log = office.readBack()
        log.records<Fact>().filter { it.fact == "budget.lit" }.size shouldBe 1
        val told = log.lines.filterIsInstance<Message>().filter { it.kind == "budget-light" }
        told.size shouldBe 1
        val light = told.single()
        listOf(light.from.value, light.to.value, light.by) shouldBe listOf("pool", "bora", "robot:POOL-25")
        light.plainArgs shouldBe mapOf("budget" to "status_reports", "subject" to "teamlead", "left" to 1.toBigDecimal(), "ceiling" to 6.toBigDecimal(),
            "type" to "sudo kp budget status_reports +1 teamlead")
        log.records<Delivered>().single { it.id == light.id.value }.to shouldBe listOf("bora")
    }
})
