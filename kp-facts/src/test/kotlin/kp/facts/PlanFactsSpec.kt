package kp.facts

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * The plan's facts (contracts.md §4.4, Amendment 32): the stage rows of `plan.md`, their column `after`, exited — the
 * log's word where it knows a stage, else the overview's tick — the waves and the chart. One spec per fact, named after
 * it; each reads its value and evidence on a fixture and is unknown on each shape the amendment calls unknown.
 */
class PlanFactsSpec : FreeSpec({
    // S5.17 T8 (Bora's yes, m-dsk-031140): the morning of 28 December — two efforts woken to propose in one second, one proposed.
    "`plan.unproposed_for` is the time since the first wake to propose of the effort that no proposal of it followed; 0m when none waits" {
        val log = LogLines()
            .wake("TL-1", "plan.proposable(effort=KT)", "2026-12-28T06:00:00Z")
            .wake("TL-1", "plan.proposable(effort=KB)", "2026-12-28T06:00:00Z")
            .proposal("KB/P2/S2.1", "2026-12-28T06:04:00Z")
        val now = java.time.Instant.parse("2026-12-28T06:23:30Z")
        unproposedFor("KT", log.lines, now).let { kt ->
            kt.value shouldBe "23m"
            kt.evidence shouldContain "the wake to propose KT of TL-1 at 2026-12-28T06:00:00Z"
        }
        unproposedFor("KB", log.lines, now).let { kb ->
            kb.value shouldBe "0m"
            kb.evidence shouldContain "its proposal m-dsk-000003 was delivered after the last"
        }
        unproposedFor("KP", log.lines, now).value shouldBe "0m"
        // A wake again of TL-3's own counts from the first; a wake in another mode, or one asked of no report of the effort, none.
        val again = log.copy().wake("TL-3", "plan.unproposed_for(effort=KT)", "2026-12-28T06:10:30Z").wake("TL-1", "plan.proposable(effort=KT)", "2026-12-28T06:11:00Z", mode = "watch")
        unproposedFor("KT", again.lines, now).value shouldBe "23m"
        unproposedFor("KP", LogLines().wake("TL-1", "m-dsk-000009", "2026-12-28T06:00:00Z").lines, now).value shouldBe "0m"
        // The proposal of KT comes: none waits until the next wake.
        val proposed = again.copy().proposal("KT/P1/S1.2", "2026-12-28T06:20:00Z")
        unproposedFor("KT", proposed.lines, now).value shouldBe "0m"
        unproposedFor("KT", proposed.copy().wake("TL-1", "plan.proposable(effort=KT)", "2026-12-28T06:21:00Z").lines, now).value shouldBe "2m"
    }

    // S5.4 T13 (D-483): the same fact asked through the world — the log's lines and the clock as `WhatTheLogKnows` hands them.
    "`plan.unproposed_for` asked through the world answers as the watch reads it, not \"kp-facts does not read\"" {
        val office = Office(tempdir())
        office.log.lines += LogLines().wake("TL-1", "plan.proposable(effort=KT)", "2026-12-28T06:00:00Z").lines
        office.log.clock = java.time.Instant.parse("2026-12-28T06:23:30Z")
        office.observe("plan.unproposed_for", "effort" to "KT").let { kt ->
            kt.shouldBeInstanceOf<Observation.Value>().value shouldBe "23m"
            kt.evidence shouldContain "the wake to propose KT of TL-1 at 2026-12-28T06:00:00Z"
        }
        office.observe("plan.unproposed_for", "effort" to "KB").shouldBeInstanceOf<Observation.Value>().value shouldBe "0m"
    }

    "`plan.wave_of` is past, current, next or later, in the effort's own plan; unknown for a stage with no row, a table with no `after` column, a cell that holds prose, a predecessor with no row" {
        val office = planned(Office(tempdir()))
        office.log.exited("KP/P1/S1.1", "2026-11-10T09:00:00Z")

        office.observe("plan.wave_of", "stage" to "KP/P1/S1.1").let { wave ->
            wave.value shouldBe "past"
            wave.evidence shouldContain "log: KP/P1/S1.1 exited"
        }
        office.observe("plan.wave_of", "stage" to "KP/P1/S1.2").let { wave ->
            wave.value shouldBe "current"
            wave.evidence shouldContain "plan.md#L6"
        }
        office.observe("plan.wave_of", "stage" to "KP/P3/S3.3").value shouldBe "next"
        office.observe("plan.wave_of", "stage" to "TOY/P0/S0.2").value shouldBe "current"
        office.observe("plan.wave_of", "stage" to "KP/P9/S9.9").missing shouldBe "plan.md has no row for S9.9"
        office.observe("plan.wave_of", "stage" to "KP/P2/S2.1").missing shouldBe "plan.md#L8: the table of S2.1 has no column 'after'"
        office.observe("plan.wave_of", "stage" to "KP/P3/S3.1").missing shouldBe
            "plan.md#L14: the cell 'after' of S3.1 holds 'S1.2 for its last two tasks', not stage and phase ids"
        office.observe("plan.wave_of", "stage" to "KP/P3/S3.2").missing shouldBe "plan.md#L15: S3.2's predecessor S9.9 has no row"
    }

    "`plan.predecessors_exited` is true when every predecessor has exited, and with none; a phase id stands for its every stage" {
        val office = planned(Office(tempdir()))

        office.observe("plan.predecessors_exited", "stage" to "KP/P1/S1.1").value shouldBe true
        office.observe("plan.predecessors_exited", "stage" to "KP/P1/S1.2").value shouldBe false
        office.log.exited("KP/P1/S1.1", "2026-11-10T09:00:00Z")
        office.observe("plan.predecessors_exited", "stage" to "KP/P1/S1.2").value shouldBe true
        office.observe("plan.predecessors_exited", "stage" to "KP/P3/S3.3").value shouldBe false
        office.project.write("tasks-overview.md", "- [x] **P1 · One**\n  - [x] S1.2 Two\n")
        office.observe("plan.predecessors_exited", "stage" to "KP/P3/S3.3").value shouldBe true
        office.observe("plan.predecessors_exited", "stage" to "KP/P3/S3.1").shouldBeInstanceOf<Observation.Unknown>()
    }

    "`plan.proposable` counts the effort's stages planned with a list and their predecessors exited; a stage with two lists, or whose predecessors cannot be read, leaves it unknown (S4.13, Amendment 70)" {
        val office = planned(Office(tempdir()))

        office.observe("plan.proposable", "effort" to "KP").let { count ->
            count.value shouldBe 0
            count.evidence shouldBe "plan.md: no stage is planned with a list and its predecessors exited"
        }
        office.project.write("tasks-p1-s1.1-one.md", "# S1.1\n")
        office.project.write("tasks-p1-s1.2-two.md", "# S1.2\n")
        office.observe("plan.proposable", "effort" to "KP").let { count ->
            count.value shouldBe 1
            count.evidence shouldContain "S1.1 (plan.md#L5)"
        }
        // S1.1 exited: it is past, and S1.2 — after S1.1 — is the one to propose.
        office.log.exited("KP/P1/S1.1", "2026-11-10T09:00:00Z")
        office.observe("plan.proposable", "effort" to "KP").let { count ->
            count.value shouldBe 1
            count.evidence shouldContain "S1.2 (plan.md#L6)"
        }
        // A list cut for a stage of a table with no column `after`: its predecessors cannot be read, nothing is guessed.
        office.project.write("tasks-p2-s2.1-three.md", "# S2.1\n")
        office.observe("plan.proposable", "effort" to "KP").missing shouldBe "plan.md#L8: the table of S2.1 has no column 'after'"
        office.project.write("tasks-p2-s2.1-three-again.md", "# S2.1\n")
        office.observe("plan.proposable", "effort" to "KP").missing shouldBe "two list files for S2.1: tasks-p2-s2.1-three-again.md, tasks-p2-s2.1-three.md"
    }

    "`plan.in_current_wave` is true when every stage named is current — one stage or a list of them; a list that names none is unknown" {
        val office = planned(Office(tempdir()))

        office.observe("plan.in_current_wave", "stage" to "KP/P1/S1.1").value shouldBe true
        office.observe("plan.in_current_wave", "stage" to listOf("KP/P1/S1.1", "TOY/P0/S0.2")).value shouldBe true
        office.observe("plan.in_current_wave", "stage" to listOf("KP/P1/S1.1", "KP/P1/S1.2")).value shouldBe false
        office.observe("plan.in_current_wave", "stage" to emptyList<String>()).missing shouldBe "the parameter 'stage' names no stage"
    }

    "`plan.last_stage_exited` is true when every stage of the phase has exited; a phase with no row is unknown" {
        val office = planned(Office(tempdir()))
        office.log.exited("KP/P1/S1.1", "2026-11-10T09:00:00Z")

        office.observe("plan.last_stage_exited", "phase" to "KP/P1").value shouldBe false
        office.project.write("tasks-overview.md", "  - [x] **S1.2** Two\n")
        office.observe("plan.last_stage_exited", "phase" to "KP/P1").value shouldBe true
        office.observe("plan.last_stage_exited", "phase" to "KP/P9").missing shouldBe "plan.md has no row of phase P9"
    }

    "`plan.open_ended` (S5.6 T14) reads the phase's own row of the plan — open-ended, or not — and a plan with no such row is unknown" {
        val office = Office(tempdir())
        office.project.write("plan.md", "| phase | goal |\n|---|---|\n| **P5 The office** | the hold |\n| **P6 The Reaper's stages** | repairs; a lane beside P5, open-ended |\n")

        office.observe("plan.open_ended", "phase" to "KP/P6").value shouldBe true
        office.observe("plan.open_ended", "phase" to "KP/P5").value shouldBe false
        office.observe("plan.open_ended", "phase" to "KP/P9").missing shouldBe "plan.md has no row of phase P9"
    }

    "`plan.stage_has_list` is true with one list file, false with none, and unknown with two — naming them" {
        val office = planned(Office(tempdir()))
        office.project.write("tasks-p1-s1.1-one.md", "# KP-keporkak-P1 · S1.1\n").write("tasks-p1-s1.10-ten.md", "# KP-keporkak-P1 · S1.10\n")

        office.observe("plan.stage_has_list", "stage" to "KP/P1/S1.1") shouldBe value(true, "tasks-p1-s1.1-one.md")
        office.observe("plan.stage_has_list", "stage" to "KP/P1/S1.2") shouldBe value(false, "no file tasks-p1-s1.2-*.md")
        office.project.write("tasks-p1-s1.1-again.md", "# KP-keporkak-P1 · S1.1\n")
        office.observe("plan.stage_has_list", "stage" to "KP/P1/S1.1").missing shouldBe "two list files for S1.1: tasks-p1-s1.1-again.md, tasks-p1-s1.1-one.md"
    }

    "`plan.chart_fresh` is true when the working tree's chart differs from the one in the newest commit not later than the phase's last exit; unknown with no exit in the log, or no such commit" {
        val office = planned(Office(tempdir()))
        office.observe("plan.chart_fresh", "phase" to "KP/P1").missing shouldBe "the log dates no exit of a stage of KP/P1"

        office.project.commit("2026-11-10T08:00:00Z")
        office.log.exited("KP/P1/S1.1", "2026-11-10T09:00:00Z")
        office.log.exited("KP/P1/S1.2", "2026-11-10T10:00:00Z")
        office.project.write("later.md", "a commit after the exit\n").commit("2026-11-10T11:00:00Z")
        office.observe("plan.chart_fresh", "phase" to "KP/P1").value shouldBe false
        office.project.write("plan.md", PLAN.replace("P1 --> P2", "P1 --> P2\n  P2 --> P3"))
        office.observe("plan.chart_fresh", "phase" to "KP/P1").let { fresh ->
            fresh.value shouldBe true
            fresh.evidence shouldContain "plan.md#L21-L25"
        }

        val early = planned(Office(tempdir()))
        early.log.exited("KP/P1/S1.2", "2026-11-10T10:00:00Z")
        early.project.commit("2026-11-10T11:00:00Z")
        early.observe("plan.chart_fresh", "phase" to "KP/P1").missing shouldBe "no commit of the project checkout is dated at or before KP/P1/S1.2's exit, 2026-11-10T10:00:00Z"
    }
})

