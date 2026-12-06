package kp.daemon.hero

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Message

/**
 * KP/P4/S4.14 T1 — the worked edit played (D-167, D-170, D-172; contracts.md §2.2, Amendment 73). The seam: the daemon as a
 * hero plays each of the edit's two walks — the real loader, log, engine, mailroom and robots on a throwaway project — each
 * step checked as it is played, and `scripts/check-rules.py --trace` gives the walker's end beside it. The push's two facts
 * are the engine's, read from the push's record: the player gives the push the record its step's facts describe. With
 * master's rules before the edit each walk fails on both: no `project.push_conflict`, no `settle`.
 */
class TheWorkedEditOfS414Spec : FreeSpec({
    extension(HeroReport) // what `just hero` prints

    /** [walk] in every order, each step as its file says, each order ending as the walker's: the ends, by stage and seat. */
    fun ends(walk: String): List<Pair<Map<String, String>, Map<String, String>>> {
        val orders = Orders.of(walk).also(HeroReport::orders)
        orders.played.filter { it.end != it.walkers } shouldBe emptyList()
        return orders.played.map { it.end.stages to it.end.seats }.distinct()
    }

    /** The nudges [walk] sent, played once to its end: each as `<to> <rule>: <its first word>`. */
    fun nudges(walk: String): List<String> = Hero(walk).use { hero ->
        hero.rest()
        hero.office.counted().filterIsInstance<Message>().filter { it.kind == "nudge" }.map { nudge ->
            fun arg(name: String) = (nudge.args?.get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
            "${nudge.to.value} ${arg("rule")}: ${arg("failed_guard").substringBefore(':')}"
        }
    }

    "the two walks of the edit, each played on the daemon as the walker plays it" - {
        "a conflict outside the office's files: T-89 nudges the Principal, its settle is delivered, and the exit sent with the list exits" {
            ends("a-conflict-outside-the-offices-files-goes-to-the-principal") shouldBe
                listOf(mapOf("S9.9" to "exited") to mapOf("teamlead-1" to "ready", "principal-1" to "ready"))
        }
        "a settled push: the stage exits" {
            ends("a-settled-push-is-told-to-the-teamlead") shouldBe listOf(mapOf("S9.9" to "exited") to mapOf("teamlead-1" to "ready"))
        }
    }

    "what the walker does not play: the emits, past the walk's steps" - {
        "the conflict's push nudges the Principal with T-89 and never the TeamLead with T-86; the exit's T-45 nudges the TeamLead once, not settled" {
            nudges("a-conflict-outside-the-offices-files-goes-to-the-principal") shouldBe
                listOf("principal T-89: conflict", "teamlead T-45: exited")
        }
        "the settled push: T-45 nudges the TeamLead twice — exited, then settled" {
            nudges("a-settled-push-is-told-to-the-teamlead") shouldBe listOf("teamlead T-45: exited", "teamlead T-45: settled")
        }
        "a push that failed with no conflict: T-86 nudges the TeamLead and T-89 does not fire" {
            nudges("a-push-fails-at-the-exit-and-the-exit-is-sent-again").filter { it.contains("T-8") } shouldBe listOf("teamlead T-86: the push of the project failed")
        }
    }
})
