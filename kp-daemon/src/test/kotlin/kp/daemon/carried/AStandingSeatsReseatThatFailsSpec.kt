package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Delivered
import kp.model.Message
import kp.model.Op
import kotlin.io.path.createDirectories
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.23 T5 — `POOL-22` with a standing seat (D-241, D-252; `POOL-22`, `SEAT-43`; contracts.md §2.2 "For S4.23",
 * Amendment 95). S4.21 played a re-seat that fails for a stage's seats ([AReseatThatFailsSpec]); nothing of a `ruling-request`
 * about no stage, `default: reseat`, was ever played. The seam, as that spec's: S3.5's fixture office started as the service
 * starts ([Serviced]) — the real mailroom, seats, facts, robots and operations, S2.1's fake agent as every seat — with its three
 * standing seats and no stage proposed; the TeamLead's process ended, and its first re-seat failed by the spec's hand
 * ([Holding]): the office performs everything else as it is. Bora is `kp` on the service's socket.
 */
class AStandingSeatsReseatThatFailsSpec : StringSpec({
    // [POOL-1 for a seat of no stage · seat.reseat failed · POOL-22 · the ticket · SEAT-43 · seat.reseat ok · POOL-14]
    "a standing seat's re-seat fails: a ruling-request about no stage reaches Bora, default reseat, the seat named; his reseat asks the re-seat again and the seat is ready".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true)
        val markers = office.folder.resolve("markers").createDirectories()
        val fails = Holding(fails = "the spec fails the re-seat", operations = { Holding.of(it, "seat.reseat", "teamlead-1") })
        Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false)), hold = fails).use { s ->
            s.start()
            s.until("the three standing seats ready", seconds = 300) { STANDING.all { (seat, _) -> s.fold().machine("seat", seat)?.state == "ready" } }
            val seq = s.messages().maxOf { it.seq.toLong() }

            s.agents.die("teamlead-1") shouldBe true
            s.until("a ruling-request from the pool for teamlead-1, delivered", seconds = 120) { s.asked(seq).any { s.delivered(it) } }

            val failed = s.lines().filterIsInstance<Op>().filter { it.seq.toLong() > seq && it.op == "seat.reseat" && it.phase == "failed" }
            failed.map { it.reason } shouldBe listOf("the spec fails the re-seat")
            val asked = s.asked(seq).single()
            // A ticket about no stage: the robot's, to Bora, naming the seat, its default the re-seat.
            listOf(asked.by, asked.to.value, asked.stage?.value, asked.arg("default"), asked.arg("citation"), asked.arg("seat")) shouldBe
                listOf("robot:POOL-22", "bora", null, "reseat", "SEAT-43", "teamlead-1")
            s.fold().machine("seat", "teamlead-1")?.state shouldBe "gone"
            val ticket = s.fold().tickets.entries.single { it.value.item == asked.id.value }.key
            s.kp("inbox").text shouldContain "sudo kp rule $ticket <outcome> seat=teamlead-1"

            // Bora's reseat: the re-seat is asked again — the hand let go — and the seat is ready.
            s.kp("rule", ticket.toString(), "reseat", "seat=teamlead-1", root = true).text shouldContain "delivered"
            s.until("teamlead-1 re-seated and ready", seconds = 120) { s.fold().machine("seat", "teamlead-1")?.state == "ready" && s.reseated(seq) == 1 }
            s.lines().filterIsInstance<Op>().filter { it.seq.toLong() > seq && it.op == "seat.reseat" }.map { it.phase } shouldBe listOf("requested", "failed", "requested", "ok")
            s.messages().single { it.seq.toLong() > seq && it.kind == "re-seated" }.by shouldBe "robot:POOL-14"
            s.asked(seq).size shouldBe 1
        }
    }
})

/** The pool's ruling-requests about teamlead-1 after the message numbered [seq]. */
private fun Serviced.asked(seq: Long): List<Message> =
    messages().filter { it.seq.toLong() > seq && it.kind == "ruling-request" && it.from.value == "pool" && it.arg("seat") == "teamlead-1" }

private fun Serviced.delivered(message: Message): Boolean = lines().any { it is Delivered && it.id == message.id.value }

/** The `re-seated` of teamlead-1 after the message numbered [seq]. */
private fun Serviced.reseated(seq: Long): Int = messages().count { it.seq.toLong() > seq && it.kind == "re-seated" && it.arg("seat") == "teamlead-1" }

private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull
