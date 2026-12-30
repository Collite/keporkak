package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kp.mailroom.OperationResult
import kp.mailroom.Operations

private val ROOT = Peer("root")

/**
 * KP/P5/S5.6 T8 — the view `holds` (contracts.md §6 "For S5.6", Amendment 130): the sixth kind of the views' table — `kp holds`, the
 * feed, `kp view holds` and the page `kp view hold h-<seq>` — and in `kp status` a band of chains in place of the lines "held" and
 * "waiting". A line reads: what waits ← on what · release: who · since when, in the office's zone; what was solved in the last day
 * follows. The seam: a TestOffice whose `worktree.create` answers `waiting` until the spec lets it go.
 */
class TheViewHoldsSpec : StringSpec({
    "a performer that waits: kp holds and the status band print one chain, its owner and its time; the page names each link; once let go it is solved" {
        var waiting = true
        TestOffice(operations = Operations { request, done ->
            done(if (waiting && request.operation == "worktree.create") OperationResult.Waiting("the spec's race") else OperationResult.Ok())
        }).use { office ->
            office.send("teamlead", proposal())
            office.kp("approve", "${office.ticket(office.id("assignment-proposal"))}", peer = ROOT)
            // The performer answers on its own lane: its answer judged, the office settles.
            office.office.settle() shouldBe true
            val held = office.office.lines().map { it.entry }.filterIsInstance<kp.model.Held>().single()
            val chain = "worktree.create for KP/P2/S2.1 ← the spec's race · release: bora · since ${office.time(held.at.value)}"

            office.kp("holds").text.lines() shouldBe listOf("holds · 1", chain, "")
            val status = office.kp("status").text.lines()
            status.subList(status.indexOf("holds:"), status.indexOf("holds:") + 2) shouldBe listOf("holds:", "   $chain")
            status.none { it.startsWith("held: ") || it.startsWith("waiting: ") } shouldBe true
            val page = office.kp("view", "hold", "h-${held.seq}").text
            listOf(chain, "what waits: worktree.create for KP/P2/S2.1", "on what: the spec's race", "release: bora").forEach { page shouldContain it }
            office.kp("view", "hold", "h-1").code shouldBe 1
            // T15's rehearsal: the page as the terminal prints it, the line `kp inbox` gives under the hold.
            office.kp("show", "h-${held.seq}").text.lines().take(4) shouldBe listOf(chain, "what waits: worktree.create for KP/P2/S2.1", "on what: the spec's race", "release: bora")

            waiting = false
            office.kp("away", peer = ROOT)
            // The request is tried again on its own lane once the judgement is on disk: its result judged, the office settles.
            office.office.settle() shouldBe true

            val after = office.kp("holds").text.lines()
            after.first() shouldBe "holds · 0"
            after[1] shouldContain "solved: worktree.create for KP/P2/S2.1 · by office · "
            office.kp("status").text.lines() shouldContain "holds: none"
        }
    }

    "holds is the sixth kind of the table: kp view names it, and its usage lists it" {
        TestOffice().use { office ->
            office.kp("view", "holds").text shouldContain "nothing waits"
            office.kp("help").text shouldContain "kp holds"
            office.kp("view", "nothing").text shouldContain "inbox, stages, seats, messages, plan, holds"
            office.kp("holds", "extra").text shouldNotContain "holds ·"
        }
    }
})

/** A time as the office's views write it, in its zone. */
private fun TestOffice.time(at: String): String = java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(java.time.ZoneId.systemDefault()).format(java.time.Instant.parse(at))
