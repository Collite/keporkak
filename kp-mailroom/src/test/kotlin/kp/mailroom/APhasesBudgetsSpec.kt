package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.engine.Datum
import kp.engine.FactRef
import kp.model.BudgetRecord
import kp.model.Fact

/**
 * KP/P5/S5.9 T5, T6 (contracts.md §3, §4 "For S5.9", Amendment 136; D-353, D-364; architecture.md §10.12): a phase handed over has three
 * budgets — stages, tokens, days — and a reserve, each a `budget` record whose subject is the phase, started at its hand-over's number.
 * A stage's proposal spends a stage; a turn booked to a stage of the phase is booked to the phase too, its tokens as units, and a day's
 * sum of the turns' tokens counts it once; the first booking of a company day spends a day. At the end of any the phase goes to
 * `stopped`, a hold whose release is the Admin's: nothing new is proposed; his top-up opens it again. A phase never handed over has
 * none of them, and no record of one is written. The seam: the mailroom, its facts and performer faked.
 */
class APhasesBudgetsSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    val phase = "KP/P2"
    fun byPhase(vararg pairs: Pair<String, String>) = Datum.Fields(mapOf(phase to Datum.Fields(pairs.associate { (key, value) -> key to Datum.Text(value) })))
    val budget = arrayOf("stages" to "2", "reserve" to "1", "tokens" to "3000", "days" to "5")
    fun Office.handOver() {
        facts.set(mapOf("handover.passes" to Datum.Bool(true), "handover.positions" to byPhase(), "handover.budget" to byPhase(*budget),
            "list.tests_without_level" to Datum.of(0)))
        val args = """{"file": "phase-p2.md", "phase": "$phase", "positions": {}, "budget": {${budget.joinToString(", ") { (key, value) -> "\"$key\": \"$value\"" }}}}"""
        bora("""{"kind": "hand-over", "subject": "hand P2 over", "args": $args}""").status shouldBe Status.DELIVERED
    }
    fun Office.turn(tokens: Long) = mailroom.recorded(FactRef("seat.usage", mapOf("seat" to Datum.Text("coder-1"), "window" to Datum.Text("turn"))), Datum.of(tokens), STAGE, "turn ended")
    fun Office.phaseRecords() = readBack().records<BudgetRecord>().filter { it.subject == phase }.map { listOf(it.budget, it.spent, it.left, it.tokens) }

    "a proposal spends a stage and the day; a turn is booked to the stage and to the phase, its tokens counted once in the day's sum" {
        val office = Office(phases = mapOf("KP/P1" to "exited"))
        office.handOver()
        office.mailroom.state.machine("phase", phase)?.state shouldBe "handed_over"
        office.phaseRecords() shouldBe emptyList()

        office.play("assignment-proposal")
        office.turn(1200)

        office.phaseRecords() shouldBe listOf(
            listOf("phase_days", 1L, 4L, null), listOf("phase_stages", 1L, 1L, null),
            listOf("phase_tokens", 1200L, 1800L, null),
        )
        office.readBack().records<BudgetRecord>().mapNotNull { it.tokens }.sum() shouldBe 1200L
        // The day is spent once: a second turn the same day spends no day.
        office.turn(300)
        office.phaseRecords().count { it.first() == "phase_days" } shouldBe 1
    }

    "a budget that runs out stops the phase — a hold of the Admin's, no proposal — and his top-up opens it again" {
        val office = Office(phases = mapOf("KP/P1" to "exited"), others = mapOf("KP/P2/S2.2" to "planned"))
        office.handOver()
        office.play("assignment-proposal")
        office.turn(3500)

        office.readBack().records<Fact>().filter { it.fact == "budget.out" }.size shouldBe 1
        office.mailroom.state.machine("phase", phase)?.state shouldBe "stopped"
        office.mailroom.state.holds.values.map { listOf(it.id, it.by, it.owner) } shouldBe listOf(listOf(phase, "PHASE-07", "bora"))
        val next = office.send("teamlead", """{"kind": "assignment-proposal", "stage": "KP/P2/S2.2", "subject": "the next", "args": {"role": "coder", "level": "L2", "seat": "coder-2"}}""")
        next should refusedBy("assignment-proposal", "{not: {fact: phase.state, eq: stopped}}")

        office.bora("""{"kind": "top-up", "subject": "more tokens", "args": {"budget": "phase_tokens", "units": 1000, "phase": "$phase"}}""").status shouldBe Status.DELIVERED
        office.mailroom.state.machine("phase", phase)?.state shouldBe "handed_over"
        office.mailroom.state.holds shouldBe emptyMap()
    }

    "a stopped phase holds no stage in flight: its stage goes on to its exit, the phase still stopped (Where it breaks, T6)" {
        val office = Office(phases = mapOf("KP/P1" to "exited"))
        office.handOver()
        office.play("assignment-proposal")
        office.turn(3500)
        office.mailroom.state.machine("phase", phase)?.state shouldBe "stopped"

        office.play("approval", "assign", "started", "stop", "triage", "review-request", "triage", "pin-stage",
            "ruling-request", "ruling", "review-bind", "verdict", "repair-done", "re-verdict", "merge", "stage-exit")
        office.stage() shouldBe "exited"
        office.mailroom.state.machine("phase", phase)?.state shouldBe "stopped"
    }

    "a re-plan the Admin signs opens a stopped phase too; the Principal's leaves it stopped" {
        val office = Office(phases = mapOf("KP/P1" to "exited"))
        office.handOver()
        office.play("assignment-proposal")
        office.turn(3500)
        office.mailroom.state.machine("phase", phase)?.state shouldBe "stopped"
        office.facts.set(mapOf("list.fence_complete" to Datum.Bool(true), "list.tasks_total" to Datum.of(8), "list.lines" to Datum.of(120)))
        val replan = """{"kind": "re-plan", "stage": "$STAGE", "subject": "fewer tokens", "args": {"file": "tasks-p2-s2.1-x.md", "reason": "fewer turns"}}"""

        office.send("principal", replan) should refusedBy("PHASE-10", "{signed: bora}")
        office.mailroom.state.machine("phase", phase)?.state shouldBe "stopped"
        office.bora(replan).status shouldBe Status.DELIVERED
        office.mailroom.state.machine("phase", phase)?.state shouldBe "handed_over"
        office.mailroom.state.holds shouldBe emptyMap()
    }

    "KP S5.9 T12 (D-364): the testing stage's proposal is paid from the phase's reserve, not from its stages" {
        val office = Office(phases = mapOf("KP/P1" to "exited"))
        office.handOver()
        office.facts.set("list.kind", "testing")
        office.play("assignment-proposal")

        office.phaseRecords().filter { it.first() != "phase_days" } shouldBe listOf(listOf("phase_reserve", 1L, 0L, null))
    }

    "KP S5.9 T5 (R2): a phase's budget that starts dark lights at its last unit and tells; one lit from its start — of one unit — triggers nothing" {
        fun lit(office: Office) = office.readBack().records<Fact>().filter { it.fact == "budget.lit" }.map { it.json["params"]!!.toString() }
        // Stages, two: the first proposal leaves one — the light goes on in that judgement, reported once (the Principal's, POOL-25).
        val two = Office(phases = mapOf("KP/P1" to "exited"))
        two.handOver()
        two.play("assignment-proposal")
        lit(two) shouldBe listOf("""{"budget":"phase_stages","subject":"$phase","owner":"principal","left":1,"ceiling":2,"type":"sudo kp budget phase_stages +1 $phase"}""")
        // The reserve, one: lit from its start, so its first spending is shown lit and reports nothing.
        val one = Office(phases = mapOf("KP/P1" to "exited"))
        one.handOver()
        one.facts.set("list.kind", "testing")
        one.play("assignment-proposal")
        one.readBack().records<BudgetRecord>().single { it.budget == "phase_reserve" }.light shouldBe true
        lit(one) shouldBe emptyList()
    }

    "a phase never handed over has no budget of its own: a proposal and a turn write none" {
        val office = Office()
        office.play("assignment-proposal")
        office.turn(1200)

        office.phaseRecords() shouldBe emptyList()
        office.mailroom.state.machine("phase", phase) shouldBe null
    }
})
