package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.engine.Trigger.Arrival

private const val ASSIGN = "m-panda-000030"
private val assignLine = """{"id":"$ASSIGN","thread":"$ASSIGN","from":"teamlead","to":"coder-1","kind":"assign","stage":"$STAGE","subject":"a","deadline":"2026-11-15T10:15:00Z","created":"$NOW","by":"seat:teamlead","args":{"seat":"coder-1"}}"""
private val assignDelivered = """{"event":"delivered","id":"$ASSIGN","to":["coder-1"],"class":"A"}"""
private val branch = table("now" to NOW, "git.branch_exists" to true)

/** S1.7 T3, T4, T7: which waiting message a delivery answers, what an expiry does to a wait, and what the fold keeps of waits. */
class RepliesAndWaitsSpec : StringSpec({
    "a delivery answers the message its re names only while that message waits" {
        val waiting = folded(log(move("stage", STAGE, "planned", "assigned"), assignLine, assignDelivered))
        val over = folded(log(move("stage", STAGE, "planned", "assigned"), assignLine, assignDelivered, """{"event":"expired","id":"$ASSIGN"}"""))
        val started = message("started", from = "coder-1", re = ASSIGN, thread = ASSIGN)

        supervised().judge(waiting, Arrival(started), branch).answers shouldBe ASSIGN
        supervised().judge(over, Arrival(started), branch).answers shouldBe null
        // S4.8 (Amendment 61): with no re, the stage's one waiting message whose kind lists it, addressed to the sender — so
        // while it waits; none once it is over.
        supervised().judge(waiting, Arrival(message("started", from = "coder-1")), branch).answers shouldBe ASSIGN
        supervised().judge(over, Arrival(message("started", from = "coder-1")), branch).answers shouldBe null
    }
    "a reply with no re answers its own stage's one waiting message: not another stage's, and none when two of its stage wait (S4.8)" {
        fun assign(id: String, stage: String) = listOf(
            """{"id":"$id","thread":"$id","from":"teamlead","to":"coder-1","kind":"assign","stage":"$stage","subject":"a","deadline":"2026-11-15T10:15:00Z","created":"$NOW","by":"seat:teamlead","args":{"seat":"coder-1"}}""",
            """{"event":"delivered","id":"$id","to":["coder-1"],"class":"A"}""")
        val elsewhere = "KP/P2/S2.9"
        val one = folded(log(move("stage", STAGE, "planned", "assigned"), move("stage", elsewhere, "planned", "assigned"),
            *assign(ASSIGN, STAGE).toTypedArray(), *assign("m-panda-000031", elsewhere).toTypedArray()))
        val two = folded(log(move("stage", STAGE, "planned", "assigned"), *assign(ASSIGN, STAGE).toTypedArray(), *assign("m-panda-000031", STAGE).toTypedArray()))

        supervised().judge(one, Arrival(message("started", from = "coder-1")), branch).answers shouldBe ASSIGN
        supervised().judge(two, Arrival(message("started", from = "coder-1")), branch).answers shouldBe null
    }
    // B1 of review-044: the match's kind and its addressee each have a case — a delivered reply that misses only one of them answers nothing.
    "a reply with no re answers no waiting message whose kind does not list it: the coder's stop, an assign waiting on it (S4.8)" {
        val building = folded(log(move("stage", STAGE, "planned", "assigned"), assignLine, assignDelivered, move("stage", STAGE, "assigned", "building")))
        val stop = supervised().judge(building, Arrival(message("stop", from = "coder-1", to = "principal", args = """{"sc": "SC-3"}""")),
            table("now" to NOW, "list.stop_conditions" to listOf("SC-3")))

        stop.outcome shouldBe Outcome.DELIVER
        building.deadlines.keys shouldBe setOf(ASSIGN)
        stop.answers shouldBe null
    }
    "a reply with no re answers no waiting message addressed to another: coder-1's started, the assign waiting on coder-2 (S4.8)" {
        val toCoder2 = folded(log(move("stage", STAGE, "planned", "assigned"), assignLine.replace(""""to":"coder-1"""", """"to":"coder-2""""),
            assignDelivered.replace("coder-1", "coder-2")))
        val started = supervised().judge(toCoder2, Arrival(message("started", from = "coder-1")), branch)

        started.outcome shouldBe Outcome.DELIVER
        toCoder2.deadlines.getValue(ASSIGN).to shouldBe "coder-2"
        started.answers shouldBe null
        supervised().judge(toCoder2, Arrival(message("started", from = "coder-2")), branch).answers shouldBe ASSIGN
    }
    "an expiry of a kind with no {wait: again} ends the wait, and so does one at its cap" {
        val stop = """{"id":"m-panda-000040","thread":"m-panda-000040","from":"coder-1","to":"principal","kind":"stop","stage":"$STAGE","subject":"s","deadline":"2026-11-15T10:00:00Z","created":"$NOW","by":"seat:coder-1","args":{"sc":"SC-3"}}"""
        val stopped = folded(log(move("stage", STAGE, "building", "stopped"), stop, """{"event":"delivered","id":"m-panda-000040","to":["principal"],"class":"C"}"""))
        val repaired = folded(log(move("stage", STAGE, "re_review", "re_review", extra = ""","counted":{"repair_expiries":1}"""),
            *sent("m-panda-000041", "repair-done", from = "coder-1", to = "reviewer-1")))

        supervised().judge(stopped, Trigger.Expiry("m-panda-000040"), table("now" to NOW, "bora.present" to true)).deadline shouldBe null
        supervised().judge(repaired, Trigger.Expiry("m-panda-000041"), table("now" to NOW)).deadline shouldBe null
        supervised().judge(repaired, Trigger.Expiry("m-panda-000041"), table("now" to NOW)).counted shouldBe mapOf("repair_expiries" to 2L)
    }
    "a fact whose value is a duration compares as one: 0s satisfies eq: 0, and 1d is the 24h of a cap" {
        val zero = requiring("{fact: seat.silent_for, seat: coder-1, eq: 0}")
        val day = requiring("{fact: seat.silent_for, seat: coder-1, eq: {cap: deadline_default}}")

        zero.failure(table("now" to NOW, "seat.silent_for(seat=coder-1)" to "0s")) shouldBe null
        zero.failure(table("now" to NOW, "seat.silent_for(seat=coder-1)" to "0.5s")) shouldBe "{fact: seat.silent_for, seat: coder-1, eq: 0}"
        day.failure(table("now" to NOW, "seat.silent_for(seat=coder-1)" to "1d")) shouldBe null
    }
})
