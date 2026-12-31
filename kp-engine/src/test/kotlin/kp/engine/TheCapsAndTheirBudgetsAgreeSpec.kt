package kp.engine

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * KP/P5/S5.5 T4 (D-407, D-415; contracts.md §4 "For S5.5", Amendment 131) — the first set's caps are also budgets, and the two
 * counts of one thing agree at every judgement. The seam: a walk of `rules/walks/`, played by the Python walker and by the engine's
 * harness, which writes the `budget` records each decision carries and checks after every step that each budget said of a cap has
 * left what its cap leaves ([engineBudgets]). Each walk goes through the point where the two could differ: the window that turns
 * at the company's midnight, the ceiling that moves with a grant and a ruling, the refusal at the spent cap. Its red: a rule set
 * whose kind no longer spends the budget — the cap counts, the budget does not, and the harness names the step.
 */
class TheCapsAndTheirBudgetsAgreeSpec : StringSpec({
    val stage = "WALK/P1/S1.1"

    "a stage's fix rounds: two spent, a third given by the Principal's grant, a fourth added by the Admin — at every step as the cap" {
        val walk = "a-stages-fix-rounds-are-a-budget-that-agrees-with-its-cap"
        engineTrace(walk) shouldBe walkerTrace(walk)
        val left = engineBudgets(walk).map { it["fix_rounds" to stage] }
        // verdict, repair, re-verdict, repair, grant_pending, grant, repair, ruling_pending, ruling, repair
        left shouldBe listOf(1L, 1L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L)
        engineBudgets(walk).last()["grants" to stage] shouldBe 0L
    }

    "a seat's status reports of a day: six spent, the seventh refused by the cap, the eighth after the company's midnight a new day's" {
        val walk = "a-days-status-reports-turn-at-the-companys-midnight"
        engineTrace(walk) shouldBe walkerTrace(walk)
        engineBudgets(walk).map { it["status_reports" to "teamlead-1"] } shouldBe listOf(5L, 4L, 3L, 2L, 1L, 0L, 0L, 5L)
    }

    "a stage's stops: two spent, the third refused by the cap" {
        val walk = "a-stages-stops-are-a-budget-that-agrees-with-its-cap"
        engineTrace(walk) shouldBe walkerTrace(walk)
        engineBudgets(walk).map { it["stops" to stage] } shouldBe listOf(1L, 1L, 0L, 0L, 0L)
    }

    "red: a kind whose delivery no longer spends its budget — the cap counts, the budget does not, and the harness names the step" {
        val unspent = ruleSet(Edit("rules/message-kinds.yaml", "    effects:  # S5.5: a stage's stops are a budget too (budgets.stops); it changes no outcome\n    - spend: stops\n", ""))
        shouldThrow<AssertionError> { engineTrace("a-stages-stops-are-a-budget-that-agrees-with-its-cap", unspent) }.message shouldContain
            "walk a-stages-stops-are-a-budget-that-agrees-with-its-cap step 1: budget stops of $stage has 2 left, its cap 1 — two counts of one thing differ"
    }

    "red: a transition that no longer spends the fix round it counts" {
        val unspent = ruleSet(Edit("rules/stage-lifecycle.yaml", "  - spend: fix_rounds  # S5.5: the budget the cap is; it changes no outcome\n", ""))
        shouldThrow<AssertionError> { engineTrace("a-stages-fix-rounds-are-a-budget-that-agrees-with-its-cap", unspent) }.message shouldContain
            "step 1: budget fix_rounds of $stage has 2 left, its cap 1"
    }
})
