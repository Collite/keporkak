package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.5 T1 — the budget in data (contracts.md §4 "For S5.5", Amendment 131; D-407, D-415): `engagement.yaml:budgets`, each by
 * its name — what one is kept for, the roles that spend it, its owner, the starting allotment and its window, who may top it up and
 * from which budget — and `budget_light`. S5.4 T2's block keyed by cap is gone; `refusals` is as S5.4 left it. The seam: the
 * loader, on the files as they stand and one edit.
 */
class BudgetsAndRefusalsSpec : StringSpec({
    val anchor = "budgets:\n"

    fun loaded(): Engagement = (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.engagement

    "the first set is read: each budget with its owner, its allotment and window, who tops it up and from what" {
        val budgets = loaded().budgets
        budgets.keys.toList() shouldBe listOf("fix_rounds", "grants", "status_reports", "stops", "stuck", "retro_wakes", "reaper_wakes", "management", "turns",
            "phase_stages", "phase_reserve", "phase_tokens", "phase_days", "deputy_acts")
        budgets.getValue("fix_rounds") shouldBe Budget("fix_rounds", BudgetScope.STAGE, listOf("coder"), REPORTS_TO, Allotment.Gauge("fix_rounds"),
            Window.STAGE, topsUp = listOf("principal"), from = "grants")
        budgets.getValue("status_reports") shouldBe Budget("status_reports", BudgetScope.SEAT, listOf("principal", "teamlead", "pool"), REPORTS_TO,
            Allotment.Gauge("status_reports"), Window.DAY)
        // KP S5.8 T11: a budget of the first set starts at its gauge's value.
        budgets.getValue("retro_wakes") shouldBe Budget("retro_wakes", BudgetScope.OFFICE, emptyList(), "bora", Allotment.Gauge("retro_wakes"), Window.DAY)
        loaded().budgetLight shouldBe BudgetLight("0.25".toBigDecimal(), 1)
        // KP S5.9 T5: a phase's budgets, each started at its hand-over's number, kept from the hand-over to the phase's exit.
        budgets.getValue("phase_tokens") shouldBe Budget("phase_tokens", BudgetScope.PHASE, emptyList(), "principal", Allotment.Handover("tokens"), Window.PHASE)
    }

    "KP S5.9 T5: a budget of a phase has the window phase and starts at its hand-over's number; neither is another budget's, nor a kind's window" {
        fun after(entry: String) = problemsAfter(ENGAGEMENT, anchor, "$anchor  extra: $entry\n")
        after("{per: phase, owner: principal, allotment: {handover: days}, window: phase}") shouldContainExactly emptyList()
        after("{per: phase, owner: principal, allotment: {handover: days}, window: stage}") shouldContainExactly
            listOf("$ENGAGEMENT: budgets.extra: a budget of a phase has the window phase")
        after("{per: phase, owner: principal, allotment: 4, window: phase}") shouldContainExactly
            listOf("$ENGAGEMENT: budgets.extra: a budget of a phase starts at its hand-over's number: allotment {handover: stages | reserve | tokens | days}")
        after("{per: phase, owner: principal, allotment: {handover: weeks}, window: phase}") shouldContainExactly listOf(
            "$ENGAGEMENT: budgets.extra: allotment {handover: weeks} is no part of a hand-over's budget: stages, reserve, tokens or days",
            "$ENGAGEMENT: budgets.extra: a budget of a phase starts at its hand-over's number: allotment {handover: stages | reserve | tokens | days}")
        // The triage of SC-8 (m-dsk-038543): check-rules.py refuses the same rows in the same words.
        pythonFailuresAfter(ENGAGEMENT, anchor, "$anchor  extra: {per: phase, owner: principal, allotment: 4, window: stage}\n") shouldBe listOf(
            "$ENGAGEMENT: budgets.extra: a budget of a phase has the window phase",
            "$ENGAGEMENT: budgets.extra: a budget of a phase starts at its hand-over's number: allotment {handover: stages | reserve | tokens | days}")
        after("{per: office, owner: bora, allotment: {handover: days}, window: phase}") shouldContainExactly listOf(
            "$ENGAGEMENT: budgets.extra: window must be stage or day", "$ENGAGEMENT: budgets.extra: allotment {handover: …} is a phase's budget's only")
        problemsAfter("rules/message-kinds.yaml", "  budget-set:  # S5.8", "  extra-kind:\n    from: bora\n    to: mailroom\n    class: {default: A, cases: []}\n    window: phase\n  budget-set:  # S5.8").any { it.endsWith("invalid window") } shouldBe true
    }

    "a budget's every field is checked: per, roles, owner, allotment, window, tops_up, from and an unknown field" {
        fun after(entry: String) = problemsAfter(ENGAGEMENT, anchor, "$anchor  extra: $entry\n")
        val base = "per: stage, roles: [coder], owner: reports_to, window: stage"
        after("{per: team, roles: [coder], owner: reports_to, window: stage}") shouldContainExactly listOf("$ENGAGEMENT: budgets.extra: per must be stage, seat, office or phase")
        after("{per: seat, owner: reports_to, window: day}") shouldContainExactly listOf("$ENGAGEMENT: budgets.extra: a budget of a seat names the roles that spend it")
        after("{per: stage, roles: [nobody], owner: reports_to, window: stage}") shouldContainExactly listOf("$ENGAGEMENT: budgets.extra: roles names unknown role 'nobody'")
        after("{per: office, owner: nobody, window: day}") shouldContainExactly listOf("$ENGAGEMENT: budgets.extra: owner names unknown role 'nobody'")
        after("{$base, allotment: {cap: nothing}}") shouldContainExactly listOf("$ENGAGEMENT: budgets.extra: allotment {cap: nothing} is no cap")
        after("{$base, allotment: 0}") shouldContainExactly
            listOf("$ENGAGEMENT: budgets.extra: allotment must be a whole number above zero, {cap: …}, {max_fires: …}, {gauge: …} or {handover: …}")
        after("{$base, allotment: {max_fires: no-such-kind}}") shouldContainExactly
            listOf("$ENGAGEMENT: budgets.extra: allotment {max_fires: no-such-kind} names no kind with max_fires")
        after("{per: stage, roles: [coder], owner: reports_to, window: session}") shouldContainExactly listOf("$ENGAGEMENT: budgets.extra: window must be stage or day")
        after("{$base, tops_up: [nobody], from: grants}") shouldContainExactly listOf("$ENGAGEMENT: budgets.extra: tops_up names unknown role 'nobody'")
        after("{$base, tops_up: [reports_to], from: nothing}") shouldContainExactly listOf("$ENGAGEMENT: budgets.extra: from names unknown budget 'nothing'")
        after("{$base, from: grants}") shouldContainExactly
            listOf("$ENGAGEMENT: budgets.extra: from names the budget a top-up gives from, and nobody but the Admin tops it up")
        after("{$base, spends: coder}") shouldContainExactly listOf("$ENGAGEMENT: unknown field 'spends'")
    }

    "budget_light is a quarter between 0 and 1 and a whole number of units" {
        problemsAfter(ENGAGEMENT, "  quarter: 0.25", "  quarter: 2") shouldContainExactly
            listOf("$ENGAGEMENT: budget_light: quarter, a fraction between 0 and 1, and last, a whole number")
    }

    "refusals says ask: reports_to and nothing else" {
        val presence = "presence:  #"
        problemsAfter(ENGAGEMENT, presence, "refusals:\n  ask: teamlead\n$presence") shouldContainExactly listOf("$ENGAGEMENT: refusals: only ask: reports_to")
        problemsAfter(ENGAGEMENT, presence, "refusals:\n  tell: reports_to\n$presence") shouldContainExactly listOf("$ENGAGEMENT: refusals: only ask: reports_to")
    }
})

/** KP S5.9 T5: what check-rules.py fails on a copy of the checkout with one edit — as LooseEndsSpec asks it, its words. */
private fun pythonFailuresAfter(file: String, from: String, to: String): List<String> {
    val copy = java.io.File(root, "build/probes/python-copy-budgets").apply { deleteRecursively(); mkdirs() }
    listOf("scripts", "rules", "robots", "pool", "agents").forEach { java.io.File(root, it).copyRecursively(java.io.File(copy, it)) }
    java.io.File(root, "gradle/libs.versions.toml").copyTo(java.io.File(copy, "gradle/libs.versions.toml"))
    val edited = java.io.File(copy, file)
    check(from in edited.readText()) { "'$from' is not in $file" }
    edited.writeText(edited.readText().replaceFirst(from, to))
    val result = runCommand(listOf(java.io.File(root, "build/python/bin/python").path, java.io.File(copy, "scripts/check-rules.py").path), copy)
    return result.output.lines().filter { it.startsWith("FAIL ") }.map { it.removePrefix("FAIL ") }
}
