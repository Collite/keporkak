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
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.21 T4 — a re-seat that fails reaches Bora, and his `reseat` asks it again (D-241; `POOL-22`, `SEAT-43`;
 * contracts.md §2.2 "For S4.21", §8, Amendment 91). S4.20's start found the stage's seats gone while its worktree folder was
 * missing: each re-seat failed, the stage stood `paused`, and nothing asked a second re-seat. The seam, as
 * [TheRulesAndTheWordsSpec]'s re-seat at a start: S3.5's fixture office started as the service starts ([Serviced]) — the
 * real mailroom, seats, facts and operations, S2.1's fake agent as every seat — stopped while the toy's stage is building,
 * its worktree folder removed, and started again; Bora is `kp` on the service's socket.
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class AReseatThatFailsSpec : StringSpec({
    // [Seats.reseat's working directory · POOL-22 · the inbox's answer line · SEAT-43 within the cap · POOL-14 · T-60, SEAT-07]
    "a start finds the stage's seats gone and its worktree folder missing: each re-seat fails and asks Bora; his reseat while it is missing asks again, and with the folder back re-seats the seat, the stage back where it was and no death counted".config(timeout = 15.minutes) {
        val office = FixtureOffice(standing = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("coder-1" to FakeScripts.coder(office, markers, step = null))).use { s ->
            s.start()
            s.until("the stage building, the coder started and the reviewer's seat ready", seconds = 300) {
                s.fold().stage(CARRIED) == "building" && s.messages().any { it.kind == "started" } && s.fold().machine("seat", "reviewer-1")?.state == "ready"
            }
            s.stop()
            val worktree = office.worktrees.resolve("toy-p0-s0.2")
            worktree.deleteRecursively()
            val seq = s.messages().maxOf { it.seq.toLong() }
            s.start()

            s.until("a ruling-request from the pool for each of the stage's seats, delivered") {
                listOf("coder-1", "reviewer-1").all { seat -> s.asked(seat, seq).any { s.delivered(it) } }
            }
            s.fold().stage(CARRIED) shouldBe "paused"
            listOf("coder-1", "reviewer-1").map { s.fold().machine("seat", it)?.state } shouldBe listOf("gone", "gone")
            val earlier = s.messages().filter { it.seq.toLong() <= seq }.map { it.id.value }.toSet()
            val failed = s.lines().filterIsInstance<Op>().filter { it.cause !in earlier && it.op == "seat.reseat" && it.phase == "failed" }
            failed.size shouldBe 2
            failed.forEach { it.reason!! shouldContain "does not exist" }
            val first = s.asked("coder-1", seq).single()
            listOf(first.by, first.to.value, first.arg("default"), first.arg("citation"), first.arg("seat")) shouldBe listOf("robot:POOL-22", "bora", "reseat", "SEAT-43", "coder-1")
            val ticket = s.ticket(first)
            s.kp("inbox").text shouldContain "sudo kp rule $ticket <outcome> seat=coder-1"
            s.deaths() shouldBe 0

            // His reseat while the folder is still missing: the re-seat is asked again, fails again, and asks him again.
            s.kp("rule", ticket.toString(), "reseat", "seat=coder-1", root = true).text shouldContain "delivered"
            s.until("a second ruling-request for coder-1") { s.asked("coder-1", seq).size == 2 && s.asked("coder-1", seq).all { s.delivered(it) } }
            val second = s.asked("coder-1", seq).last()
            s.fold().stage(CARRIED) shouldBe "paused"

            // The folder made again, empty, and his reseat on the second ticket: the seat is re-seated, the stage back at building.
            worktree.createDirectories()
            s.kp("rule", s.ticket(second).toString(), "reseat", "seat=coder-1", root = true).text shouldContain "delivered"
            s.until("coder-1 re-seated and the stage building") { s.reseated("coder-1", seq) == 1 && s.fold().stage(CARRIED) == "building" }
            s.fold().machine("seat", "coder-1")?.state shouldBe "ready"
            s.messages().single { it.seq.toLong() > seq && it.kind == "re-seated" && it.arg("seat") == "coder-1" }.by shouldBe "robot:POOL-14"
            s.deaths() shouldBe 0
            s.asked("coder-1", seq).size shouldBe 2
            worktree.exists() shouldBe true
        }
    }
})

/** The pool's ruling-requests about [seat] after the message numbered [seq]. */
private fun Serviced.asked(seat: String, seq: Long): List<Message> =
    messages().filter { it.seq.toLong() > seq && it.kind == "ruling-request" && it.from.value == "pool" && it.arg("seat") == seat }

/** The ticket Bora answers [request] by. */
private fun Serviced.ticket(request: Message): Long = fold().tickets.entries.single { it.value.item == request.id.value }.key

private fun Serviced.delivered(message: Message): Boolean = lines().any { it is Delivered && it.id == message.id.value }

/** The `re-seated` of [seat] after the message numbered [seq]. */
private fun Serviced.reseated(seat: String, seq: Long): Int = messages().count { it.seq.toLong() > seq && it.kind == "re-seated" && it.arg("seat") == seat }

/** The deaths the toy's stage has counted against its three. */
private fun Serviced.deaths(): Long = fold().counter(CARRIED, "seat_gone_events")

/** An argument of a message, as text. */
private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull
