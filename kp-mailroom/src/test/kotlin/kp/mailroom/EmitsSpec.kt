package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kp.model.Delivered
import kotlin.time.Duration.Companion.hours

/** T4 — the declared emits: what the rules make the mailroom send goes through the same loop, `by` naming the rule that declares it. */
class EmitsSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    "a review-request with a Found line untriaged makes the mailroom send found-batch to the principal, by T-17, in reply to it" {
        val office = Office(seed = "building")

        office.play("review-request")

        val (request, batch) = office.readBack().messages
        listOf(batch.kind, batch.from.value, batch.to.value, batch.by, batch.re?.value, batch.thread.value, batch.stage?.value) shouldBe
            listOf("found-batch", "mailroom", "principal", "effect:T-17", request.id.value, request.thread.value, STAGE)
        office.readBack().records<Delivered>().map { it.id } shouldBe listOf(request.id.value, batch.id.value)
        office.readBack().records<Delivered>().last().observed!!.keys shouldBe setOf("list.found_untriaged", "gauge approves")
        // The teamlead is woken with the review-request; the principal, whose copy of it is quiet (S4.8, Amendment 61), with the
        // found-batch addressed to it (S2.4) — two seats side by side (contracts.md §7, Amendment 36).
        office.readBack()
        office.seats.woken shouldContainExactlyInAnyOrder listOf("teamlead" to request.id.value, "principal" to batch.id.value)
        office.seats.woken.filter { it.first == "principal" } shouldBe listOf("principal" to batch.id.value)
    }

    "with no Found line untriaged, no found-batch is sent" {
        val office = Office(seed = "building")
        office.facts.set("list.found_untriaged", 0)

        office.play("review-request")

        office.readBack().messages.map { it.kind } shouldBe listOf("review-request")
    }

    "the third FIX FIRST makes the mailroom send grant-request to the principal, by T-24, judged under its own kind's requirement" {
        val office = Office(seed = "re_review", counters = """{"fix_rounds": 2}""")
        office.facts.set("pr.head", "head-3")
        office.facts.set("pr.review_on", "changes_requested")

        val fixFirst = office.send("reviewer-1", """{"kind": "re-verdict", "stage": "$STAGE", "subject": "still blocked",
            "args": {"verdict": "FIX FIRST", "sha": "head-3", "blockers": [{"id": "B3"}], "new_findings": [], "follow_ups": [], "reviewed": []}}""")

        val grant = office.readBack().sent("grant-request").single()
        listOf(fixFirst.transition, grant.by, grant.to.value, grant.re?.value) shouldBe listOf("T-24", "effect:T-24", "principal", fixFirst.id)
        office.readBack().records<Delivered>().single { it.id == grant.id.value }.rule shouldBe null
        office.stage() shouldBe "grant_pending"
    }

    "the fourth FIX FIRST makes the mailroom send ruling-request to Bora, by T-29, with the default and the citation T-29 declares (S1.8, D-68)" {
        val office = Office(seed = "re_review", counters = """{"fix_rounds": 3}""")
        office.facts.set("pr.head", "head-4")
        office.facts.set("pr.review_on", "changes_requested")

        val fixFirst = office.send("reviewer-1", """{"kind": "re-verdict", "stage": "$STAGE", "subject": "still blocked",
            "args": {"verdict": "FIX FIRST", "sha": "head-4", "blockers": [{"id": "B4"}], "new_findings": [], "follow_ups": [], "reviewed": []}}""")

        val ruling = office.readBack().sent("ruling-request").single()
        listOf(fixFirst.transition, ruling.by, ruling.to.value, ruling.plainArgs["default"], ruling.plainArgs["citation"]) shouldBe
            listOf("T-29", "effect:T-29", "bora", "recut", "T-29")
        // S5.17 T7: the request Bora reads — its rule's texts, the stage filled in, before its default and citation.
        ruling.plainArgs["happened"] shouldBe "The review of $STAGE still finds blockers after its third fix round; a fourth round is yours to grant, or the stage goes back to the Planner."
        ruling.plainArgs.keys.toList() shouldBe listOf("happened", "work", "type", "after", "not", "default", "citation")
        office.readBack().records<Delivered>().single { it.id == ruling.id.value }.to shouldBe listOf("bora")
        office.stage() shouldBe "ruling_pending"
    }

    "an assignment-proposal that expires with its proposals spent goes back to planned, and T-07's nudge reaches the principal (S1.8)" {
        val office = Office(seed = "planned", counters = """{"proposals": 1}""")
        office.send("teamlead", """{"kind": "assignment-proposal", "stage": "$STAGE", "subject": "propose", "args": {"role": "coder", "level": "senior", "seat": "coder-1"}}""")

        office.clock.advance(24.hours)
        office.mailroom.tick()

        val nudge = office.readBack().sent("nudge").single()
        office.stage() shouldBe "planned"
        listOf(nudge.by, nudge.to.value) shouldBe listOf("effect:T-07", "principal")
        office.readBack().records<Delivered>().single { it.id == nudge.id.value }.to shouldBe listOf("principal", "board")
    }

    "an emit of a seat's arrow is by that arrow: SEAT-02's nudge tells the TeamLead a seat it asked for is ready — none for a standing seat (S4.0, Amendments 58, 59)" {
        // S5.17 (D-480): the stage is assigned — a seat is asked for a stage only once Bora approved it.
        fun started(standing: Boolean): Office = Office(seed = "assigned", seats = listOf("coder-1")).apply {
            facts.set("roster.model_allowed", true)
            facts.set("pool.standing", standing)
            val request = send("teamlead", """{"kind": "session-request", "stage": "$STAGE", "subject": "a reviewer", "args": {"action": "add", "role": "reviewer", "seat": "reviewer-1"}}""")
            send("pool-1", """{"kind": "session-report", "re": "${request.id}", "subject": "reviewer-1", "args": {"seat": "reviewer-1", "role": "reviewer"}}""")
            mailroom.settle()
        }

        started(standing = false).let { office ->
            office.mailroom.state.machine("seat", "reviewer-1")?.state shouldBe "ready"
            val nudge = office.readBack().sent("nudge").single()
            listOf(nudge.by, nudge.to.value, nudge.args?.toString()) shouldBe
                listOf("effect:SEAT-02", "teamlead", """{"rule":"SEAT-02","failed_guard":"ready: the seat this report names can be given its work"}""")
        }
        started(standing = true).let { office ->
            office.mailroom.state.machine("seat", "reviewer-1")?.state shouldBe "ready"
            office.readBack().sent("nudge") shouldBe emptyList()
        }
    }
})
