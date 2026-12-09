package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Delivered
import kp.model.Fact
import kp.model.Message
import kp.model.Op
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.16 T1 — the standing seats are compacted at a stage's exit (D-200, D-201; contracts.md §2.2 "For S4.16", Amendment
 * 79). In S4.15 two thirds of the tokens counted went to the TeamLead's and the Principal's seats, whose sessions hold every
 * stage since they were started. The seam: S3.5's fixture office started as the service starts ([Serviced]) — the real
 * mailroom, seat API, driver, facts, operations and robots, S2.1's fake agent as every seat — carrying the toy's stage to its
 * exit. A compaction is seen at the driver: the `/compact` prompt each seat's fake agent received.
 */
class TheStandingSeatsAreCompactedSpec : StringSpec({
    // [POOL-20, POOL-21 on a delivered stage-exit · compact's requirement: the cause · Seats.compact: a seat in a turn is compacted when it ends]
    "a stage's exit is sent: the TeamLead's seat, in its turn, is compacted when that turn ends, the Principal's at once or after its turn".config(timeout = 10.minutes) {
        Serviced(FixtureOffice(standing = true)).use { s ->
            s.start()
            s.until("the toy's stage exited", seconds = 300) { s.fold().stage(CARRIED) == "exited" }
            s.until("both compactions ended", seconds = 120) { s.compacted("teamlead-1") != null && s.compacted("principal-1") != null }

            s.compacts() shouldBe listOf("robot:POOL-20 → teamlead: teamlead-1, stage exited", "robot:POOL-21 → principal: principal-1, stage exited")
            s.compacted("teamlead-1") shouldBe "ok"
            s.compacted("principal-1") shouldBe "ok"
            // The TeamLead sent the exit in a turn: its compaction is asked while that turn runs, and done once it has ended.
            val exit = s.messages().single { it.kind == "stage-exit" }
            val asked = s.compaction("teamlead-1", "requested")!!
            val ended = s.lines().filterIsInstance<Fact>().first { it.fact == "seat.usage" && it.subject.startsWith("teamlead-1") && it.seq.toLong() > exit.seq.toLong() }
            (asked.seq.toLong() < ended.seq.toLong()) shouldBe true
            (s.compaction("teamlead-1", "ok")!!.seq.toLong() > ended.seq.toLong()) shouldBe true
            listOf("teamlead-1", "principal-1").forEach { seat -> s.prompts(seat).count { it == "/compact" } shouldBe 1 }
        }
    }

    // [the turns the two seats take at an exit (the README's "to be confirmed in T1"): a delivered compact is mail, read after the compaction]
    "at the exit each standing seat takes its compaction, then one turn more: the compact, read as mail once the compaction has ended".config(timeout = 10.minutes) {
        Serviced(FixtureOffice(standing = true)).use { s ->
            s.start()
            s.until("the toy's stage exited", seconds = 300) { s.fold().stage(CARRIED) == "exited" }
            s.until("both compactions ended", seconds = 120) { s.compacted("teamlead-1") != null && s.compacted("principal-1") != null }
            s.until("each compact read as mail", seconds = 120) { listOf("teamlead-1", "principal-1").all { seat -> s.heads(seat).any { "compact from pool" in it } } }
            s.running!!.office.settle()
            Thread.sleep(SETTLE_MILLIS)

            // Neither seat is woken by the delivery — each is in a turn, or compacting — but the message is its unread mail.
            val compacts = s.messages().filter { it.kind == "compact" }.associate { (it.args?.get("seat") as? JsonPrimitive)?.contentOrNull to it.id.value }
            s.lines().filterIsInstance<Delivered>().filter { it.id in compacts.values }.flatMap { it.woke.orEmpty() } shouldBe emptyList()
            listOf("teamlead-1", "principal-1").forEach { seat ->
                val heads = s.heads(seat)
                heads.subList(heads.indexOf("/compact"), heads.indexOf("/compact") + 2) shouldBe listOf("/compact", "Mail ${compacts[seat]}: compact from pool about $CARRIED.")
            }
            // The Principal's turns from the exit on: the stage-exit's, the compaction, the compact's.
            s.heads("principal-1").takeLast(3).map { it.substringAfter(": ").substringBefore(" about") } shouldBe listOf("stage-exit from teamlead-1", "/compact", "compact from pool")
        }
    }

    // [POOL-21's if: seat.name of the principal unknown where the office holds no seat of the role]
    "an office with no Principal's seat sends one compact, to the TeamLead's".config(timeout = 10.minutes) {
        Serviced(FixtureOffice(standing = true, standingSeats = STANDING.filter { it.second != "principal" })).use { s ->
            s.start()
            s.until("the toy's stage exited", seconds = 300) { s.fold().stage(CARRIED) == "exited" }
            s.until("the TeamLead's compaction ended", seconds = 120) { s.compacted("teamlead-1") != null }
            s.running!!.office.settle()
            Thread.sleep(SETTLE_MILLIS)

            s.compacts() shouldBe listOf("robot:POOL-20 → teamlead: teamlead-1, stage exited")
        }
    }
}) {
    private companion object {
        /** What the office is given to do what follows before a spec reads that nothing more was written. */
        const val SETTLE_MILLIS = 3000L
    }
}

/** Each `compact` on the log: `<by> → <to>: <seat>, <cause>`. */
private fun Serviced.compacts(): List<String> = messages().filter { it.kind == "compact" }.map { message ->
    fun arg(name: String) = (message.args?.get(name) as? JsonPrimitive)?.contentOrNull
    "${message.by} → ${message.to.value}: ${arg("seat")}, ${arg("cause")}"
}

/** The record of [seat]'s `seat.compact` in [phase] — its request names the seat, its result the request's cause; null when there is none. */
private fun Serviced.compaction(seat: String, phase: String): Op? {
    val ops = lines().filterIsInstance<Op>().filter { it.op == "seat.compact" }
    val asked = ops.firstOrNull { it.phase == "requested" && (it.with?.get("seat") as? JsonPrimitive)?.contentOrNull == seat } ?: return null
    return if (phase == "requested") asked else ops.firstOrNull { it.phase == phase && it.cause == asked.cause }
}

/** How [seat]'s compaction ended — `ok`, or `<phase>: <reason>` — null while it has not. */
private fun Serviced.compacted(seat: String): String? {
    val asked = compaction(seat, "requested") ?: return null
    val end = lines().filterIsInstance<Op>().firstOrNull { it.op == "seat.compact" && it.phase != "requested" && it.cause == asked.cause } ?: return null
    return if (end.phase == "ok") "ok" else "${end.phase}: ${end.reason}"
}

/** Each prompt [seat]'s fake agent was given, in order, by its first line: `Mail <id>: <kind> from <sender> …`, `/compact`, `Wake …`. */
private fun Serviced.heads(seat: String): List<String> = prompts(seat).map { it.lines().first() }

/** Every prompt [seat]'s fake agent was given, in order. */
private fun Serviced.prompts(seat: String): List<String> =
    agents.received(seat).filter { (it["event"] as? JsonPrimitive)?.contentOrNull == "session/prompt" }.mapNotNull { (it["text"] as? JsonPrimitive)?.contentOrNull }
