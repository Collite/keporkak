package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.engine.Datum
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.model.Message
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P6/S6.2 T2 (#214, case 2 of CI 50919805036: three prompts of REAP-1's wake where two were expected) — a robot's wake kept
 * for a scheduled seat is given to one start of it once, whichever of its callers comes first: the start's own (`opening`,
 * `idleAfter`), the one at each judged result (`scheduledReady`), the turn's end (`ended`), and the death that keeps it again
 * (`died`). The seam is S4.6's ([Serviced], the fixture office as the service, `reaper-1` S2.1's fake agent); the orders are
 * the spec's own steps, not timing: a wake kept before the seat is started (the log's REAP-1 at the start), one handed to the
 * seats by the spec while the seat is in a turn the spec holds and then ends, and one given to a session that dies in it.
 * After each wake given, a turn of Bora's `tell` ends again — one more chance for every caller to give it twice.
 * What is counted is the fake's own record: each prompt it was given, under the start it was given in.
 */
class AKeptWakeIsGivenOnceSpec : StringSpec({
    // [clock.due · REAP-1 kept, the seat not live · POOL-23 · the start's callers (opening, idleAfter) and each judged result's (scheduledReady) · given once · a tell's turn's end gives nothing more]
    // It counts the wake's prompts by start; when in the start the wake is given — before or after the seat's `ready` — it does not read (review-086 B1).
    "kept before the start: whichever of the start's callers gives it, the start is given it once, and a later turn's end gives it no more".config(timeout = 15.minutes) {
        reaper(schedule = "00:00").use { s ->
            s.start()
            s.until("reaper-1's attack-plan of REAP-1's wake") { s.plans().any { "woken by clock.due" in it.body.orEmpty() } }
            s.toldAgainAndEnded()
            s.wakesByStart() shouldBe listOf(1)
            s.kept() shouldBe 0
        }
    }

    // [a tell starts reaper-1 · its turn held · the spec's REAP-1 wake kept, the seat busy · each result judged meanwhile (scheduledReady) · the turn's end (ended) gives it once]
    "kept in a turn: while the seat is in a turn the spec holds, the wake is kept and given to no caller; the turn's end gives it once, and the next turn's end no more".config(timeout = 15.minutes) {
        reaper(hangs = true).use { s ->
            s.start()
            s.until("the three standing seats ready", seconds = 600) { STANDING.all { (seat, _) -> s.fold().machine("seat", seat)?.state == "ready" } }
            s.kp("tell", "reaper-1", "a first look", root = true).code shouldBe 0
            s.until("reaper-1 in the turn of Bora's tell") { s.hangs().exists() }
            val results = s.wake(cause = "the-spec-s-wake")
            s.until("the wake kept for reaper-1, in its turn") { s.kept() == 1 }
            // While the turn is held, no caller gives it: the seat is busy.
            s.until("the office settled, the wake kept") { s.running!!.office.settle() }
            s.wakesByStart() shouldBe listOf(0)
            results.shouldBeEmpty()
            s.endTheHeldTurn()
            s.until("reaper-1's attack-plan of the spec's wake") { s.plans().any { "woken by the-spec-s-wake" in it.body.orEmpty() } }
            s.toldAgainAndEnded()
            s.wakesByStart() shouldBe listOf(1)
            s.kept() shouldBe 0
            results.map { it is OperationResult.Ok } shouldBe listOf(true)
        }
    }

    // review-076 B2, S4.33: [REAP-1 given · the session dies in its turn · died keeps it again · SEAT-06 · SEAT-46 · POOL-23 · SEAT-66 · given once to the new start, not lost]
    "a session that dies in the wake's turn: the wake is kept again and given to the next start once — not lost, and not given twice to either".config(timeout = 15.minutes) {
        reaper(schedule = "00:00", hangs = true).use { s ->
            s.start()
            s.until("reaper-1 in the turn of REAP-1's wake") { s.hangs().exists() }
            s.agents.die("reaper-1") shouldBe true
            s.until("reaper-1's attack-plan from a fresh session") { s.plans().any { "woken by clock.due" in it.body.orEmpty() } }
            s.toldAgainAndEnded()
            s.wakesByStart() shouldBe listOf(1, 1)
            s.kept() shouldBe 0
        }
    }
})

