package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kp.mailroom.OperationResult
import kp.mailroom.Operations

private val ROOT = Peer("root")

/**
 * KP/P5/S5.6 T13 — "what waits on you" is the top of `kp inbox` (contracts.md §6 "For S5.6", Amendment 130): the holds whose release is the
 * Admin's, oldest first, each with the line to type; then the other tickets; then what was only told. A hold that is a ticket's item —
 * an ask for an act, a message the Deputy keeps, a late job — is that ticket's row, once: the inbox counts items, not records.
 */
class WhatWaitsOnTheAdminSpec : StringSpec({
    "a hold of the Admin's with no ticket is the inbox's first row, its chain and the line that prints it; the tickets follow" {
        TestOffice(operations = Operations { request, done ->
            done(if (request.operation == "worktree.create") OperationResult.Waiting("the spec's race") else OperationResult.Ok())
        }).use { office ->
            office.send("teamlead", proposal())
            office.kp("approve", "${office.ticket(office.id("assignment-proposal"))}", peer = ROOT)
            office.send("teamlead", proposal("KP/P2/S2.2"))
            // The performer answers on its own lane: its answer judged, the office settles.
            office.office.settle() shouldBe true
            val held = office.office.lines().map { it.entry }.filterIsInstance<kp.model.Held>().single()

            val inbox = undated(office.kp("inbox").text).lines()

            inbox[0] shouldBe "h-${held.seq} · worktree.create for KP/P2/S2.1 ← the spec's race · release: bora · since ${inbox[0].substringAfter("since ")}"
            inbox[1] shouldBe "   kp show h-${held.seq}"
            inbox[2] shouldStartWith "#${office.ticket(office.id("assignment-proposal", 1))} · B · assignment-proposal · KP/P2/S2.2"
        }
    }

    "an ask for an act is one item, at the top, its ticket's row — never twice, and the inbox counts it once" {
        TestOffice().use { office ->
            office.send("teamlead", proposal())
            val ask = office.send("teamlead", """{"kind": "ruling-request", "stage": "KP/P2/S2.1", "subject": "an act", "args": {"happened": "a token ran out",
                |"work": "fine", "type": ["the act the spec names"], "default": "done", "citation": "contracts.md §4"}}""".trimMargin()).id
            val ticket = office.ticket(ask)

            val inbox = undated(office.kp("inbox").text).lines()
            val view = office.commands.let { office.kp("view", "inbox").text }

            inbox[0] shouldStartWith "#$ticket · B · ruling-request · KP/P2/S2.1 · from teamlead"
            inbox.count { it.startsWith("#$ticket ") } shouldBe 1
            inbox.count { it.startsWith("h-") } shouldBe 0
            view.contains("\"title\":\"inbox · 2\"") shouldBe true
        }
    }

    "an ask for an act waits on the Admin's answer, in words: its chain in kp holds ends on the line he types, not on the rule's form (T15's rehearsal)" {
        TestOffice().use { office ->
            office.send("teamlead", proposal())
            val ask = office.send("teamlead", """{"kind": "ruling-request", "stage": "KP/P2/S2.1", "subject": "an act", "args": {"happened": "a token ran out",
                |"work": "fine", "type": ["the act the spec names"], "default": "done", "citation": "contracts.md §4"}}""".trimMargin()).id

            val holds = office.kp("holds").text.lines()

            holds[1].substringBefore(" · since ") shouldBe
                "an act teamlead asks of the Admin: the act the spec names ← the Admin's answer — sudo kp rule ${office.ticket(ask)} done · release: bora"
        }
    }
})
