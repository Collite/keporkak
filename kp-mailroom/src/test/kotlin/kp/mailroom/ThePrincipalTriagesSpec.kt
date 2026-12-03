package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.engine.Datum
import kp.model.Delivered

/**
 * KP/P4/S4.10 T1 — S4.8's leftovers, as the mailroom carries them (D-154; contracts.md §2.2 "S4.8 as built, and what
 * S4.10 takes from it" — Amendment 63; Collite/keporkak#89, item 1). Bora reads this. The seam: kp-mailroom's suite —
 * the real mailroom, engine and robots host on a throwaway project, master's rules, the world faked ([Office]): QA's
 * seat has no performer on the office, so its queue is played here, where its robot is.
 */
class ThePrincipalTriagesSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    // [robots/qa.yaml QA-6 · React.freed: the waits as the engine has them — none about a stage that has ended (Amendment 57)]
    "a QA job that waits on a stage that has ended holds no queue: the next job starts" {
        val office = Office(walk = "H-3", others = mapOf("KP/P3/S3.1" to "released", "KP/P3/S3.2" to "released"), robots = true)
        val first = office.send("coder-1", """{"kind": "qa-request", "stage": "KP/P3/S3.1", "args": $CERTIFY}""")
        val next = office.send("coder-2", """{"kind": "qa-request", "stage": "KP/P3/S3.2", "args": $CERTIFY}""")
        office.handed() shouldBe listOf(first.id)

        // The first job's stage exits while QA has not answered it: its wait stays on the fold, and ends in what is read.
        office.facts.setAll("KP/P3/S3.1", mapOf("stage.live" to Datum.Text("none"), "status.entry_present" to Datum.Bool(true), "list.found_untriaged" to Datum.of(0)))
        office.send("teamlead", """{"kind": "stage-exit", "stage": "KP/P3/S3.1", "subject": "S3.1 exits"}""")

        office.mailroom.state.stage("KP/P3/S3.1") shouldBe "exited"
        office.mailroom.state.deadlines.keys.contains(first.id) shouldBe true
        office.handed() shouldBe listOf(first.id, next.id)
    }
})

private const val CERTIFY = """{"task": "T5", "done": "D1", "verify": "the candidate"}"""

/** The requests QA was handed, in order: each delivered to it. */
private fun Office.handed(): List<String> = readBack().records<Delivered>().filter { "qa" in it.to }.map { it.id }