/** A plan of the effort KP: P1 with an `after` column, P2 without, P3 with prose and a missing predecessor; and the toy's. */
private val PLAN = """
    # KP — plan
    ### P1
    | stage | after | goal |
    |---|---|---|
    | **S1.1 One** | — | first |
    | **S1.2 Two** | S1.1 | second |
    ### P2
    | stage | goal |
    |---|---|
    | **S2.1 Old table** | no column after |
    ### P3
    | stage | after | goal |
    |---|---|---|
    | **S3.1 Prose** | S1.2 for its last two tasks | prose |
    | **S3.2 Missing** | S9.9 | a predecessor with no row |
    | **S3.3 Phase** | P1 | after a phase |
    | **TOY S0.2 Smoke** | — | another effort's row |

    ## 3. Dependency chart

    ```mermaid
    flowchart LR
      P1 --> P2
    ```
""".trimIndent() + "\n"

private fun planned(office: Office): Office = office.apply {
    project.write("plan.md", PLAN).write("tasks-overview.md", "- [ ] **P1 · One**\n")
    project.write("toy/plan.md", "| stage | after | goal |\n|---|---|---|\n| **S0.1 Skeleton** | — | built |\n| **S0.2 Smoke** | S0.1 | smoke |\n")
    project.write("toy/tasks-overview.md", "- [ ] **P0**\n  - [x] S0.1 The skeleton\n")
}

