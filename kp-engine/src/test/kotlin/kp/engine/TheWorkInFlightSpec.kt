package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.34 T3 — `office.work_in_flight` (contracts.md §9 "For S4.34", Amendment 121): a fact of the log, its source L alone,
 * so the engine's own, read from the stage machine — a stage of any effort in an active state of the lifecycle or `paused`, the
 * set the swap's performer is held by. At `T-106` the stage whose exit is judged is `exited`, and none of it; a `merged` stage is
 * in an active state, and in flight. Never unknown.
 * And at `T-106`, the build's `ok` under a running stage asks no swap: the built daemon is kept.
 */
class TheWorkInFlightSpec : StringSpec({
    val inFlight = "{fact: office.work_in_flight}"
    // `eq: false`, not `not:` — a `not` holds on an unknown fact too, and "never unknown" is what is held here.
    val none = "{fact: office.work_in_flight, eq: false}"
    val other = "KT/P0/S0.1"

    // review-079 B1: the probe, T-990, fires from `planned` only — its own stage, STAGE, stays `planned` in every case, and each case
    // holds both sides: the answer it names fires the probe, the other does not.
    /** [state] read as true, as false: the one that fires the probe. */
    fun reads(state: State): Boolean? = when {
        requiring(inFlight).failure(state = state) == null && requiring(none).failure(state = state) != null -> true
        requiring(none).failure(state = state) == null && requiring(inFlight).failure(state = state) != null -> false
        else -> null
    }

    "no stage known but the probe's own, planned: false, never unknown" {
        reads(State()) shouldBe false
    }

    "one stage of any effort in an active state: true" {
        listOf("assigned", "building", "in_review", "passed").forEach { active ->
            reads(folded(log(move("stage", other, "planned", active)))) shouldBe true
        }
    }

    "one stage paused: true" {
        reads(folded(log(move("stage", other, "planned", "paused")))) shouldBe true
    }

    "a stage exited — as the stage whose exit T-106 judges is — is none: false" {
        reads(folded(log(move("stage", other, "merged", "exited")))) shouldBe false
    }

    "a stage merged is in an active state, so in flight: true — another stage's exit not yet sent holds the swap" {
        reads(folded(log(move("stage", other, "passed", "merged")))) shouldBe true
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
