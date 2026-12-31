package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.engine.Datum
import kp.engine.FactRef
import kp.model.BudgetRecord

/**
 * KP/P5/S5.5 T9 (D-417) — a turn's end, the fact `seat.usage` of the window `turn` the daemon records, is booked in its judgement: one
 * unit, the turn, and its tokens as the fact counts them; where the driver passed no usage on it counts zero, and the turn is
 * booked. Counted and shown, never a ground to refuse. The seam: the mailroom's `recorded`, as the seats' service calls it.
 */
class ATurnsTokensAreBookedSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    fun turn(seat: String, tokens: Datum) = FactRef("seat.usage", mapOf("seat" to Datum.Text(seat), "window" to Datum.Text("turn"))) to tokens

    "a coder's turn is booked to its stage's turns: one turn, its tokens; a second adds to them" {
        val office = Office()

        turn("coder-1", Datum.of(1200L)).let { (fact, value) -> office.mailroom.recorded(fact, value, STAGE, "turn ended") }
        turn("coder-1", Datum.of(800L)).let { (fact, value) -> office.mailroom.recorded(fact, value, STAGE, "turn ended") }

        office.readBack().records<BudgetRecord>().map { listOf(it.budget, it.subject, it.spent, it.tokens, it.ceiling, it.left) } shouldBe listOf(
            listOf("turns", STAGE, 1L, 1200L, null, null), listOf("turns", STAGE, 1L, 800L, null, null),
        )
        office.mailroom.state.budgets.getValue("turns" to STAGE).tokens shouldBe 2000L
    }

    "a turn the driver passed no usage on counts nothing — zero, as the driver weighs no part — and is booked as a turn" {
        val office = Office()

        turn("coder-1", Datum.of(0L)).let { (fact, value) -> office.mailroom.recorded(fact, value, STAGE, "turn ended, no usage reported") }

        office.readBack().records<BudgetRecord>().single().let { listOf(it.budget, it.spent, it.tokens) } shouldBe listOf("turns", 1L, 0L)
    }
})
