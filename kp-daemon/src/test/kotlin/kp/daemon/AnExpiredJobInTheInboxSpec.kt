package kp.daemon

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kp.model.Expired
import kotlin.io.path.readText
import kotlin.io.path.writeText

private val ROOT = Peer("root")

/**
 * KP/P5/S5.4 T10 (D-483; contracts.md §2.2, §6 "For S5.4", Amendment 129) — the inbox item a job's expiry raised says what it is:
 * the job, its seat, since when, and what may be typed; `rule` on its ticket is answered in plain words, never with "built input
 * that is no message" (Bora's `rule 31048 done` of 29 December) — while its job is open, and after it closed. The seam: the office
 * on a copy of the rules whose office `panda` schedules `retro-1` — the Retro reports to the Admin, so its job's expiry is his
 * ticket — Bora's `tell` asking its job, the clock past the hour it promises, and the commands as Bora types them.
 */
class AnExpiredJobInTheInboxSpec : FreeSpec({
    /** The office with retro-1's job asked by Bora's tell and expired: [test] gets the office, the job and its ticket. */
    fun expired(test: (TestOffice, String, Long) -> Unit) {
        val root = TestOffice.copyOfTheRules()
        val offices = root.resolve("pool/offices.yaml")
        val end = "    watch: {every: 30s, origin_every: 2m}\n  dsk:"
        offices.readText().contains(end) shouldBe true
        offices.writeText(offices.readText().replaceFirst(end, "    watch: {every: 30s, origin_every: 2m}\n    scheduled:\n      linger: 10m\n      seats:\n" +
            "        - {seat: retro-1, role: retro, job: {closes: [retro-report], promised: 60m, notes: notes/retro-1.md}}\n  dsk:"))
        try {
            TestOffice(root = root).use { office ->
                office.kp("tell", "retro-1", "the", "stage-retro", "of", "S5.4", peer = ROOT)
                val job = office.office.lines().map { it.entry }.filterIsInstance<kp.model.Job>().single().job
                office.now = office.now.plusSeconds(61 * 60)
                office.office.tick()
                val expired = office.office.lines().map { it.entry }.filterIsInstance<Expired>().single { it.json["id"]?.toString() == "\"$job\"" }
                test(office, job, expired.seq.toLong())
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    "S5.6 T5: the late job's ticket and its hold are one item — the inbox shows the ticket's row once and no row of the hold, which kp holds shows (review-090 B2)" {
        expired { office, _, ticket ->
            val held = office.office.lines().map { it.entry }.filterIsInstance<kp.model.Held>().single { it.id == "retro-1" }
            office.kp("holds").text shouldContain "retro-1"
            val inbox = office.kp("inbox").text.lines()
            inbox.count { "#$ticket · " in it } shouldBe 1
            inbox.none { "h-${held.seq} · " in it } shouldBe true
        }
    }

    "the inbox names the job, the seat and since when, and what may be typed; rule on its ticket says why nothing is sent" {
        expired { office, job, ticket ->
            val inbox = office.kp("inbox").text
            inbox shouldContain "#$ticket · C · job $job of retro-1 · open since "
            inbox shouldContain " — its promised time passed"
            inbox shouldContain "   it ends when a turn of retro-1 that read the tell ends: that closes the job and answers this ticket"
            inbox shouldContain "   sudo kp tell retro-1 <text>"

            val before = office.messages().size
            val ruled = office.kp("rule", "$ticket", "done", peer = ROOT)
            ruled.code shouldBe 1 // refused: nothing is sent
            ruled.text shouldContain "kp: #$ticket is the expiry of job $job of retro-1, and no message: nothing is sent."
            ruled.text shouldNotContain "built input"
            office.messages().size shouldBe before
        }
    }

    "its job closed by a turn that read the tell: the ticket leaves the inbox, and rule on it says in plain words that nothing is left to answer" {
        expired { office, job, ticket ->
            val tell = office.office.lines().map { it.entry }.filterIsInstance<kp.model.Job>().single().cause
            office.office.read("retro-1", listOf(tell))
            office.office.turnEnded("retro-1")
            office.office.lines().map { it.entry }.filterIsInstance<kp.model.Job>().last().let { (it.job to it.phase) shouldBe (job to "closed") }
            office.kp("inbox").text shouldNotContain "#$ticket "

            val before = office.messages().size
            val ruled = office.kp("rule", "$ticket", "done", peer = ROOT)
            ruled.code shouldBe 1 // refused: nothing is sent
            ruled.text shouldContain "kp: #$ticket is the expiry of $job, a job that is closed: nothing is sent, and nothing is left to answer"
            ruled.text shouldNotContain "built input"
            office.messages().size shouldBe before
        }
    }
})
