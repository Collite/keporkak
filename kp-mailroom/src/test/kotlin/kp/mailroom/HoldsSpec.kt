package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.model.Held

/** S1.4 T5 — intercepts and holds (contracts.md §2.2, Amendment 8): what is kept, what is refused instead, and how it is let go. */
class HoldsSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    fun absent() = Office(walk = "H-2-prime", seed = "passed", robots = true, at = "2026-11-13T22:00:00Z").apply { bora("""{"kind": "away"}""") }

    "a message the Deputy would keep whose args break its kind is refused, not held" {
        val office = absent()

        val asked = office.send("reviewer-1", """{"kind": "classify-request", "stage": "$STAGE", "args": {"question": "blocker?"}}""")

        asked should refusedBy("classify-request", "args: 'default' is required")
        office.readBack().records<Held>() shouldBe emptyList()
    }

    "what the Deputy kept is let go in the order it was kept, after the digest, and a merge only then meets its deadman" {
        val office = absent()
        // A merge reads the reviewer's review and the checks on the head (D-108): the head reviewed and green.
        office.facts.set(STAGE, "pr.review_on", "approved")
        office.facts.set(STAGE, "ci.state", "green")

        val first = office.send("reviewer-1", """{"kind": "classify-request", "stage": "$STAGE", "args": {"question": "one?", "default": "follow-up"}}""")
        val merge = office.send("teamlead", """{"kind": "merge", "stage": "$STAGE"}""")
        val second = office.send("reviewer-1", """{"kind": "classify-request", "stage": "$STAGE", "args": {"question": "two?", "default": "follow-up"}}""")
        val passedWhileAway = office.stage()
        office.command(signed = true)

        passedWhileAway shouldBe "passed"
        office.readBack().story().dropWhile { it != "presence absent→present" } shouldBe listOf(
            "presence absent→present", "digest by robot:DEP-8 delivered", "classify-request delivered", "merge delivered", "classify-request delivered", "nudge delivered")
        // The merge done, T-36 tells the TeamLead (S4.0, Amendment 58).
        office.readBack().records<kp.model.Delivered>().takeLast(4).map { it.id } shouldBe listOf(first.id, merge.id, second.id, office.readBack().sent("nudge").single().id.value)
        office.stage() shouldBe "merged"
    }

    "a deploy the Deputy kept goes to QA's queue when it is let go, and waits there its turn" {
        val office = Office(walk = "H-3", others = mapOf("KP/P3/S3.1" to "building", "KP/P3/S3.3" to "released"), robots = true, at = "2026-11-13T22:00:00Z")
        office.facts.set("KP/P3/S3.1", "live.namespace_absent", false)
        office.send("coder-1", """{"kind": "qa-request", "stage": "KP/P3/S3.1", "args": {"task": "T5", "done": "D1", "verify": "the candidate"}}""")
        office.bora("""{"kind": "away"}""")

        val deploy = office.send("teamlead", """{"kind": "deploy-request", "stage": "KP/P3/S3.3", "args": {"pin": "image-head-1", "smoke": "the stage smoke"}}""")
        office.command(signed = true)

        office.readBack().records<Held>().filter { it.id == deploy.id }.map { it.by } shouldBe listOf("robot:DEP-15", "robot:QA-6")
        office.mailroom.state.held[deploy.id]?.by shouldBe "robot:QA-6"
    }

    "a deploy QA's queue kept from before Bora left goes to the Deputy when the queue lets it go while he is away, and back to the queue on his return (review-015 B1)" {
        val office = Office(walk = "H-3", others = mapOf("KP/P3/S3.1" to "building", "KP/P3/S3.3" to "released"), robots = true, at = "2026-11-13T22:00:00Z")
        office.facts.set("KP/P3/S3.1", "live.namespace_absent", false)
        val job = office.send("coder-1", """{"kind": "qa-request", "stage": "KP/P3/S3.1", "args": {"task": "T5", "done": "D1", "verify": "the candidate"}}""")
        val deploy = office.send("teamlead", """{"kind": "deploy-request", "stage": "KP/P3/S3.3", "args": {"pin": "image-head-1", "smoke": "the stage smoke"}}""")
        office.bora("""{"kind": "away"}""")

        office.changed("live.namespace_absent", true, stage = "KP/P3/S3.1")
        office.send("qa", """{"kind": "qa-report", "re": "${job.id}",
            "args": {"outcome": "pass", "fixture": "fixtures/a", "command": "fake check", "counts": {"checks": 1}, "sha": "head-1"}}""")
        val whileAway = office.readBack()
        office.command(signed = true)

        whileAway.records<Held>().filter { it.id == deploy.id }.map { listOf(it.by, it.deadline) } shouldBe listOf(listOf("robot:QA-6", null), listOf("robot:DEP-15", null))
        whileAway.sent("hold").map { listOf(it.by, it.re?.value, it.to.value) } shouldBe listOf(listOf("robot:DEP-15", deploy.id, "teamlead"))
        whileAway.records<kp.model.Refused>() shouldBe emptyList()
        office.readBack().records<Held>().filter { it.id == deploy.id }.map { it.by } shouldBe listOf("robot:QA-6", "robot:DEP-15", "robot:QA-6")
        office.readBack().records<kp.model.Delivered>().single { it.id == deploy.id }.to shouldBe listOf("qa", "bora")
    }

    "Bora's ruling on a question the Deputy kept answers its ticket once the question is delivered" {
        val office = absent()
        val asked = office.send("reviewer-1", """{"kind": "classify-request", "stage": "$STAGE", "args": {"question": "blocker?", "default": "follow-up"}}""")
        office.command(signed = true)
        val open = office.mailroom.state.openTickets().values.map { it.item }

        office.bora("""{"kind": "ruling", "re": "${asked.id}", "args": {"outcome": "follow-up"}}""")

        open shouldBe listOf(asked.id)
        office.mailroom.state.openTickets() shouldBe emptyMap()
    }
})
