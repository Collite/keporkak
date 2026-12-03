package kp.facts

import io.kotest.core.spec.style.StringSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.10 T1 — a list as it stood (D-152; contracts.md §2.2 "For S4.10" — Amendment 62; §4.4 `list.sections`,
 * `list.sections_changed`). Bora reads these. The seam: kp-facts' one entry on a list the spec writes in a project
 * checkout, and what the log recorded of that list with a delivery, as the spec sets it ([KnownLog]). The digest of
 * the `Tasks` section below is `sha256sum`'s of its five lines, each ended by a line feed.
 */
class ThePrincipalTriagesSpec : StringSpec({
    // [StageList's sections · list.sections · list.sections_changed: the record against the list now]
    "`list.sections_changed` names the sections that differ from the list as it stood — a line changed, a section added, one removed, none" {
        val office = Office(tempdir())
        office.project.write(PATH, LIST)
        val stood = office.observe("list.sections", "stage" to STAGE).value as Map<*, *>
        stood.keys shouldBe setOf("(head)", "Scope fence", "Tasks", "Found while doing", "Retro notes")
        stood["Tasks"] shouldBe "d3acddeb4eccf62248fee602face0aa3d25687abcc1b6f291ec57e841cab8b24"
        office.log.recorded(STAGE, "stop", "m-panda-000040", stood)

        office.changed(since = "m-panda-000040") shouldBe emptyList<String>()
        office.project.write(PATH, LIST.replace("- the CI was down", "- the CI was down for an hour"))
        office.changed(since = "m-panda-000040") shouldBe listOf("Found while doing")
        office.project.write(PATH, LIST.replace("- [ ] T2 — Shape", "- [ ] T2 — Shape, and its size"))
        office.changed(since = "m-panda-000040") shouldBe listOf("Tasks")
        office.project.write(PATH, LIST.replace("## Found while doing", "## Notes\n- a note\n\n## Found while doing"))
        office.changed(since = "m-panda-000040") shouldBe listOf("Notes")
        office.project.write(PATH, LIST.substringBefore("## Retro notes"))
        office.changed(since = "m-panda-000040") shouldBe listOf("Retro notes")
    }

    // [list.sections_changed: since — a message's id, or a kind: the stage's last delivery of it · unknown with no record]
    "`since` names the record by its message's id or by its kind — the stage's last delivery of that kind; with no record the fact is unknown, naming the message" {
        val office = Office(tempdir())
        office.project.write(PATH, LIST)
        office.log.recorded(STAGE, "stop", "m-panda-000040", office.observe("list.sections", "stage" to STAGE).value as Map<*, *>)
        office.project.write(PATH, LIST.replace("- the CI was down", "- the CI was down\n- and the fixture with it"))
        office.log.recorded(STAGE, "stop", "m-panda-000060", office.observe("list.sections", "stage" to STAGE).value as Map<*, *>)
        office.project.write(PATH, LIST.replace("- the CI was down", "-"))

        office.changed(since = "m-panda-000040") shouldBe listOf("Found while doing")
        office.changed(since = "m-panda-000060") shouldBe listOf("Found while doing")
        office.project.write(PATH, LIST.replace("- the CI was down", "- the CI was down\n- and the fixture with it"))
        office.changed(since = "stop") shouldBe emptyList<String>()
        office.changed(since = "m-panda-000040") shouldBe listOf("Found while doing")

        office.log.delivery(STAGE, "found-batch", "m-panda-000070")
        office.observe("list.sections_changed", "stage" to STAGE, "since" to "found-batch").missing shouldBe
            "m-panda-000070 (found-batch) has no record of list.sections: the list as it stood at its delivery is not known"
        office.observe("list.sections_changed", "stage" to STAGE, "since" to "m-panda-000099").missing shouldBe
            "m-panda-000099 has no record of list.sections: the list as it stood at its delivery is not known"
        office.observe("list.sections_changed", "stage" to STAGE, "since" to "triage").missing shouldBe
            "$STAGE has no delivered triage: no record of list.sections to compare with"
    }
})

private const val STAGE = "TOY/P0/S0.2"
private const val PATH = "toy/tasks-p0-s0.2-smoke.md"

private val LIST = """
    # TOY-kp-toy-P0 · S0.2 — Smoke            (PR: feat/toy-kp-toy-p0-s0.2-smoke)
    rolls: none  ·  live: none  ·  touches: none

    ## Scope fence
    - Stop conditions: SC-1 another repo · SC-9 the live target is unavailable

    ## Tasks (tick right after landing)
    - [x] T1 — Specs
          done 1a2b3c4
    - [ ] T2 — Shape

    ## Found while doing (one line each)
    - the CI was down

    ## Retro notes (one line each)
    -
""".trimIndent() + "\n"

/** `list.sections_changed` of the stage since [since], as kp-facts answers it: the value, or what was missing. */
private fun Office.changed(since: String): Any? = observe("list.sections_changed", "stage" to STAGE, "since" to since).let { it.value ?: it.missing }
