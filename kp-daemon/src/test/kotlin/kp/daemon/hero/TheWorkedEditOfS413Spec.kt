package kp.daemon.hero

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.13 T1 — the worked edit played (D-167, D-168; contracts.md §2.2, Amendments 70 and 71). The seam: the daemon as
 * a hero plays each of the edit's four walks — the real loader, log, engine, mailroom and robots on a throwaway project —
 * each step checked as it is played, and `scripts/check-rules.py --trace` gives the walker's end beside it; a step's
 * expected rules, sends and wakes are the player's as they are the walker's. With master's rules before the edit each
 * walk fails on both: no `plan.proposable`, no `stage.quiet_for`, no `T-86`, a retired seat's name delivered.
 */
class TheWorkedEditOfS413Spec : FreeSpec({
    extension(HeroReport) // what `just hero` prints

    /** [walk] in every order, each step as its file says, each order ending as the walker's: the ends, by stage and seat. */
    fun ends(walk: String): List<Pair<Map<String, String>, Map<String, String>>> {
        val orders = Orders.of(walk).also(HeroReport::orders)
        orders.played.filter { it.end != it.walkers } shouldBe emptyList()
        return orders.played.map { it.end.stages to it.end.seats }.distinct()
    }

    "the four walks of the edit, each played on the daemon as the walker plays it" - {
        "a stage that can be proposed wakes the TeamLead: TL-1, no send, the wake propose" {
            ends("a-stage-that-can-be-proposed-wakes-the-teamlead") shouldBe listOf(mapOf("S9.9" to "planned") to mapOf("teamlead-1" to "ready"))
        }
        "a stage with nothing in flight reaches Bora: POOL-18 sends one ruling-request, and the stage stays" {
            ends("a-stage-with-nothing-in-flight-reaches-bora") shouldBe listOf(mapOf("S9.9" to "merged") to mapOf("teamlead-1" to "ready"))
        }
        "a push that fails at the exit: T-86 keeps the stage merged, and the exit sent again exits it" {
            ends("a-push-fails-at-the-exit-and-the-exit-is-sent-again") shouldBe listOf(mapOf("S9.9" to "exited") to mapOf("teamlead-1" to "ready"))
        }
        "a retired seat's name is not asked for again: the request is refused, another name is delivered" {
            ends("a-retired-seats-name-is-not-asked-for-again") shouldBe listOf(mapOf("S9.9" to "planned") to mapOf("coder-1" to "retired", "teamlead-1" to "provisioned"))
        }
    }
})
