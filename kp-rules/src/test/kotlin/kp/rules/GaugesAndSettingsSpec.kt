package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.8 T1, T4 (contracts.md §3, §4 "For S5.8", Amendment 132; D-418, D-419, D-457; architecture.md §10.1, §10.4): the loader reads
 * three roots — the product's rule files, the company's settings and the project's — and a gauge is a table in the rules, position to
 * values, with two columns, Bora's and the careful preset's; a position named and not built is refused. The seam: [Rules.load].
 */
class GaugesAndSettingsSpec : StringSpec({
    fun ruleSet(files: Map<String, String> = filesOnMaster()) = (Rules.load(files) as Loaded.Valid).ruleSet
    fun problems(vararg settings: Pair<String, String>) = Rules.load(filesOnMaster() + settings).problems.map { it.toString() }

    "T4: master's first set — the gauge of classes and one gauge for each budget of a cap; every table builds the two presets" {
        val engagement = ruleSet().engagement
        engagement.presets shouldBe listOf("bora", "careful")
        engagement.gauges.keys.toList() shouldBe listOf("approves", "fix_rounds", "stops", "status_reports", "stuck", "retro_wakes", "reaper_wakes")
        engagement.gauges.values.forEach { it.built shouldBe setOf("bora", "careful") }
        val approves = engagement.gauges.getValue("approves")
        approves.positions.keys shouldBe setOf("bora", "careful", "assisted", "autonomous")
        (approves.positions.getValue("bora") as GaugePosition.Classes).values["merge"] shouldBe Literal.Text("C")
        (approves.positions.getValue("careful") as GaugePosition.Classes).values["merge"] shouldBe Literal.Text("B")
        engagement.gauges.getValue("stops").sets shouldBe GaugeSets.Limit("stops")
        engagement.gauges.getValue("stops").positions shouldBe mapOf("bora" to GaugePosition.Limit(2, Decides.BUDGET), "careful" to GaugePosition.Limit(2, Decides.CAP))
        ruleSet().kinds.getValue("stop").maxFiresGauge shouldBe "stops"
        ruleSet().kinds.getValue("stop").maxFires shouldBe null
    }

    "T4: a table that leaves out a preset, builds a position that is no preset, or writes a limit wrongly is refused" {
        val anchor = "      careful: {value: 2, decides: cap}\n  stops:"
        problemsAfter(ENGAGEMENT, anchor, "      careful: not built\n  stops:") shouldContainExactly
            listOf("$ENGAGEMENT: gauges.fix_rounds: the preset 'careful' is a column of every table: a position built")
        problemsAfter(ENGAGEMENT, anchor, "      careful: {value: 2, decides: cap}\n      bold: {value: 9, decides: budget}\n  stops:") shouldContainExactly
            listOf("$ENGAGEMENT: gauges.fix_rounds: 'bold' is no preset: named, it is not built")
        problemsAfter(ENGAGEMENT, anchor, "      careful: {value: 0, decides: cap}\n  stops:") shouldContainExactly
            listOf("$ENGAGEMENT: gauges.fix_rounds.positions.careful: {value: <a whole number above zero>, decides: cap | budget}")
        problemsAfter(ENGAGEMENT, "    limits: stops\n", "    limits: nothing\n") shouldContainExactly listOf(
            "$ENGAGEMENT: gauges.stops: sets the limit of unknown budget 'nothing'",
            "$ENGAGEMENT: budgets.stops: allotment {gauge: stops} names no gauge of its limit",
        )
    }

    "T5: a {gauge: …} and a max_fires that name no gauge of a limit are refused" {
        problemsAfter("rules/message-kinds.yaml", "max_fires: {gauge: stops}", "max_fires: {gauge: nothing}") shouldContainExactly
            listOf("rules/message-kinds.yaml: stop: max_fires names unknown gauge 'nothing': no gauge sets a limit by that name")
        problemsAfter("rules/stage-lifecycle.yaml", "    lt:\n      gauge: fix_rounds\n", "    lt:\n      gauge: approves\n") shouldContainExactly
            listOf("rules/stage-lifecycle.yaml: T-20: unknown gauge 'approves': no gauge sets a limit by that name")
    }

    "T1: with no settings every gauge is at the first preset; the two files are read when given, as the commit holds them" {
        ruleSet().settings shouldBe Settings.NONE
        val company = "version: 1\nzone: Europe/Prague\ngauges:\n  stops: {position: careful, by: bora, at: '2027-01-02T08:00:00Z'}\nallotments:\n  stuck: {units: 4, by: bora, at: '2027-01-02T08:01:00Z'}\n"
        val project = "version: 1\ngauges:\n  approves: {position: careful}\nphases:\n  KP/P5:\n    stops: {position: bora, now: true, by: bora, at: '2027-01-02T09:00:00Z'}\n"
        val settings = ruleSet(filesOnMaster() + (COMPANY_SETTINGS to company) + (PROJECT_SETTINGS to project)).settings
        settings.company shouldBe ScopeSettings(gauges = mapOf("stops" to Moved("careful", "bora", "2027-01-02T08:00:00Z")), zone = "Europe/Prague",
            allotments = mapOf("stuck" to Allotted(4, "bora", "2027-01-02T08:01:00Z")))
        settings.project shouldBe ScopeSettings(gauges = mapOf("approves" to Moved("careful")),
            phases = mapOf("KP/P5" to mapOf("stops" to Moved("bora", "bora", "2027-01-02T09:00:00Z", now = true))))
    }

    "T4, T8: a setting that chooses a position not built, or none of the table's, is refused by the loader — as an unknown gauge, budget or zone" {
        problems(COMPANY_SETTINGS to "version: 1\ngauges:\n  approves: {position: autonomous}\n") shouldContainExactly
            listOf("$COMPANY_SETTINGS: gauges.approves: the position 'autonomous' is not built — bora or careful")
        problems(COMPANY_SETTINGS to "version: 1\ngauges:\n  approves: {position: reckless}\n") shouldContainExactly
            listOf("$COMPANY_SETTINGS: gauges.approves: 'reckless' is no position of the gauge — bora or careful")
        problems(PROJECT_SETTINGS to "version: 1\nphases:\n  KP/P5:\n    merges: {position: bora}\n") shouldContainExactly
            listOf("$PROJECT_SETTINGS: phases.KP/P5: unknown gauge 'merges'")
        problems(COMPANY_SETTINGS to "version: 1\nzone: Mars/Olympus\nallotments:\n  turns: {units: 3}\n  nothing: {units: 1}\n") shouldContainExactly listOf(
            "$COMPANY_SETTINGS: zone: 'Mars/Olympus' is no time zone (an IANA name, Europe/Prague)",
            "$COMPANY_SETTINGS: allotments.turns: the budget is only counted, and has no allotment to set",
            "$COMPANY_SETTINGS: allotments: unknown budget 'nothing'",
        )
        problems(PROJECT_SETTINGS to "version: 1\nphases:\n  P5: {}\n") shouldContainExactly listOf("$PROJECT_SETTINGS: phases: 'P5' is no phase (KP/P5)")
        // The company's settings hold no phase, the project's no zone: each is an unknown field of its file.
        problems(PROJECT_SETTINGS to "version: 1\nzone: Europe/Prague\n") shouldContainExactly listOf("$PROJECT_SETTINGS: unknown field 'zone'")
        problems(COMPANY_SETTINGS to "version: 1\nphases: {}\n") shouldContainExactly listOf("$COMPANY_SETTINGS: unknown field 'phases'")
    }

    "T1: a file of neither root is no file of the rule set" {
        problems("settings/office.yaml" to "version: 1\n") shouldContainExactly listOf("settings/office.yaml: not a file of the rule set")
    }
})
