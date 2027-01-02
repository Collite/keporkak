package kp.facts

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe

/**
 * KP S5.9 T11, T12 (D-364, D-387): a list's kind, `kind: testing` on its `rolls:` line; the phase's testing stage exited; the hand-over's
 * done sentences answered by the exit's request. One spec per fact, named after it.
 */
class PhaseExitFactsSpec : FreeSpec({
    val build = "# S2.1 — Format\nrolls: none · live: none · touches: none\n"
    val testing = "# S2.9 — Test the phase\nrolls: none · live: bp-dsk · touches: none · kind: testing\n"
    val handOver = "---\ngoal: Format\ndone:\n  - D1: S2.1 exited\n  - D2: the demo answers\nstages: [S2.1]\nborder: none\nchecks: {}\n" +
        "budget:\n  stages: 2\n  reserve: 1\n  tokens: 100\n  days: 3\nplanned_under: 1a2b3c4\n---\n"
    fun office() = Office(tempdir()).apply {
        project.write("toy/tasks-p2-s2.1-format.md", build).write("toy/tasks-p2-s2.9-test.md", testing).write("toy/phase-p2.md", handOver)
    }

    "`list.kind` is testing where the list's rolls line says so, build where it says none; another word is unknown, named" {
        val office = office()
        office.observe("list.kind", "stage" to "TOY/P2/S2.9") shouldBe value("testing", "toy/tasks-p2-s2.9-test.md#L2")
        office.observe("list.kind", "stage" to "TOY/P2/S2.1").value shouldBe "build"
        office.project.write("toy/tasks-p2-s2.1-format.md", build.replace("touches: none", "touches: none · kind: rehearsal"))
        office.observe("list.kind", "stage" to "TOY/P2/S2.1").missing shouldBe "toy/tasks-p2-s2.1-format.md#L2: 'kind: rehearsal' — a list is of the kind build or testing"
    }

    "`plan.testing_exited` is the testing stage's exit, as the log says it; false with no testing stage; unknown with two" {
        val office = office()
        office.observe("plan.testing_exited", "phase" to "TOY/P2").value shouldBe false
        office.log.exited("TOY/P2/S2.9", "2027-01-02T09:00:00Z")
        office.observe("plan.testing_exited", "phase" to "TOY/P2") shouldBe value(true, "toy/tasks-p2-s2.9-test.md: TOY/P2/S2.9 exited")
        office.project.write("toy/tasks-p2-s2.9-test.md", build)
        office.observe("plan.testing_exited", "phase" to "TOY/P2").value shouldBe false
        office.project.write("toy/tasks-p2-s2.1-format.md", testing).write("toy/tasks-p2-s2.9-test.md", testing)
        office.observe("plan.testing_exited", "phase" to "TOY/P2").missing shouldBe "2 testing stages of TOY/P2: toy/tasks-p2-s2.1-format.md, toy/tasks-p2-s2.9-test.md"
    }

    "`handover.done_answered` holds when every done sentence's id is among those answered, and names those that are not" {
        val office = office()
        office.observe("handover.done_answered", "phase" to "TOY/P2", "ids" to listOf("D1", "D2")).value shouldBe true
        office.observe("handover.done_answered", "phase" to "TOY/P2", "ids" to listOf("D1")) shouldBe value(false, "toy/phase-p2.md#L5: not answered — D2")
    }
})
