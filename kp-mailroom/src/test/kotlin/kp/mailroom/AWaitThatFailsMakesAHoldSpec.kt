package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.model.Held
import kp.model.Refused

/**
 * KP/P5/S5.6 T2 — a `wait:` that fails makes a hold (contracts.md §4 "For S5.6", Amendment 130; architecture.md §10.2, source 1). The
 * mailroom meets the engine's HOLD: it writes one `held` record — what waits, the rule and the requirement, whose the release is, the
 * trigger to judge again — and does nothing of the rule; what the office itself asked for waits. A seat's message kept back is refused,
 * as one whose guard fails is, uncounted, and nothing of it waits. No rule on master has a `wait:`: each case gives one rule one.
 */
class AWaitThatFailsMakesAHoldSpec : StringSpec({
    afterSpec { Office.checkAndCloseAll() }
    val green = "    wait:\n    - fact: ci.state\n      eq: green\n"

    "an operation's result whose rule waits: one held names what waits, the rule, the requirement and the release, and nothing of the rule is done" {
        val nudge = "  - emit: nudge\n    to: teamlead\n    args:\n      rule: T-45\n      failed_guard: \"exited: ask the Pool Manager to remove the stage's seats\"\n"
        val office = Office(seed = "merged", rules = { edit("rules/stage-lifecycle.yaml", nudge, nudge + green) })
        office.facts.set("list.found_untriaged", 0)
        office.facts.set(STAGE, "ci.state", "red")

        // T-45 moves the stage to exited on the push's result: kept back, nothing of it is done — the stage stays merged.
        office.play("stage-exit") shouldBe listOf("merged")

        val exit = office.idOf("exit")
        val held = office.readBack().records<Held>().single()
        listOf(held.id, held.by, held.source, held.rule, held.requirement, held.what, held.owner) shouldBe
            listOf(exit, "T-45", "wait", "T-45", "{fact: ci.state, eq: green}", "nudge to teamlead", "bora")
        held.trigger?.toString() shouldBe """{"on":"op-result","op":"project.commit_push","ok":true,"cause":"$exit","with":{"office":null,"origin":null},"result":{}}"""
        office.readBack().sent("nudge") shouldBe emptyList()
        office.mailroom.state.holds.values.map { it.id } shouldBe listOf(exit)
    }

    "a robot's rule whose wait fails: held by the robot's rule, its release the robot's role's manager, no wake — and the trigger again writes nothing more" {
        val office = Office(robots = true, rules = { edit("robots/teamlead.yaml", "- id: TL-1\n", "- id: TL-1\n  wait:\n  - fact: ci.state\n    eq: green\n") })
        office.facts.set("office.install_owed", false)
        office.facts.set("ci.state", "red")

        office.changed("plan.proposable", 1, params = mapOf("effort" to "KP"))
        office.changed("plan.proposable", 2, params = mapOf("effort" to "KP"))

        val held = office.readBack().records<Held>().single()
        listOf(held.by, held.source, held.rule, held.requirement, held.owner) shouldBe listOf("robot:TL-1", "wait", "TL-1", "{fact: ci.state, eq: green}", "bora")
        office.operations.requested.filter { it.operation == "seat.wake" } shouldBe emptyList()
    }

    "Bora's message its rule keeps back is written and held, to be judged again at its release" {
        val office = Office(rules = { edit("rules/stage-lifecycle.yaml", "  - do: worktree.create\n    with:\n      stage:\n        msg: stage\n",
            "  - do: worktree.create\n    with:\n      stage:\n        msg: stage\n$green") })
        office.facts.set(STAGE, "ci.state", "red")
        office.play("assignment-proposal")

        val approval = office.bora("""{"kind": "approval", "stage": "$STAGE", "re": "${office.idOf("proposal")}", "subject": "yes"}""")

        listOf(approval.status, approval.rule) shouldBe listOf(Status.HELD, "T-02")
        val held = office.readBack().records<Held>().single()
        listOf(held.id, held.by, held.what, held.owner) shouldBe listOf(approval.id, "T-02", "approval from bora", "bora")
        (approval.id in office.readBack().messages.map { it.id.value }) shouldBe true
        office.stage() shouldBe "proposed"
    }

    "a seat's message its rule keeps back is refused, uncounted, and nothing of it waits" {
        val t08 = "  id: T-08\n  'on': message\n  require:\n  - fact: git.branch_exists\n  effects: []\n"
        val office = Office(seed = "assigned", rules = { edit("rules/stage-lifecycle.yaml", t08, t08.replace("  effects: []\n", "  effects:\n  - count: stops\n$green")) })
        office.facts.set(STAGE, "git.branch_exists", true)
        office.facts.set(STAGE, "ci.state", "red")

        val kept = office.send("coder-1", """{"kind": "started", "stage": "$STAGE", "args": {"attest": []}}""")

        kept should refusedBy("T-08", "{fact: ci.state, eq: green}")
        kept.refusalsToday shouldBe 0L
        office.readBack().records<Refused>().single().also { it should refusedBy("T-08", "{fact: ci.state, eq: green}") }.refusalsToday?.toLong() shouldBe 0L
        office.readBack().records<Held>() shouldBe emptyList()
        office.stage() shouldBe "assigned"
    }
})
