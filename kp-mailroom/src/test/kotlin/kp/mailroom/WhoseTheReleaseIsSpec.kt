package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.model.Held
import kp.model.Record
import kp.model.plain
import kp.rules.ADMIN
import kp.rules.releaseOf
import kotlin.time.Duration.Companion.hours

/**
 * KP/P5/S5.6 T6 — whose the release is, and the chain (contracts.md §4 "For S5.6", Amendment 130; architecture.md §10.2, GI-1): the
 * owner is read from the rules — the manager of the role that waits (`reports_to`), else the Admin; no hold is without one. A hold
 * behind another names it: a late job of a seat whose wake the mailroom keeps stands behind that wake.
 */
class WhoseTheReleaseIsSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    "the owner is the role's manager in the rules in force, else the Admin — for a seat, a role, a party and nothing" {
        val rules = InForce.load(Office().texts.read()).first!!.ruleSet.engagement

        listOf(rules.releaseOf("qa-1"), rules.releaseOf("coder"), rules.releaseOf("teamlead-1"), rules.releaseOf("principal"), rules.releaseOf("bora"), rules.releaseOf(null))
            .shouldBe(listOf("teamlead", "teamlead", ADMIN, ADMIN, ADMIN, ADMIN))
    }

    "a late job of a seat whose wake is kept stands behind that wake: the chain" {
        val office = Office(walk = "a-live-stage-with-a-fix-round-is-verified-again", seed = "building", robots = false, rules = { withJobs() },
            seats = listOf("coder-1", "reviewer-1", "qa"), seatStates = mapOf("qa" to "gone")).apply {
            facts.set("bora.present", true)
            facts.set("pr.head", "head-1")
            seats.busy += "qa"
        }
        office.play("qa-request")
        val kept = office.readBack().records<Held>().single()
        office.readBack().lines.filterIsInstance<Record>().single { it.event == "job" }.plain()["seat"] shouldBe "qa"
        office.clock.advance(2.hours)

        office.mailroom.tick()

        val late = office.readBack().records<Held>().single { it.source == "effect" }
        listOf(kept.id, kept.source, late.behind, late.owner) shouldBe listOf("qa", "kept", kept.seq.toLong(), "teamlead")
    }
})
