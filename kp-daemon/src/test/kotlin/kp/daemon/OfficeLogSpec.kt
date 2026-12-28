package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.engine.Datum
import kp.engine.FactRef
import kp.facts.Observation
import kp.mailroom.FactSource
import kp.mailroom.Status

/**
 * The slice of T5 in the daemon: what the log knows for GitHub's facts (Amendment 33) — the `pr.head` a message's judgement
 * observed, read back from the log, and when a stage's last message of some kinds was delivered, from the fold. S4.10: a
 * list as it stood (Amendment 62) — the record a delivery wrote, and the stage's last delivery of a kind.
 */
class OfficeLogSpec : FreeSpec({
    "the head a message's judgement observed is read back from the log — refused or delivered — and a message judged with none, or not on the log, has none" {
        val head = "028e9e2dece9c94f65f3c0da144e6f2ce3c9f013"
        val github = FactSource { fact, _ ->
            when (fact.name) {
                "pr.ready" -> Datum.of(true)
                "pr.head" -> Datum.Text(head)
                "ci.state" -> Datum.Text("green")
                else -> null
            }
        }
        FactsOffice(beside = github, states = mapOf("KP/P3/S3.1" to "building")).use { office ->
            val log = OfficeLog().apply { this.office = office.office }

            office.send("coder-1", """{"kind": "review-request", "stage": "KP/P3/S3.1", "subject": "review", "args": {"attest": ["done_lines_hold"]}}""") should
                refusedBy("review-request", """{"fact":"list.tasks_open","eq":0}""")
            val requested = office.office.lines().map { it.entry }.filterIsInstance<kp.model.Message>().single { it.kind == "review-request" }.id.value
            office.send("teamlead", """{"kind": "ruling-request", "stage": "KP/P3/S3.1", "subject": "a ruling", "args": {"happened": "the question the spec asks", "work": "fine", "type": ["the line the spec types"], "default": "go on", "citation": "D-95"}}""").status shouldBe Status.DELIVERED
            val ruling = office.office.lines().map { it.entry }.filterIsInstance<kp.model.Message>().single { it.kind == "ruling-request" }.id.value

            log.observedHead(requested) shouldBe head
            log.observedHead(ruling) shouldBe null
            log.observedHead("m-panda-999999") shouldBe null
            log.lastDelivered("KP/P3/S3.1", setOf("ruling-request", "verdict")) shouldBe "2026-11-20T09:00:00Z"
            log.lastDelivered("KP/P3/S3.1", setOf("verdict", "re-verdict")) shouldBe null
            log.lastDelivered("KP/P3/S3.0", setOf("ruling-request")) shouldBe null
        }
    }

    // S4.10 T2 (Amendment 62): the mailroom's record, the daemon's reading of it, kp-facts' comparison — on the real mailroom.
    "a list as it stood: each stop's delivery records it; since a stop's id reads that stop's record, since `stop` the last stop's; a kind not delivered, or a delivery that recorded nothing, is unknown" {
        FactsOffice(states = mapOf("KP/P3/S3.1" to "building")).use { office ->
            val log = OfficeLog().apply { this.office = office.office }
            fun changed(since: String) = office.world.observation(FactRef("list.sections_changed", mapOf("since" to Datum.Text(since))), "KP/P3/S3.1")!!.second
            val list = "tasks-p3-s3.1-facts.md"

            val first = office.send("coder-1", """{"kind": "stop", "stage": "KP/P3/S3.1", "subject": "stop", "args": {"sc": "SC-1"}}""")
            val resume = office.send("principal-1", """{"kind": "triage", "re": "${first.id}", "subject": "resume", "args": {"outcome": "resume", "since": "${first.id}"}}""")
            office.edit(office.project, list) { it.replace("## Found while doing\n-\n", "## Found while doing\n- the fixture's CI is down\n") }
            val second = office.send("coder-1", """{"kind": "stop", "stage": "KP/P3/S3.1", "subject": "stop", "args": {"sc": "SC-1"}}""")
            office.edit(office.project, list) { it.replace("- the fixture's CI is down\n", "-\n") }

            listOf(first.status, resume.status, second.status) shouldBe listOf(Status.DELIVERED, Status.DELIVERED, Status.DELIVERED)
            log.lastDeliveredId("KP/P3/S3.1", "stop") shouldBe second.id
            listOf(log.sections(first.id)?.stage, log.sections(second.id)?.stage, log.sections(resume.id)) shouldBe listOf("KP/P3/S3.1", "KP/P3/S3.1", null)
            (changed(first.id) as Observation.Value).value shouldBe emptyList<String>()
            (changed("stop") as Observation.Value).value shouldBe listOf("Found while doing")
            changed("found-batch") shouldBe Observation.Unknown("KP/P3/S3.1 has no delivered found-batch: no record of list.sections to compare with")
            changed(resume.id) shouldBe Observation.Unknown("${resume.id} has no record of list.sections: the list as it stood at its delivery is not known")
        }
    }
})
