package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kp.mailroom.Status

/**
 * KP/P6/S6.7 T5 — a ticket's lines are lines the office knows (contracts.md §4 "For S6.7", Amendment 138). On 1 January a ticket told
 * the Admin to merge by hand, and no rule followed such a merge. Through the real judgement ([TestOffice], master's rules): a
 * `ruling-request` whose `type` holds a `kp` line that is no command of the office's, a `kp rule` with no outcome, or a merge by hand
 * is refused back to its seat, the line named — the merge with the office's own way; one whose lines are the office's is delivered, and
 * a line that is not `kp`'s is delivered and marked in the ticket.
 */
class ATicketsLinesAreKnownSpec : FreeSpec({
    fun request(vararg lines: String) = """{"kind": "ruling-request", "stage": "KP/P2/S2.1", "subject": "a ruling", "args": {"happened": "the coder asks",
        "work": "fine", "type": [${lines.joinToString(", ") { "\"$it\"" }}], "default": "wait", "citation": "D-496"}}"""
    val failed = """{"fact":"request.lines_unknown","lines":{"arg":"type"},"eq":""}"""

    "a line of kp's that is no command of the office's is refused, the line named" {
        TestOffice().use { office ->
            val answer = office.send("teamlead", request("kp status KP/P2/S2.1", "kp frobnicate 12"))
            answer should refusedBy("ruling-request", failed)
            answer.unknownLine!! shouldContain "'kp frobnicate 12': the office has no command 'frobnicate'"
        }
    }

    "a kp rule with no outcome is refused; one whose outcome a rule follows, with the ticket for the Admin to fill, is delivered" {
        TestOffice().use { office ->
            office.send("teamlead", request("sudo kp rule 12")).let { answer ->
                answer should refusedBy("ruling-request", failed)
                answer.unknownLine!! shouldContain "'sudo kp rule 12' names no outcome"
            }
            office.send("teamlead", request("kp rule <the number of this ticket> wait")).status shouldBe Status.DELIVERED
        }
    }

    "a merge by hand is refused, and the refusal names the office's own way" {
        TestOffice().use { office ->
            val answer = office.send("teamlead", request("gh pr merge 371 --squash", "sudo kp rule <the number of this ticket> merged"))
            answer should refusedBy("ruling-request", failed)
            answer.unknownLine!! shouldContain "'gh pr merge 371 --squash' merges by hand, which no rule follows"
            answer.unknownLine!! shouldContain "the TeamLead's merge, by kp-merger"
        }
    }

    "a line that is not kp's is delivered and marked in the ticket: the office does not see what it does" {
        TestOffice().use { office ->
            val answer = office.send("teamlead", request("git log --oneline -3", "kp rule <the number of this ticket> wait"))
            answer.status shouldBe Status.DELIVERED
            val shown = office.kp("show", answer.id).text
            shown shouldContain "      git log --oneline -3   (not the office's: it does not see what this does)\n"
            shown shouldNotContain "wait   (not the office's"
        }
    }
})
