package kp.facts

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * KP S5.9 T8 (architecture.md §10.12; contracts.md §7 "For S5.9", Amendment 136): a phase handed over has its block of its effort's
 * `plan.md` — its overview and its chart — written by the office from its hand-over and its lists, between two marks; no other
 * phase's part is touched; the plan's reader reads its rows as the phase's stages; `plan.chart_fresh` holds when the block is what
 * the hand-over and the lists say now. The seam: [PhaseBlock.written] and the facts, on a project the spec writes.
 */
class PhaseBlockSpec : FreeSpec({
    val plan = "# TOY — plan\n\n## 2. Stages\n| stage | after | goal |\n|---|---|---|\n| **S1.1 Parse** | — | text |\n\n## 3. Chart\n```mermaid\nflowchart LR\n  S11\n```\n"
    fun office(): Office = Office(tempdir()).apply {
        project.write("toy/plan.md", plan).write("toy/tasks-overview.md", "# TOY — overview\n- [x] S1.1\n")
            .write("toy/phase-p2.md", "---\ngoal: The library formats a duration\ndone:\n  - D1: S2.1 exited\nstages: [S2.1]\nborder: none\nchecks: {}\n" +
                "budget:\n  stages: 2\n  reserve: 1\n  tokens: 100\n  days: 3\nplanned_under: 1a2b3c4\n---\n")
            .write("toy/tasks-p2-s2.1-format.md", "# TOY-kp-toy-P2 · S2.1 — Format  (PR: feat/format)\nrolls: none · live: none · touches: none\n")
            .write("toy/tasks-p2-s2.2-the-demo.md", "# TOY-kp-toy-P2 · S2.2 — The demo  (PR: feat/demo)\nrolls: none · live: none · touches: none · after: S2.1\n")
    }
    val block = """
        <!-- the office writes phase P2 from its hand-over and its lists: not edited by hand -->
        ### P2 — The library formats a duration (handed over)

        | stage | after | list |
        |---|---|---|
        | **S2.1 Format** | — | toy/tasks-p2-s2.1-format.md |
        | **S2.2 The demo** | S2.1 | toy/tasks-p2-s2.2-the-demo.md |

        ```mermaid
        flowchart LR
          S2_1["S2.1 Format"]
          S2_2["S2.2 The demo"]
          S2_1 --> S2_2
        ```
        <!-- the office's phase P2 ends -->
    """.trimIndent() + "\n"

    "the block is the hand-over's stages first, then the others by number — each its title and its after — and the chart of the same, after the plan's last line" {
        val written = PhaseBlock.written(office().checkouts, "TOY/P2")
        written.shouldBeInstanceOf<PhaseBlock.Written.Ok>()
        written.block shouldBe block
        written.text shouldBe plan + "\n" + block
    }

    "written again, the block takes its own place and no other phase's part changes; the plan's reader reads its rows as the phase's stages" {
        val office = office()
        val first = PhaseBlock.written(office.checkouts, "TOY/P2") as PhaseBlock.Written.Ok
        office.project.write("toy/plan.md", first.text).write("toy/tasks-p2-s2.3-more.md", "# TOY-kp-toy-P2 · S2.3 — More\nrolls: none · after: S2.2\n")
        val again = PhaseBlock.written(office.checkouts, "TOY/P2") as PhaseBlock.Written.Ok

        again.text.substringBefore("<!-- the office writes phase P2") shouldBe first.text.substringBefore("<!-- the office writes phase P2")
        again.text shouldContain "| **S2.3 More** | S2.2 | toy/tasks-p2-s2.3-more.md |"
        office.project.write("toy/plan.md", again.text)
        office.observe("plan.predecessors_exited", "stage" to "TOY/P2/S2.3").value shouldBe false
        office.observe("plan.wave_of", "stage" to "TOY/P2/S2.1").value shouldBe "current"
    }

    "an after of two ids is written as ids and commas, and the plan's reader reads the stage's predecessors from it (Where it breaks, T8)" {
        val office = office()
        office.project.write("toy/tasks-p2-s2.3-more.md", "# TOY-kp-toy-P2 · S2.3 — More\nrolls: none · after: S2.1, S2.2\n")
        val written = PhaseBlock.written(office.checkouts, "TOY/P2") as PhaseBlock.Written.Ok
        written.text shouldContain "| **S2.3 More** | S2.1, S2.2 | toy/tasks-p2-s2.3-more.md |"
        office.project.write("toy/plan.md", written.text)
        office.observe("plan.predecessors_exited", "stage" to "TOY/P2/S2.3").value shouldBe false
    }

    "`plan.chart_fresh` of a phase with its block holds when the block is what the hand-over and the lists say now, and not after a list changed" {
        val office = office()
        office.project.write("toy/plan.md", (PhaseBlock.written(office.checkouts, "TOY/P2") as PhaseBlock.Written.Ok).text)
        office.observe("plan.chart_fresh", "phase" to "TOY/P2").value shouldBe true
        office.project.write("toy/tasks-p2-s2.2-the-demo.md", "# TOY-kp-toy-P2 · S2.2 — A demo service\nrolls: none · after: S2.1\n")
        office.observe("plan.chart_fresh", "phase" to "TOY/P2").value shouldBe false
    }

    "rows of the phase the Planner wrote outside the block, or an after that is no list of ids, are not written over: what is wrong is named" {
        val office = office()
        office.project.write("toy/plan.md", plan.replace("| **S1.1 Parse** | — | text |", "| **S1.1 Parse** | — | text |\n| **S2.1 Format** | S1.1 | text |"))
        (PhaseBlock.written(office.checkouts, "TOY/P2") as PhaseBlock.Written.Failed).reason shouldBe
            "toy/plan.md#L7: rows of P2 outside the office's block — a phase handed over has its rows written by the office"
        office.project.write("toy/plan.md", plan).write("toy/tasks-p2-s2.2-the-demo.md", "# TOY · S2.2 — The demo\nrolls: none · after: the format stage\n")
        (PhaseBlock.written(office.checkouts, "TOY/P2") as PhaseBlock.Written.Failed).reason shouldBe
            "toy/tasks-p2-s2.2-the-demo.md#L2: 'after: the format stage' — ids and commas only (S<n.m> or P<n>)"
    }
})
