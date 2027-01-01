package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.5 T2, T11 (contracts.md §2.2 "For S5.5", Amendment 131) — the fold of budgets: what a budget is, is what its last `budget`
 * record says — the ceiling, what is left, the light, the day — with its tokens summed and its last movements kept; a `refused`
 * record that names a budget is counted on it (D-460). No setting and no clock is read: the records alone.
 */
class TheFoldOfBudgetsSpec : StringSpec({
    val stage = "KP/P5/S5.5"

    "the last record stands; tokens add up; each movement is kept, newest last" {
        val state = folded(log(
            """{"event":"budget","budget":"stops","subject":"$stage","owner":"teamlead","ceiling":2,"left":1,"light":true,"day":"2026-12-31","spent":1,"rule":"stop","cause":"m-panda-000001"}""",
            """{"event":"budget","budget":"stops","subject":"$stage","owner":"teamlead","ceiling":3,"left":2,"light":false,"day":"2026-12-31","moved":1,"rule":"top-up","cause":"m-panda-000002"}""",
            """{"event":"budget","budget":"turns","subject":"$stage","owner":"teamlead","ceiling":null,"left":null,"light":false,"day":"2026-12-31","spent":1,"tokens":700,"cause":"seat.usage"}""",
            """{"event":"budget","budget":"turns","subject":"$stage","owner":"teamlead","ceiling":null,"left":null,"light":false,"day":"2026-12-31","spent":1,"tokens":300,"cause":"seat.usage"}""",
        ))

        val stops = state.budgets.getValue("stops" to stage)
        listOf(stops.ceiling, stops.left, stops.light, stops.owner) shouldBe listOf(3L, 2L, false, "teamlead")
        stops.last.map { it.spent to it.moved } shouldBe listOf(1L to 0L, 0L to 1L)
        state.budgets.getValue("turns" to stage).tokens shouldBe 1000L
    }

    "a refusal that names a budget is counted on it; one that names none is counted on nothing" {
        val state = folded(log(
            """{"event":"refused","id":"m-panda-000001","rule":"stop","requirement":"max_fires: 2, window: stage","budget":{"budget":"stops","subject":"$stage","owner":"teamlead"}}""",
            """{"event":"refused","id":"m-panda-000002","rule":"stop","requirement":"max_fires: 2, window: stage","budget":{"budget":"stops","subject":"$stage","owner":"teamlead"}}""",
            """{"event":"refused","id":"m-panda-000003","rule":"T-20","requirement":"a guard"}""",
        ))

        state.budgetRefusals shouldBe mapOf(("stops" to stage) to 2L)
    }
})
