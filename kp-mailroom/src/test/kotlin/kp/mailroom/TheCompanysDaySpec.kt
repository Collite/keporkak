package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.model.BudgetRecord

/**
 * KP/P5/S5.5 T8 (D-415; architecture.md §10.3, §10.5) — "reset the day" is a signed kind, `reset-day`: one record for each budget of
 * the day's window. The day is the company's local day, also in the hour around midnight UTC: at 23:30 UTC on 31 December it is
 * already 1 January in Prague, and the record says so. Unsigned, it is refused. The seam: the mailroom, its clock set there.
 */
class TheCompanysDaySpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    val prague = java.time.ZoneId.of("Europe/Prague")
    val report = """{"kind": "status-report", "subject": "where I stand", "args": {"doing_now": "in review", "after_approval": "the exit"}}"""

    "at 23:30 UTC on 31 December a budget's record carries 1 January — Prague's day — and so does the Admin's reset of the day" {
        val office = Office(at = "2026-12-31T23:30:00Z", zone = prague)

        office.send("teamlead", report)
        office.bora("""{"kind": "reset-day", "subject": "the day again"}""").status shouldBe Status.DELIVERED

        val records = office.readBack().records<BudgetRecord>()
        records.map { listOf(it.budget, it.day, it.reset, it.left) } shouldBe listOf(
            listOf("status_reports", "2027-01-01", false, 5L),
            listOf("status_reports", "2027-01-01", true, 6L),
            listOf("retro_wakes", "2027-01-01", true, 6L),
            listOf("reaper_wakes", "2027-01-01", true, 3L),
            listOf("deputy_acts", "2027-01-01", true, 10L),  // KP S5.10: the Deputy's day budget
        )
    }

    "in UTC — the office's zone before S5.5 — the same moment is still 31 December" {
        val office = Office(at = "2026-12-31T23:30:00Z")

        office.send("teamlead", report)

        office.readBack().records<BudgetRecord>().single().day shouldBe "2026-12-31"
    }

    "unsigned, reset-day is refused and writes no record" {
        val office = Office(at = "2026-12-31T23:30:00Z", zone = prague)

        office.bora("""{"kind": "reset-day", "subject": "the day again"}""", signed = false) should refusedBy("reset-day", "{signed: bora}")
        office.readBack().records<BudgetRecord>() shouldBe emptyList()
    }
})
