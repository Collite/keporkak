package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.5 T5 (D-416; architecture.md §10.3) — a budget's light: on at the last quarter of what it may spend, at the latest when
 * one unit is left; of a count of three, after the second. Turning on is the trigger: `lit` is true in the one judgement whose
 * record turned it on, never in one after it while it stays on — and again only if a top-up put it out first. The seam: the
 * engine's budgeting, on master's table (`budget_light`), spending against the state the records before it left.
 */
class TheLightSpec : StringSpec({
    val day = "2026-12-31"

    /** [times] units of [budget] spent for [subject], one judgement each, each record folded before the next: each record's light and trigger. */
    fun spent(budget: String, subject: String, times: Int, moved: Int = -1): List<Pair<Boolean, Boolean>> {
        var state = State()
        var seq = 0
        val lights = ArrayList<Pair<Boolean, Boolean>>()
        fun fold(entries: List<Spent>) = entries.forEach { entry ->
            seq++
            state = folded(listOf(kp.model.parseLine("""{"v":1,"seq":$seq,"at":"${day}T10:00:00Z",""" + budgetRecord(entry, "m-panda-%06d".format(seq)).removePrefix("{"))), state)
        }
        repeat(times) { index ->
            if (index == moved) fold(Budgeting(master, state, day).move(budget, subject, 1, "a top-up", giver = null))
            val entry = checkNotNull(Budgeting(master, state, day).spend(budget, subject, 1, "a spend"))
            lights += entry.light to entry.lit
            fold(listOf(entry))
        }
        return lights
    }

    "of six a day: on at the fifth — one left, under a quarter of six — the trigger fired once, at the fifth" {
        spent("status_reports", "teamlead-1", 6) shouldBe listOf(false to false, false to false, false to false, false to false, true to true, true to false)
    }

    "of three, after the second; of two, after the first: at the latest when one unit is left" {
        spent("stuck", "KP/P5/S5.5", 3) shouldBe listOf(false to false, true to true, true to false)
        spent("stops", "KP/P5/S5.5", 2) shouldBe listOf(true to true, true to false)
    }

    "of forty: on at the last quarter, ten left — not at every judgement after" {
        val lights = spent("management", "teamlead-1", 32)
        lights.indexOfFirst { it.first } shouldBe 29
        lights.count { it.second } shouldBe 1
    }

    "a top-up that puts the light out lets it go on again — a second trigger, once more" {
        // Of three: on at the second spend; one added before the third (four, two left: out); on again at the third (one left).
        spent("stuck", "KP/P5/S5.5", 3, moved = 2) shouldBe listOf(false to false, true to true, true to true)
    }
})
