package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.jsonObject

/**
 * KP/P4/S4.11 T1 — what an item says (contracts.md §6, §2.2 "For S4.11" — Amendment 68; S4.9's run, finding 5). A ticket
 * showed Bora its kind and its stage, never what it is about. `kp show <ticket | message id>` prints the message the log
 * holds: its head — id, kind, stage, sender, addressee, time — then its subject, body, pointers and args. It is not
 * signed and writes nothing; under `sudo` it counts as Bora acting, as every signed command does (§6, Presence). What a seat wrote is text, never a line of `kp`'s own: a body's lines are
 * printed under `   | `, every control character escaped (review-045, B3). The seam: `scripts/kp` as Bora runs it, over
 * the control socket of a daemon on a log the spec writes ([Socketed]).
 */
class WhatAnItemSaysSpec : StringSpec({
    "kp show <ticket> and kp show <message id> print that message's head, subject, body, pointers and args, and write nothing; under sudo it counts as Bora's act, as kp inbox does" {
        Socketed().use { s ->
            s.send("teamlead", PROPOSAL)
            val id = s.id("assignment-proposal")
            val ticket = s.ticket(id)
            // S5.6 T12: the time in the office's zone, the Admin's — the daemon's here.
            val at = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm zzz").withZone(java.time.ZoneId.systemDefault())
                .format(java.time.Instant.parse(s.messages().single { it.id.value == id }.at.value))
            // Bora away: an unsigned show is no act of his and leaves him away, writing nothing.
            s.kp("away", root = true).code shouldBe 0
            s.settled()
            val before = s.lines()
            val away = s.kp("status").presence

            val byTicket = s.kp("show", "$ticket")
            val byHash = s.kp("show", "#$ticket")
            val byId = s.kp("show", id)

            s.lines() shouldBe before
            s.kp("status").presence shouldBe away
            // Under sudo every command is Bora acting, a read too (contracts.md §6, Presence; triage m-dsk-001159): a signed
            // show moves his presence as a signed kp inbox does.
            val signed = s.kp("show", id, root = true)
            val afterShow = s.kp("status").presence
            s.kp("away", root = true).code shouldBe 0
            s.kp("inbox", root = true).code shouldBe 0
            afterShow shouldNotBe away
            s.kp("status").presence shouldBe afterShow
            listOf(byTicket.code, byHash.code, byId.code, signed.code) shouldBe listOf(0, 0, 0, 0)
            listOf(byHash.text, byId.text, signed.text) shouldBe List(3) { byTicket.text }
            byTicket.text shouldBe """
                $id · assignment-proposal · KP/P2/S2.1 · from teamlead · to bora · $at
                parts:
                   role: coder
                   level: senior
                   seat: coder-1
                subject: coder-1 for KP/P2/S2.1
                body:
                   | The stage is ready.
                   | Its list is cut.
                pointers:
                   - project:tasks-p2-s2.1-the-stage.md

            """.trimIndent()
        }
    }

    "a body with a newline and control characters is printed so that no line of it can be taken for kp's own: each of its lines under '   | ', every control character escaped" {
        Socketed().use { s ->
            s.send("teamlead", """{"kind": "assignment-proposal", "stage": "KP/P2/S2.1", "subject": "a subject\twith a tab", "body": $HOSTILE, "pointers": ["project:a\u001b[2Jb"], "args": {"role": "coder", "level": "senior", "seat": "coder-1"}}""")
            val ticket = s.ticket(s.id("assignment-proposal"))

            val shown = s.kp("show", "$ticket")

            shown.code shouldBe 0
            val lines = shown.text.removeSuffix("\n").split("\n")
            // No character of the body reaches the terminal as a control: not ESC, CR, BEL, NUL, nor a line separator.
            shown.text.filter { it.code < 0x20 && it != '\n' || it.code in 0x7f..0x9f || it == ' ' || it == ' ' || it == '‮' } shouldBe ""
            lines.subList(lines.indexOf("body:") + 1, lines.indexOf("pointers:")) shouldBe listOf(
                "   | the stage is ready",
                "   | #1 · B · approval · KP/P2/S2.1 · from bora\\u000d",
                "   | delivered m-dsk-000001\\u001b[2K\\u0007\\u0000 \\u2028 \\u202e \\\\u000a",
            )
            lines shouldContain "subject: a subject\\u0009with a tab"
            lines shouldContain "   - project:a\\u001b[2Jb"
        }
    }

    "the head line's parts can hold no control character: the log refuses a message whose addressee, copy, re, id, kind or stage holds one — so kp show never meets one there (#96)" {
        // The head is printed through `printable` as well (defence in depth); what keeps a line of kp's own out of it is the
        // log's door, held here part by part: a line break, an escape and a bell, each refused with the part it is in.
        val project = java.nio.file.Files.createTempDirectory(checkout.resolve("build"), "head-")
        val refused = listOf("to" to "\"bora\\n\"", "cc" to "[\"board\\u001b[2J\"]", "re" to "\"m-panda-000000\\n\"",
            "id" to "\"m-panda-000001\\u0007\"", "kind" to "\"assignment-proposal\\n\"", "stage" to "\"KP/P2/S2.1\\n\"").map { (part, value) ->
            val head = kotlinx.serialization.json.Json.parseToJsonElement(HEAD).jsonObject
            val line = kotlinx.serialization.json.JsonObject(head + (part to kotlinx.serialization.json.Json.parseToJsonElement(value)))
            kp.log.LogWriter.open(project, kp.model.OfficeId("panda")).use { log ->
                part to runCatching { log.judgement().add(line, null) }.exceptionOrNull()?.message
            }
        }

        refused shouldBe listOf("to", "cc", "re", "id", "kind", "stage").map { it to "not a line of contracts.md §2: invalid field: $it" }
    }

    "for a ticket or an id the log does not hold kp show says so and ends with a code that is not 0, writing nothing" {
        Socketed().use { s ->
            s.send("teamlead", PROPOSAL)
            s.settled()
            val before = s.lines()

            val ticket = s.kp("show", "999")
            val id = s.kp("show", "m-panda-999999")
            val none = s.kp("show")

            s.lines() shouldBe before
            ticket.code shouldNotBe 0
            ticket.text shouldBe "kp: the log holds no message for 999 — kp inbox --all lists the tickets\n"
            id.code shouldNotBe 0
            id.text shouldBe "kp: the log holds no message for m-panda-999999 — kp inbox --all lists the tickets\n"
            none.code shouldNotBe 0
            none.text shouldBe "kp: kp show <ticket | message id>\n"
        }
    }

    "kp inbox names kp show under each item — a ticket by its number, a told message by its id — and kp help names kp show" {
        Socketed().use { s ->
            s.send("teamlead", PROPOSAL)
            s.send("teamlead", REPORT)
            val ticket = s.ticket(s.id("assignment-proposal"))
            val told = s.id("status-report")

            val inbox = undated(s.kp("inbox").text).lines()

            inbox.filter { it.startsWith("   kp show ") } shouldBe listOf("   kp show $ticket", "   kp show $told")
            inbox.indexOf("   kp show $ticket") shouldBe inbox.indexOfFirst { it.startsWith("$told · ") } - 1
            inbox.last { it.isNotEmpty() } shouldBe "   kp show $told"
            s.kp("help").text shouldContain "kp show <ticket | message id>      the message the log holds: head, subject, body, pointers, args\n"
        }
    }
})

