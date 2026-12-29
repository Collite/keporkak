package kp.daemon.hero

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.engine.Datum
import kp.model.Delivered
import kp.model.Message
import kp.model.Op
import java.time.Instant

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
            // S5.17 (D-480): the stage is assigned — a seat is asked for only once Bora approved it.
            ends("a-retired-seats-name-is-not-asked-for-again") shouldBe listOf(mapOf("S9.9" to "assigned") to mapOf("coder-1" to "retired", "teamlead-1" to "ready"))
        }
    }

    "what no walk can play, on the daemon's clock and past the walk's end" - {
        "a session-request that runs out nudges the pool and the TeamLead, each naming session-request-expiry" {
            Hero("a-retired-seats-name-is-not-asked-for-again").use { hero ->
                hero.rest()
                val request = hero.office.counted().filterIsInstance<Message>().last { it.kind == "session-request" }.id.value
                val deadline = hero.office.counted().filterIsInstance<Delivered>().single { it.id == request }.deadline!!.value
                hero.at(Instant.parse(deadline).plusSeconds(60).toString())
                hero.office.counted().filterIsInstance<Message>().filter { it.kind == "nudge" && it.re?.value == request }.map { nudge ->
                    "${nudge.to.value} ${(nudge.args?.get("rule") as? JsonPrimitive)?.contentOrNull}"
                }.sorted() shouldBe listOf("pool session-request-expiry", "teamlead session-request-expiry")
            }
        }
        "a push that fails at three exits keeps the stage merged, the TeamLead nudged with T-86 each time; a fourth stage-exit is refused by its cap" {
            val walk = kp.daemon.Walk.read(Hero.walkFile("a-push-fails-at-the-exit-and-the-exit-is-sent-again"))
            val failed = walk.steps.take(4)
            fun round(n: Int) = failed.map { step ->
                val again = step.with("id", Datum.Text(step.id!!.replace("-1", "-$n")))
                if (step.text("request") != null) again.with("request", Datum.Text("exit-$n"))
                else again.with("expect", Datum.Fields(mapOf("state" to Datum.Text("merged"), "transitions" to Datum.Items(listOf(Datum.Text("T-44"))))))
            }
            val fourth = walk.steps.first().with("id", Datum.Text("exit-4")).with("expect", Datum.Fields(mapOf("refused" to Datum.Bool(true), "refused_by" to Datum.Text("stage-exit"), "state" to Datum.Text("merged"))))
            Hero(walk.name, amend = { w ->
                kp.daemon.Walk(w.name, w.stage, w.seats, w.facts, failed + round(2) + round(3) + fourth, w.initial, w.stages, Datum.Text("merged"), w.expectedCounts, w.claudeSeats, w.fixtures, w.file, w.seatsStart)
            }).use { hero ->
                hero.rest()
                val lines = hero.office.counted()
                lines.filterIsInstance<Message>().filter { it.kind == "nudge" }.mapNotNull { (it.args?.get("rule") as? JsonPrimitive)?.contentOrNull } shouldBe listOf("T-86", "T-86", "T-86")
                // The fourth, refused by the kind's cap: its step expects it (`refused_by: stage-exit`).
                lines.filterIsInstance<Message>().count { it.kind == "stage-exit" } shouldBe 4
                hero.office.state.stage(hero.stage()) shouldBe "merged"
                // The operation's record keeps why the push failed.
                lines.filterIsInstance<Op>().filter { it.op == "project.commit_push" && it.phase == "failed" }.size shouldBe 3
            }
        }
    }
})
