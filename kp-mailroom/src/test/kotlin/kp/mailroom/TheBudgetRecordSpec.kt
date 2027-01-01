package kp.mailroom

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.model.BudgetRecord
import kp.model.Delivered

/**
 * KP/P5/S5.5 T2, T3 (contracts.md §2.2 "For S5.5", Amendment 131; architecture.md §10.3) — the `budget` record. A judgement that
 * spends writes one, in the judgement, with what it saw: the ceiling in force, what is left, the light, the company's local day;
 * the fold reads what is left from these records and from no setting or clock of its own. A kind names the budget it spends
 * (`status-report`, `stop`), a robot's rule its own (REAP-1). No judgement changes its outcome by it: the caps still rule. What is
 * left is what it was after a restart, and a judgement voided at a start counts for nothing — its message is judged again, once.
 * The seam: the mailroom, on master's rules, its log read back.
 */
class TheBudgetRecordSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    val report = """{"kind": "status-report", "subject": "where I stand", "args": {"doing_now": "in review", "after_approval": "the exit"}}"""

    "a delivered status report writes one budget record in its judgement: the seat's budget, its owner, the ceiling, what is left, the light, the day" {
        val office = Office(zone = java.time.ZoneId.of("Europe/Prague"))

        val told = office.send("teamlead", report)

        val record = office.readBack().records<BudgetRecord>().single()
        listOf(record.budget, record.subject, record.owner, record.ceiling, record.left, record.light, record.day, record.spent, record.rule, record.cause) shouldBe
            listOf("status_reports", "teamlead", "bora", 6L, 5L, false, "2026-11-16", 1L, "status-report", told.id)
        val delivered = office.readBack().records<Delivered>().single { it.id == told.id }
        office.readBack().lines.none { it is kp.model.Judged && it.seq > delivered.seq && it.seq < record.seq } shouldBe true
        office.mailroom.state.budgets.getValue("status_reports" to "teamlead").left shouldBe 5L
    }

    "the caps still rule: six delivered, the seventh refused by the cap, and the refusal spends nothing — as with no budget at all" {
        val budgeted = Office()
        val bare = Office(rules = { edit("rules/message-kinds.yaml", "    effects:  # S5.5: a seat's status reports of a day are a budget too (budgets.status_reports)\n    - spend: status_reports\n", "") })

        val withBudgets = (1..7).map { budgeted.send("teamlead", report) }
        val without = (1..7).map { bare.send("teamlead", report) }

        withBudgets.map { it.status } shouldBe without.map { it.status }
        withBudgets.last() should refusedBy("status-report", "max_fires: {gauge: status_reports} = 6, bora (preset), window: day — the budget status_reports of teamlead is spent; it is bora's")
        without.last() should refusedBy("status-report", "max_fires: {gauge: status_reports} = 6, bora (preset), window: day — the budget status_reports of teamlead is spent; it is bora's")
        budgeted.readBack().records<BudgetRecord>().map { it.left } shouldBe listOf(5L, 4L, 3L, 2L, 1L, 0L)
        bare.readBack().records<BudgetRecord>() shouldBe emptyList()
    }

    "a robot's rule spends its own: REAP-1's wake of the Reaper is a unit of reaper_wakes, the Admin's, the office's" {
        val office = Office(walk = "H-2-prime", robots = true)

        office.changed("clock.due", true, params = mapOf("name" to "reaper-scan"))

        val record = office.readBack().records<BudgetRecord>().single()
        listOf(record.budget, record.subject, record.owner, record.ceiling, record.left, record.rule) shouldBe listOf("reaper_wakes", "office", "bora", 3L, 2L, "REAP-1")
    }

    // KP S5.5 B1 (review-092; m-dsk-034520 point 1: "a spec shows each spent") — the walk harness plays no robot: each robot rule
    // that spends is played on the mailroom with the robots on, as EveryRobotRuleSpec plays it, and its record read back.
    "TL-2 spends its own: a STUCK: line's wake of the TeamLead is a unit of the stage's stuck, the coder's, the TeamLead's" {
        val office = Office(walk = "H-2-prime", seed = "building", robots = true)

        office.facts.set("list.found_stuck", listOf("STUCK: the push is refused; I hold nothing unpushed"))
        office.changed("list.found_stuck", listOf("STUCK: the push is refused; I hold nothing unpushed"), stage = STAGE, params = mapOf("stage" to STAGE))

        val record = office.readBack().records<BudgetRecord>().single { it.budget == "stuck" }
        listOf(record.budget, record.subject, record.owner, record.ceiling, record.left, record.spent, record.rule) shouldBe
            listOf("stuck", STAGE, "teamlead", 3L, 2L, 1L, "TL-2")
    }

    "RET-1 spends its own: a stage that exits after a fix round wakes the Retro, a unit of retro_wakes, the Admin's, the office's" {
        val office = Office(walk = "H-2-prime", seed = "merged", counters = """{"fix_rounds": 1}""", robots = true)

        office.facts.set("status.entry_present", true)
        office.send("teamlead", """{"kind": "stage-exit", "stage": "$STAGE"}""")

        retroWake(office) shouldBe listOf("retro_wakes", "office", "bora", 6L, 5L, 1L, "RET-1")
    }

    "RET-2 spends its own: the fifth clean exit since the last stage retro wakes the Retro, a unit of retro_wakes" {
        val stages = (1..5).map { "KP/P4/S4.$it" }
        val office = Office(walk = "H-2-prime", others = stages.associateWith { "merged" }, robots = true)

        office.facts.set("status.entry_present", true)
        stages.forEach { stage -> office.send("teamlead", """{"kind": "stage-exit", "stage": "$stage"}""") }

        retroWake(office) shouldBe listOf("retro_wakes", "office", "bora", 6L, 5L, 1L, "RET-2")
    }

    "RET-3 spends its own: the last stage of a phase exits and the phase retro is woken, a unit of retro_wakes" {
        val office = Office(walk = "H-2-prime", seed = "merged", robots = true)

        office.facts.set("status.entry_present", true)
        office.facts.set("plan.last_stage_exited", true)
        office.facts.set("plan.open_ended", false)
        office.send("teamlead", """{"kind": "stage-exit", "stage": "$STAGE"}""")

        retroWake(office) shouldBe listOf("retro_wakes", "office", "bora", 6L, 5L, 1L, "RET-3")
    }

    "what is left is what it was after a restart: the fold reads it from the records" {
        val office = Office()
        repeat(2) { office.send("teamlead", report) }

        office.restart()

        office.mailroom.state.budgets.getValue("status_reports" to "teamlead").left shouldBe 4L
        office.send("teamlead", report)
        office.mailroom.state.budgets.getValue("status_reports" to "teamlead").left shouldBe 3L
    }

    "a judgement voided at a start spends nothing: its message is judged again, once, and one unit is spent" {
        val office = Office()
        office.stopWriterAfter { it is BudgetRecord }

        shouldThrow<WriterStopped> { office.send("teamlead", report) }
        office.restart()

        val log = office.readBack()
        log.counted.filterIsInstance<BudgetRecord>().map { it.left } shouldBe listOf(5L)
        office.mailroom.state.budgets.getValue("status_reports" to "teamlead").left shouldBe 5L
    }
})

/** The one record of the Retro's wakes on [office]'s log, as its budget, subject, owner, ceiling, left, spent and rule. */
private fun retroWake(office: Office): List<Any?> = office.readBack().records<BudgetRecord>().single { it.budget == "retro_wakes" }
    .let { listOf(it.budget, it.subject, it.owner, it.ceiling, it.left, it.spent, it.rule) }
