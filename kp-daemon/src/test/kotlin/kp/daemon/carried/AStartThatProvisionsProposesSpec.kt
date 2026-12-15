package kp.daemon.carried

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.daemon.checkout
import kp.model.Message
import kp.model.Op
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.deleteIfExists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.20 T1, T2 — a start that provisions a standing seat proposes (contracts.md §2.2 "For S4.20", Amendment 89; S4.18's
 * run, finding 1). S4.18's first start with `qa-1` in the pool: `POOL-17`'s `session-report` for the new seat was judged
 * before the start re-seated the three standing seats, `TL-1` fired on `plan.proposable` and its wake of the TeamLead failed —
 * "has no session" — and nothing was proposed for 47 minutes. The seam: S3.5's fixture office started as the service starts
 * ([Serviced]) with dsk's three standing seats and nothing to propose — the toy's list taken away — then stopped; the pool
 * gains `qa-1` and the list is back; the second start provisions `qa-1` and finds a stage to propose. The TeamLead's turns
 * are counted at its fake agent.
 */
class AStartThatProvisionsProposesSpec : StringSpec({
    // [Seats.robotWake → WakeNow: in use with no session, before the start's report · Seats.opening: kept wake performed after the re-seat]
    "a start that provisions a standing seat: the TeamLead is woken by TL-1 once, after its re-seat, and proposes; no seat.wake fails".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true, qa = true)
        val markers = office.folder.resolve("markers").createDirectories()
        val list = office.list.readText()
        office.list.deleteExisting()
        Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, markers), "qa-1" to FakeScripts.qa(office, markers))).use { s ->
            val (seq, before) = s.asS418(office, markers, list)

            s.start()
            s.until("the TeamLead's assignment-proposal", seconds = 180) { s.after(seq).any { it.kind == "assignment-proposal" && it.by == "seat:teamlead-1" } }
            // The stage is approved and carried on from there: TL-1's own wakes are what this case waits for.
            s.until("every TL-1 wake asked since the stop has its result") {
                val asked = s.lines().drop(seq).filterIsInstance<Op>().filter { it.op == "seat.wake" && it.phase == "requested" && it.with?.get("rule")?.let { r -> (r as? JsonPrimitive)?.contentOrNull } == "TL-1" }.map { it.cause }
                s.lines().drop(seq).filterIsInstance<Op>().count { it.op == "seat.wake" && it.phase != "requested" && it.cause in asked } == asked.size
            }

            // The case is S4.18's: the provisioning's session-report is judged before the TeamLead is re-seated.
            val report = s.after(seq).single { it.kind == "session-report" && it.arg("seat") == "qa-1" }
            val reseated = s.after(seq).single { it.kind == "re-seated" && it.arg("seat") == "teamlead-1" }
            withClue("the session-report of qa-1 before the TeamLead's re-seated") { (report.seq.toLong() < reseated.seq.toLong()) shouldBe true }
            val ops = s.lines().drop(seq).filterIsInstance<Op>()
            val tl1 = ops.filter { it.op == "seat.wake" && it.with?.get("rule")?.let { rule -> (rule as? JsonPrimitive)?.contentOrNull } == "TL-1" }
            withClue("TL-1 asked its wake before the TeamLead had a session") {
                val asked = tl1.first { it.phase == "requested" }.seq.toLong()
                val seated = ops.first { it.op == "seat.reseat" && it.phase == "ok" && it.result?.get("seat")?.let { s -> (s as JsonPrimitive).content } == "teamlead-1" }.seq.toLong()
                (asked < seated) shouldBe true
            }
            // No wake failed; TL-1's ended ok after the re-seat, and the TeamLead was prompted by it once.
            val proposed = s.after(seq).first { it.kind == "assignment-proposal" }.seq.toLong()
            ops.filter { it.op == "seat.wake" && it.phase == "failed" && it.seq.toLong() < proposed }.map { it.json.toString() }.shouldBeEmpty()
            // A wake's end names its cause, not its rule: TL-1's are those whose cause its requests name.
            val causes = tl1.map { it.cause }.toSet()
            ops.filter { it.op == "seat.wake" && it.phase != "requested" && it.cause in causes }.map { it.phase }.distinct() shouldBe listOf("ok")
            s.wakesOfTl1() - before shouldBe 1
            s.after(seq).filter { it.kind == "assignment-proposal" }.map { it.by } shouldBe listOf("seat:teamlead-1")
            s.fold().machine("seat", "qa-1")?.state shouldBe "ready"
        }
    }
    // [Seats.start: the sweep at the start's report · Seats.failKept]
    "a wake kept before the start's report for a seat the start does not re-seat is failed at the report, once: no wake is kept for ever".config(timeout = 10.minutes) {
        val office = FixtureOffice(standing = true, qa = true)
        val markers = office.folder.resolve("markers").createDirectories()
        val list = office.list.readText()
        office.list.deleteExisting()
        Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, markers), "qa-1" to FakeScripts.qa(office, markers))).use { s ->
            val (seq, before) = s.asS418(office, markers, list)
            // The start asks no re-seat: the fixture's robots without POOL-1, the pool's robot that re-seats a seat reported gone.
            office.root.resolve("robots").let { robots ->
                robots.deleteExisting()
                robots.createDirectories()
                checkout.resolve("robots").listDirectoryEntries().forEach { Files.copy(it, robots.resolve(it.name)) }
                robots.resolve("pool.yaml").let { pool ->
                    val text = pool.readText()
                    val from = text.indexOf("\n- id: POOL-1\n").also { check(it >= 0) { "robots/pool.yaml has no POOL-1" } }
                    val to = text.indexOf("\n- id: ", from + 1)
                    pool.writeText(text.substring(0, from) + text.substring(to))
                }
            }

            s.start()
            s.until("TL-1's wake asked and ended", seconds = 180) {
                val ops = s.lines().drop(seq).filterIsInstance<Op>().filter { it.op == "seat.wake" }
                val asked = ops.filter { it.phase == "requested" && it.rule() == "TL-1" }.map { it.cause }
                asked.isNotEmpty() && ops.count { it.phase != "requested" && it.cause in asked } == asked.size
            }

            val ops = s.lines().drop(seq).filterIsInstance<Op>()
            withClue("the start asked no re-seat of the TeamLead") {
                ops.filter { it.op == "seat.reseat" && it.with?.get("seat")?.let { seat -> (seat as JsonPrimitive).content } == "teamlead-1" }.map { it.phase }.shouldBeEmpty()
            }
            val asked = ops.filter { it.op == "seat.wake" && it.phase == "requested" && it.rule() == "TL-1" }
            val ends = ops.filter { it.op == "seat.wake" && it.phase != "requested" && it.cause in asked.map { wake -> wake.cause } }
            // TL-1's wake and the start's report race (D-293): `plan.proposable` is reported by the start after its report of
            // the seats (Reports.seated), and before it by a judgement of the start that moved a seat. A wake asked before
            // the report is kept and failed by the report's sweep, in the sweep's words; one asked after it fails at once
            // (WakeNow.FAIL), in the wake's. Either way it is failed, once, and none is kept: that is what holds. The order
            // is not the daemon's to promise, and this case does not ask it — the sweep alone is forced by no case yet.
            ends.map { it.phase } shouldBe listOf("failed")
            ends.single().reason shouldBeIn listOf(
                "teamlead-1 has no session, and the start asked no re-seat of it",
                "teamlead-1, the standing seat of the role teamlead, has no session",
            )
            ends.size shouldBe asked.size
            s.wakesOfTl1() - before shouldBe 0
        }
    }
})

