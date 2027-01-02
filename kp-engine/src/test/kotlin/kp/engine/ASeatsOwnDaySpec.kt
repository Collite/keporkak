package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.engine.Trigger.Arrival

/**
 * KP/P4/S4.33 T3 — a seat's day count is its own (contracts.md §4.2 after Amendment 58, §9 "For S4.33", Amendment 120; #198).
 * For a message about no stage whose `seat` argument names a seat, a kind's `window: stage` counts the sender's deliveries of
 * the kind about no stage that name the same seat on the day of the judgement; one that names no seat is counted as before.
 * The seam: the engine's judgement of the arrival, on a log that holds the day's earlier deliveries. On 21 December the
 * Reaper's twelve starts spent the office's day — `retro-1`'s first and a standing seat's start (`POOL-17`) with it.
 */
class ASeatsOwnDaySpec : StringSpec({
    val day = "2026-11-14T23:59:00Z"

    /** The day's twelve deliveries of [kind] from the Pool Manager about no stage, each naming [seat]. */
    fun twelve(kind: String, seat: String, args: (String) -> String): State = folded(log(*(1..12).flatMap { n ->
        sent("m-panda-%06d".format(n), kind, from = "pool", to = if (kind == "retire") seat else "teamlead", args = args(seat), stage = null).toList()
    }.toTypedArray()))

    fun reportOf(seat: String, role: String = "reaper") = """{"seat": "$seat", "role": "$role"}"""
    fun retireOf(seat: String) = """{"seat": "$seat"}"""

    fun report(seat: String, role: String) = Arrival(message("session-report", from = "pool", to = "teamlead", args = reportOf(seat, role), stage = null, by = "robot:POOL-23"))
    fun retire(seat: String) = Arrival(message("retire", from = "pool", to = seat, args = retireOf(seat), stage = null, by = "robot:POOL-24"))
    fun done(vararg seats: String) = table("now" to day, *seats.map { "seat.job_done(seat=$it)" to true }.toTypedArray())
    /** What SEAT-01 reads to start [seat] — the pool names it, its model allowed, a slot open — on [now]. */
    fun startable(seat: String, how: String, now: String = day) = table("now" to now, "$how(seat=$seat)" to true, "roster.model_allowed(seat=$seat)" to true,
        "budget.slot_open(dimension=office)" to true, "budget.slot_open(dimension=subscription)" to true)

    "twelve session-reports for reaper-1 on the day: retro-1's first and a standing seat's (POOL-17) are delivered, reaper-1's thirteenth refused" {
        val spent = twelve("session-report", "reaper-1") { reportOf(it) }
        supervised().judge(spent, report("retro-1", "retro"), startable("retro-1", "pool.scheduled")).outcome shouldBe Outcome.DELIVER
        supervised().judge(spent, report("teamlead-1", "teamlead"), startable("teamlead-1", "pool.standing")).outcome shouldBe Outcome.DELIVER
        supervised().judge(spent, report("reaper-1", "reaper"), startable("reaper-1", "pool.scheduled")) should refusedBy("session-report", "max_fires: 12, window: stage")
        // The next day the seat's count begins again.
        supervised().judge(spent, report("reaper-1", "reaper"), startable("reaper-1", "pool.scheduled", "2026-11-15T00:00:00Z")).outcome shouldBe Outcome.DELIVER
    }

    "twelve retires of reaper-1 on the day: retro-1's first is delivered, reaper-1's thirteenth refused" {
        val spent = twelve("retire", "reaper-1") { retireOf(it) }
        supervised().judge(spent, retire("retro-1"), done("retro-1")).outcome shouldBe Outcome.DELIVER
        supervised().judge(spent, retire("reaper-1"), done("reaper-1")) should refusedBy("retire", "max_fires: 12, window: stage")
    }

    "a message about no stage that names no seat is counted as before: every one of the sender's deliveries of the kind about no stage that day" {
        val args = """{"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "reseat", "citation": "T-81"}"""
        val named = """{"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "reseat", "citation": "T-81", "seat": "coder-1"}"""
        // Two rulings asked about no stage naming coder-1, one naming none: the fourth naming none is refused, as before.
        val asked = folded(log(*sent("m-panda-000051", "ruling-request", from = "principal-1", to = "bora", args = named, stage = null),
            *sent("m-panda-000052", "ruling-request", from = "principal-1", to = "bora", args = named, stage = null),
            *sent("m-panda-000053", "ruling-request", from = "principal-1", to = "bora", args = args, stage = null)))
        supervised().judge(asked, Arrival(message("ruling-request", from = "principal-1", to = "bora", args = args, stage = null)), table("now" to day, LINES_KNOWN)) should
            refusedBy("ruling-request", "max_fires: 3, window: stage")
        // One naming another seat is counted for that seat: its first.
        supervised().judge(asked, Arrival(message("ruling-request", from = "principal-1", to = "bora", args = """{"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "reseat", "citation": "T-81", "seat": "coder-2"}""",
            stage = null)), table("now" to day, LINES_KNOWN)).outcome shouldBe Outcome.DELIVER
    }

    "away, which names no seat, as before: Bora's day about no stage" {
        val away = folded(log(*(1..3).flatMap { n -> sent("m-panda-%06d".format(n), "away", from = "bora", to = "mailroom", stage = null).toList() }.toTypedArray()))
        val again = Arrival(message("away", from = "bora", to = "mailroom", stage = null, signed = true))
        fires(away, master.kinds.getValue("away"), "bora", null, null) { day } shouldBe 3
        // Its `max_fires: null` is caps.max_fires_default, 3: Bora's fourth about no stage that day is refused, as before.
        supervised().judge(away, again, table("now" to day)) should refusedBy("away", "caps.max_fires_default: 3, window: stage")
        supervised().judge(away, again, table("now" to "2026-11-15T00:00:00Z")).outcome shouldBe Outcome.DELIVER
    }
})