private const val SEAT = "reaper-1"
private const val WAKE_LINE = "Wake REAP-1: your mode scan."

/** The fixture office with dsk's standing and scheduled seats and the Reaper's script; [hangs]: its first turn of any session waits until the spec ends it. */
private fun reaper(schedule: String? = null, hangs: Boolean = false): Serviced {
    val office = FixtureOffice(standing = true, scheduled = "2m", schedule = schedule)
    val markers = office.folder.resolve("markers").createDirectories()
    return Serviced(office, mapOf(SEAT to FakeScripts.scheduled(office, markers, SEAT, hangsOnce = office.folder.resolve("reaper-1-hangs").takeIf { hangs }),
        "teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false)))
}

/** The mark the fake makes when its first turn begins to wait. */
private fun Serviced.hangs(): Path = office.folder.resolve("reaper-1-hangs")

/** The Reaper's attack-plans on the log. */
private fun Serviced.plans(): List<Message> = messages().filter { it.kind == "attack-plan" && it.by == "seat:$SEAT" }

/** The robots' wakes the seats keep for reaper-1 now. */
private fun Serviced.kept(): Int = running?.seated?.seats?.now(SEAT)?.kept ?: 0

/**
 * For each start of reaper-1, in order, how many prompts it was given that carry REAP-1's wake — as its fake recorded them:
 * each `start` of a fake process, then the prompts it received.
 */
private fun Serviced.wakesByStart(): List<Int> {
    val counts = ArrayList<Int>()
    agents.received(SEAT).forEach { event ->
        when (event.text("event")) {
            "start" -> counts += 0
            "session/prompt" -> if (WAKE_LINE in event.text("text").orEmpty()) counts[counts.lastIndex] = counts.last() + 1
        }
    }
    return counts
}

/** REAP-1's wake of the Reaper's role, handed to the seats as the mailroom hands a robot's: the results it is answered with. */
private fun Serviced.wake(cause: String): List<OperationResult> {
    val results = CopyOnWriteArrayList<OperationResult>()
    val request = OperationRequest("seat.wake", cause, Datum.Fields(mapOf("role" to Datum.Text("reaper"), "rule" to Datum.Text("REAP-1"), "mode" to Datum.Text("scan"))))
    running!!.seated!!.seats.operations { _, done -> done(OperationResult.Failed("not the seats'")) }.perform(request) { results += it }
    return results
}

/** The turn the fake holds ends: its `sleep` is ended, and the fake goes on with the turn — a failed tool call does not end it. */
private fun Serviced.endTheHeldTurn() {
    val pid = agents.pid(SEAT) ?: error("$SEAT has no fake agent")
    until("the held turn's sleep found under reaper-1's fake") { sleeps(pid).isNotEmpty() }
    sleeps(pid).forEach { it.destroy() }
}

private fun sleeps(pid: Long): List<ProcessHandle> = ProcessHandle.of(pid).map { process ->
    process.descendants().filter { it.info().command().orElse("").endsWith("/sleep") }.toList()
}.orElse(emptyList())

/** Bora tells reaper-1 again; the turn of that tell ends, and the seat is idle: every caller has had one more chance. */
private fun Serviced.toldAgainAndEnded() {
    val before = plans().size
    kp("tell", SEAT, "once more", root = true).code shouldBe 0
    until("reaper-1's attack-plan of Bora's second tell") { givenOnce() && plans().size > before }
    until("reaper-1 idle after it") { givenOnce() && running?.seated?.seats?.idle(SEAT) == true }
    // Each result judged since has asked each kept wake again: the office settled, nothing is in hand.
    until("the office settled") { givenOnce() && running!!.office.settle() }
}

/** While it waits, red at once when a start of reaper-1 has been given REAP-1's wake more than once — not at the wait's end. */
private fun Serviced.givenOnce(): Boolean = wakesByStart().let { counts ->
    check(counts.all { it <= 1 }) { "a start of reaper-1 was given REAP-1's wake more than once — the wake's prompts by start: $counts" }
    true
}

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
