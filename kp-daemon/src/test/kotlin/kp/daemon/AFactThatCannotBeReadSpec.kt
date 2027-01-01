package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/**
 * KP/P6/S6.7 T1, T2 — a refusal says what to mend (contracts.md §2.2 "For S6.7", Amendment 138). On 1 January a remark in the
 * plan's `after` cell refused the TeamLead's proposal as "not supplied", and the TeamLead was paused for it. Through the real
 * judgement on a real checkout ([FactsOffice]): the fact that could not be read is recorded with the file, the line and the words
 * beside "unknown"; the refusal to the seat, `kp show` and `kp status` print them; three such refusals count nothing toward the
 * seat's three. A fact nobody answers stays "not supplied".
 */
class AFactThatCannotBeReadSpec : FreeSpec({
    "a proposal of a stage whose `after` cell holds a remark is refused with the file, the line and the words — red at 57f1c7e, which said 'not supplied'" {
        FactsOffice().use { office ->
            office.edit(office.project, "plan.md") { it.replace("| **S3.1 Facts** | — |", "| **S3.1 Facts** | — (after S3.0's review) |") }
            val answer = office.send("teamlead", proposal("KP/P3/S3.1"))
            answer should refusedBy("assignment-proposal", """{"fact":"plan.predecessors_exited"}""")
            // Its value to the guard is unknown, as before; its cause is beside it.
            val observed = office.observedOf("assignment-proposal").getValue("plan.predecessors_exited")
            observed shouldContain """"unknown":"could not be read""""
            observed shouldContain "plan.md#L5: the cell 'after' of S3.1"
            observed shouldContain "— (after S3.0's review)"
            // The seat's answer names the fact, the file, the line and the words, and whose it is to mend.
            answer.unreadable!! shouldContain "plan.predecessors_exited could not be read: plan.md#L5: "
            answer.unreadable!! shouldContain "holds '— (after S3.0's review)', not stage and phase ids"
            answer.unreadable!! shouldContain "the Planner's to mend"
            // `kp show` of the message says it in a sentence, and `kp status` once.
            office.kp("show", answer.id) shouldContain "refused by assignment-proposal: plan.predecessors_exited could not be read: plan.md#L5: "
            office.kp("status").lines().filter { it.startsWith("could not read · KP/P3/S3.1 · refused 1 times,") } shouldHaveSize 1
        }
    }

    "three such refusals pause nobody: none is counted in the TeamLead's refusals of the day, and kp status says the words once, with the three tries" {
        FactsOffice().use { office ->
            office.edit(office.project, "plan.md") { it.replace("| **S3.1 Facts** | — |", "| **S3.1 Facts** | — (after S3.0's review) |") }
            repeat(3) { office.send("teamlead", proposal("KP/P3/S3.1")) should refusedBy("assignment-proposal", """{"fact":"plan.predecessors_exited"}""") }
            office.office.state.refusalsOn("teamlead", "2026-11-20") shouldBe 0L
            office.kp("status").lines().filter { it.startsWith("could not read · KP/P3/S3.1 · ") }.single() shouldContain "refused 3 times"
        }
    }

    "the same proposal refused by a fact nobody answers is counted, and its fact stays 'not supplied'" {
        FactsOffice().use { office ->
            office.send("teamlead", proposal("KP/P3/S3.1")) should
                refusedBy("assignment-proposal", """{"fact":"pool.seat_available","role":{"arg":"role"},"level":{"arg":"level"}}""")
            office.observedOf("assignment-proposal").getValue("pool.seat_available(level=senior, role=coder)") shouldBe NOT_SUPPLIED
            office.office.state.refusalsOn("teamlead", "2026-11-20") shouldBe 1L
            office.kp("status") shouldNotContain "could not read"
        }
    }
})
