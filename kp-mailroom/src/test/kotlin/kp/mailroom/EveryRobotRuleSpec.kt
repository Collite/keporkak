package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kp.model.Held
import kp.model.Op
import kp.model.plain
import kotlin.time.Duration.Companion.minutes

/** The robot rules an office's log shows fired: a message or a hold `by: robot:<rule>`, or a wake that names its rule. */
private fun Office.fired(): Set<String> = readBack().let { log ->
    val by = (log.messages.map { it.by } + log.records<Held>().map { it.by }).filter { it.startsWith("robot:") }.map { it.removePrefix("robot:") }
    by + log.records<Op>().mapNotNull { (it.plain()["with"] as? Map<*, *>)?.get("rule") as? String }
}.toSet()

/** An office on H-2′'s facts with the robots host on, its stage in [seed], at 22:00 on H-2′'s night. */
private fun night(seed: String? = "building", counters: String = "{}", seatStates: Map<String, String> = emptyMap()) =
    Office(walk = "H-2-prime", seed = seed, counters = counters, robots = true, at = "2026-11-13T22:00:00Z", seatStates = seatStates)

/**
 * KP S5.10: an office on H-2′'s night with a delegation in force that admits every item the Deputy's robot hears for the Admin: its
 * seat is woken for each (DEP-17 to DEP-21), and an act under it is the Deputy's for him. A ruling-request only the pool's robot raised:
 * one a seat asked no delegation may admit (the Admin's limit, m-dsk-038501).
 */
private fun delegated(seed: String? = "building", extra: String = "") = Office(walk = "H-2-prime", seed = seed, robots = true, at = "2026-11-13T22:00:00Z", rules = {
    delegation("first", "version: 1\nid: first\nwords: |\n  Answer what the office asks of me, as I would.\npattern:\n- item: kind\n" +
        "  in: [ruling-request, assignment-proposal, classify-request, recut-notice, budget-light]\n" +
        "- any:\n  - item: kind\n    ne: ruling-request\n  - item: seat\n    eq: pool\n" + extra)
})

/** KP S5.10: the pool's ruling-request to the Admin — a robot's item, which a delegation may admit. */
private fun Office.poolAsks(): Answer = script("pool", """{"kind": "ruling-request", "to": "bora", "stage": "$STAGE", "args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "resume", "citation": "project:STATUS.md"}}""")

/** The Deputy's wakes a rule of the robot asked, by the rule's id. */
private fun Office.wakesBy(rule: String): Int = readBack().records<Op>().count { it.op == "seat.wake" && it.phase == "requested" && (it.plain()["with"] as? Map<*, *>)?.get("rule") == rule }

/** The robot's hold of [id], by its rule: `robot:<rule>`, or null when it is not held. */
private fun Office.heldBy(id: String): String? = readBack().records<Held>().lastOrNull { it.id == id }?.by

/** The same, with Bora gone away: the Deputy is active. */
private fun away(seed: String? = "building") = night(seed).apply { bora("""{"kind": "away"}""") }

/**
 * S1.4's DONE — every executed robot rule on master is triggered by a spec, and each spec's name says which. A spec
 * plays what the rule's `when` describes and passes when the log shows the rule fired.
 */
class EveryRobotRuleSpec : StringSpec() {
    private val named = LinkedHashSet<String>()

    private fun rule(id: String, what: String, scenario: () -> Office) {
        named += id
        "$id — $what" { scenario().fired() shouldContain id }
    }

