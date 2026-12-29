package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * KP/P5/S5.17 — the office does not stand still (contracts.md §4 "For S5.17", Amendment 128), at the mailroom's seam: a message
 * submitted in a sender's name, master's rules, facts and seats faked (`Office`).
 */
class TheOfficeDoesNotStandStillSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    // T9 (P5 retro items 4, 6): on 27 December an approved stage beyond the effort's slots was refused its coder three times, and
    // the third refusal paused the TeamLead (POOL-4) — the seat every review needs. Each refusal named three limits, not the full one.
    "T9: the lock of 27 December — three session-requests refused for no slot name what holds the slots and what frees one, count no refusal, and the TeamLead is not paused" {
        val office = Office(seed = "assigned", robots = true, others = mapOf("KP/P2/S2.2" to "building", "KP/P2/S2.3" to "in_review"))
        office.facts.set("budget.slot_open", mapOf("office" to true, "subscription" to true, "effort" to false))
        val answers = (1..3).map { n ->
            office.send("teamlead", """{"kind": "session-request", "stage": "$STAGE", "subject": "a coder", "args": {"action": "add", "role": "coder", "level": "senior M", "seat": "coder-$n"}}""")
        }

        answers.forEach { it should refusedBy("session-request", "{any: [{arg: action, eq: remove}, {not: {any: [{not: {fact: budget.slot_open, dimension: office}}, {not: {fact: budget.slot_open, dimension: subscription}}, {not: {fact: budget.slot_open, dimension: effort}}]}}]}") }
        // No refusal is counted: the count stays as it was, and POOL-4 is not asked.
        answers.map { it.refusalsToday } shouldBe listOf(0L, 0L, 0L)
        office.readBack().sent("pause").shouldBeEmpty()
        office.readBack().sent("ruling-request").shouldBeEmpty()
        // What holds the slots, the limit, and what frees one — the stages of KP in flight, as the log holds them.
        answers.first().slots!! shouldContain "stages of KP in flight (slots.stages_in_flight_per_effort)"
        answers.first().slots!! shouldContain "KP/P2/S2.2 building"
        answers.first().slots!! shouldContain "a seat opens when one exits"
        answers.first().result().toString() shouldContain "\"slots\":"
    }

    // T7 (P5 retro items 5, 8): a seat's ruling-request without what happened, the work or the lines to type is refused back
    // naming the part it lacks — each part alone, the other two carried; with all three it is delivered.
    "T7: a seat's ruling-request that lacks happened, work or type — each alone — is refused naming it; with the three it is delivered" {
        val parts = mapOf("happened" to "\"S3.1 passed, then master moved twice\"", "work" to "\"fine: it passed twice\"", "type" to "[\"kp rule <ticket> merge-by-hand\"]")
        fun request(without: String?) = parts.filterKeys { it != without }.entries.joinToString(", ") { (k, v) -> "\"$k\": $v" }
            .let { """{"kind": "ruling-request", "stage": "$STAGE", "subject": "a question", "args": {$it, "default": "wait", "citation": "T-116"}}""" }
        parts.keys.forEach { part ->
            val office = Office(seed = "passed")
            office.send("teamlead", request(without = part)) should refusedBy("ruling-request", "args: '$part' is required")
        }
        val office = Office(seed = "passed")
        office.send("teamlead", request(without = null)).status shouldBe Status.DELIVERED
    }

    "T9: a refusal for any other cause is counted as before, and says nothing of slots" {
        // A seat asked for a stage only proposed (part A): the seat's own fault, counted.
        val office = Office(seed = "proposed")
        office.facts.set("budget.slot_open", true)
        val answer = office.send("teamlead", """{"kind": "session-request", "stage": "$STAGE", "subject": "a coder", "args": {"action": "add", "role": "coder", "level": "senior M", "seat": "coder-1"}}""")

        answer should refusedBy("session-request", "{any: [{arg: action, eq: remove}, {not: {fact: stage.state, in: [planned, proposed]}}]}")
        answer.refusalsToday shouldBe 1L
        answer.slots shouldBe null
    }
})
