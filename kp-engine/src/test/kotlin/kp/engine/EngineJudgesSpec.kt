package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.engine.Trigger.Arrival

/**
 * S1.2's five behaviours at the engine's `judge`: master's rule set as S1.0 loads it, a state folded from fixture
 * records, the facts given as a table.
 */
class EngineJudgesSpec : StringSpec({
    "a message whose requirements hold is delivered, and names the transition it fires and the counters it moves" {
        val state = folded(log(move("stage", STAGE, "assigned", "building")))
        val review = message("review-request", from = "coder-1", args = """{"attest": ["done_lines_hold"]}""")
        val facts = table("now" to NOW, "pr.ready" to true, "pr.head" to "abc", "ci.state(of=abc)" to "green",
            "list.tasks_open" to 0, "list.found_untriaged" to 0)

        val decision = supervised().judge(state, Arrival(review), facts)

        decision.outcome shouldBe Outcome.DELIVER
        decision.rule shouldBe "T-17"
        decision.moves shouldBe listOf(Move("stage", STAGE, "building", "ready_for_review", "T-17", mapOf("review_requests" to 1L)))
        decision.counted shouldBe mapOf("review_requests" to 1L)
    }

    "a message whose requirement fails is refused, naming the rule's id and the first failed requirement in the rules' own words" {
        val state = folded(log(move("stage", STAGE, "building", "stopped", extra = ""","counted":{"resumes":2}""")))
        val resume = message("triage", from = "principal", to = "coder", args = """{"outcome": "resume", "since": "2026-11-15T09:00:00Z"}""")
        val facts = table("now" to NOW, "list.sections_changed(since=2026-11-15T09:00:00Z)" to listOf("Found while doing"), "list.tasks_total" to 8)

        val decision = supervised().judge(state, Arrival(resume), facts)

        decision should refusedBy("T-13", "{counter: resumes, lt: {cap: resumes_per_stage}}")
        decision.requirement shouldBe "outcome=resume · task-count diff within R4.11 · no edit outside the Found section (observed) · counter resumes ≤ 2, the 3rd needs Bora" +
            // S4.12 T4: and what each arrow of the kind from the state lacked.
            " — none of triage's arrows from stopped holds: T-13 lacks {counter: resumes, lt: {cap: resumes_per_stage}} · T-14 lacks {arg: outcome, eq: recut}"
    }

    "a kind its sender's role does not own, a kind past its max_fires in its window, a thread past its hop cap and a body past its line cap are refused though no requirement says so" {
        val assigned = folded(log(move("stage", STAGE, "planned", "assigned")))
        val startedOnce = folded(log(move("stage", STAGE, "planned", "assigned"), *sent("m-panda-000050", "started", from = "coder-1")))
        val eightHops = folded(log(move("stage", STAGE, "planned", "assigned"),
            *sent("m-panda-000051", "stop", from = "coder-1", thread = "m-panda-000051"), *sent("m-panda-000052", "stop", from = "coder-1", thread = "m-panda-000051"),
            *sent("m-panda-000053", "stop", from = "coder-1", thread = "m-panda-000051"), *sent("m-panda-000054", "stop", from = "coder-1", thread = "m-panda-000051"),
            *sent("m-panda-000055", "stop", from = "coder-1", thread = "m-panda-000051"), *sent("m-panda-000056", "stop", from = "coder-1", thread = "m-panda-000051"),
            *sent("m-panda-000057", "stop", from = "coder-1", thread = "m-panda-000051"), *sent("m-panda-000058", "stop", from = "coder-1", thread = "m-panda-000051")))
        val fortyOneLines = (1..41).joinToString("\n")
        val facts = table("now" to NOW, "git.branch_exists" to true)
        val engine = supervised()

        engine.judge(assigned, Arrival(message("started", from = "teamlead")), facts) should refusedBy("started", "from: coder")
        engine.judge(startedOnce, Arrival(message("started", from = "coder-1")), facts) should refusedBy("started", "max_fires: 1, window: stage")
        engine.judge(eightHops, Arrival(message("started", from = "coder-1", thread = "m-panda-000051")), facts) should refusedBy("started", "caps.hops_per_thread: 8")
        engine.judge(assigned, Arrival(message("started", from = "coder-1", body = fortyOneLines)), facts) should refusedBy("started", "caps.body_lines: 40")
    }

    // S4.25 T1 (contracts.md §2.1, Amendment 102): eight seat hops on a thread — a seat's message is still refused by the cap,
    // and a nudge the mailroom sends there is not: the mailroom's own messages are neither counted nor refused by it.
    "on a thread holding eight seat hops a seat's message is refused naming caps.hops_per_thread, and a mailroom nudge is delivered" {
        val thread = "m-panda-000061"
        val seats = (61..68).flatMap { n -> sent("m-panda-0000$n", "stop", from = "coder-1", thread = thread).toList() }
        val nudges = (71..74).flatMap { n -> sent("m-panda-0000$n", "nudge", from = "mailroom", to = "coder-1", thread = thread, args = NUDGE).toList() }
        val eightHops = folded(log(move("stage", STAGE, "planned", "assigned"), *(seats + nudges).toTypedArray()))
        val sevenHops = folded(log(move("stage", STAGE, "planned", "assigned"), *(seats.dropLast(2) + nudges).toTypedArray()))
        val facts = table("now" to NOW, "git.branch_exists" to true, "refusals.today" to 0)
        val engine = supervised()

        eightHops.hops(thread) shouldBe 8
        engine.judge(eightHops, Arrival(message("started", from = "coder-1", thread = thread)), facts) should refusedBy("started", "caps.hops_per_thread: 8")
        engine.judge(sevenHops, Arrival(message("started", from = "coder-1", thread = thread)), facts).outcome shouldBe Outcome.DELIVER
        val nudge = message("nudge", from = "mailroom", by = "effect:T-71", to = "coder-1", thread = thread, args = NUDGE)
        engine.judge(eightHops, Arrival(nudge), facts).outcome shouldBe Outcome.DELIVER
    }

    "of two candidate transitions, the first in file order whose requirements hold is the one that fires" {
        val passed = folded(log(move("stage", STAGE, "in_review", "passed")))
        val merge = message("merge", from = "teamlead", to = "daemon")
        val audit = arrayOf("now" to NOW, "pr.head" to "abc", "pr.review_on(sha=abc)" to "approved", "ci.state(of=abc)" to "green", "pr.evidence_present" to true,
            "list.tasks_open" to 0, "project.proof_files" to 0, "list.found_untriaged" to 0)
        val strayChange = table(*audit, "git.stray_changes" to 1)
        val clean = table(*audit, "git.stray_changes" to 0)
        val frozenOnNoChangeToo = ruleSet(Edit("rules/stage-lifecycle.yaml", "  - fact: git.stray_changes\n    gt: 0", "  - fact: git.stray_changes\n    gte: 0"))

        supervised().judge(passed, Arrival(merge), strayChange).rule shouldBe "T-38"
        supervised().judge(passed, Arrival(merge), clean).rule shouldBe "T-35"
        supervised(frozenOnNoChangeToo).judge(passed, Arrival(merge), clean).rule shouldBe "T-35"
    }

    "every walk that needs no robot passes through the engine with the states the Python walker gives it" {
        engineTrace("approval-create-failure") shouldBe walkerTrace("approval-create-failure")
        engineTrace("body-lines-cap") shouldBe walkerTrace("body-lines-cap")
        engineTrace("H-3") shouldBe walkerTrace("H-3")
        engineTrace("H-3-rollback") shouldBe walkerTrace("H-3-rollback")
        engineTrace("no-roll-live-D-42") shouldBe walkerTrace("no-roll-live-D-42")
        engineTrace("reserved-model") shouldBe walkerTrace("reserved-model")
        // S4.8's three walks that need no robot.
        engineTrace("a-retired-seat-is-not-reported-gone") shouldBe walkerTrace("a-retired-seat-is-not-reported-gone")
        engineTrace("a-teamlead-asks-eleven-times-in-a-day") shouldBe walkerTrace("a-teamlead-asks-eleven-times-in-a-day")
        engineTrace("bora-answers-a-seat-four-times-in-a-stage") shouldBe walkerTrace("bora-answers-a-seat-four-times-in-a-stage")
        // S5.7 T1: a tell of the Admin's answered by its seat (FLAG_THREAD-10); an answer in reply to nothing refused.
        engineTrace("a-tell-of-the-admins-is-answered-by-its-seat") shouldBe walkerTrace("a-tell-of-the-admins-is-answered-by-its-seat")
        // S5.7 T4: the Admin speaks for the TeamLead — a kind he may not send himself delivered as its own, its guard still refusing.
        engineTrace("the-admin-speaks-for-the-teamlead") shouldBe walkerTrace("the-admin-speaks-for-the-teamlead")
        // S5.9 T3: the hand-over — delivered once its file passes and the phase before exited; refused from a seat, as a role, unsigned.
        engineTrace("a-hand-over-opens-the-phase") shouldBe walkerTrace("a-hand-over-opens-the-phase")
        engineTrace("a-hand-over-opens-the-phase").map { it.refused } shouldBe listOf(true, false, false, false, true)
        engineTrace("a-hand-over-waits-for-the-phase-before-to-exit") shouldBe walkerTrace("a-hand-over-waits-for-the-phase-before-to-exit")
        engineTrace("a-hand-over-sent-by-a-seat-is-refused") shouldBe walkerTrace("a-hand-over-sent-by-a-seat-is-refused")
        engineTrace("a-hand-over-spoken-for-a-role-or-unsigned-is-refused") shouldBe walkerTrace("a-hand-over-spoken-for-a-role-or-unsigned-is-refused")
        // S5.9 T4: a move said without --now passed over by a phase never handed over, in force from the hand-over; the hand-over's own.
        engineTrace("a-move-said-without-now-waits-for-the-next-hand-over") shouldBe walkerTrace("a-move-said-without-now-waits-for-the-next-hand-over")
        engineTrace("a-move-said-without-now-waits-for-the-next-hand-over").last().refused shouldBe false
        engineTrace("a-move-said-without-now-is-in-force-from-the-hand-over") shouldBe walkerTrace("a-move-said-without-now-is-in-force-from-the-hand-over")
        engineTrace("a-move-said-without-now-is-in-force-from-the-hand-over").last().refused shouldBe true
        engineTrace("a-position-the-hand-over-sets-is-the-phases-own") shouldBe walkerTrace("a-position-the-hand-over-sets-is-the-phases-own")
        // S5.9 T7, T9: a re-plan refused uncounted, delivered counted, completed the Admin's alone; none before a hand-over.
        engineTrace("a-re-plan-of-a-phase-handed-over-is-pushed-and-told") shouldBe walkerTrace("a-re-plan-of-a-phase-handed-over-is-pushed-and-told")
        engineTrace("a-re-plan-waits-for-a-hand-over") shouldBe walkerTrace("a-re-plan-waits-for-a-hand-over")
        // S5.9 T10: the Admin's reverse of a changed done sentence before midnight, refused twice and after it.
        engineTrace("a-changed-done-sentence-stands-until-midnight") shouldBe walkerTrace("a-changed-done-sentence-stands-until-midnight")
        // S5.9 T11, T12: the Principal asks a phase handed over's exit, the TeamLead any other's; a testing stage has no cap of tasks.
        engineTrace("a-phase-handed-over-exits-by-the-principals-request") shouldBe walkerTrace("a-phase-handed-over-exits-by-the-principals-request")
        engineTrace("a-phase-never-handed-over-keeps-the-teamleads-exit") shouldBe walkerTrace("a-phase-never-handed-over-keeps-the-teamleads-exit")
        engineTrace("a-testing-stage-has-no-cap-of-tasks-and-is-paid-from-the-reserve") shouldBe walkerTrace("a-testing-stage-has-no-cap-of-tasks-and-is-paid-from-the-reserve")
        // S4.14's two: the push's facts are the engine's, read from the record the step's facts describe.
        engineTrace("a-conflict-outside-the-offices-files-goes-to-the-principal") shouldBe walkerTrace("a-conflict-outside-the-offices-files-goes-to-the-principal")
        engineTrace("a-settled-push-is-told-to-the-teamlead") shouldBe walkerTrace("a-settled-push-is-told-to-the-teamlead")
        // S4.12's one that needs no robot: a triage that finds a Retro note changed.
        engineTrace("a-retro-note-does-not-block-a-triage") shouldBe walkerTrace("a-retro-note-does-not-block-a-triage")
        // S4.15's one (D-183): the issue persona is the Reaper, and its one kind, the attack plan, is delivered.
        engineTrace("the-reaper-sends-the-attack-plan") shouldBe walkerTrace("the-reaper-sends-the-attack-plan")
        engineTrace("the-reaper-sends-the-attack-plan").map { it.refused } shouldBe listOf(false)
        // S4.17's one (D-205): a stage further off is refused, one of the current wave without a list is told to Bora.
        engineTrace("a-stage-of-the-current-wave-without-a-list-is-told") shouldBe walkerTrace("a-stage-of-the-current-wave-without-a-list-is-told")
        engineTrace("a-stage-of-the-current-wave-without-a-list-is-told").map { it.refused } shouldBe listOf(true, false)
    }
})

/** A nudge's args, as an arrow's emit writes them. */
private const val NUDGE = """{"rule":"T-71","failed_guard":"the roll is made"}"""
