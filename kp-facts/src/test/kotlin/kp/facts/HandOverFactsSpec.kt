package kp.facts

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe

/**
 * KP S5.9 T1 (D-353, D-383; architecture.md §10.12; contracts.md §4 "For S5.9", Amendment 136): a phase's hand-over, the file
 * `phase-p<n>.md` in its effort's folder. `kp-facts` answers each part of its front matter as a fact; what cannot be read says the
 * file, the line and the words. One spec per fact, named after it, and the file's form last.
 */
class HandOverFactsSpec : FreeSpec({
    "`handover.goal` is the goal as written, cited at its line; unknown with no file, naming the file" {
        val office = handedOver(Office(tempdir()))

        office.observe("handover.goal", "phase" to "TOY/P2") shouldBe value("The library parses and formats a duration.", "toy/phase-p2.md#L2")
        office.observe("handover.goal", "phase" to "TOY/P3").missing shouldBe "toy/phase-p3.md does not exist"
    }

    "`handover.done` is each sentence by its id, in the file's order; a sentence without an id is unknown, naming its line and words" {
        val office = handedOver(Office(tempdir()))

        office.observe("handover.done", "phase" to "TOY/P2") shouldBe
            value(mapOf("D1" to "S2.1 and S2.2 exited", "D2" to "the demo answers on bp-dsk"), "toy/phase-p2.md#L3-L5")
        office.project.write(FILE, HANDOVER.replace("  - D2: the demo", "  - the demo"))
        office.observe("handover.done", "phase" to "TOY/P2").missing shouldBe
            "toy/phase-p2.md#L5: '- the demo answers on bp-dsk' — a 'done' sentence without an id '- <id>: <sentence>'"
        office.project.write(FILE, HANDOVER.replace("  - D2:", "  - D1:"))
        office.observe("handover.done", "phase" to "TOY/P2").missing shouldBe "toy/phase-p2.md#L4-L5: two 'done' sentences of the id D1"
    }

    "`handover.stages` is the first stages, below the key or on its line; a word that is no stage is unknown, naming it" {
        val office = handedOver(Office(tempdir()))

        office.observe("handover.stages", "phase" to "TOY/P2") shouldBe value(listOf("S2.1", "S2.2"), "toy/phase-p2.md#L6-L8")
        office.project.write(FILE, HANDOVER.replace("stages:\n  - S2.1\n  - S2.2\n", "stages: [S2.1, S2.2]\n"))
        office.observe("handover.stages", "phase" to "TOY/P2") shouldBe value(listOf("S2.1", "S2.2"), "toy/phase-p2.md#L6")
        office.project.write(FILE, HANDOVER.replace("  - S2.2\n", "  - the demo\n"))
        office.observe("handover.stages", "phase" to "TOY/P2").missing shouldBe "toy/phase-p2.md#L8: '- the demo' — 'the demo' is no stage S<n.m>"
    }

    "`handover.border` is the border as written" {
        val office = handedOver(Office(tempdir()))

        office.observe("handover.border", "phase" to "TOY/P2") shouldBe value("rolls none · live bp-dsk · touches none", "toy/phase-p2.md#L9")
    }

    "`handover.checks` is what each level checks, by the level; a level that is none of L1, L2, L3 is unknown" {
        val office = handedOver(Office(tempdir()))

        office.observe("handover.checks", "phase" to "TOY/P2") shouldBe
            value(mapOf("L1" to "the unit tests and lints", "L2" to "the component run", "L3" to "the demo on bp-dsk"), "toy/phase-p2.md#L10-L13")
        office.project.write(FILE, HANDOVER.replace("  L3:", "  L4:"))
        office.observe("handover.checks", "phase" to "TOY/P2").missing shouldBe "toy/phase-p2.md#L13: 'L4: the demo on bp-dsk' — 'L4' is no level: L1, L2, L3"
    }

    "`handover.budget` is its four numbers; one missing, one not a number, or a key of no budget is unknown, naming it" {
        val office = handedOver(Office(tempdir()))

        office.observe("handover.budget", "phase" to "TOY/P2") shouldBe
            value(mapOf("stages" to "4", "reserve" to "1", "tokens" to "20000000", "days" to "6"), "toy/phase-p2.md#L14-L18")
        office.project.write(FILE, HANDOVER.replace("  days: 6\n", ""))
        office.observe("handover.budget", "phase" to "TOY/P2").missing shouldBe "toy/phase-p2.md#L14: 'budget:' — the budget has no number for 'days'"
        office.project.write(FILE, HANDOVER.replace("  days: 6", "  days: six"))
        office.observe("handover.budget", "phase" to "TOY/P2").missing shouldBe "toy/phase-p2.md#L18: 'days: six' — the budget's days is no number: a whole number, at least 0"
        office.project.write(FILE, HANDOVER.replace("  days: 6", "  weeks: 1"))
        office.observe("handover.budget", "phase" to "TOY/P2").missing shouldBe "toy/phase-p2.md#L18: 'weeks: 1' — the budget has no 'weeks': it is stages, reserve, tokens, days"
    }

    "`handover.positions` is each gauge the hand-over sets, to its position; `{}` and no key are none" {
        val office = handedOver(Office(tempdir()))

        office.observe("handover.positions", "phase" to "TOY/P2") shouldBe value(mapOf("stops" to "careful"), "toy/phase-p2.md#L19-L20")
        office.project.write(FILE, HANDOVER.replace("positions:\n  stops: careful\n", "positions: {}\n"))
        office.observe("handover.positions", "phase" to "TOY/P2") shouldBe value(emptyMap<String, String>(), "toy/phase-p2.md#L19")
        office.project.write(FILE, HANDOVER.replace("positions:\n  stops: careful\n", ""))
        office.observe("handover.positions", "phase" to "TOY/P2").value shouldBe emptyMap<String, String>()
    }

    "`handover.planned_under` is the settings' commit; a word that is no commit is unknown" {
        val office = handedOver(Office(tempdir()))

        office.observe("handover.planned_under", "phase" to "TOY/P2") shouldBe value("1a2b3c4", "toy/phase-p2.md#L21")
        office.project.write(FILE, HANDOVER.replace("planned_under: 1a2b3c4", "planned_under: yesterday"))
        office.observe("handover.planned_under", "phase" to "TOY/P2").missing shouldBe "toy/phase-p2.md#L21: 'planned_under: yesterday' — 'yesterday' is no commit: 7 to 40 hex digits"
    }

    "`handover.passes` holds when every part reads, each first stage is a row of the phase in the plan, and each position is a gauge's built one; else false, each problem named" {
        val office = handedOver(Office(tempdir(), gauges = mapOf("stops" to setOf("bora", "careful"), "approves" to setOf("bora", "careful"))))
        office.project.write("toy/plan.md", PLAN)

        office.observe("handover.passes", "phase" to "TOY/P2") shouldBe value(true, "toy/phase-p2.md passes its check")
        office.project.write(FILE, HANDOVER.replace("  - D2: the demo", "  - the demo").replace("  - S2.2", "  - S2.3").replace("  days: 6\n", "")
            .replace("  stops: careful", "  stops: reckless\n  speed: high"))
        office.observe("handover.passes", "phase" to "TOY/P2") shouldBe value(false, listOf(
            "toy/phase-p2.md#L5: '- the demo answers on bp-dsk' — a 'done' sentence without an id '- <id>: <sentence>'",
            "toy/phase-p2.md#L14: 'budget:' — the budget has no number for 'days'",
            "toy/phase-p2.md#L6-L8: S2.3 is not in toy/plan.md's rows of TOY/P2",
            "toy/phase-p2.md#L18-L20: the gauge stops builds no position 'reckless' — it builds bora, careful",
            "toy/phase-p2.md#L18-L20: the rules have no gauge 'speed'",
        ).joinToString("; "))
        Office(tempdir()).apply { handedOver(this); project.write("toy/plan.md", PLAN) }.observe("handover.passes", "phase" to "TOY/P2").missing shouldBe
            "the gauges of the rules were not handed to this reader: toy/phase-p2.md's positions cannot be held against them"
    }

    "the template `docs/templates/phase-handover.md`, comments and all, is read as it is meant and passes its check" {
        val template = java.nio.file.Path.of(System.getProperty("kp.root")).resolve("docs/templates/phase-handover.md").toFile().readText()
        val office = Office(tempdir(), gauges = mapOf("stops" to setOf("bora", "careful")))
        office.project.write(FILE, template).write("toy/plan.md", PLAN)

        office.observe("handover.passes", "phase" to "TOY/P2") shouldBe value(true, "toy/phase-p2.md passes its check")
        office.observe("handover.done", "phase" to "TOY/P2").value shouldBe
            mapOf("D1" to "S2.1 and S2.2 exited, each through the office", "D2" to "the demo answers a duration on bp-dsk, QA's fixture saved")
        office.observe("handover.planned_under", "phase" to "TOY/P2").value shouldBe "1a2b3c4"
        office.project.write(FILE, template.replace("goal: The library parses and formats a duration, and a small service shows it.", "goal: 'issue #12 is mended'  # a comment"))
        office.observe("handover.goal", "phase" to "TOY/P2").value shouldBe "issue #12 is mended"
    }

    "the front matter: a key the office does not read, a key said twice, a line of no form, no closing fence — each names the file, the line and the words" {
        val office = handedOver(Office(tempdir()))

        office.project.write(FILE, HANDOVER.replace("goal:", "aim:"))
        office.observe("handover.goal", "phase" to "TOY/P2").missing shouldBe
            "toy/phase-p2.md#L2: 'aim: The library parses and formats a duration.' — the office reads no key 'aim' — it reads goal, done, stages, border, checks, budget, positions, planned_under"
        office.project.write(FILE, HANDOVER.replace("border:", "goal: again\nborder:"))
        office.observe("handover.border", "phase" to "TOY/P2").missing shouldBe "toy/phase-p2.md#L2,L9: two keys 'goal'"
        office.project.write(FILE, HANDOVER.replace("  stops: careful", "  stops careful"))
        office.observe("handover.positions", "phase" to "TOY/P2").missing shouldBe "toy/phase-p2.md#L20: 'stops careful' — neither an item '- …' nor a field '<name>: <value>'"
        office.project.write(FILE, HANDOVER.replace("---\n\n# TOY", "\n# TOY"))
        office.observe("handover.goal", "phase" to "TOY/P2").missing shouldBe "toy/phase-p2.md#L1: the front matter opened by '---' is never closed"
        office.project.write(FILE, "# TOY P2\n")
        office.observe("handover.goal", "phase" to "TOY/P2").missing shouldBe "toy/phase-p2.md has no front matter: its first line is not '---'"
    }
})

private const val FILE = "toy/phase-p2.md"

/** A hand-over in the template's shape (T2): every key, two `done` sentences, two stages, three levels, the budget, one position. */
private val HANDOVER = """
    ---
    goal: The library parses and formats a duration.
    done:
      - D1: S2.1 and S2.2 exited
      - D2: the demo answers on bp-dsk
    stages:
      - S2.1
      - S2.2
    border: rolls none · live bp-dsk · touches none
    checks:
      L1: the unit tests and lints
      L2: the component run
      L3: the demo on bp-dsk
    budget:
      stages: 4
      reserve: 1
      tokens: 20000000
      days: 6
    positions:
      stops: careful
    planned_under: 1a2b3c4
    ---

    # TOY P2 — the prose the Planner writes, which no fact reads
""".trimIndent() + "\n"

/** The effort's plan, with the rows of P2 the hand-over names and one of another phase. */
private val PLAN = """
    # TOY — plan
    | stage | after | goal |
    |---|---|---|
    | **S1.1 Parse** | — | text |
    | **S2.1 Format** | P1 | text |
    | **S2.2 The demo** | S2.1 | a service |
""".trimIndent() + "\n"

private fun handedOver(office: Office): Office = office.apply { project.write(FILE, HANDOVER) }
