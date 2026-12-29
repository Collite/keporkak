package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import kp.model.Message
import kp.model.Read
import java.time.Duration

/**
 * KP/P5/S5.17 T10 (#203's second half; review-087 B1) — a retire carried out records read with it the seat's unread mail of the
 * kinds `engagement.yaml`'s `read_with_a_retire` names, here a `kill` (the Serviced case of `ARetireIsReadSpec` holds `remove` and
 * `break`). The seam: the seats' fixture office ([SeatsOffice]), a coder held in its turn so that what reaches it stays unread,
 * killed by the watchdog (POOL-2), then retired by the pool.
 */
class AKillIsReadWithTheRetireSpec : StringSpec({
    // [POOL-2 · seat.kill · retire · seat.retire · Seats.readRetires · read_with_a_retire · Office.read]
    "a coder killed by the watchdog and then retired: the retire's read record names the retire and the kill, and the triage it never read stays unread" {
        val holding = """{"turns": [[{"do": "hold", "until": "%s"}], [{"do": "hold", "until": "%s"}]]}"""
        SeatsOffice(scripts = mapOf("coder-1" to holding.format(SeatsOffice.holdPath("never"), SeatsOffice.holdPath("never")))).use { office ->
            val first = office.send("principal", "triage", """{"outcome": "issue", "found": "0", "since": "m-panda-000001"}""").id
            office.until("coder-1 in a turn") { office.prompts("coder-1").any { first in it } }
            // A second triage while it is in its turn: unread, and no kind read with a retire.
            val later = office.send("principal", "triage", """{"outcome": "issue", "found": "1", "since": "m-panda-000001"}""").id

            // kill, by the watchdog: silent past its limit, no tool call open.
            office.clock.now = office.clock.now.plus(Duration.ofMinutes(6))
            office.until("the kill done") { office.ops("seat.kill").any { it.phase != "requested" } }
            val kill = office.lines().filterIsInstance<Message>().single { it.kind == "kill" }.id.value
            office.unread("coder-1") shouldContain "kill $kill"

            val retire = office.send("pool", "retire", """{"seat": "coder-1"}""", stage = office.stage("S2.5")).id
            office.until("the retire done") { office.ops("seat.retire").any { it.phase == "ok" } }
            office.lines().filterIsInstance<Read>().single { it.seat == "coder-1" && retire in it.ids }.ids.sorted() shouldBe listOf(retire, kill).sorted()
            office.unread("coder-1") shouldBe listOf("triage $later")
        }
    }
})
