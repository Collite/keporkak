package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.34 T3 — `office.work_in_flight` (contracts.md §9 "For S4.34", Amendment 121): a fact of the log, its source L alone,
 * so the engine's own, read from the stage machine — a stage of any effort in an active state of the lifecycle or `paused`, the
 * set the swap's performer is held by. The stage whose exit is judged is `merged` or `exited`, and none of it. Never unknown.
 * And at `T-106`, the build's `ok` under a running stage asks no swap: the built daemon is kept.
 */
class TheWorkInFlightSpec : StringSpec({
    val inFlight = "{fact: office.work_in_flight}"
    // `eq: false`, not `not:` — a `not` holds on an unknown fact too, and "never unknown" is what is held here.
    val none = "{fact: office.work_in_flight, eq: false}"
    val other = "KT/P0/S0.1"

    "no stage in an active state or paused — none known, or only merged and exited ones: false, never unknown" {
        requiring(none).failure(state = State()) shouldBe null
        requiring(none).failure(state = folded(log(move("stage", STAGE, "planned", "merged"), move("stage", other, "planned", "exited")))) shouldBe null
    }

    "one stage of any effort in an active state: true" {
        listOf("assigned", "building", "in_review", "passed").forEach { active ->
            requiring(inFlight).failure(state = folded(log(move("stage", other, "planned", active)))) shouldBe null
        }
    }

    "one stage paused: true" {
        requiring(inFlight).failure(state = folded(log(move("stage", other, "planned", "paused")))) shouldBe null
    }

    "the exiting stage alone — exited at its own exit's judgement: false" {
        val state = folded(log(move("stage", STAGE, "merged", "exited")))
        requiring(none).failure(state = state) shouldBe null
    }

    "T-106: the build ended ok — the swap is asked when nothing is in flight, and not under a running stage" {
        fun swaps(vararg lines: String): List<String> {
            val state = folded(log(*sent("m-panda-000001", "stage-exit", from = "teamlead", to = "daemon"), move("stage", STAGE, "merged", "exited"), *lines))
            return supervised().judge(state, Trigger.Result("m-panda-000001", "office.build", ok = true), table("now" to NOW))
                .effects.filterIsInstance<Requested.Do>().map { it.operation }
        }
        swaps() shouldBe listOf("office.swap")
        swaps(move("stage", other, "planned", "building", cause = "m-panda-000002")) shouldBe emptyList()
        swaps(move("stage", other, "planned", "paused", cause = "m-panda-000002")) shouldBe emptyList()
    }
})
