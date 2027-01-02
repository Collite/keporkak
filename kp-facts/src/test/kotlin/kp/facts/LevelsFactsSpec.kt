package kp.facts

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe

/**
 * KP S5.9 T13 (D-362; architecture.md §10.13): a list says the level of every test it names — `[L1]`, `[L2]` or `[L3]` after it — and
 * names the tests of its pull request's gate on its head's `gate:` line, as `just list-check` reads them. One spec per fact.
 */
class LevelsFactsSpec : FreeSpec({
    val list = "# S2.1 — Format\nrolls: none · live: none · touches: none\ngate: `kp-facts:HandOverFactsSpec` [L1] · `python:test_s5_9_the_phase` [L1]\n" +
        "## Tasks\n- [ ] T1 — `kp-facts:LevelsFactsSpec` [L1] and `kp-daemon:TheRePlanSpec/the operations` [L2]\n## DONE\n- `kp-toy:TheDemoSpec` answers\n"
    fun office() = Office(tempdir()).apply { project.write("toy/tasks-p2-s2.1-format.md", list) }

    "`list.tests_without_level` counts the tests named with no level, each named" {
        val office = office()
        office.observe("list.tests_without_level", "stage" to "TOY/P2/S2.1") shouldBe value(1, "toy/tasks-p2-s2.1-format.md#L7: no level — kp-toy:TheDemoSpec")
        office.project.write("toy/tasks-p2-s2.1-format.md", list.replace("`kp-toy:TheDemoSpec` answers", "`kp-toy:TheDemoSpec` [L3] answers"))
        office.observe("list.tests_without_level", "stage" to "TOY/P2/S2.1").value shouldBe 0
    }

    "`list.gate_tests` is the tests of the head's gate line, in its order; none with no such line" {
        val office = office()
        office.observe("list.gate_tests", "stage" to "TOY/P2/S2.1") shouldBe
            value(listOf("kp-facts:HandOverFactsSpec", "python:test_s5_9_the_phase"), "toy/tasks-p2-s2.1-format.md#L3")
        office.project.write("toy/tasks-p2-s2.1-format.md", list.replace(Regex("gate:.*\n"), ""))
        office.observe("list.gate_tests", "stage" to "TOY/P2/S2.1").value shouldBe emptyList<String>()
    }
})
