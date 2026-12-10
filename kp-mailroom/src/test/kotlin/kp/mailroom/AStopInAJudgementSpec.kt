package kp.mailroom

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kp.log.LogReader
import kp.model.Judged

/**
 * KP/P4/S4.19 T1, T5 — the log at a stop (S4.17's Found line 10: CI run 48284081480 on `362fd19`, "seq jumps from 309 to
 * 312" at a second start). A daemon's stop interrupts its threads; a thread interrupted while it writes a judgement's lines
 * meets `ClosedByInterruptException` at that write, and the threads still running go on writing. The seam: S1.3's office on
 * a throwaway log (`Office`, MailroomSupport.kt) — master's rules, facts, operations and seats faked — whose disk throws as
 * an interrupted write does, once, at the record of a judgement the case names ([Office.interruptWriterAt]); then an arrival
 * from another thread, and a start. One stop at each record of a judgement: the `review-request`'s, every line to its
 * `judged` one.
 */
class AStopInAJudgementSpec : FreeSpec({
    afterTest { Office.checkAndCloseAll() }

    "a judgement whose write is interrupted at any of its records, while another arrival is judged after it, leaves a log the next start takes: no seq jumps, and the judgement is voided or was never written" {
        // The judgement of the review-request, uninterrupted, on an office started again as the stopped ones are.
        val twin = Office(seed = "building", robots = true)
        twin.restart()
        val from = twin.readBack().lines.last().seq.toLong() + 1
        twin.play("review-request")
        val records = twin.readBack().lines.filter { it.seq.toLong() >= from }.let { after -> after.take(after.indexOfFirst { it is Judged } + 1) }

        var stops = 0
        for (k in records.indices) {
            val office = Office(seed = "building", robots = true)
            office.interruptWriterAt(k.toLong())
            withClue("the stop at record ${k + 1} of ${records.size} (${records[k]::class.simpleName})") {
                runCatching { office.play("review-request") }.isFailure shouldBe true
                // A thread the stop did not reach goes on: a fact arrives and is judged — or refused, the writer being spent.
                office.changed("seat.process_gone", true, stage = STAGE, params = mapOf("seat" to "coder-1"))
                office.journal.any { "could not all be written" in it && "the writer takes no more lines" in it } shouldBe true
                office.restart()

                // The start takes the log: what of the judgement reached the disk is voided — nothing, when the stop met its first record.
                LogReader(office.project, panda).read().problems.shouldBeEmpty()
                office.readBack().voidedJudgements().size shouldBe (if (k == 0) 0 else 1)
                office.readBack().lines.none { it is kp.model.Fact && it.fact == "seat.process_gone" } shouldBe true
                stops += 1
            }
        }
        stops shouldBe records.size
    }
})
