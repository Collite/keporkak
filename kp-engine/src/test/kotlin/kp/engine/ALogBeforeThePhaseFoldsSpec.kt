package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kp.engine.Trigger.Arrival
import kp.model.parseLine

/**
 * KP/P5/S5.9 DONE (contracts.md §4 "For S5.9", Amendment 136): the log of a daemon before this stage folds, and the open phases of KP,
 * KT and KB stay `open`. The office's log holds one phase record — KT/P0 asked out by PHASE-01, copied here as the office wrote it;
 * KP's, KT's later and KB's phases have none, and a subject with no record is in its machine's first state. None of them was handed
 * over: a proposal in each is judged as before this stage — T-01 alone, no phase's arrow, no phase's budget.
 */
class ALogBeforeThePhaseFoldsSpec : StringSpec({
    val officeLog = """{"v":1,"seq":23361,"at":"2026-12-25T07:43:25Z","event":"transition","machine":"phase","subject":"KT/P0","from":"open","to":"exit_pending","rule":"PHASE-01","cause":"m-dsk-023359"}"""
    val state = folded(listOf(parseLine(officeLog)))
    val open = listOf("KP/P5", "KT/P1", "KB/P1")

    "the office's log folds: KT/P0 stays where PHASE-01 put it, and the open phases stay open, none handed over" {
        state.machine(PHASE_MACHINE, "KT/P0")?.state shouldBe "exit_pending"
        open.map { state.machine(PHASE_MACHINE, it) } shouldBe listOf(null, null, null)
        (open + "KT/P0").mapNotNull { handedOverOf(state, it) }.shouldBeEmpty()
    }

    "a proposal of a stage in each open phase is judged as before this stage: T-01 alone, and no phase's budget is spent" {
        val facts = table("now" to NOW, "plan.predecessors_exited" to true, "pool.seat_available(level=senior, role=coder)" to true, "budget.slot_open(dimension=office)" to true,
            "budget.slot_open(dimension=subscription)" to true, "budget.slot_open(dimension=effort)" to true, "list.fence_complete" to true, "list.tasks_total" to 8, "list.lines" to 90,
            "list.kind" to "build", "list.tests_without_level" to 3)
        open.map { phase ->
            val proposal = Arrival(message("assignment-proposal", from = "teamlead", to = "bora", args = """{"role": "coder", "level": "senior", "seat": "coder-1"}""", stage = "$phase/S1.1"))
            val decision = supervised().judge(state, proposal, facts)
            listOf(decision.outcome, decision.moves.map { it.rule }, decision.budgets.filter { it.subject == phase })
        } shouldBe open.map { listOf(Outcome.DELIVER, listOf("T-01"), emptyList<Spent>()) }
    }

    "the TeamLead asks an open phase's exit as before this stage: PHASE-01 moves it from open" {
        val retro = sent("m-dsk-000010", "retro-report", "retro", "principal", """{"mode":"phase-retro","report":"retro-p1.md","candidates":[]}""", stage = "KB/P1/S1.1")
        val withRetro = folded(after(state, *retro), state)
        val exit = Arrival(message("phase-exit-request", from = "teamlead", to = "bora", args = """{"attest": ["floors_checked"]}""", stage = "KB/P1/S1.1"))
        val facts = table("now" to NOW, "plan.last_stage_exited" to true, "plan.chart_fresh" to true)
        val decision = supervised().judge(withRetro, exit, facts)
        decision.moves.map { listOf(it.subject, it.from, it.to, it.rule) } shouldBe listOf(listOf("KB/P1", "open", "exit_pending", "PHASE-01"))
    }
})
