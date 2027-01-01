package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.should
import kp.model.Held

/**
 * KP/P5/S5.5 T11 (D-460; contracts.md §6 "For S5.5", Amendment 131) — a message refused at a spent cap names the budget the cap is and
 * its owner in the refusal's words, and its `refused` record names them; it writes no hold. It is counted on that budget's line.
 * The seam: the mailroom, on master's rules, its log read back.
 */
class ARefusalAtASpentCapNamesItsBudgetSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    val report = """{"kind": "status-report", "subject": "where I stand", "args": {"doing_now": "in review", "after_approval": "the exit"}}"""

    "the TeamLead's seventh status report of a day is refused naming the budget status_reports and its owner, the Admin — no hold, one count" {
        val office = Office()
        repeat(6) { office.send("teamlead", report) }

        val refused = office.send("teamlead", report)

        refused should refusedBy("status-report", "max_fires: {gauge: status_reports} = 6, bora (preset), window: day — the budget status_reports of teamlead is spent; it is bora's")
        val record = office.readBack().lines.filterIsInstance<kp.model.Record>().single { it.event == "refused" }
        record.json["budget"].toString() shouldBe """{"budget":"status_reports","subject":"teamlead","owner":"bora"}"""
        office.readBack().records<Held>() shouldBe emptyList()
        office.mailroom.state.budgetRefusals shouldBe mapOf(("status_reports" to "teamlead") to 1L)
    }
})