/** How many prompts of TL-1's wake the TeamLead's fake agent has received, every start's. */
private fun Serviced.wakesOfTl1(): Int =
    agents.received("teamlead-1").count { it["event"]?.let { e -> (e as JsonPrimitive).contentOrNull } == "session/prompt" && (it["text"] as? JsonPrimitive)?.contentOrNull?.startsWith("Wake TL-1:") == true }

/**
 * S4.18's office, up to its second start: a first start with dsk's three standing seats and nothing to propose, then
 * stopped; the pool gains `qa-1`, the list is back and the fake TeamLead's once-only proposal mark is taken away. The log's
 * size at the stop, and TL-1's prompts by then.
 */
private fun Serviced.asS418(office: FixtureOffice, markers: java.nio.file.Path, list: String): Pair<Int, Int> {
    start()
    until("the three standing seats ready, every wake asked ended") {
        val wakes = lines().filterIsInstance<Op>().filter { it.op == "seat.wake" }
        STANDING.all { (seat, _) -> fold().machine("seat", seat)?.state == "ready" && running!!.seated.seats.session(seat) != null } &&
            wakes.count { it.phase == "requested" } == wakes.count { it.phase != "requested" }
    }
    stop()
    val seq = lines().size
    val before = wakesOfTl1()
    // What S4.18's office had at its start: a fourth standing seat in the pool, and a stage the plan can propose.
    office.root.resolve("pool/offices.yaml").let { pool ->
        val text = pool.readText()
        val principal = "      - {seat: principal-1, role: principal}\n"
        // The fixture's office only: dsk's entry names qa-1 already.
        val at = text.indexOf(principal, text.indexOf("\n  $FIXTURE_OFFICE:\n").also { check(it >= 0) { "the fixture's pool has no office $FIXTURE_OFFICE" } })
        check(at >= 0) { "the fixture's pool names no standing principal-1 for $FIXTURE_OFFICE" }
        pool.writeText(text.substring(0, at + principal.length) + "      - {seat: qa-1, role: qa}\n" + text.substring(at + principal.length))
    }
    office.list.writeText(list)
    // The fake TeamLead proposes on its first turn once (`FakeScripts.teamlead`): the first start's, with no stage to
    // propose, spent it — a refused proposal. The second start's is the one this case reads.
    markers.resolve("teamlead-1/proposed").deleteIfExists()
    return seq to before
}

/** The messages after the log's first [seq] lines. */
private fun Serviced.after(seq: Int): List<Message> = lines().drop(seq).filterIsInstance<Message>()

private fun Op.rule(): String? = (with?.get("rule") as? JsonPrimitive)?.contentOrNull

private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull
