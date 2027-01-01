package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.mailroom.Sender
import kp.mailroom.Status

private val ROOT = Peer("root")

/**
 * KP/P5/S5.7 T4 (D-425; contracts.md §4 "For S5.7", Amendment 134) — `sudo kp as <role> <kind> … --reason <text…>`: the Admin's signed
 * `as`, his reason its body, then the role's message — from the role, by `bora-cli`, signed, its pointer the `as`, its subject naming
 * both. It stands over who may send and nothing else: a kind the Admin may not send himself is delivered as the TeamLead's, and a guard
 * that is not who may send refuses it as it would the TeamLead's own. The seam: `kp` as Bora types it on the office of [TestOffice].
 */
class TheAdminSpeaksForARoleSpec : StringSpec({
    val report = arrayOf("as", "teamlead", "status-report", "doing_now=the wave is quiet", "after_approval=nothing")

    "unsigned, as is refused to its caller and sends nothing; a role the rules do not name sends nothing; no reason is the usage line" {
        TestOffice().use { office ->
            office.kp(*report, "--reason", "the seat is gone").let { it.code shouldBe 1; it.text shouldContain "counts only under sudo" }
            office.kp("as", "conductor", "status-report", "--reason", "why", peer = ROOT).let { it.code shouldBe 1; it.text shouldContain "the rules name no role conductor; nothing is sent" }
            office.kp(*report, peer = ROOT).text shouldContain "kp: sudo kp as <role> <kind>"
            office.kp(*report, "--reason", peer = ROOT).text shouldContain "kp: sudo kp as <role> <kind>"
            office.messages() shouldBe emptyList()
        }
    }

    "as teamlead: a kind the Admin may not send himself is delivered as the TeamLead's — from teamlead, by bora-cli, signed, with his reason" {
        TestOffice().use { office ->
            val own = office.office.submit(Sender.Bora(signed = true), json("""{"kind": "status-report", "subject": "mine", "args": {"doing_now": "x", "after_approval": "y"}}"""))
            (own as kp.mailroom.Offer.Answered).answer.let { listOf(it.status, it.rule, it.requirement) } shouldBe listOf(Status.REFUSED, "status-report", "from: principal | teamlead | pool")

            val said = office.kp(*report, "--reason", "teamlead-1", "is", "gone", "and", "the", "board", "must", "say", "so", peer = ROOT)

            said.code shouldBe 0
            val speaking = office.messages().single { it.kind == "as-role" }
            val spoken = office.messages().single { it.kind == "status-report" && it.from.value == "teamlead" }
            listOf(speaking.from.value, speaking.by, speaking.signed, speaking.body, speaking.plainArgs) shouldBe
                listOf("bora", "bora-cli", true, "teamlead-1 is gone and the board must say so", mapOf("role" to "teamlead", "kind" to "status-report"))
            listOf(spoken.by, spoken.signed, spoken.subject, spoken.pointers?.map { it.value }) shouldBe
                listOf("bora-cli", true, "status-report — the Admin as teamlead", listOf("mail:${speaking.id.value}"))
            said.text shouldContain "delivered ${speaking.id.value}"
            said.text shouldContain "delivered ${spoken.id.value}"
            said.text shouldContain "(from teamlead, by the Admin)"
            val shown = office.kp("show", spoken.id.value).text
            shown shouldContain "from teamlead"
            shown shouldContain "subject: status-report — the Admin as teamlead"
            shown shouldContain "- mail:${speaking.id.value}"
        }
    }

    "as teamlead: a guard that is not who may send refuses it as the TeamLead's own — status-report's not bora_now" {
        TestOffice().use { office ->
            val said = office.kp(*report, "bora_now=you must look", "--reason", "a test of the guard", peer = ROOT)

            said.code shouldBe 1
            said.text shouldContain "refused "
            said.text shouldContain "— status-report: "
            office.messages().single { it.kind == "status-report" }.from.value shouldBe "teamlead"
        }
    }
})
