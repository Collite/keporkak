package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.model.BudgetRecord
import io.kotest.matchers.should

/**
 * KP/P5/S5.5 T6 (D-415; contracts.md §4 "For S5.5", Amendment 131) — the effect that moves units, and the kind `top-up`, judged as any
 * message: its guard checks the sender's right — the Admin any budget, another one whose `tops_up` names its role — and what is left
 * of the budget it gives from. The effect moves the units and writes both records; units are moved, never made, but by the Admin.
 * A top-up of units the sender does not have is refused, and the refusal's observed facts say what is left.
 * The seam: the mailroom, on master's rules, its log read back.
 */
class ATopUpMovesUnitsSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    fun topUp(budget: String, units: Int) = """{"kind": "top-up", "subject": "top-up $budget", "stage": "$STAGE", "args": {"budget": "$budget", "units": $units}}"""

    "the Admin's signed top-up adds units from nothing of his: one record, the budget's ceiling and what is left raised" {
        val office = Office(seed = "building")

        office.bora(topUp("stops", 1)).status shouldBe Status.DELIVERED

        val record = office.readBack().records<BudgetRecord>().single()
        listOf(record.budget, record.subject, record.moved, record.with, record.ceiling, record.left) shouldBe listOf("stops", STAGE, 1L, null, 3L, 3L)
    }

    "the Principal's top-up of a stage's fix rounds gives from its grants: both records, the two budgets' sum as it was" {
        val office = Office(seed = "building")

        office.send("principal", topUp("fix_rounds", 1)).status shouldBe Status.DELIVERED

        val (given, added) = office.readBack().records<BudgetRecord>()
        listOf(given.budget, given.moved, given.with, given.ceiling, given.left) shouldBe listOf("grants", -1L, "fix_rounds" to STAGE, 0L, 0L)
        listOf(added.budget, added.moved, added.with, added.ceiling, added.left) shouldBe listOf("fix_rounds", 1L, "grants" to STAGE, 3L, 3L)
    }

    "a top-up of more units than the sender has left of the budget it gives from is refused, and the refusal says what is left" {
        val office = Office(seed = "building")

        val refused = office.send("principal", topUp("fix_rounds", 2))

        refused should refusedBy("top-up", "{any: [{signed: bora}, {fact: budget.giveable, budget: {arg: budget}, sender: {msg: from}, gte: {arg: units}}]}")
        val record = office.readBack().lines.filterIsInstance<kp.model.Record>().single { it.event == "refused" }
        record.json["observed"]!!.let { it as kotlinx.serialization.json.JsonObject }["budget.giveable(budget=fix_rounds, sender=principal)"].toString() shouldBe "1"
        office.readBack().records<BudgetRecord>() shouldBe emptyList()
    }

    "a sender the budget's tops_up does not name may not top it up; nor the Admin unsigned beyond what he has — nothing of his to give" {
        val office = Office(seed = "building")

        office.send("teamlead", topUp("stops", 1)) should refusedBy("top-up", "{fact: budget.may_top_up, budget: {arg: budget}, sender: {msg: from}}")
        office.bora(topUp("stops", 1), signed = false) should refusedBy("top-up", "{any: [{signed: bora}, {fact: budget.giveable, budget: {arg: budget}, sender: {msg: from}, gte: {arg: units}}]}")
        office.readBack().records<BudgetRecord>() shouldBe emptyList()
    }
})
