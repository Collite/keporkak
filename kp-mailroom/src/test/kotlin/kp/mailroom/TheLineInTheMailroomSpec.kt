package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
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

    val asking: Texts.() -> Unit = {
        toTheManager()
        edit("rules/engagement.yaml", "presence:  #", "refusals:\n  ask: reports_to\npresence:  #")
        edit("rules/message-kinds.yaml", "      failed_guard:\n        type: string\n        required: true\n",
            "      failed_guard:\n        type: string\n        required: true\n      ask:\n        type: string\n")
    }
    val badReport = """{"kind": "status-report", "subject": "where I stand", "args": {"doing_now": "this"}}"""

    "T4: under refusals: {ask: reports_to}, a refusal names the sender's manager — on the refused record and in the sender's answer" {
        val office = Office(rules = asking)
        val refused = office.send("pool-1", badReport)
        refused should refusedBy("status-report", "args: 'bora_now' is required")
        refused.ask shouldBe "teamlead"
        refused.result()["ask"]?.toString() shouldBe "\"teamlead\""
        office.readBack().records<kp.model.Refused>().single { it.id == refused.id }.also { it should refusedBy("status-report", "args: 'bora_now' is required") }.json["ask"]?.toString() shouldBe "\"teamlead\""
        // A sender at the top of the line has no one to ask: the record and the answer name nobody.
        val bora = office.bora("""{"kind": "tell", "args": {}}""")
        bora should refusedBy("tell", "args: 'seat' is required")
        bora.ask shouldBe null
    }

    "T4: without refusals: in the rules, a refusal names nobody — the record and the answer as before, byte for byte" {
        val office = Office(rules = toTheManager)
        val refused = office.send("pool-1", badReport)
        refused.ask shouldBe null
        refused.result().keys shouldBe setOf("status", "id", "rule", "requirement", "refusals_today")
        office.readBack().records<kp.model.Refused>().single { it.id == refused.id }.also { it should refusedBy("status-report", "args: 'bora_now' is required") }.json.keys shouldBe
            setOf("v", "seq", "at", "event", "id", "rule", "requirement", "observed", "refusals_today")
    }

    "T4: the nudge for a held message refused when it is let go names whom to ask, the sender's manager" {
        val office = Office(walk = "H-2-prime", seed = "passed", robots = true, at = "2026-11-13T22:00:00Z", rules = {
            asking()
            line(line + ("reviewer" to listOf("reports_to: teamlead")))
        }).apply { bora("""{"kind": "away"}""") }
        // The Deputy keeps all four while Bora is away; let go, the fourth meets classify-request's max_fires of 3 in the stage.
        val asked = (1..4).map { office.send("reviewer-1", """{"kind": "classify-request", "stage": "$STAGE", "args": {"question": "q$it?", "default": "follow-up"}}""") }
        asked.map { it.status }.distinct() shouldBe listOf(Status.HELD)
        office.command(signed = true)
        val nudge = office.readBack().sent("nudge").single { it.re?.value == asked.last().id }
        nudge.to.value shouldBe "reviewer-1"
        nudge.args?.get("ask")?.toString() shouldBe "\"teamlead\""
    }

    "T4 (B1): under refusals: {ask: reports_to} with master's nudge row, which names no ask, the nudge is delivered without it; the record and the answer still name the manager" {
        val office = Office(walk = "H-2-prime", seed = "passed", robots = true, at = "2026-11-13T22:00:00Z", rules = {
            toTheManager()
            edit("rules/engagement.yaml", "presence:  #", "refusals:\n  ask: reports_to\npresence:  #")
            line(line + ("reviewer" to listOf("reports_to: teamlead")))
        }).apply { bora("""{"kind": "away"}""") }
        val asked = (1..4).map { office.send("reviewer-1", """{"kind": "classify-request", "stage": "$STAGE", "args": {"question": "q$it?", "default": "follow-up"}}""") }
        asked.map { it.status }.distinct() shouldBe listOf(Status.HELD)
        office.command(signed = true)
        val nudge = office.readBack().sent("nudge").single { it.re?.value == asked.last().id }
        nudge.to.value shouldBe "reviewer-1"
        nudge.args?.containsKey("ask") shouldBe false
        office.readBack().records<kp.model.Refused>().single { it.id == asked.last().id }.also { it should refusedBy("classify-request", "max_fires: 3, window: stage") }.json["ask"]?.toString() shouldBe "\"teamlead\""
        val refused = office.send("pool-1", badReport)
        refused should refusedBy("status-report", "args: 'bora_now' is required")
        refused.ask shouldBe "teamlead"
    }

    "T5: a message its rule keeps back — HOLD — is answered held with the rule and the requirement, and nothing of it is written before S5.6" {
        val t08 = "  id: T-08\n  'on': message\n  require:\n  - fact: git.branch_exists\n  effects: []\n"
        val office = Office(seed = "assigned", rules = {
            edit("rules/stage-lifecycle.yaml", t08, t08.replace("  effects: []\n", "  effects:\n  - count: stops\n    wait:\n    - fact: ci.state\n      eq: green\n"))
        })
        office.facts.set(STAGE, "git.branch_exists", true)
        office.facts.set(STAGE, "ci.state", "red")
        val lines = office.readBack().lines.size
        val kept = office.send("coder-1", """{"kind": "started", "stage": "$STAGE", "args": {"attest": []}}""")
        listOf(kept.status, kept.rule) shouldBe listOf(Status.HELD, "T-08")
        office.readBack().lines.size shouldBe lines
        office.stage() shouldBe "assigned"
        office.journal.single { "kept back by T-08" in it }
        office.submitted.remove(kept.id)
    }
})
