package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.9 T1 — the journal's line for a role no seat holds (contracts.md §2.2 "For S4.9", Amendment 66; D-159). Bora
 * reads these. `seat.name` of a role that is unknown is said once for that role and a start of the daemon, however many
 * judgements ask; every other unknown fact each time, as before (Amendment 34). The seam: a daemon composed as the service
 * composes it ([ServiceOffice]), asked as a judgement asks — its journal as the spec captures it. A start of the daemon is
 * a new [ServiceOffice] on the same stages.
 */
class TheJournalSaysAnUnknownSeatOnceSpec : StringSpec({
    "an unknown seat.name of one role is in the journal once after ten judgements ask it; a second role's once too; another fact's unknown each time; a start again names it again" {
        ServiceOffice(STAGES).use { office ->
            repeat(TEN) { office.ask("seat.name", "of" to "coder", stage = S32) shouldBe null }
            repeat(TEN) { office.ask("seat.name", "of" to "reviewer", stage = S32) shouldBe null }
            repeat(2) { office.ask("seat.effort", "of" to "reviewer", stage = S32) shouldBe null }

            office.journal.count { it.startsWith(seatName("coder")) } shouldBe 1
            office.journal.count { it.startsWith(seatName("reviewer")) } shouldBe 1
            office.journal.count { it == "facts: seat.effort(of=reviewer) for $S32 is unknown — no seat is bound to the role reviewer in $S32" } shouldBe 2
        }
        ServiceOffice(STAGES).use { again ->
            repeat(TEN) { again.ask("seat.name", "of" to "coder", stage = S32) shouldBe null }

            again.journal.count { it.startsWith(seatName("coder")) } shouldBe 1
        }
    }
})

private const val TEN = 10
private const val S32 = "KP/P3/S3.2"
private val STAGES = mapOf(S32 to "assigned")

/** How the journal's line for `seat.name` of [role] begins — about S3.2, or about no stage, as the first judgement that asked it was. */
private fun seatName(role: String) = "facts: seat.name(of=$role) for "
