package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.20 T1, T2 — what a robot's wake of a standing seat does now (contracts.md §2.2, Amendments 71 and 89). The seam:
 * [WakeNow.of], the one answer `Seats.robotWake` acts on. A wake is kept for a seat in use with no session only while the
 * daemon's start has not yet reported the seats it found gone; a seat the log does not hold live — a retired one — fails.
 */
class WakeNowSpec : StringSpec({
    fun now(opening: Boolean = false, session: Boolean = false, idle: Boolean = true, seating: Boolean = false, inUse: Boolean = false, startReported: Boolean = true) =
        WakeNow.of(opening, session, { idle }, { seating }, { inUse }, startReported)

    "an idle seat with a session, not opening, is prompted" {
        now(session = true) shouldBe WakeNow.PROMPT
    }

    "Amendment 71 as before: opening, in a turn, or with its re-seat or start in flight on the log — kept" {
        now(opening = true, session = true) shouldBe WakeNow.KEEP
        now(opening = true) shouldBe WakeNow.KEEP
        now(session = true, idle = false) shouldBe WakeNow.KEEP
        now(seating = true) shouldBe WakeNow.KEEP
    }

    "Amendment 89: at a start, before its report, a seat the log holds live with no session yet is kept" {
        now(inUse = true, startReported = false) shouldBe WakeNow.KEEP
    }

    "a retired seat, or one the log does not hold live, still fails — at a start too" {
        now(inUse = false, startReported = false) shouldBe WakeNow.FAIL
        now(inUse = false) shouldBe WakeNow.FAIL
    }

    // A wake kept before the report is failed by the report's sweep: AStartThatProvisionsProposesSpec's second case.
    "a wake that comes after the start's report, for a seat in use with no session and no re-seat in flight, fails at once" {
        now(inUse = true, startReported = true) shouldBe WakeNow.FAIL
    }

    "the seat is claimed only when it would be prompted: a seat opening is not marked busy" {
        var claimed = 0
        WakeNow.of(opening = true, session = true, claimed = { claimed++; true }, seating = { false }, inUse = { false }, startReported = true) shouldBe WakeNow.KEEP
        claimed shouldBe 0
    }
})
