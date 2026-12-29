package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.4 T2 — the blocks `budgets` and `refusals` of the engagement (contracts.md §3 "For S5.4", Amendment 129; D-350,
 * D-351): read and checked, and nothing spends or tops up by them. A budget is a cap of the engagement; its `tops_up` a role or
 * `reports_to`; its `allotment` a cap. `refusals` says only `ask: reports_to`. The seam: the loader, on master's files and one edit.
 */
class BudgetsAndRefusalsSpec : StringSpec({
    val anchor = "presence:  #"

    fun engagement(block: String): Engagement {
        val files = filesOnMaster()
        val text = files.getValue(ENGAGEMENT).replaceFirst(anchor, "$block$anchor")
        return when (val loaded = Rules.load(files + (ENGAGEMENT to text))) {
            is Loaded.Valid -> loaded.ruleSet.engagement
            is Loaded.Invalid -> error(loaded.problems.joinToString("\n"))
        }
    }

    "a rule set without them loads as today: no budget, and a refusal names nobody to ask" {
        (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.engagement.let { it.budgets to it.refusals } shouldBe (emptyMap<String, Budget>() to null)
    }

    "each budget is read with its owner, who tops it up, from which allotment and by which kind" {
        val read = engagement(
            "budgets:\n  review_requests_per_stage: {owner: coder, tops_up: teamlead, allotment: qa_requests_per_stage, with: grant}\n" +
                "  hops_per_thread: {owner: sender, tops_up: reports_to}\nrefusals:\n  ask: reports_to\n",
        )
        read.budgets shouldBe mapOf(
            "review_requests_per_stage" to Budget(owner = "coder", topsUp = "teamlead", allotment = "qa_requests_per_stage", with = "grant"),
            "hops_per_thread" to Budget(owner = "sender", topsUp = REPORTS_TO, allotment = null, with = null),
        )
        read.refusals shouldBe Refusals(ask = REPORTS_TO)
    }

    "a budget of no cap, a tops_up of no role, an allotment of no cap and an unknown field are reported" {
        problemsAfter(ENGAGEMENT, anchor, "budgets:\n  no_such_cap: {owner: coder}\n$anchor") shouldContainExactly
            listOf("$ENGAGEMENT: budgets: 'no_such_cap' is no cap")
        problemsAfter(ENGAGEMENT, anchor, "budgets:\n  hops_per_thread: {tops_up: nobody}\n$anchor") shouldContainExactly
            listOf("$ENGAGEMENT: budgets.hops_per_thread: tops_up names unknown role 'nobody'")
        problemsAfter(ENGAGEMENT, anchor, "budgets:\n  hops_per_thread: {allotment: nothing}\n$anchor") shouldContainExactly
            listOf("$ENGAGEMENT: budgets.hops_per_thread: allotment 'nothing' is no cap")
        problemsAfter(ENGAGEMENT, anchor, "budgets:\n  hops_per_thread: {spends: coder}\n$anchor") shouldContainExactly
            listOf("$ENGAGEMENT: budgets.hops_per_thread: unknown field 'spends'")
    }

    "refusals says ask: reports_to and nothing else" {
        problemsAfter(ENGAGEMENT, anchor, "refusals:\n  ask: teamlead\n$anchor") shouldContainExactly listOf("$ENGAGEMENT: refusals: only ask: reports_to")
        problemsAfter(ENGAGEMENT, anchor, "refusals:\n  tell: reports_to\n$anchor") shouldContainExactly listOf("$ENGAGEMENT: refusals: only ask: reports_to")
    }
})
