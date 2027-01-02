package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.10 T1, T2 (contracts.md §3, §4 "For S5.10", Amendment 137; D-367, D-370, D-382, D-430, D-433; architecture.md §10.6): a
 * delegation is a file of the company's settings folder — an id, a pattern in the rules' requirement language over the item's observed
 * fields alone, the Admin's words, an optional end and an optional budget — and what is reserved to the Admin says so. The seam: [Rules.load].
 */
class TheDelegationsSpec : StringSpec({
    val file = "${DELEGATIONS}first.yaml"
    fun load(vararg delegations: Pair<String, String>) = Rules.load(filesOnMaster() + delegations)
    fun problems(vararg delegations: Pair<String, String>) = load(*delegations).problems.map { it.toString() }
    fun delegation(pattern: String, extra: String = "") = "version: 1\nid: first\nwords: |\n  Re-seat the top of the line when it is gone.\npattern:\n$pattern$extra"
    val byPool = "- item: kind\n  eq: ruling-request\n- item: seat\n  eq: pool\n"

    "T1: a delegation is read with its pattern, its words, its end and its budget" {
        val set = (load(file to delegation(byPool, "ends: '2027-02-01'\nbudget: {units: 1, per: seat}\n")) as Loaded.Valid).ruleSet
        val first = set.delegations.getValue("first")
        first.words shouldBe "Re-seat the top of the line when it is gone."
        first.ends shouldBe "2027-02-01"
        first.budget shouldBe DelegationBudget(1, perSeat = true)
        first.pattern shouldBe listOf(
            Requirement.Item(ItemField.KIND, Comparison(Operator.EQ, Value.Constant(Literal.Text("ruling-request")))),
            Requirement.Item(ItemField.SEAT, Comparison(Operator.EQ, Value.Constant(Literal.Text("pool")))),
        )
    }

    "the rule set with the stage's kinds, robot and guard loads with no problem" {
        Rules.load(filesOnMaster()).problems.map { it.toString() }.shouldBeEmpty()
    }

    "T1: with no delegation none is in force — master's set holds none" {
        (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.delegations shouldBe emptyMap()
    }

    "T1: a field the pattern may not read is refused at the load, with the field named" {
        problems(file to delegation("- item: kind\n  eq: ruling-request\n- item: body\n  eq: covered\n")) shouldContainExactly
            listOf("$file: first: pattern: the item's 'body' is not a field a delegation may read — kind, effort, phase, stage, repository, seat")
        problems(file to delegation("- item: kind\n  eq: ruling-request\n- fact: stage.state\n  eq: passed\n")) shouldContainExactly
            listOf("$file: first: pattern: 'fact' is not a field a delegation may read — {item: kind | effort | phase | stage | repository | seat}, any, not")
        problems(file to delegation("- item: kind\n  eq: ruling-request\n- any:\n  - msg: from\n    eq: pool\n")) shouldContainExactly
            listOf("$file: first: pattern: 'msg' is not a field a delegation may read — {item: kind | effort | phase | stage | repository | seat}, any, not")
        problems(file to delegation("- item: kind\n  eq: {arg: outcome}\n")) shouldContainExactly
            listOf("$file: first: pattern: 'arg' is not a field a delegation may read — a value is written out")
    }

    "T2: a pattern that could admit a reserved kind is refused at the load, with the kind named" {
        problems(file to delegation("- item: seat\n  eq: pool\n")).filter { "could admit" in it }.map { it.substringAfter("admit '").substringBefore("'") }.sorted() shouldContainExactly
            // KP S5.9: the Admin's hand-over and his re-plan are reserved too.
            listOf("admin-merge", "as-role", "away", "budget-set", "delegate", "gauge-move", "hand-over", "re-plan", "reset-day", "reverse", "undelegate").filter { kind ->
                (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.kinds[kind]?.reserved == Reserved.YES
            }
        problems(file to delegation("- item: kind\n  in: [ruling-request, gauge-move]\n- item: seat\n  eq: pool\n")) shouldContainExactly
            listOf("$file: first: pattern: it could admit 'gauge-move', which is reserved to the Admin's own signature — rule it out")
        problems(file to delegation("- not:\n    item: kind\n    eq: ruling-request\n")).filter { "could admit 'gauge-move'" in it }.size shouldBe 1
        problems(file to delegation("- any:\n  - item: kind\n    eq: ruling-request\n  - item: seat\n    eq: pool\n")).filter { "which is reserved" in it }.size shouldBe
            (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.kinds.values.count { it.reserved == Reserved.YES }
        problems(file to delegation(byPool)).shouldBeEmpty()
    }

    "the Admin's limit (m-dsk-038501): a pattern that could admit a ruling-request a seat asked is refused at the load; a robot's stays delegable" {
        val refused = "$file: first: pattern: it could admit a 'ruling-request' a seat asked, which only the Admin answers — admit only the seats of the office's robots (deputy, mailroom, pool, qa, reaper, retro, teamlead)"
        problems(file to delegation("- item: kind\n  eq: ruling-request\n")) shouldContainExactly listOf(refused)
        problems(file to delegation("- item: kind\n  eq: ruling-request\n- item: stage\n  eq: KP/P5/S5.7\n")) shouldContainExactly listOf(refused)
        problems(file to delegation("- item: kind\n  eq: ruling-request\n- item: seat\n  in: [pool, principal-1]\n")) shouldContainExactly listOf(refused)
        problems(file to delegation("- item: kind\n  eq: ruling-request\n- item: seat\n  ne: principal-1\n")) shouldContainExactly listOf(refused)
        problems(file to delegation("- item: kind\n  eq: ruling-request\n- not:\n    item: seat\n    eq: pool\n")) shouldContainExactly listOf(refused)
        problems(file to delegation(byPool)).shouldBeEmpty()
        problems(file to delegation("- item: kind\n  eq: ruling-request\n- item: seat\n  in: [pool, mailroom]\n")).shouldBeEmpty()
        // His limit: a seat's stage proposal, recut or classify-request may still be delegated (D-369, D-370).
        problems(file to delegation("- item: kind\n  in: [assignment-proposal, recut-notice, classify-request]\n")).shouldBeEmpty()
        problems(file to delegation("- item: kind\n  ne: ruling-request\n- item: kind\n  ne: gauge-move\n")).filter { "a seat asked" in it }.shouldBeEmpty()
    }

    "T2: every kind the Admin sends says whether it is reserved; no other kind says it" {
        val kinds = (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.kinds.values
        kinds.filter { "bora" in it.from }.filter { it.reserved == null }.map { it.name }.shouldBeEmpty()
        kinds.filter { "bora" !in it.from }.filter { it.reserved != null }.map { it.name }.shouldBeEmpty()
        kinds.filter { it.reserved == Reserved.YES }.map { it.name }.toSet().containsAll(setOf("gauge-move", "budget-set", "as-role")) shouldBe true
        problemsAfter("rules/message-kinds.yaml", "    reserved: true  # S5.10 T2 (D-367, D-433): only the Admin's own signature — never a Deputy's act 'for the Admin'\n", "") shouldContainExactly
            listOf("rules/message-kinds.yaml: away: reserved: a kind the Admin sends says whether only his own signature sends it — true, false or per-repository")
        problemsAfter("rules/message-kinds.yaml", "  assignment-proposal:\n    from: teamlead\n", "  assignment-proposal:\n    from: teamlead\n    reserved: false\n") shouldContainExactly
            listOf("rules/message-kinds.yaml: assignment-proposal: reserved: only a kind the Admin sends says it")
    }

    "T1: no pattern, an empty one, no words, a wrong id, an end or a budget not written as asked are each refused" {
        problems(file to "version: 1\nid: first\nwords: x\n") shouldContainExactly listOf("$file: first: pattern: none — no pattern, no act (D-382)")
        problems(file to "version: 1\nid: first\nwords: x\npattern: []\n") shouldContainExactly listOf("$file: first: pattern: empty — no pattern, no act (D-382)")
        problems(file to "version: 1\nid: other\nwords: ''\npattern:\n$byPool") shouldContainExactly listOf(
            "$file: first: id: 'other' is not the file's name 'first'",
            "$file: first: words: the Admin's own words, which the Deputy reads — none are written",
        )
        problems(file to delegation(byPool, "ends: next month\nbudget: {units: 0, per: week}\n")) shouldContainExactly listOf(
            "$file: first: ends: 'next month' is neither a date (2027-02-01) nor an instant (2027-02-01T00:00:00Z)",
            "$file: first: budget.units: a whole number above zero",
        )
        problems(file to delegation("- item: kind\n  eq: nothing-such\n")) shouldContainExactly listOf("$file: first: pattern: unknown kind 'nothing-such'")
    }

    "T11: the company's delegable names only a kind reserved per repository, and is empty unless the Admin names one" {
        (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.kinds["admin-merge"]?.reserved shouldBe Reserved.PER_REPOSITORY
        Rules.load(filesOnMaster() + (COMPANY_SETTINGS to "version: 1\ndelegable:\n  admin-merge: [keporkak]\n")).problems.shouldBeEmpty()
        Rules.load(filesOnMaster() + (COMPANY_SETTINGS to "version: 1\ndelegable:\n  ruling: [keporkak]\n")).problems.map { it.toString() } shouldContainExactly
            listOf("$COMPANY_SETTINGS: delegable: 'ruling' is no kind reserved per repository")
    }
})
