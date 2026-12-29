package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P5/S5.4 — the forms of the line in the mailroom (contracts.md §2.2, §4 "For S5.4", Amendment 129). No kind on master is
 * addressed `{manager: from}` and no rule set on master says `refusals:`: the seam is the mailroom on master's rules with
 * `status-report` so addressed and a line of the spec's own — the Pool reports to the TeamLead, the TeamLead to Bora.
 */
class TheLineInTheMailroomSpec : StringSpec({
    val line = mapOf("pool" to listOf("reports_to: teamlead"), "teamlead" to listOf("reports_to: bora"), "principal" to listOf("reports_to: bora"))
    val toTheManager: Texts.() -> Unit = {
        line(line)
        edit("rules/message-kinds.yaml", "  status-report:\n    from: principal | teamlead | pool\n    to: bora\n",
            "  status-report:\n    from: principal | teamlead | pool\n    to: {manager: from}\n")
    }
    fun report(to: String? = null) =
        """{"kind": "status-report", ${to?.let { "\"to\": \"$it\", " }.orEmpty()}"subject": "where I stand", "args": {"doing_now": "this", "bora_now": "nothing", "after_approval": "that"}}"""

    "T3: a message whose kind is addressed to the sender's manager, sent with no to, is written to that manager" {
        val office = Office(rules = toTheManager)
        val answer = office.send("pool-1", report())
        answer.status shouldBe Status.DELIVERED
        office.readBack().messages.single { it.id.value == answer.id }.to.value shouldBe "teamlead"
        val teamlead = office.send("teamlead-1", report())
        office.readBack().messages.single { it.id.value == teamlead.id }.to.value shouldBe "bora"
    }
})