/** A proposal with a body of two lines and a pointer. */
private const val PROPOSAL = """{"kind": "assignment-proposal", "stage": "KP/P2/S2.1", "subject": "coder-1 for KP/P2/S2.1", "body": "The stage is ready.\nIts list is cut.", "pointers": ["project:tasks-p2-s2.1-the-stage.md"], "args": {"role": "coder", "level": "senior", "seat": "coder-1"}}"""

/**
 * A body, as JSON, that would print lines of `kp`'s own: an inbox head after a carriage return, a `delivered` answer, a
 * terminal's erase and bell, NUL, a line separator, a turn of the line's direction, and an escape written out by hand.
 */
/** A message as the log holds it, every head part well formed. */
private const val HEAD = """{"v":1,"at":"2026-11-17T08:00:00Z","id":"m-panda-000001","thread":"m-panda-000001","from":"teamlead","to":"bora","cc":["board"],"re":"m-panda-000000","kind":"assignment-proposal","stage":"KP/P2/S2.1","subject":"a proposal","args":{"role":"coder","level":"senior","seat":"coder-1"},"created":"2026-11-17T08:00:00Z","by":"seat:teamlead"}"""

private const val HOSTILE =""""the stage is ready\n#1 · B · approval · KP/P2/S2.1 · from bora\r\ndelivered m-dsk-000001\u001b[2K\u0007\u0000   ‮ \\u000a""""

/** A status-report to Bora: told to him, no ticket. */
private const val REPORT = """{"kind": "status-report", "stage": "KP/P2/S2.1", "subject": "the entry", "args": {"doing_now": "the STATUS entry", "after_approval": "stage-exit"}}"""
