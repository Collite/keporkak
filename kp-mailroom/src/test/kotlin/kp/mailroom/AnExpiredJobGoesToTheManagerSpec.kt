package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.model.Record
import kp.model.plain
import kotlin.time.Duration.Companion.hours

/**
 * KP/P5/S5.4 T10 (D-483; contracts.md §2.2 "For S5.4", Amendment 129; first look, choice 3) — a job whose promised time ran out
 * is told to the seat's manager, its role's `reports_to`, and not to Bora: QA reports to the TeamLead. Where the manager is the
 * Admin — the Retro's, the Reaper's — its expiry is his inbox item as before (AJobIsARecordSpec (i)). The seam: the mailroom on
 * the walk with a fix round, with AJobIsARecordSpec's jobs, the clock the spec's.
 */
class AnExpiredJobGoesToTheManagerSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    "QA's job past its promised time: one expired naming it raises no ticket, and the TeamLead is told in a nudge that names the job and the seat" {
        val office = Office(walk = "a-live-stage-with-a-fix-round-is-verified-again", seed = "building", robots = false, rules = { withJobs() }).apply {
            facts.set("bora.present", true)
            facts.set("pr.head", "head-1")
        }
        office.play("qa-request")
        val job = office.readBack().lines.filterIsInstance<Record>().single { it.event == "job" }.plain()
        job["seat"] shouldBe "qa"
        office.clock.advance(2.hours)
        office.mailroom.tick()

        val expired = office.readBack().expired(job["job"] as String).single()
        listOf(expired.report, expired.ticket, expired.deadline) shouldBe listOf(null, null, null)
        office.mailroom.state.openTickets().values.map { it.item }.contains(job["job"]) shouldBe false
        val told = office.readBack().sent("nudge").single { it.args?.get("rule")?.toString() == "\"${job["job"]}\"" }
        listOf(told.to.value, told.by, told.args?.get("seat")?.toString()) shouldBe listOf("teamlead", "mailroom", "\"qa\"")
        office.readBack().records<kp.model.Delivered>().single { it.id == told.id.value }.to.first() shouldBe "teamlead"
    }
})
