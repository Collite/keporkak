package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kp.model.Message
import kp.model.Op
import kp.model.Delivered
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.27 T4 — a re-seat and its prompt (contracts.md §7 "For S4.27", Amendment 106). The seam: S3.5's carried stage on
 * the fixture office ([Carried]), the real mailroom and seats, with a spec's hand on what it performs ([Holding]).
 *
 * A re-seated seat's session is prompted only after its re-seat's result has been judged: until then the stage may still be
 * `paused`, and a message of the seat's would be refused and counted against it. The cause of `GoingOnAfterAStopSpec`'s
 * failure by chance in five stages (S4.26, Found line 8) is forced here: its cut after step 13, the coder in its turn, and the
 * results of both re-seats held before the mailroom judges them — the stage stays `paused` until one of them is judged. And a wake held for a seat does not make its re-seat wait (S4.25, Found line 6).
 */
class AReseatIsPromptedOnceJudgedSpec : StringSpec({
    // [Seats.reseat · its one prompt after its result is judged · the cut after step 13, the re-seats' results held (Holding.results)]
    "cut after step 13 — the coder in its turn — and started again, both seats' re-seat results held before they are judged: its prompt waits for the judgement, and nothing of the coder's is refused".config(timeout = 10.minutes) {
        val hold = Holding(results = { it.operation == "seat.reseat" }, resultFor = java.time.Duration.ofSeconds(30)).apply { armed = false }
        Carried(hold = hold).use { carried ->
            carried.play(cutAfter = 13) shouldBe null
            hold.armed = true
            carried.play() shouldBe true

            hold.resultsHeld shouldBe 2
            // Each message of the coder's is delivered: none waited on the log, or was refused while the stage was paused.
            val delivered = carried.lines().filterIsInstance<Delivered>().map { it.id }.toSet()
            carried.lines().filterIsInstance<Message>().filter { it.from.value == "coder-1" && it.id.value !in delivered }.map { it.kind }.shouldBeEmpty()
            carried.end() shouldBe UNCUT_END
        }
    }

    // [Mailroom.perform · a seat's re-seat on a lane of its own · the coder's wake held (Holding.wakes), its process ended: its re-seat goes first]
    "a wake of the coder held on its way, the coder's process ends: its re-seat is performed and judged while the wake is still held".config(timeout = 10.minutes) {
        val office = FixtureOffice()
        // As ASeatCanBuildSpec's held wake: the `re-seated` copy wakes the coder (Amendment 61 aside), and its wake is held.
        office.withCopiesWaking("re-seated")
        val markers = office.folder.resolve("markers").createDirectories()
        val release = markers.resolve("release")
        val hold = Holding(wakes = { seat, message -> seat == "coder-1" && message.kind == "re-seated" })
        Carried(office, coder = FakeScripts.coder(office, markers, holds = FakeScripts.RE_SEATED, release = release, sendsIn = FakeScripts.RE_SEATED_MAIL), hold = hold).use { carried ->
            val rehearsal = carried.start()
            carried.until { markers.resolve("held").exists() && rehearsal.playing?.awaiting == "coder-1" }
            release.createFile()
            hold.awaitCome()
            val before = carried.reseatsOk("coder-1")

            rehearsal.fake!!.die("coder-1") shouldBe true
            // Before S4.27 the re-seat waited on the seat's lane behind the held wake, until the spec let it go.
            carried.until { carried.reseatsOk("coder-1") > before }
            hold.release()
        }
    }
})

/** How many of [seat]'s re-seats have ended `ok` on the office's log. */
private fun Carried.reseatsOk(seat: String): Int = lines().filterIsInstance<Op>().count { op ->
    op.op == "seat.reseat" && op.phase == "ok" && ((op.result?.get("seat") ?: op.with?.get("seat")) as? kotlinx.serialization.json.JsonPrimitive)?.content == seat
}
