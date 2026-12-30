package kp.model

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.6 T1 — the two records (contracts.md §2.2 "For S5.6", Amendment 130; architecture.md §10.2). `held`: what waits, by which
 * rule and requirement, since when (its `at`), whose the release is, behind which hold. `released`: which hold, by what, who solved it.
 * The `held` a robot writes for a message it keeps is the same record, read as before.
 */
class TheTwoRecordsSpec : StringSpec({
    "held names what waits, by which rule and requirement, whose the release is and the hold it stands behind" {
        val held = parseLine("""{"v":1,"seq":40,"at":"2026-12-30T12:00:00Z","event":"held","id":"m-dsk-000031","by":"T-106","until":"not office.work_in_flight",""" +
            """"what":"office.swap for KP/P5/S5.6","source":"wait","rule":"T-106","requirement":"not office.work_in_flight","failed":{"not":{"fact":"office.work_in_flight"}},""" +
            """"release":"teamlead","behind":12,"cause":"m-dsk-000031"}""") as Held

        listOf(held.what, held.source, held.rule, held.requirement, held.release, held.behind, held.cause, held.at.value) shouldBe
            listOf("office.swap for KP/P5/S5.6", "wait", "T-106", "not office.work_in_flight", "teamlead", 12L, "m-dsk-000031", "2026-12-30T12:00:00Z")
        held.failed.toString() shouldBe """{"not":{"fact":"office.work_in_flight"}}"""
        held.unknownFields() shouldBe emptyList()
    }
    "a robot's held, as written before S5.6, is the same record: its new fields absent" {
        val held = parseLine("""{"v":1,"seq":3,"at":"2026-11-15T12:00:00Z","event":"held","id":"m-panda-000003","by":"robot:DEP-1","until":"presence","deadline":null}""") as Held

        listOf(held.what, held.source, held.rule, held.release, held.behind) shouldBe listOf(null, null, null, null, null)
    }
    "released names the hold, what released it and who solved it — or why it was closed" {
        val released = parseLine("""{"v":1,"seq":41,"at":"2026-12-30T12:10:00Z","event":"released","hold":40,"id":"m-dsk-000031","by":"m-dsk-000038","solved":"teamlead-1"}""") as Released
        val closed = parseLine("""{"v":1,"seq":42,"at":"2026-12-30T12:10:00Z","event":"released","hold":40,"by":"m-dsk-000039","reason":"KP/P5/S5.6 exited"}""") as Released

        listOf(released.hold, released.id, released.by, released.solved, released.reason) shouldBe listOf(40L, "m-dsk-000031", "m-dsk-000038", "teamlead-1", null)
        listOf(closed.solved, closed.reason) shouldBe listOf(null, "KP/P5/S5.6 exited")
        released.unknownFields() shouldBe emptyList()
    }
    "a released without its hold, or a held of a source §10.2 does not name, is no record" {
        shouldThrowAny { parseLine("""{"v":1,"seq":41,"at":"2026-12-30T12:10:00Z","event":"released","by":"m-dsk-000038"}""") }
        shouldThrowAny { parseLine("""{"v":1,"seq":41,"at":"2026-12-30T12:10:00Z","event":"released","hold":0,"by":"m-dsk-000038"}""") }
        shouldThrowAny { parseLine("""{"v":1,"seq":40,"at":"2026-12-30T12:00:00Z","event":"held","id":"x","by":"T-1","until":"y","source":"budget"}""") }
    }
})
