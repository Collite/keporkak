package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * KP/P5/S5.6 T10 — a status report only tells (contracts.md §4 "For S5.6", Amendment 130; P5 retro item 17 (a)): its parts are what is
 * going on (`doing_now`) and what the sender does next (`after_approval`); `bora_now` is gone. One that carries it — an ask of the
 * Admin — is refused back, and the refusal's words name the kind to send instead, so that a manager refused in the night learns
 * it from the first refusal.
 */
class AStatusReportOnlyTellsSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    "a report that tells — what is going on, what comes next — is delivered to the Admin" {
        val office = Office()

        val told = office.send("teamlead", """{"kind": "status-report", "subject": "where I stand", "args": {"doing_now": "S2.1 is in review", "after_approval": "I triage at its exit"}}""")

        told.status shouldBe Status.DELIVERED
    }

    "a report that asks the Admin for an act is refused back, and the refusal names the ruling-request to send instead" {
        val office = Office()

        val asking = office.send("teamlead", """{"kind": "status-report", "subject": "where I stand", "args": {"doing_now": "S2.1 passed", "bora_now": "merge it by hand", "after_approval": "the exit"}}""")

        asking should refusedBy("status-report", "{not: {arg: bora_now}}")
        asking.requirement!! shouldContain "a status report only tells"
        asking.requirement!! shouldContain "is a ruling-request"
        asking.requirement!! shouldContain "its answer done"
    }
})
