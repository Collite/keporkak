package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.model.Held

/**
 * KP/P5/S5.6 T3 — what the mailroom keeps itself is a hold (contracts.md §4 "For S5.6", Amendment 130; architecture.md §10.2, source 2):
 * a message a robot or a queue holds is the `held` record it always was, now of the source `kept`, naming what waits and whose the
 * release is; a wake kept for a seat that is not live is one `held` by the mailroom, one a seat.
 */
class WhatTheMailroomKeepsSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    "a message the Deputy keeps while Bora is away: its held is of the source kept, names what waits, and its release is Bora's" {
        val office = Office(walk = "H-2-prime", seed = "passed", robots = true, at = "2026-11-13T22:00:00Z").apply { bora("""{"kind": "away"}""") }

        val asked = office.send("reviewer-1", """{"kind": "classify-request", "stage": "$STAGE", "args": {"question": "one?", "default": "follow-up"}}""")

        asked.status shouldBe Status.HELD
        val held = office.readBack().records<Held>().single()
        listOf(held.id, held.by, held.source, held.what, held.owner) shouldBe listOf(asked.id, "robot:DEP-9", "kept", "classify-request from reviewer-1 to bora", "bora")
        office.mailroom.state.held.keys shouldBe setOf(asked.id)
        office.mailroom.state.holds.values.single().robotsMessage shouldBe true
    }

    "a message the Deputy kept and let go at Bora's return: its hold is solved" {
        val office = Office(walk = "H-2-prime", seed = "passed", robots = true, at = "2026-11-13T22:00:00Z").apply { bora("""{"kind": "away"}""") }
        val asked = office.send("reviewer-1", """{"kind": "classify-request", "stage": "$STAGE", "args": {"question": "one?", "default": "follow-up"}}""")

        office.command(signed = true)

        office.mailroom.state.holds shouldBe emptyMap()
        office.mailroom.state.solved.map { it.standing.id } shouldBe listOf(asked.id)
    }

    "deliveries to a seat that is not live keep its wake: one held by the mailroom on the seat, its release the seat's manager" {
        val office = Office(seatStates = mapOf("coder-1" to "gone"))
        // The seats hold no session of a seat that is gone: it is not idle.
        office.seats.busy += "coder-1"

        // Bora's break: a kind whose rules ask no wake of their own (a tell's does, and that wake is no kept one).
        office.bora("""{"kind": "break", "to": "coder-1", "subject": "a word", "args": {"seat": "coder-1"}}""").status shouldBe Status.DELIVERED
        office.bora("""{"kind": "break", "to": "coder-1", "subject": "a second word", "args": {"seat": "coder-1"}}""").status shouldBe Status.DELIVERED

        val held = office.readBack().records<Held>().single()
        listOf(held.id, held.by, held.source, held.what, held.until, held.owner) shouldBe
            listOf("coder-1", "mailroom", "kept", "a wake of coder-1", "coder-1's start", "teamlead")
        office.seats.woken shouldBe emptyList()
    }

    "a seat that is live and busy keeps no wake: it is woken at its turn's end, as before" {
        val office = Office(seatStates = mapOf("coder-1" to "busy"))
        office.seats.busy += "coder-1"

        office.bora("""{"kind": "tell", "to": "coder-1", "subject": "a word", "args": {"seat": "coder-1"}, "body": "read this"}""").status shouldBe Status.DELIVERED

        office.readBack().records<Held>() shouldBe emptyList()
    }
})
