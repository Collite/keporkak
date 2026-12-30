package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.engine.Trigger.Arrival

/**
 * KP/P5/S5.6 T2 — what a HOLD keeps (architecture.md §10.2, source 1): the judgement names the effect its `wait:` kept back, resolved as
 * it would have been requested, so that the mailroom's `held` record says what waits. A count kept back moves no counter.
 */
class WhatAHoldKeepsSpec : StringSpec({
    val t08 = "  id: T-08\n  'on': message\n  require:\n  - fact: git.branch_exists\n  effects: []\n"
    val assigned = folded(log(move("stage", STAGE, "planned", "assigned")))
    val started = Arrival(message("started", from = "coder-1"))
    fun facts(ci: String) = table("now" to NOW, "git.branch_exists" to true, "ci.state" to ci)

    "the HOLD names the operation its wait kept back, with what it would have been asked with" {
        val waiting = Edit("rules/stage-lifecycle.yaml", t08,
            "  id: T-08\n  'on': message\n  require:\n  - fact: git.branch_exists\n  effects:\n  - do: office.swap\n    with:\n      stage:\n        msg: stage\n    wait:\n    - fact: ci.state\n      eq: green\n")
        val decision = supervised(ruleSet(waiting)).judge(assigned, started, facts("red"))

        listOf(decision.outcome, decision.kept) shouldBe listOf(Outcome.HOLD, Requested.Do("T-08", "office.swap", mapOf("stage" to Datum.Text(STAGE))))
        decision.effects shouldBe emptyList()
    }
    "a count kept back moves no counter, and is no effect the hold names" {
        val waiting = Edit("rules/stage-lifecycle.yaml", t08,
            "  id: T-08\n  'on': message\n  require:\n  - fact: git.branch_exists\n  effects:\n  - count: stops\n    wait:\n    - fact: ci.state\n      eq: green\n")
        val decision = supervised(ruleSet(waiting)).judge(assigned, started, facts("red"))

        listOf(decision.outcome, decision.kept, decision.counted) shouldBe listOf(Outcome.HOLD, null, emptyMap<String, Long>())
    }
    "a judgement that comes to no HOLD keeps nothing" {
        val waiting = Edit("rules/stage-lifecycle.yaml", t08,
            "  id: T-08\n  'on': message\n  require:\n  - fact: git.branch_exists\n  effects:\n  - do: office.swap\n    with:\n      stage:\n        msg: stage\n    wait:\n    - fact: ci.state\n      eq: green\n")

        supervised(ruleSet(waiting)).judge(assigned, started, facts("green")).kept shouldBe null
    }
})
