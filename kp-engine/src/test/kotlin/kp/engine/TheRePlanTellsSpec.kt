package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.engine.Trigger.Arrival

/**
 * KP/P5/S5.9 T7, T10 (contracts.md §4 "For S5.9", Amendment 136; review-099 B2, B3): a re-plan of a phase handed over tells the coder
 * of the stage whose list changed — `list-changed` with the re-plan's thread — while that stage is at work, and no one while it is
 * planned, exited or closed (PHASE-09; the Admin's PHASE-10 from `stopped`, and with completed PHASE-11 and -12). The Admin's
 * reverse of a changed done sentence tells the Principal the same way (PHASE-15, and PHASE-16 from `stopped`). The seam: the
 * engine's judgement, its requested emits.
 */
class TheRePlanTellsSpec : StringSpec({
    val phase = "KP/P7"
    val stage = "KP/P7/S7.1"
    val handOver = sent("m-dsk-000001", "hand-over", "bora", "principal",
        """{"file": "kp/phase-p7.md", "phase": "$phase", "positions": {}, "budget": {"stages": "4", "reserve": "1", "tokens": "1000", "days": "5"}}""", stage = null)
    val handedOver = """{"event":"transition","machine":"phase","subject":"$phase","from":"open","to":"handed_over","rule":"PHASE-06","cause":"m-dsk-000001"}"""
    val stopped = """{"event":"transition","machine":"phase","subject":"$phase","from":"handed_over","to":"stopped","rule":"PHASE-07","cause":"m-dsk-000001"}"""
    fun at(stageState: String?, phaseStopped: Boolean = false): State {
        val lines = listOf(*handOver, handedOver) + listOfNotNull(stopped.takeIf { phaseStopped }) +
            listOfNotNull(stageState?.let { """{"event":"transition","machine":"stage","subject":"$stage","from":"planned","to":"$it","rule":"T-01","cause":"m-dsk-000001"}""" })
        return folded(after(State(), *lines.toTypedArray()))
    }
    val listFacts = table("now" to NOW, "list.fence_complete" to true, "list.tasks_total" to 8, "list.lines" to 90, "list.kind" to "build",
        "list.tests_without_level" to 0, "done.changed" to false)
    val args = """{"file": "kp/tasks-p7-s7.1-the-list.md", "reason": "the list changed"}"""
    fun told(decision: Decision) = decision.effects.filterIsInstance<Requested.Emit>().filter { it.kind == "list-changed" }
        .map { listOf(it.rule, it.to, (it.args["re_plan"] as? Datum.Text)?.value) }

    "the Principal's re-plan tells the stage's coder while the stage is at work, and no one while it is planned, exited or closed (PHASE-09)" {
        val replan = message("re-plan", from = "principal", to = "mailroom", args = args, id = "m-dsk-000100", stage = stage)
        listOf("building", null, "exited", "closed").map { state -> state to told(supervised().judge(at(state), Arrival(replan), listFacts)) } shouldBe listOf(
            "building" to listOf(listOf("PHASE-09", "coder", "m-dsk-000100")),
            null to emptyList(), "exited" to emptyList(), "closed" to emptyList(),
        )
    }

    "the Admin's signed re-plan tells the stage's coder at work too — of a stopped phase (PHASE-10), and with completed, the phase handed over or stopped (PHASE-11, PHASE-12)" {
        val completed = """{"file": "kp/tasks-p7-s7.1-the-list.md", "reason": "the list changed", "completed": true}"""
        listOf(args to true, completed to false, completed to true).map { (written, phaseStopped) ->
            val replan = message("re-plan", from = "bora", to = "mailroom", args = written, id = "m-dsk-000100", stage = stage, signed = true)
            told(supervised().judge(at("building", phaseStopped), Arrival(replan), listFacts))
        } shouldBe listOf("PHASE-10", "PHASE-11", "PHASE-12").map { listOf(listOf(it, "coder", "m-dsk-000100")) }
    }

    "the Admin's reverse of a changed done sentence tells the Principal, the phase handed over or stopped (PHASE-15, PHASE-16)" {
        val copy = sent("m-dsk-000050", "done-changed", "mailroom", "bora", """{"re_plan": "m-dsk-000040", "before": {}, "after": {}}""", stage = stage)
        val reverse = message("reverse", from = "bora", to = "mailroom", args = "{}", id = "m-dsk-000100", re = "m-dsk-000050", stage = stage, signed = true)
        listOf(false, true).map { phaseStopped ->
            val state = folded(after(at("building", phaseStopped), *copy), at("building", phaseStopped))
            told(supervised().judge(state, Arrival(reverse), table("now" to NOW)))
        } shouldBe listOf(listOf(listOf("PHASE-15", "principal", "m-dsk-000100")), listOf(listOf("PHASE-16", "principal", "m-dsk-000100")))
    }
})
