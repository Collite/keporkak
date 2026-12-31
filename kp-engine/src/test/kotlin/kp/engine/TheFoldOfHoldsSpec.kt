package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.6 T1 — the two records in the fold (contracts.md §2.2 "For S5.6", Amendment 130): a `held` opens a hold, keyed by its own
 * `seq`; a `released` naming that seq ends it, and the fold keeps what was solved, by what and by whom. A robot's `held` is the same
 * record: its hold ends when its message is let go, whether or not a `released` says so (a log written before S5.6 has none).
 */
class TheFoldOfHoldsSpec : StringSpec({
    val swap = """{"event":"held","id":"m-dsk-000001","by":"T-106","until":"not office.work_in_flight","what":"office.swap for KP/P5/S5.6","source":"wait",""" +
        """"rule":"T-106","requirement":"not office.work_in_flight","failed":{"not":{"fact":"office.work_in_flight"}},"release":"teamlead","cause":"m-dsk-000001"}"""

    "a held opens a hold with all it names, since its at; a released ends it, and what was solved is kept" {
        val lines = log(swap, """{"event":"released","hold":1,"id":"m-dsk-000001","by":"m-dsk-000009","solved":"teamlead-1"}""")
        val open = folded(lines.take(1)).holds.getValue(1L)

        listOf(open.id, open.what, open.source, open.rule, open.requirement, open.owner, open.cause, open.since, open.behind) shouldBe
            listOf("m-dsk-000001", "office.swap for KP/P5/S5.6", "wait", "T-106", "not office.work_in_flight", "teamlead", "m-dsk-000001", "2026-11-14T09:00:00Z", null)
        open.failed shouldBe Datum.Fields(mapOf("not" to Datum.Fields(mapOf("fact" to Datum.Text("office.work_in_flight")))))
        folded(lines).holds shouldBe emptyMap()
        folded(lines).solved.map { listOf(it.standing.key, it.at, it.by, it.solved, it.reason) } shouldBe listOf(listOf(1L, "2026-11-14T09:01:00Z", "m-dsk-000009", "teamlead-1", null))
    }
    "a hold behind another names it: the chain" {
        val behind = """{"event":"held","id":"coder-3","by":"mailroom","until":"seat.live(seat=coder-3)","what":"a wake of coder-3","source":"kept","release":"teamlead","behind":1}"""
        val state = folded(log(swap, behind))

        state.holds.getValue(2L).behind shouldBe 1L
        state.holds.keys shouldBe setOf(1L, 2L)
    }
    "a robot's held opens a hold too, and it ends when its message is let go, with or without a released" {
        val held = """{"event":"held","id":"m-panda-000001","by":"robot:DEP-1","until":"presence","ticket":2}"""
        val message = """{"id":"m-panda-000001","thread":"m-panda-000001","from":"reviewer-1","to":"bora","kind":"classify-request","stage":"KP/P1/S1.1","subject":"c","created":"2026-11-14T09:00:00Z","by":"seat:reviewer-1"}"""
        val delivered = """{"event":"delivered","id":"m-panda-000001","to":["bora"],"class":"A"}"""
        val kept = folded(log(message, held))
        val letGo = folded(log(message, held, delivered))
        val released = folded(log(message, held, """{"event":"released","hold":2,"by":"presence","solved":"bora"}""", delivered))

        kept.holds.values.map { listOf(it.key, it.id, it.by, it.source, it.owner) } shouldBe listOf(listOf(2L, "m-panda-000001", "robot:DEP-1", null, null))
        kept.held.keys shouldBe setOf("m-panda-000001")
        letGo.holds shouldBe emptyMap()
        letGo.solved.map { listOf(it.standing.key, it.by, it.solved) } shouldBe listOf(listOf(2L, "m-panda-000001", null))
        released.solved.map { listOf(it.standing.key, it.by, it.solved) } shouldBe listOf(listOf(2L, "presence", "bora"))
    }
    "a hold the office writes is no robot's held message: it raises no ticket and holds no message back" {
        val state = folded(log(swap))

        listOf(state.held, state.tickets) shouldBe listOf(emptyMap<String, Hold>(), emptyMap<Long, Ticket>())
    }
    "T7: a move to the same state moves since, and leaves when the subject entered its state — what closes a hold reads the latter" {
        val state = folded(log(move("stage", "KP/P5/S5.6", "merged", "exited"), move("stage", "KP/P5/S5.6", "exited", "exited")))

        state.machine("stage", "KP/P5/S5.6")!!.let { listOf(it.state, it.since, it.entered) } shouldBe listOf("exited", "2026-11-14T09:01:00Z", "2026-11-14T09:00:00Z")
    }
    "a released of a hold the fold does not hold changes nothing" {
        folded(log("""{"event":"released","hold":7,"by":"m-dsk-000009"}""")).let { listOf(it.holds, it.solved) } shouldBe listOf(emptyMap<Long, OpenHold>(), emptyList<SolvedHold>())
    }
})
