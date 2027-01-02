package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.4 T5 — the hold's forms in the loader (contracts.md §4 "For S5.4", Amendment 129; architecture.md §10.2): `wait:`
 * beside `if:` on a transition's effect and on a robot's rule, and the effect `hold` — its subject, whose the release is, the
 * requirement that ends it. No rule on master has one: the seam is the loader on master's files with one edit.
 */
class TheHoldsFormsSpec : StringSpec({
    val t08 = "  id: T-08\n  'on': message\n  require:\n  - fact: git.branch_exists\n  effects: []\n"
    fun t08With(effects: String) = "  id: T-08\n  'on': message\n  require:\n  - fact: git.branch_exists\n  effects:\n$effects"

    fun loaded(file: String, from: String, to: String): RuleSet {
        val files = filesOnMaster()
        return when (val loaded = Rules.load(files + (file to files.getValue(file).replaceFirst(from, to)))) {
            is Loaded.Valid -> loaded.ruleSet
            is Loaded.Invalid -> error(loaded.problems.joinToString("\n"))
        }
    }

    "the rules in force use the forms since S5.6 — waits on the swap, holds on a late job, an ask for an act and (S5.7) a tell unanswered — and (KP S5.8) the robots' wakes of the first set wait on their budgets" {
        val master = (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet
        val transitions = master.lifecycle.machines.values.flatMap { it.transitions }
        transitions.filter { transition -> transition.effects.any { it.wait.isNotEmpty() } }.map { it.id } shouldBe listOf("T-106", "T-110")
        // S5.11: a red master after a merge is a hold on the repository (T-124), the source S5.6 left out.
        // KP S5.9 T6: a phase's budget run out stops the phase — a hold of the Admin's (PHASE-07).
        transitions.filter { transition -> transition.effects.any { it is Effect.Hold } }.map { it.id } shouldBe listOf("T-124", "FLAG_THREAD-07", "FLAG_THREAD-09", "SEAT-68", "PHASE-07")
        master.robots.values.flatMap { it.rules }.filter { it.wait.isNotEmpty() }.map { it.id } shouldBe listOf("RET-1", "RET-2", "RET-3", "TL-2", "REAP-1")
    }

    "wait: beside if: on a transition's effect is read" {
        val rules = loaded(LIFECYCLE, t08, t08With("  - count: stops\n    if: {fact: git.branch_exists}\n    wait:\n    - fact: ci.state\n      eq: green\n"))
        val effect = rules.lifecycle.stage.transitions.single { it.id == "T-08" }.effects.single() as Effect.Count
        effect.wait shouldBe listOf(Requirement.Fact(FactCall("ci.state", emptyMap()), Comparison(Operator.EQ, Value.Constant(Literal.Text("green")))))
    }

    "a hold names its subject, whose the release is and the requirement that ends it" {
        val rules = loaded(LIFECYCLE, t08, t08With("  - hold: {msg: from}\n    release: reports_to\n    until: {fact: ci.state, eq: green}\n"))
        rules.lifecycle.stage.transitions.single { it.id == "T-08" }.effects.single() shouldBe Effect.Hold(Value.Message(MessageField.FROM), REPORTS_TO,
            Requirement.Fact(FactCall("ci.state", emptyMap()), Comparison(Operator.EQ, Value.Constant(Literal.Text("green")))), null)
        loaded(LIFECYCLE, t08, t08With("  - hold: {msg: from}\n    release: teamlead\n    until: {fact: ci.state, eq: green}\n"))
            .lifecycle.stage.transitions.single { it.id == "T-08" }.effects.single().let { (it as Effect.Hold).release } shouldBe "teamlead"
    }

    "a hold without its release or its end, or whose release is no role, is reported" {
        problemsAfter(LIFECYCLE, t08, t08With("  - hold: {msg: from}\n    until: {fact: ci.state, eq: green}\n")) shouldContainExactly
            listOf("$LIFECYCLE: T-08: a hold names whose the release is: release")
        problemsAfter(LIFECYCLE, t08, t08With("  - hold: {msg: from}\n    release: teamlead\n")) shouldContainExactly
            listOf("$LIFECYCLE: T-08: a hold names the requirement that ends it: until")
        problemsAfter(LIFECYCLE, t08, t08With("  - hold: {msg: from}\n    release: nobody\n    until: {fact: ci.state, eq: green}\n")) shouldContainExactly
            listOf("$LIFECYCLE: T-08: a hold's release names unknown role 'nobody'")
    }

    "a wait's requirement is checked as any other: an unknown fact is reported; a wait alone is no effect" {
        problemsAfter(LIFECYCLE, t08, t08With("  - count: stops\n    wait:\n    - fact: no.such_fact\n")) shouldContainExactly
            listOf("$LIFECYCLE: T-08: unknown fact 'no.such_fact'")
        problemsAfter(LIFECYCLE, t08, t08With("  - wait:\n    - fact: ci.state\n")) shouldContainExactly listOf("$LIFECYCLE: T-08: unknown effect")
    }

    "wait: beside if: on a robot's rule is read" {
        val robot = "robots/teamlead.yaml"
        val rules = loaded(robot, "- id: TL-1\n", "- id: TL-1\n  wait:\n  - fact: ci.state\n    eq: green\n")
        rules.robots.getValue(robot).rules.single { it.id == "TL-1" }.wait shouldBe
            listOf(Requirement.Fact(FactCall("ci.state", emptyMap()), Comparison(Operator.EQ, Value.Constant(Literal.Text("green")))))
    }
})
