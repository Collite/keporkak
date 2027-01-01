package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.engine.Trigger.Arrival
import kp.rules.Loaded
import kp.rules.Rules

/**
 * KP/P5/S5.4 T3 — `to: {manager: from}` (contracts.md §4 "For S5.4", Amendment 129; D-350): the sender's manager, its role's
 * `asks_first` before its `reports_to`, one level and none skipped. No kind on master is so addressed: the seam is the engine on
 * master's rules with `status-report` addressed so, and a line of the spec's own. A sender with no manager is a problem at load.
 */
class TheManagerSpec : StringSpec({
    val reports = Edit("rules/message-kinds.yaml", "  status-report:\n    from: principal | teamlead | pool\n    to: bora\n",
        "  status-report:\n    from: principal | teamlead | pool\n    to: {manager: from}\n")
    val line = mapOf("pool" to listOf("reports_to: teamlead"), "teamlead" to listOf("reports_to: bora", "asks_first: principal"),
        "principal" to listOf("reports_to: bora"))
    val args = """{"doing_now": "this", "after_approval": "that"}"""
    val now = table("now" to NOW)
    fun report(from: String, to: String) = Arrival(message("status-report", from = from, to = to, args = args))

    "a word to the sender's manager is delivered; to anyone else it is refused by the address" {
        val engine = supervised(ruleSetOnTheLine(line, reports))
        engine.judge(State(), report("pool-1", "teamlead"), now).outcome shouldBe Outcome.DELIVER
        engine.judge(State(), report("pool-1", "teamlead-1"), now).outcome shouldBe Outcome.DELIVER
        engine.judge(State(), report("pool-1", "bora"), now) should refusedBy("status-report", "to: {manager: from}")
        engine.judge(State(), report("principal-1", "bora"), now).outcome shouldBe Outcome.DELIVER
    }

    "asks_first comes before reports_to, and no level is skipped" {
        val engine = supervised(ruleSetOnTheLine(line, reports))
        engine.judge(State(), report("teamlead-1", "principal"), now).outcome shouldBe Outcome.DELIVER
        engine.judge(State(), report("teamlead-1", "bora"), now) should refusedBy("status-report", "to: {manager: from}")
        // Without its asks_first, the TeamLead's manager is the one it reports to.
        val plain = supervised(ruleSetOnTheLine(line + ("teamlead" to listOf("reports_to: bora")), reports))
        plain.judge(State(), report("teamlead-1", "bora"), now).outcome shouldBe Outcome.DELIVER
        plain.judge(State(), report("teamlead-1", "principal"), now) should refusedBy("status-report", "to: {manager: from}")
    }

    "T6 (D-458): a word to one's manager is refused for want of no right and of no count; its form is still checked" {
        val guarded = Edit("rules/message-kinds.yaml", "    window: day\n    require:\n    - not:\n        arg: bora_now\n    expiry: []\n  attack-plan:",
            "    window: day\n    require:\n    - fact: ci.state\n      eq: green\n    expiry: []\n  attack-plan:")
        val spent = folded(log(*(1..6).flatMap { sent("m-panda-%06d".format(50 + it), "status-report", from = "pool-1", args = args).toList() }.toTypedArray()))
        // The log's six were delivered on 2026-11-14: the judgements are of that day.
        val red = table("now" to "2026-11-14T10:00:00Z", "ci.state" to "red")
        val upward = supervised(ruleSetOnTheLine(line, reports, guarded))
        // Its six of the day spent, and its kind's requirement failing: to the manager it goes.
        upward.judge(spent, report("pool-1", "teamlead"), red).outcome shouldBe Outcome.DELIVER
        // Its form is still checked: an argument it lacks refuses it.
        upward.judge(spent, Arrival(message("status-report", from = "pool-1", to = "teamlead", args = """{"doing_now": "this"}""")), red) should
            refusedBy("status-report", "args: 'after_approval' is required")
        // The same kind addressed to Bora, as on master: the count and the requirement refuse it.
        val toBora = supervised(ruleSetOnTheLine(line, guarded))
        toBora.judge(spent, report("pool-1", "bora"), table("now" to "2026-11-14T10:00:00Z", "ci.state" to "green")) should refusedBy("status-report", "max_fires: {gauge: status_reports} = 6, bora (preset), window: day — the budget status_reports of pool-1 is spent; it is teamlead's")
        toBora.judge(State(), report("pool-1", "bora"), red) should refusedBy("status-report", "{fact: ci.state, eq: green}")
    }

    "a sender with no manager is a problem of the rule set at load" {
        val files = filesOnMaster().toMutableMap()
        files["rules/engagement.yaml"] = withTheLine(files.getValue("rules/engagement.yaml"), line - "principal")
        files["rules/message-kinds.yaml"] = files.getValue("rules/message-kinds.yaml").replaceFirst(reports.from, reports.to)
        val loaded = Rules.load(files)
        (loaded is Loaded.Invalid) shouldBe true
        loaded.problems.map { it.toString() } shouldContain
            "rules/message-kinds.yaml: status-report: to: {manager: from}, and its sender 'principal' has no manager: no asks_first, no reports_to"
    }
})
