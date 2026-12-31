package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.model.Held
import kp.model.Record
import kp.model.Released
import kp.model.plain
import kotlin.time.Duration.Companion.hours

/**
 * KP/P5/S5.6 T5 — a promised time that ran out is a hold (contracts.md §4 "For S5.6", Amendment 130; architecture.md §10.2, source 4):
 * a job's expiry reports `job.late(seat)`, and SEAT-68 declares by the effect `hold` that the seat waits — its release the seat's
 * manager's, the Admin's where the seat reports to him; the job's close lets it go. S5.4's expiry stands beside it: the manager's
 * nudge, or the Admin's ticket. The seam: AnExpiredJobGoesToTheManagerSpec's — QA's job on the walk with a fix round.
 */
class APromisedTimeThatRanOutSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    "QA's job past its promised time: one held on the seat by SEAT-68, its release the TeamLead's; QA's report closes the job and releases it" {
        val office = Office(walk = "a-live-stage-with-a-fix-round-is-verified-again", seed = "building", robots = false, rules = { withJobs() }).apply {
            facts.set("bora.present", true)
            facts.set("pr.head", "head-1")
        }
        office.play("qa-request")
        val job = office.readBack().lines.filterIsInstance<Record>().single { it.event == "job" }.plain()["job"] as String
        office.clock.advance(2.hours)
        office.mailroom.tick()

        val held = office.readBack().records<Held>().single()
        listOf(held.id, held.by, held.source, held.owner, held.what) shouldBe listOf("qa", "SEAT-68", "effect", "teamlead", "the job $job of qa, past its promised time")
        held.requirement shouldBe "{not: {fact: job.late, seat: {trigger: seat}}}"
        office.mailroom.tick()
        office.readBack().records<Held>().size shouldBe 1

        office.play("qa-report")

        val released = office.readBack().records<Released>().single()
        listOf(released.held, released.id, released.solved) shouldBe listOf(held.seq.toLong(), "qa", "qa")
        office.mailroom.state.holds shouldBe emptyMap()
    }
})
