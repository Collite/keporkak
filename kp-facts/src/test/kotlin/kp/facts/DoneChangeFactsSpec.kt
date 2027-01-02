package kp.facts

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe

/**
 * KP S5.9 T10 (D-428): what a re-plan changes of the done sentences — the stage's list's `DONE` section and its phase's hand-over's
 * `done:` — as the working tree holds each against the project's last commit. One spec per fact, named after it; a file the commit
 * does not hold yet changes no sentence.
 */
class DoneChangeFactsSpec : FreeSpec({
    val list = "# TOY-kp-toy-P2 · S2.1 — Format\nrolls: none · live: none · touches: none\n## Tasks\n- [ ] T1 — a task\n## DONE\n- the format is canonical\n## Found while doing\n-\n"
    val handOver = "---\ngoal: Format\ndone:\n  - D1: S2.1 exited\nstages: [S2.1]\nborder: none\nchecks: {}\nbudget:\n  stages: 2\n  reserve: 1\n  tokens: 100\n  days: 3\nplanned_under: 1a2b3c4\n---\n"
    fun office() = Office(tempdir()).apply {
        project.write("toy/tasks-p2-s2.1-format.md", list).write("toy/phase-p2.md", handOver).commit("2027-01-02T09:00:00+01:00")
    }

    "`done.changed` is false while the done sentences are as the last commit holds them, true once the list's or the hand-over's differ" {
        val office = office()
        office.observe("done.changed", "stage" to "TOY/P2/S2.1").value shouldBe false
        office.project.write("toy/tasks-p2-s2.1-format.md", list.replace("## Tasks\n- [ ] T1 — a task", "## Tasks\n- [x] T1 — a task\n      done 1a2b3c4"))
        office.observe("done.changed", "stage" to "TOY/P2/S2.1").value shouldBe false
        office.project.write("toy/phase-p2.md", handOver.replace("D1: S2.1 exited", "D1: S2.1 and S2.2 exited"))
        office.observe("done.changed", "stage" to "TOY/P2/S2.1").value shouldBe true
    }

    "`done.before` and `done.after` are, by file, the changed sentences at the last commit and in the working tree" {
        val office = office()
        office.project.write("toy/tasks-p2-s2.1-format.md", list.replace("- the format is canonical", "- the format is canonical and round-trips"))

        office.observe("done.before", "stage" to "TOY/P2/S2.1").value shouldBe mapOf("toy/tasks-p2-s2.1-format.md" to "## DONE\n- the format is canonical")
        office.observe("done.after", "stage" to "TOY/P2/S2.1").value shouldBe mapOf("toy/tasks-p2-s2.1-format.md" to "## DONE\n- the format is canonical and round-trips")
    }

    "a list the last commit does not hold yet changes no done sentence: it is new" {
        val office = office()
        office.project.write("toy/tasks-p2-s2.2-demo.md", list.replace("S2.1 — Format", "S2.2 — Demo"))
        office.observe("done.changed", "stage" to "TOY/P2/S2.2").value shouldBe false
    }
})
