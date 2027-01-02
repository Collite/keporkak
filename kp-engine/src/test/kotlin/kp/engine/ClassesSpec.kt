package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.engine.Trigger.Arrival
import kp.rules.COMPANY_SETTINGS
import kp.rules.MessageClass

private val passed = folded(log(move("stage", STAGE, "in_review", "passed")))
private val merge = Arrival(message("merge", from = "teamlead", to = "daemon"))
// A merge reads the reviewer's review and the checks on the head (D-108): the head reviewed and green.
private val audit = arrayOf("now" to NOW, "pr.head" to "abc", "pr.review_on(sha=abc)" to "approved", "ci.state(of=abc)" to "green", "pr.evidence_present" to true, "list.tasks_open" to 0, "project.proof_files" to 0, "list.found_untriaged" to 0, "git.stray_changes" to 0,
    "roster.rank(of=reviewer)" to 2, "roster.rank(of=coder)" to 1, "roster.model_rank(of=reviewer)" to 2, "roster.floor_rank" to 2, "seat.name(of=coder)" to "coder-1")
private val secondKeyHolds = table(*audit, "seat.name(of=reviewer)" to "reviewer-1")
private val sameSeatReviewed = table(*audit, "seat.name(of=reviewer)" to "coder-1")

private fun Decision.cls(): Pair<MessageClass?, Boolean> = messageClass to waitsForBora

/** T6: classes (contracts.md §4.2, §4.3; engagement.yaml: classes, second_key, autonomy_profiles). */
class ClassesSpec : StringSpec({
    "a kind's default class, when no case holds; Bora's own class-B message waits for no one (Amendment 15)" {
        val assigned = folded(log(move("stage", STAGE, "planned", "assigned")))
        val proposed = folded(log(move("stage", STAGE, "planned", "proposed")))
        val building = folded(log(move("stage", STAGE, "assigned", "building")))

        supervised().judge(assigned, Arrival(message("started", from = "coder-1")), table("now" to NOW, "git.branch_exists" to true)).cls() shouldBe (MessageClass.A to false)
        supervised().judge(building, Arrival(message("stop", from = "coder-1", to = "principal", args = """{"sc": "SC-3"}""")), table("now" to NOW, "list.stop_conditions" to listOf("SC-3"))).cls() shouldBe (MessageClass.C to false)
        supervised().judge(proposed, Arrival(message("decline", from = "bora", signed = true)), table("now" to NOW)).cls() shouldBe (MessageClass.B to false)
    }
    "a kind's first case that holds gives its class" {
        val stopped = folded(log(move("stage", STAGE, "building", "stopped")))
        fun triage(outcome: String) = supervised().judge(stopped, Arrival(message("triage", from = "principal", to = "coder", args = """{"outcome": "$outcome", "found": "F1", "since": "t0"}""")),
            table("now" to NOW, "list.sections_changed(since=t0)" to listOf("Found while doing"))).cls()

        triage("stage") shouldBe (MessageClass.C to false)
        triage("recut") shouldBe (MessageClass.B to true)
        triage("drop") shouldBe (MessageClass.A to false)
    }
    "the second key: a merge whose reviewer is the coder's own seat is class B, and waits for Bora" {
        supervised().judge(passed, merge, secondKeyHolds).cls() shouldBe (MessageClass.C to false)
        supervised().judge(passed, merge, sameSeatReviewed).cls() shouldBe (MessageClass.B to true)
    }
    "KP S5.8 T4, T6: the position of the gauge of classes in force decides: the careful column makes a merge class B with no change to the engine; a case still decides where it holds" {
        val careful = Engine(ruleSet(mapOf(COMPANY_SETTINGS to "version: 1\ngauges:\n  approves: {position: careful, now: true}\n")))

        Engine(master).judge(passed, merge, secondKeyHolds).cls() shouldBe (MessageClass.C to false)
        careful.judge(passed, merge, secondKeyHolds).cls() shouldBe (MessageClass.B to true)
        careful.judge(passed, merge, secondKeyHolds).observed["gauge approves"] shouldBe Datum.Text("careful (company)")
        // A case that holds decides before the gauge is read: the second key's class B, in either column.
        careful.judge(passed, merge, sameSeatReviewed).cls() shouldBe (MessageClass.B to true)
    }
    "a word of the gauge's table that is not a class leaves the kind its default" {
        val planned = State()
        val proposal = Arrival(message("assignment-proposal", from = "teamlead", to = "bora", args = """{"role": "coder", "level": "senior", "seat": "coder-1"}"""))
        val facts = table("now" to NOW, "plan.predecessors_exited" to true, "pool.seat_available(level=senior, role=coder)" to true, "budget.slot_open(dimension=office)" to true,
            "budget.slot_open(dimension=subscription)" to true, "budget.slot_open(dimension=effort)" to true, "list.fence_complete" to true, "list.tasks_total" to 8, "list.lines" to 90)
        val queued = Edit("rules/engagement.yaml", "      bora:  # as the office ran until S5.8 (the profile `supervised`)\n        assignment-proposal: B",
            "      bora:  # as the office ran until S5.8 (the profile `supervised`)\n        assignment-proposal: queue")

        Engine(ruleSet(queued)).judge(planned, proposal, facts).cls() shouldBe (MessageClass.B to true)
    }
})