    init {
        afterTest { Office.checkAndCloseAll() }

        // ---- the Deputy (robots/deputy.yaml): active while Bora is absent

        rule("DEP-1", "a proposal to Bora while he is away, its stage in no queue of his: held, hold to the asker, the shadow woken") {
            away(seed = null).apply { send("teamlead", """{"kind": "assignment-proposal", "stage": "$STAGE", "args": {"role": "coder", "level": "senior", "seat": "coder-1"}}""") }
        }
        rule("DEP-2", "a proposal for a stage in Bora's signed queue: queued-approval to the TeamLead") {
            night(seed = null).apply {
                bora("""{"kind": "queue-approval", "args": {"stages": ["$STAGE"]}}""")
                bora("""{"kind": "away"}""")
                send("teamlead", """{"kind": "assignment-proposal", "stage": "$STAGE", "args": {"role": "coder", "level": "senior", "seat": "coder-1"}}""")
            }
        }
        rule("DEP-3", "a merge while Bora is away: held, hold to the TeamLead") {
            away(seed = "passed").apply { send("teamlead", """{"kind": "merge", "stage": "$STAGE"}""") }
        }
        rule("DEP-14", "a release while Bora is away: held, hold to the TeamLead") {
            away(seed = "merged").apply { send("teamlead", """{"kind": "release", "stage": "$STAGE"}""") }
        }
        rule("DEP-15", "a deploy-request while Bora is away: held, hold to the TeamLead") {
            away(seed = "released").apply { send("teamlead", """{"kind": "deploy-request", "stage": "$STAGE", "args": {"pin": "image-head-1", "smoke": "the stage smoke"}}""") }
        }
        rule("DEP-4", "two FIX FIRST in a row on one stage: anomaly-stop to the TeamLead") {
            night(seed = "in_review", seatStates = mapOf("coder-1" to "busy")).apply {
                bora("""{"kind": "away"}""")
                val first = send("reviewer-1", """{"kind": "verdict", "stage": "$STAGE", "args": {"verdict": "FIX FIRST", "sha": "head-1", "blockers": [{"id": "B1"}], "follow_ups": []}}""")
                facts.set(STAGE, "pr.head", "head-2"); facts.set(STAGE, "pr.commits_since", 1); facts.set(STAGE, "pr.blocker_responses", listOf("B1"))
                send("coder-1", """{"kind": "repair-done", "stage": "$STAGE", "args": {"verdict": "${first.id}"}}""")
                send("reviewer-1", """{"kind": "re-verdict", "stage": "$STAGE",
                    "args": {"verdict": "FIX FIRST", "sha": "head-2", "blockers": [{"id": "B1"}], "reviewed": ["B1"], "new_findings": [], "follow_ups": []}}""")
            }
        }
        rule("DEP-5", "two seat-gone events within an hour: anomaly-stop to the Pool Manager") {
            away().apply {
                changed("seat.process_gone", true, stage = STAGE, params = mapOf("seat" to "coder-1"))
                clock.advance(10.minutes)
                changed("seat.process_gone", true, stage = STAGE, params = mapOf("seat" to "coder-1"))
            }
        }
        rule("DEP-6", "consumption above twice the daily median: anomaly-stop to the Pool Manager") {
            away().apply { changed("budget.vs_daily_median", 2.5, params = mapOf("subscription" to "claude")) }
        }
        rule("DEP-7", "a stray change in a main checkout: anomaly-stop to the TeamLead") {
            away().apply { changed("git.stray_changes", 1, stage = STAGE, params = mapOf("office" to "panda")) }
        }
        rule("DEP-8", "Bora's presence turns present: the digest to Bora") {
            away().apply { command(signed = true) }
        }
        rule("DEP-9", "a classify-request to Bora while he is away: held, hold to the asker") {
            away().apply { send("reviewer-1", """{"kind": "classify-request", "stage": "$STAGE", "args": {"question": "blocker?", "default": "follow-up"}}""") }
        }
        rule("DEP-10", "a ruling-request to Bora while he is away: held, hold to the asker") {
            away().apply { send("teamlead", """{"kind": "ruling-request", "stage": "$STAGE", "args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "resume", "citation": "project:STATUS.md"}}""") }
        }
        rule("DEP-11", "a phase-exit-request to Bora while he is away: held, hold to the asker") {
            away().apply { send("teamlead", """{"kind": "phase-exit-request", "stage": "$STAGE", "args": {"attest": ["floors_checked"]}}""") }
        }
        rule("DEP-12", "a recut-notice to Bora while he is away: held, hold to the asker") {
            away().apply { send("teamlead", """{"kind": "recut-notice", "stage": "$STAGE"}""") }
        }
        rule("DEP-13", "a computer-use-session to Bora while he is away, the office's class B: held, hold to the asker") {
            away().apply {
                facts.set("office.computer_use", "B")
                send("qa", """{"kind": "computer-use-session", "stage": "$STAGE", "args": {"task": "T5", "done": "D1", "purpose": "the page in a real browser"}}""")
            }
        }

        // ---- the Deputy by delegation (KP S5.10): an item a delegation admits wakes its seat, present or away

        rule("DEP-17", "a ruling-request to Bora that a delegation admits: the Deputy's seat woken to act") {
            delegated().apply { script("pool", """{"kind": "ruling-request", "to": "bora", "stage": "$STAGE", "args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "resume", "citation": "project:STATUS.md"}}""") }
        }
        rule("DEP-18", "an assignment-proposal to Bora that a delegation admits: the Deputy's seat woken to act") {
            delegated(seed = null).apply { send("teamlead", """{"kind": "assignment-proposal", "stage": "$STAGE", "args": {"role": "coder", "level": "senior", "seat": "coder-1"}}""") }
        }
        rule("DEP-19", "a classify-request to Bora that a delegation admits: the Deputy's seat woken to act") {
            delegated().apply { send("reviewer-1", """{"kind": "classify-request", "stage": "$STAGE", "args": {"question": "blocker?", "default": "follow-up"}}""") }
        }
        rule("DEP-20", "a recut-notice to Bora that a delegation admits: the Deputy's seat woken to act") {
            delegated(seed = "recut").apply { send("teamlead", """{"kind": "recut-notice", "stage": "$STAGE"}""") }
        }
        rule("DEP-21", "a budget's light told to Bora that a delegation admits: the Deputy's seat woken to act") {
            delegated().apply { send("pool", """{"kind": "budget-light", "to": "bora", "args": {"budget": "retro_wakes", "subject": "office", "left": 0, "ceiling": 2, "type": "sudo kp budget retro_wakes +1"}}""") }
        }
        rule("DEP-16", "the Admin's second reversal of an act under one delegation: delegation-ended to the Admin") {
            delegated().apply {
                repeat(2) {
                    val asked = script("pool", """{"kind": "ruling-request", "to": "bora", "stage": "$STAGE", "args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "resume", "citation": "project:STATUS.md"}}""")
                    val act = send("deputy-1", """{"kind": "ruling", "re": "${asked.id}", "under": "first", "stage": "$STAGE", "args": {"outcome": "resume"}}""")
                    bora("""{"kind": "reverse", "re": "${act.id}", "args": {"digest_item": "${act.id}", "severity": "minor"}}""")
                }
            }
        }

        // ---- the Pool Manager (robots/pool.yaml): always active

        rule("POOL-1", "a seat's process gone, no tool call open, under the stage's cap: seat-gone to the TeamLead") {
            night().apply { changed("seat.process_gone", true, stage = STAGE, params = mapOf("seat" to "coder-1")) }
        }
        rule("POOL-11", "a seat's process gone at the stage's cap of seat-gone events: pause to the seat") {
            night(counters = """{"seat_gone_events": 3}""").apply { changed("seat.process_gone", true, stage = STAGE, params = mapOf("seat" to "coder-1")) }
        }
        rule("POOL-12", "a seat's protocol closed, no tool call open, under the stage's cap: seat-gone to the TeamLead") {
            night().apply { changed("seat.protocol_closed", true, stage = STAGE, params = mapOf("seat" to "coder-1")) }
        }
        rule("POOL-13", "a seat's protocol closed at the stage's cap of seat-gone events: pause to the seat") {
            night(counters = """{"seat_gone_events": 3}""").apply { changed("seat.protocol_closed", true, stage = STAGE, params = mapOf("seat" to "coder-1")) }
        }
        rule("POOL-14", "a re-seat that is ok — its prompt replayed the inbox (D-107): re-seated to the TeamLead") {
            night().apply { changed("seat.process_gone", true, stage = STAGE, params = mapOf("seat" to "coder-1")) }
        }
        rule("POOL-22", "a re-seat that failed — its stage's worktree folder missing (S4.21): a ruling-request to Bora, default reseat, the seat") {
            night().apply {
                operations.failing["seat.reseat"] = "the working directory does not exist: creating it is worktree.create's"
                changed("seat.process_gone", true, stage = STAGE, params = mapOf("seat" to "coder-1"))
            }
        }
        rule("POOL-2", "a seat silent past the watchdog, no tool call open: kill to the seat") {
            night().apply { changed("seat.silent_for", "6m", stage = STAGE, params = mapOf("seat" to "coder-1")) }
        }
        rule("POOL-3", "a seat's context past the health threshold: compact to the seat") {
            night().apply { changed("seat.context_used", 0.8, stage = STAGE, params = mapOf("seat" to "coder-1")) }
        }
        rule("POOL-4", "a seat's third refusal of the day: pause to the seat") {
            night().apply { repeat(3) { send("coder-1", """{"kind": "started", "stage": "$STAGE"}""") } }
        }
        rule("POOL-5", "an anomaly-stop that names a seat: pause to that seat") {
            away().apply { changed("git.stray_changes", 1, stage = STAGE, params = mapOf("office" to "panda")) }
        }
        rule("POOL-15", "an anomaly-stop whose target is provisioning: pause to the Pool Manager") {
            away().apply { changed("budget.vs_daily_median", 2.5, params = mapOf("subscription" to "claude")) }
        }
        rule("POOL-6", "a ruling that clears the cause of a pause: resume to the seat") {
            night().apply {
                val stop = send("coder-1", """{"kind": "stop", "stage": "$STAGE", "args": {"sc": "SC-3"}}""")
                bora("""{"kind": "ruling", "re": "${stop.id}", "args": {"outcome": "cleared", "seat": "coder-1", "cause": "anomaly-stop"}}""")
            }
        }
        rule("POOL-19", "a ruling cleared that names the seat and no cause — Bora's answer to POOL-4's request: resume to the seat") {
            night().apply {
                repeat(3) { send("coder-1", """{"kind": "started", "stage": "$STAGE"}""") }
                val asked = readBack().messages.last { it.kind == "ruling-request" }
                bora("""{"kind": "ruling", "re": "${asked.id.value}", "args": {"outcome": "cleared", "seat": "coder-1"}}""")
            }
        }
        rule("POOL-7", "a subscription's consumption past a warning of pool/budgets.yaml: the report mode woken") {
            night().apply { changed("budget.consumption", 0.75, params = mapOf("subscription" to "claude", "window" to "subscription")) }
        }
        rule("POOL-8", "a session-request to remove an idle seat: retire to the seat") {
            night(seatStates = mapOf("coder-1" to "idle")).apply {
                send("teamlead", """{"kind": "session-request", "stage": "$STAGE", "args": {"action": "remove", "seat": "coder-1"}}""")
            }
        }
        rule("POOL-16", "seats in use above a slot limit: the provision mode woken") {
            night().apply { changed("budget.slots_over", 1, params = mapOf("dimension" to "office")) }
        }
        rule("POOL-17", "a standing seat of the office the log does not hold live: its session-report to the TeamLead (S4.0)") {
            night().apply {
                facts.set("pool.standing_missing", true)
                changed("pool.standing_missing", true, params = mapOf("seat" to "teamlead-1", "role" to "teamlead"))
            }
        }
        rule("POOL-18", "a stage in an active state with nothing in flight past the stall threshold: a ruling-request to Bora (S4.13)") {
            night().apply { changed("stage.quiet_for", "70m", stage = STAGE, params = mapOf("stage" to STAGE)) }
        }
        rule("POOL-20", "a stage has exited — the exit's own nudge, after its push — and the office holds a TeamLead's seat: compact to it, cause stage exited (S4.16, S4.17)") {
            night(seed = "merged").apply {
                facts.set("status.entry_present", true)
                facts.set("seat.name", mapOf("teamlead" to "teamlead-1"))
                send("teamlead", """{"kind": "stage-exit", "stage": "$STAGE"}""")
            }
        }
        rule("POOL-21", "a stage has exited — the exit's own nudge, after its push — and the office holds a Principal's seat: compact to it, cause stage exited (S4.16, S4.17)") {
            night(seed = "merged").apply {
                facts.set("status.entry_present", true)
                facts.set("seat.name", mapOf("principal" to "principal-1"))
                send("teamlead", """{"kind": "stage-exit", "stage": "$STAGE"}""")
            }
        }
        rule("POOL-9", "a tool call open past the watch limit: the report mode woken") {
            night().apply { changed("seat.tool_call_open_for", "61m", stage = STAGE, params = mapOf("seat" to "coder-1")) }
        }
        rule("POOL-10", "an assign whose deadline passed, its seat gone: seat-gone to the TeamLead") {
            night(seed = "assigned").apply {
                send("teamlead", """{"kind": "assign", "stage": "$STAGE", "args": {"seat": "coder-1"}}""")
                facts.set(STAGE, "seat.process_gone", true)
                clock.advance(16.minutes)
                mailroom.tick()
            }
        }

        // ---- the TeamLead (robots/teamlead.yaml, S4.13): always active, wakes its own seat only

        rule("TL-1", "the plan holds a stage that can be proposed: the TeamLead's seat woken in propose") {
            night(seed = null).apply { changed("plan.proposable", 1, params = mapOf("effort" to "KP")) }
        }
        // S4.26 (D-272, Amendment 104): a stage proposed while the office is to be swapped would start on the old daemon.
        "TL-1 is silent while an install of the office is owed: the plan holds a stage to propose, and nobody is woken" {
            val office = night(seed = null).apply {
                facts.set("office.install_owed", true)
                changed("plan.proposable", 1, params = mapOf("effort" to "KP"))
            }
            office.fired() shouldNotContain "TL-1"
        }
        // S4.27 (Amendment 106): when the install ends the daemon reports plan.proposable again, and TL-1 is the wake.
        "TL-1 wakes the TeamLead when plan.proposable is reported again once no install is owed" {
            val office = night(seed = null).apply {
                facts.set("office.install_owed", true)
                changed("plan.proposable", 1, params = mapOf("effort" to "KP"))
                facts.set("office.install_owed", false)
                changed("plan.proposable", 1, params = mapOf("effort" to "KP"))
            }
            office.fired() shouldContain "TL-1"
        }

        // S5.17 T5 (P5 retro item 13): a coder's STUCK: line wakes the TeamLead at once; it holds no merge.
        rule("TL-2", "a Found line of a stage's list begins STUCK: — the TeamLead's seat woken in stuck (S5.17)") {
            night().apply {
                facts.set("list.found_stuck", listOf("STUCK: the push is refused; I hold nothing unpushed"))
                changed("list.found_stuck", listOf("STUCK: the push is refused; I hold nothing unpushed"), stage = STAGE, params = mapOf("stage" to STAGE))
            }
        }
        // S5.17 T8 (P5 retro item 14): a wake to propose that led to no proposal is given again, then told to Bora once.
        rule("TL-3", "a wake to propose that led to no proposal of its effort ten minutes ago: the TeamLead's seat woken in propose again (S5.17)") {
            night(seed = null).apply {
                facts.set("plan.proposable", 2)
                facts.set("plan.unproposed_for", "10m")
                changed("plan.unproposed_for", "10m", params = mapOf("effort" to "KT"))
            }
        }
        rule("TL-4", "three wakes to propose again led to no proposal of the effort: a status-report to Bora, once (S5.17)") {
            night(seed = null).apply {
                facts.set("plan.proposable", 2)
                facts.set("plan.unproposed_for", "40m")
                changed("plan.unproposed_for", "40m", params = mapOf("effort" to "KT"))
            }
        }

        // ---- the Retro (robots/retro.yaml): always active, wakes its own seat only

        // S4.6 (Amendment 119): the scheduled seats' two and the Reaper's clock.
        rule("POOL-23", "a scheduled seat the log does not hold live, with work waiting for it: its session-report to the TeamLead (S4.6)") {
            night().apply {
                facts.set("pool.scheduled_owed", true)
                changed("pool.scheduled_owed", true, params = mapOf("seat" to "reaper-1", "role" to "reaper"))
            }
        }
        rule("POOL-24", "a scheduled seat whose job is done, or that died in it: retire to the seat (S4.6)") {
            night().apply {
                facts.set("seat.job_done", true)
                changed("seat.job_done", true, params = mapOf("seat" to "reaper-1"))
            }
        }
        // KP S5.5 T5: a budget's light turns on — the TeamLead's fifth status report of a day.
        rule("POOL-25", "a budget's light goes on: budget-light to its owner, with the line that adds to it (S5.5)") {
            night().apply {
                repeat(5) { send("teamlead", """{"kind": "status-report", "subject": "where I stand", "args": {"doing_now": "in review", "after_approval": "the exit"}}""") }
            }
        }
        rule("REAP-1", "the office's schedule gives the Reaper's scan a time of day that has passed today: the scan mode woken (S4.6)") {
            night().apply {
                facts.set("clock.due", true)
                changed("clock.due", true, params = mapOf("name" to "reaper-scan"))
            }
        }
        // KP S5.11: the nightly run — QA's robot on the clock, on a red integration run, on each spec taken out run apart — and a
        // red master, the TeamLead's robot.
        rule("QA-7", "the office's schedule gives the nightly run a time of day that has passed today: nightly-run to the daemon (S5.11)") {
            night().apply {
                facts.set("clock.due", true)
                changed("clock.due", true, params = mapOf("name" to "nightly"))
            }
        }
        rule("QA-8", "the nightly's integration run ended red: nightly-red to the TeamLead (S5.11)") {
            night().apply {
                facts.set("nightly.run", "red")
                changed("nightly.run", "red", params = mapOf("repo" to "kp-toy", "run" to "19920"))
            }
        }
        rule("QA-9", "a spec taken out passed in the nightly's apart part: taken-out-result, passed (S5.11)") {
            night().apply {
                facts.set("nightly.taken_out", "green")
                changed("nightly.taken_out", "green", params = mapOf("repo" to "kp-toy", "run" to "19921", "spec" to "lib:AClockSpec", "issue" to "7"))
            }
        }
        rule("QA-10", "a spec taken out failed in the nightly's apart part: taken-out-result, failed (S5.11)") {
            night().apply {
                facts.set("nightly.taken_out", "red")
                changed("nightly.taken_out", "red", params = mapOf("repo" to "kp-toy", "run" to "19921", "spec" to "lib:AClockSpec", "issue" to "7"))
            }
        }
        rule("TL-5", "master's whole check red after a merge: the TeamLead's seat woken in red-master (S5.11)") {
            night(seed = "merged").apply {
                facts.set("master.check", "red")
                changed("master.check", "red", params = mapOf("repo" to "kp-toy"))
            }
        }
        rule("TL-6", "the whole check the office started beside the review ended green on a passed stage: the TeamLead's seat woken in land (S6.7)") {
            night(seed = "passed").apply {
                facts.set("whole.run", "green")
                changed("whole.run", "green", stage = STAGE, params = mapOf("stage" to STAGE, "repo" to "keporkak", "run" to "19930"))
            }
        }
        rule("TL-7", "the whole check beside the review was cancelled again after the office asked it again: a ticket to the Admin that passes over it in one line (S6.7 T8)") {
            night(seed = "passed").apply {
                facts.set("whole.run", "cancelled")
                facts.set("whole.again", 1)
                changed("whole.run", "cancelled", stage = STAGE, params = mapOf("stage" to STAGE, "repo" to "keporkak", "run" to "19930"))
            }
        }
        rule("RET-1", "a stage exits after a FIX FIRST or a stop: the stage-retro mode woken") {
            night(seed = "merged", counters = """{"fix_rounds": 1}""").apply {
                facts.set("status.entry_present", true)
                send("teamlead", """{"kind": "stage-exit", "stage": "$STAGE"}""")
            }
        }
        rule("RET-2", "the 5th clean exit since the last stage-retro: the stage-retro mode woken") {
            val stages = (1..5).map { "KP/P4/S4.$it" }
            Office(walk = "H-2-prime", others = stages.associateWith { "merged" }, robots = true).apply {
                facts.set("status.entry_present", true)
                stages.forEach { stage -> send("teamlead", """{"kind": "stage-exit", "stage": "$stage"}""") }
            }
        }
        rule("RET-3", "the last stage of a phase exits: the phase-retro mode woken") {
            night(seed = "merged").apply {
                facts.set("status.entry_present", true)
                facts.set("plan.last_stage_exited", true)
                // S5.6 T14: a phase whose row does not say open-ended.
                facts.set("plan.open_ended", false)
                send("teamlead", """{"kind": "stage-exit", "stage": "$STAGE"}""")
            }
        }

        // KP S5.10 T5 (B1 of review-097): the robot reads a delegation's pattern too — to wake the Deputy's seat (DEP-17) and to let an
        // item go unheld while the Admin is away (DEP-10). A delegation past its end, or one two reversals ended, admits nothing there:
        // the item is held as on master and no seat is woken.
        "DEP-17 and DEP-10 — a delegation past its end admits nothing to the robot: no Deputy woken, the pool's ruling-request held" {
            delegated(extra = "ends: '2026-11-01'\n").apply {
                bora("""{"kind": "away"}""")
                val asked = poolAsks()
                wakesBy("DEP-17") shouldBe 0
                heldBy(asked.id) shouldBe "robot:DEP-10"
            }
            // Its end not yet come: admitted, woken, not held.
            delegated(extra = "ends: '2026-12-01'\n").apply {
                bora("""{"kind": "away"}""")
                val asked = poolAsks()
                wakesBy("DEP-17") shouldBe 1
                heldBy(asked.id) shouldBe null
            }
        }
        "DEP-17 and DEP-10 — a delegation two reversals ended admits nothing to the robot: no Deputy woken, the next item held" {
            delegated().apply {
                repeat(2) {
                    val asked = poolAsks()
                    val act = send("deputy-1", """{"kind": "ruling", "re": "${asked.id}", "under": "first", "stage": "$STAGE", "args": {"outcome": "resume"}}""")
                    bora("""{"kind": "reverse", "re": "${act.id}", "args": {"digest_item": "${act.id}", "severity": "minor"}}""")
                }
                wakesBy("DEP-17") shouldBe 2
                bora("""{"kind": "away"}""")
                val third = poolAsks()
                wakesBy("DEP-17") shouldBe 2
                heldBy(third.id) shouldBe "robot:DEP-10"
            }
        }

        "every executed robot rule on master is triggered by a spec named after it" {
            val executed = listOf("deputy", "pool", "retro", "qa", "teamlead", "reaper").flatMap { robot -> Office.robotRules("robots/$robot.yaml").filterValues { persona -> !persona }.keys }

            named shouldBe executed.toSet()
        }
    }
}