/** S5.17 T8: a log's lines as they count, written in order — robots' wakes to propose and delivered proposals. */
private class LogLines(private val json: MutableList<String> = ArrayList()) {
    fun copy() = LogLines(ArrayList(json))

    fun wake(rule: String, cause: String, at: String, mode: String = "propose") = apply {
        json += """{"v": 1, "seq": ${json.size + 1}, "at": "$at", "event": "op", "op": "seat.wake", "phase": "requested", "cause": "$cause", "with": {"role": "teamlead", "mode": "$mode", "rule": "$rule"}}"""
    }

    fun proposal(stage: String, at: String) = apply {
        val id = "m-dsk-${"%06d".format(json.size + 1)}"
        json += """{"v": 1, "seq": ${json.size + 1}, "at": "$at", "id": "$id", "thread": "$id", "from": "teamlead-1", "to": "bora", "kind": "assignment-proposal", "stage": "$stage", "subject": "assignment-proposal", "created": "$at", "by": "seat:teamlead-1", "args": {}}"""
        json += """{"v": 1, "seq": ${json.size + 1}, "at": "$at", "event": "delivered", "id": "$id", "to": ["bora"], "class": "B"}"""
    }

    val lines: List<kp.model.Envelope> get() = json.map { kp.model.parseLine(it) }
}
