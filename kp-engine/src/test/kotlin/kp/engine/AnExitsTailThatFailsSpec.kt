package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.21 T3 — a step of an exit's tail that fails before the push tells the TeamLead (D-241; contracts.md §2.2 "For
 * S4.21", Amendment 91). The seam: the engine on the rules in force, a stage at the exit's three states, `stage-exit` sent,
 * and the result of `worktree.remove` or `register.rebuild` it started. A failed one fires the state's own arrow — `T-93`
 * at `merged`, `T-94` at `released`, `T-95` at `deployed` — which keeps the stage and nudges the TeamLead; an `ok` one goes
 * on to the tail's next step as before.
 */
class AnExitsTailThatFailsSpec : StringSpec({
    /** Each exit state: the arrow a failed step fires, and the arrows an ok removal and an ok REGISTER fire. */
    val exits = listOf(
        Triple("merged", "T-93", "T-61" to "T-62"),
        Triple("released", "T-94", "T-63" to "T-64"),
        Triple("deployed", "T-95", "T-65" to "T-66"),
    )
    val guard = "the exit's tail failed before the push — the worktree's removal or REGISTER: the stage is not exited; ask Bora with " +
        "what the operation's record says, and send stage-exit once more when he has answered"

    "at merged, released and deployed: a failed worktree.remove or register.rebuild keeps the stage and nudges the TeamLead with the state's arrow; an ok one goes on" {
        val seen = exits.flatMap { (state, _, _) ->
            val exiting = folded(log(move("stage", STAGE, "passed", state), *sent("m-panda-000050", "stage-exit", from = "teamlead", to = "daemon")))
            listOf("worktree.remove", "register.rebuild").flatMap { operation ->
                val failed = supervised().judge(exiting, Trigger.Result("m-panda-000050", operation, ok = false), table("now" to NOW))
                val ok = supervised().judge(exiting, Trigger.Result("m-panda-000050", operation, ok = true), table("now" to NOW))
                listOf(
                    "$state $operation failed: ${failed.moves.map { "${it.rule} ${it.from} → ${it.to}" }} ${failed.effects}",
                    "$state $operation ok: ${ok.moves.map { it.rule }}",
                )
            }
        }
        seen shouldBe exits.flatMap { (state, failedArrow, oks) ->
            val nudge = listOf(Requested.Emit(failedArrow, "nudge", "teamlead", mapOf("rule" to Datum.Text(failedArrow), "failed_guard" to Datum.Text(guard))))
            listOf(
                "$state worktree.remove failed: [$failedArrow $state → $state] $nudge",
                "$state worktree.remove ok: [${oks.first}]",
                "$state register.rebuild failed: [$failedArrow $state → $state] $nudge",
                "$state register.rebuild ok: [${oks.second}]",
            )
        }
    }
})
