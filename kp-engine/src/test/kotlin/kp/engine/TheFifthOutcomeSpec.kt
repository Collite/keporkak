package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.engine.Trigger.Arrival

/**
 * KP/P5/S5.4 T5 — the engine's fifth outcome, HOLD (contracts.md §4 "For S5.4", Amendment 129; architecture.md §10.2): when every
 * one of a rule's `require` holds and a `wait` requirement of one of its effects fails, the judgement is HOLD, carrying the rule
 * and that requirement; a robot's rule whose `if` holds and whose `wait` fails is kept back. No rule on master has a `wait:`: the
 * seam is the engine on master's rules with T-08 (`started`, assigned → building) given an effect that waits for a green CI.
 */
class TheFifthOutcomeSpec : StringSpec({
    val t08 = "  id: T-08\n  'on': message\n  require:\n  - fact: git.branch_exists\n  effects: []\n"
    val waiting = Edit("rules/stage-lifecycle.yaml", t08,
        "  id: T-08\n  'on': message\n  require:\n  - fact: git.branch_exists\n  effects:\n  - count: stops\n    wait:\n    - fact: ci.state\n      eq: green\n")
    val assigned = folded(log(move("stage", STAGE, "planned", "assigned")))
    val started = Arrival(message("started", from = "coder-1"))

    "every require holds and the wait fails: HOLD, naming the rule and the requirement that failed" {
        val decision = supervised(ruleSet(waiting)).judge(assigned, started, table("now" to NOW, "git.branch_exists" to true, "ci.state" to "red"))
        listOf(decision.outcome, decision.rule, decision.failed?.flow()) shouldBe listOf(Outcome.HOLD, "T-08", "{fact: ci.state, eq: green}")
        decision.moves shouldBe emptyList()
    }

    "the wait holds: the rule fires as it would with no wait" {
        val decision = supervised(ruleSet(waiting)).judge(assigned, started, table("now" to NOW, "git.branch_exists" to true, "ci.state" to "green"))
        listOf(decision.outcome, decision.rule) shouldBe listOf(Outcome.DELIVER, "T-08")
    }

    "a require that fails refuses, as today: the wait is not reached" {
        supervised(ruleSet(waiting)).judge(assigned, started, table("now" to NOW, "git.branch_exists" to false, "ci.state" to "red")) should refusedBy("started", "{fact: git.branch_exists}")
    }

    "a robot's rule whose if holds and whose wait fails is kept back: nothing of it is done" {
        val tl1 = Edit("robots/teamlead.yaml", "- id: TL-1\n", "- id: TL-1\n  wait:\n  - fact: ci.state\n    eq: green\n")
        val rules = ruleSet(tl1)
        val trigger = Trigger.Changed("plan.proposable")
        fun facts(ci: String) = table("now" to NOW, "plan.proposable" to 1, "office.install_owed" to false, "ci.state" to ci)
        val kept = supervised(rules).react(State(), trigger, facts("red"))
        listOf(kept.fired, kept.wakes, kept.waits.map { it.rule to it.failed.flow() }) shouldBe
            listOf(emptyList<String>(), emptyList<RobotWake>(), listOf("TL-1" to "{fact: ci.state, eq: green}"))
        val woken = supervised(rules).react(State(), trigger, facts("green"))
        listOf(woken.fired, woken.waits) shouldBe listOf(listOf("TL-1"), emptyList<RobotWait>())
    }
})
