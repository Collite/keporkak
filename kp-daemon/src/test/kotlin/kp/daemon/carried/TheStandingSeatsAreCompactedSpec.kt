package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.model.Delivered
import kp.model.Message
import kp.model.Op
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.16 T1, S4.17 T1 — the standing seats are compacted at a stage's exit (D-200, D-201, D-216; contracts.md §2.2 "For
 * S4.16", "For S4.17", Amendments 79, 81): since S4.17 once the exit's push has ended the stage, at its own nudge. In S4.15 two thirds of the tokens counted went to the TeamLead's and the Principal's seats, whose sessions hold every
 * stage since they were started. The seam: S3.5's fixture office started as the service starts ([Serviced]) — the real
 * mailroom, seat API, driver, facts, operations and robots, S2.1's fake agent as every seat — carrying the toy's stage to its
 * exit. A compaction is seen at the driver: the `/compact` prompt each seat's fake agent received.
 */
class TheStandingSeatsAreCompactedSpec : StringSpec({
    // [S4.17: POOL-20, POOL-21 on the exit's own nudge (failed_guard "exited: …") · compact's requirement: the cause · no arrow of the exit moves the seats]
    "a stage's exit is sent: no compact at its delivery; after the push the TeamLead's and the Principal's seats are each sent one, and both stand ready".config(timeout = 10.minutes) {
        Serviced(FixtureOffice(standing = true)).use { s ->
            s.start()
            s.until("the toy's stage exited", seconds = 300) { s.fold().stage(CARRIED) == "exited" }
            s.until("both compactions ended", seconds = 120) { s.compacted("teamlead-1") != null && s.compacted("principal-1") != null }
            s.running!!.office.settle()
            s.until("both standing seats stand ready", seconds = 120) { listOf("teamlead-1", "principal-1").all { s.fold().machine("seat", it)?.state == "ready" } }

            s.compacts() shouldBe listOf("robot:POOL-20 → teamlead: teamlead-1, stage exited", "robot:POOL-21 → principal: principal-1, stage exited")
            s.compacted("teamlead-1") shouldBe "ok"
            s.compacted("principal-1") shouldBe "ok"
            // Each compact follows the push that ended the stage, and its cause is the exit's own nudge — the one the rule tells by its words.
            val pushed = s.lines().filterIsInstance<Op>().single { it.op == "project.commit_push" && it.phase == "ok" }.seq.toLong()
            val exited = s.messages().single { it.kind == "nudge" && (it.args?.get("failed_guard") as? JsonPrimitive)?.contentOrNull == "exited: ask the Pool Manager to remove the stage's seats" }
            s.messages().filter { it.kind == "compact" }.forEach { compact ->
                (compact.seq.toLong() > pushed) shouldBe true
                compact.re?.value shouldBe exited.id.value
            }
            listOf("teamlead-1", "principal-1").forEach { seat -> s.prompts(seat).count { it == "/compact" } shouldBe 1 }
        }
    }

    // [the turns the two seats take at an exit, S4.17: the TeamLead in its turn on the exit's nudge, the Principal idle after its turn on the stage-exit]
    "at the exit each standing seat takes its compaction, then the compact as mail: the TeamLead's turn on the exit's nudge comes first, the Principal is woken by its compact".config(timeout = 10.minutes) {
        Serviced(FixtureOffice(standing = true)).use { s ->
            s.start()
            s.until("the toy's stage exited", seconds = 300) { s.fold().stage(CARRIED) == "exited" }
            s.until("both compactions ended", seconds = 120) { s.compacted("teamlead-1") != null && s.compacted("principal-1") != null }
            s.until("each compact read as mail", seconds = 120) { listOf("teamlead-1", "principal-1").all { seat -> s.heads(seat).any { "compact from pool" in it } } }
            s.running!!.office.settle()
            Thread.sleep(SETTLE_MILLIS)

            // The TeamLead is in its turn on the exit's nudge when its compact is delivered: woken by nothing. The Principal's turn on
            // the stage-exit has ended: its compact wakes it, and its compaction is done before that turn's prompt.
            val compacts = s.messages().filter { it.kind == "compact" }.associate { (it.args?.get("seat") as? JsonPrimitive)?.contentOrNull to it.id.value }
            s.lines().filterIsInstance<Delivered>().filter { it.id in compacts.values }.associate { it.id to it.woke.orEmpty() } shouldBe
                mapOf(compacts.getValue("teamlead-1") to emptyList(), compacts.getValue("principal-1") to listOf("principal-1"))
            fun turns(seat: String) = s.heads(seat).takeLast(3).map { it.substringAfter(": ").substringBefore(" about") }
            turns("teamlead-1") shouldBe listOf("nudge from mailroom", "/compact", "compact from pool")
            turns("principal-1") shouldBe listOf("stage-exit from teamlead-1", "/compact", "compact from pool")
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
