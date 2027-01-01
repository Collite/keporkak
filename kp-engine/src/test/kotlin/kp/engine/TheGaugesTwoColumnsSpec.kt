package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.8 T11 (D-457; contracts.md §4 "For S5.8", Amendment 132) — a budget rules where its gauge says so. For each gauge of the first
 * set that a cap reads, a walk in each column: the Admin adds one unit, and in Bora's column, where the budget decides, the next use
 * passes; in the careful column, where the cap decides, it is refused at the table's value. The seam: the walks of `rules/walks/`,
 * played by the Python walker and by the engine's harness, which checks at every judgement that what the gauge leaves is what its count
 * leaves. The wakes' three (stuck, retro_wakes, reaper_wakes) are robots' rules: the Python walker plays them, and `just hero` the retro's in Bora's column.
 * S5.5's walks, where the cap and the budget agree, still pass ([TheCapsAndTheirBudgetsAgreeSpec]).
 */
class TheGaugesTwoColumnsSpec : StringSpec({
    val stage = "WALK/P1/S1.1"
    fun both(gauge: String) = listOf("a-topped-up-$gauge-in-boras-column", "a-topped-up-$gauge-in-the-careful-column")

    "each walk of a gauge a cap reads passes through the engine as the walker plays it, in both columns" {
        for (walk in both("stop") + both("status-report") + both("fix-round")) engineTrace(walk) shouldBe walkerTrace(walk)
    }

    "stops: after the Admin's unit, the third is delivered in Bora's column and refused in the careful one" {
        val (bora, careful) = both("stop").map { engineTrace(it).last().refused }
        bora shouldBe false
        careful shouldBe true
        engineBudgets(both("stop").first()).map { it["stops" to stage] }.takeLast(2) shouldBe listOf(1L, 0L)
    }

    "status reports: after the Admin's unit, the seventh of a day is delivered in Bora's column and refused in the careful one" {
        val (bora, careful) = both("status-report").map { engineTrace(it).last().refused }
        bora shouldBe false
        careful shouldBe true
    }

    "fix rounds: after the Admin's unit, the third FIX FIRST opens a round by itself in Bora's column and asks for a grant in the careful one" {
        val (bora, careful) = both("fix-round").map { engineTrace(it).last().fired }
        bora shouldBe listOf("T-21")
        careful shouldBe listOf("T-24")
    }
})
