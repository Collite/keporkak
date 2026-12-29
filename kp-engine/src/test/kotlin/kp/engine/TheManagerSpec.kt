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
    val args = """{"doing_now": "this", "bora_now": "nothing", "after_approval": "that"}"""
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
