package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

/**
 * KP/P5/S5.6 T12 — `kp inbox` and `kp show` print a message's parts on lines of their own, under their headings (contracts.md §6 "For
 * S5.6", Amendment 130; P5 retro item 17 (b)): never a JSON line, never a paragraph joined by dots; every time the Admin reads is in his
 * zone. A message from before this stage — a report with `bora_now` — still prints, its old part named so.
 */
class WhatTheAdminReadsSpec : StringSpec({
    val report = """{"kind": "status-report", "subject": "where I stand", "args": {"doing_now": "S2.1 is in review", "after_approval": "I triage at its exit"}}"""

    "a status report told to the Admin: its two parts each on a line of its own under its heading, in kp inbox and in kp show" {
        TestOffice().use { office ->
            val told = office.send("teamlead", report).id

            office.kp("inbox").text.lines() shouldContainInOrder listOf("   going on: S2.1 is in review", "   next: I triage at its exit")
            val shown = office.kp("show", told).text
            shown.lines() shouldContainInOrder listOf("parts:", "   going on: S2.1 is in review", "   next: I triage at its exit", "subject: where I stand")
            shown shouldNotContain "{\""
            shown shouldNotContain " · next:"
        }
    }

    "a list among a message's parts prints one item a line; kp show's time is in the office's zone" {
        TestOffice().use { office ->
            val asked = office.send("principal", """{"kind": "ruling-request", "stage": "KP/P2/S2.1", "subject": "which", "args": {"happened": "a question", "work": "fine", "type": ["the first line", "the second line"], "default": "wait", "citation": "contracts.md §4.5"}}""").id
            val at = office.messages().single { it.id.value == asked }.at.value

            val shown = office.kp("show", asked).text.lines()

            shown shouldContainInOrder listOf("   type, in this order:", "      the first line   (not the office's: it does not see what this does)", "      the second line   (not the office's: it does not see what this does)")
            shown.first().split(" · ") shouldContainInOrder listOf(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm zzz")
                .withZone(java.time.ZoneId.systemDefault()).format(java.time.Instant.parse(at)))
        }
    }

    "a report from before this stage, with bora_now, still prints: each part under its heading, the old one named so" {
        val rules = TestOffice.copyOfTheRules()
        val kinds = rules.resolve("rules/message-kinds.yaml")
        kinds.toFile().writeText(kinds.toFile().readText().replace("    require:\n    - not:\n        arg: bora_now\n", "    require: []\n"))
        TestOffice(root = rules).use { office ->
            val old = office.send("teamlead", """{"kind": "status-report", "subject": "an old one", "args": {"doing_now": "this", "bora_now": "merge it", "after_approval": "that"}}""").id

            office.kp("show", old).text.lines() shouldContainInOrder
                listOf("parts:", "   going on: this", "   Bora now (a report before S5.6): merge it", "   next: that")
        }
    }
})
