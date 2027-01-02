package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.engine.Datum
import kp.engine.FactRef
import kp.mailroom.FactSource
import kp.mailroom.Status

/**
 * KP/P6/S6.7 T7 — the merge waits for the whole check (contracts.md §4 "For S6.7", Amendment 138). Through the real judgement on a
 * fixture office ([PoolOffice], master's rules) whose stage has passed, on the repository that builds the office: a `merge` asked
 * while the whole check on the head runs is refused by the merge's own requirement, and the refusal is not counted in the
 * TeamLead's refusals of the day; green on the head, the merge goes. A stage the office never started a whole check for is not
 * held for one (its review was asked under the rules before). The walk `a-merge-waits-for-the-whole-check` says the same with TL-6.
 */
class AMergeWaitsForTheWholeCheckSpec : StringSpec({
    fun office(whole: String, more: Map<String, Datum> = emptyMap()): PoolOffice = PoolOffice(FixtureLog(stages = mapOf(S31 to "passed"))).also { office ->
        val table = more + mapOf(
            "bora.present" to Datum.Bool(true), "pr.head" to Datum.Text(HEAD), "pr.review_on" to Datum.Text("approved"), "ci.state" to Datum.Text("green"),
            "pr.evidence_present" to Datum.Bool(true), "list.tasks_open" to Datum.of(0), "project.proof_files" to Datum.of(0), "list.found_untriaged" to Datum.of(0),
            "git.stray_changes" to Datum.of(0), "stage.pin_unannounced" to Datum.Bool(false), "stage.moves_the_adapter" to Datum.Bool(false),
            "stage.office_gate" to Datum.Bool(false), "stage.builds_the_office" to Datum.Bool(true), "pr.whole_check" to Datum.Text(whole),
        )
        office.seats = FactSource { fact, _ -> table[fact.name] }
    }

    "a merge asked while the whole check runs is refused by its own requirement, and not counted; green on the head, it goes" {
        office("pending").use { office ->
            val answer = office.send("teamlead", "merge", "{}")
            answer should kp.daemon.refusedBy("merge", REQUIREMENT)
            answer.refusalsToday shouldBe 0L
        }
        office("green").use { office -> office.send("teamlead", "merge", "{}").status shouldBe Status.DELIVERED }
    }

    "a stage whose whole check failed to start is held — `none` on its head: its merge refused and not counted, until the Admin passes over it (review-098 B2)" {
        val failed = mapOf("whole.run" to Datum.Text("not_started"), "whole.again" to Datum.of(1))
        office("none", failed).use { office ->
            val answer = office.send("teamlead", "merge", "{}")
            answer should kp.daemon.refusedBy("merge", REQUIREMENT)
            answer.refusalsToday shouldBe 0L
            // Asked again and not started again: TL-7's ticket, and the Admin's one line.
            office.office.recorded(FactRef("whole.run", mapOf("stage" to Datum.Text(S31), "repo" to Datum.Text("keporkak"), "run" to Datum.Text(""))),
                Datum.Text("not_started"), S31, "the start failed")
            val ticket = office.office.lines().map { it.entry }.filterIsInstance<kp.model.Message>().single { it.kind == "ruling-request" }.id.value
            office.office.submit(kp.mailroom.Sender.Bora(signed = true), kp.daemon.json("""{"kind": "ruling", "re": "$ticket", "args": {"outcome": "pass-over"}}"""))
            office.send("teamlead", "merge", "{}").status shouldBe Status.DELIVERED
        }
    }

    "a stage the office never started a whole check for is not held for one" {
        office("not_asked").use { office -> office.send("teamlead", "merge", "{}").status shouldBe Status.DELIVERED }
    }
}) {
    private companion object {
        const val S31 = "KP/P3/S3.1"
        const val HEAD = "4fa12ab0c0ffee00000000000000000000000002"
        const val REQUIREMENT = """{"any":[{"not":{"fact":"stage.builds_the_office"}},{"fact":"pr.whole_check","sha":{"fact":"pr.head"},"in":["green","not_asked"]},{"fact":"log.count","kind":"ruling","scope":"stage","where":{"outcome":"pass-over"},"gt":0}]}"""
    }
}
