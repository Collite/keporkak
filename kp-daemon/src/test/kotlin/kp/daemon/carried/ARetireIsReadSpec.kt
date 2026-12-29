package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.daemon.seats.Seated
import kp.mailroom.OperationRequest
import kp.model.Message
import kp.model.Op
import kp.model.Read
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P5/S5.1 T1 to T3 — a `retire` is read by being carried out (contracts.md §2.2, §4.4, §9 "For S5.1", Amendment 123; D-362,
 * D-366; issue #203). The seam: S3.5's fixture office started as the service ([Serviced]) with dsk's standing and scheduled
 * seats, each S2.1's fake agent; Bora at the command line by the case; the clock moves only when the case moves it. What a seat
 * is handed is read from what its fake agent was prompted with; what it holds unread, from the office's fold and its `inbox`'s
 * source ([kp.daemon.Office.unread]). Each case waits on the log, never on the machine's speed or its clock (D-303).
 */
class ARetireIsReadSpec : StringSpec({
    // (a) [seat.retire · Office.read after the session ended · pool.scheduled_owed · clock.due the next day · REAP-1 · SEAT-66 · the kept wake given]
    "a scheduled seat retired by POOL-24 and started again by the clock's wake is handed no retire: its inbox returns none, and its first prompt is the wake".config(timeout = 15.minutes) {
        scheduled(schedule = "00:00").use { s ->
            s.start()
            s.until("reaper-1's first attack-plan") { s.plans().size == 1 }
            val retire = s.retiredAfterTheLinger("reaper-1")
            s.running!!.office.unread("reaper-1").map { it.id.value } shouldNotContain retire
            s.running!!.office.unread("reaper-1").shouldBeEmpty()
            val before = s.prompts("reaper-1").size
            // The next day: the clock's wake of the scan starts the seat again.
            s.clock.pass(Duration.ofDays(1))
            // The fake Reaper sends one attack-plan per wake's trigger, and the clock's reads the same each day: the wake given
            // to the new session, and its turn ended, is what is waited for.
            s.until("the clock's wake given to reaper-1's new session") { s.prompts("reaper-1").drop(before).any { "Wake REAP-1: your mode scan." in it } }
            s.until("reaper-1 idle after the wake") { s.running?.seated?.seats?.idle("reaper-1") == true }
            s.sessions("reaper-1").size shouldBe 2
            val second = s.prompts("reaper-1").drop(before)
            second.first() shouldContain "Wake REAP-1: your mode scan."
            s.mailIn(second) shouldNotContain "retire"
            s.running!!.office.unread("reaper-1").shouldBeEmpty()
        }
    }

    // (b) [seat.retire · Office.read · Bora's tell to a retired seat · POOL-23 · SEAT-66 · the kept tell first]
    "the same, started by Bora's tell: the first prompt is the tell, and the mail it is handed holds the tell and no retire".config(timeout = 15.minutes) {
        scheduled().use { s ->
            s.start()
            s.standingReady()
            s.kp("tell", "reaper-1", "scan now", root = true).code shouldBe 0
            s.until("reaper-1's first attack-plan") { s.plans().size == 1 }
            s.retiredAfterTheLinger("reaper-1")
            val before = s.prompts("reaper-1").size
            s.kp("tell", "reaper-1", "scan again", root = true).code shouldBe 0
            s.until("reaper-1's second attack-plan") { s.plans().size == 2 }
            val second = s.prompts("reaper-1").drop(before)
            second.first() shouldContain "Bora's word to you (sudo kp tell)"
            s.mailIn(listOf(second.first())) shouldBe listOf("tell")
            s.mailIn(second) shouldNotContain "retire"
        }
    }

    // (c) [kp status of a retired scheduled seat · waitingMail · unreadMail]
    "kp status of the retired seat shows no retire as unread or waiting".config(timeout = 15.minutes) {
        scheduled().use { s ->
            s.start()
            s.standingReady()
            s.kp("tell", "reaper-1", "scan now", root = true).code shouldBe 0
            s.until("reaper-1's attack-plan") { s.plans().size == 1 }
            val retire = s.retiredAfterTheLinger("reaper-1")
            val status = s.kp("status").text
            status.lines().single { it.startsWith("scheduled seat reaper-1 ") } shouldContain "— waits: nothing; not started: nothing waits for it"
            status shouldNotContain retire
        }
    }

    // (d) [T-45 · session-request remove · POOL-8 · seat.retire of a stage's coder · Office.read of its retire alone]
    "a working seat's retire — the stage's coder at its exit — is recorded read the same way, and nothing else of its unread mail is".config(timeout = 20.minutes) {
        Serviced(FixtureOffice(standing = true)).use { s ->
            s.start()
            s.until("the toy's stage exited", seconds = 600) { s.fold().stage(CARRIED) == "exited" }
            s.until("coder-1 retired") { s.fold().machine("seat", "coder-1")?.state == "retired" }
            val retire = s.messages().last { it.kind == "retire" && it.arg("seat") == "coder-1" }.id.value
            s.until("the retire of coder-1 ended") { s.retireEnded(retire) }
            s.fold().unread("coder-1") shouldNotContain retire
            // Read by the retire's carrying-out: one `read` record names it, and that record names nothing else.
            s.lines().filterIsInstance<Read>().filter { it.seat == "coder-1" && retire in it.ids }.single().ids shouldBe listOf(retire)
            // What it held unread besides — the quiet copies of its stage's end — stays unread.
            s.fold().unread("coder-1").shouldNotBeEmpty()
        }
    }

    // (e) [seat.retire · Office.read · the daemon stopped and started · the fold]
    "a restart between the retire and the next start folds to the same: no retire unread".config(timeout = 15.minutes) {
        scheduled().use { s ->
            s.start()
            s.standingReady()
            s.kp("tell", "reaper-1", "scan now", root = true).code shouldBe 0
            s.until("reaper-1's attack-plan") { s.plans().size == 1 }
            val retire = s.retiredAfterTheLinger("reaper-1")
            s.stop()
            s.fold().unread("reaper-1") shouldNotContain retire
            s.start()
            s.fold().unread("reaper-1") shouldNotContain retire
            s.running!!.office.unread("reaper-1").shouldBeEmpty()
        }
    }

    // T2 [the daemon stopped in a job · Seats.start reports the seat gone · seat.job_done on gone · POOL-24 · seat.retire of a seat with no session · Office.read]
    "a seat with no session — its daemon stopped in its job — is retired and its retire read the same way".config(timeout = 15.minutes) {
        scheduled().use { s ->
            s.start()
            s.standingReady()
            s.kp("tell", "reaper-1", "scan now", root = true).code shouldBe 0
            s.until("reaper-1's attack-plan") { s.plans().size == 1 }
            s.stop()
            s.start()
            s.until("reaper-1 retired, gone with the daemon before") { s.fold().machine("seat", "reaper-1")?.state == "retired" }
            val retire = s.messages().last { it.kind == "retire" && it.arg("seat") == "reaper-1" }.id.value
            s.until("the retire of reaper-1 ended") { s.retireEnded(retire) }
            s.fold().unread("reaper-1") shouldNotContain retire
            s.lines().filterIsInstance<Read>().filter { it.seat == "reaper-1" && retire in it.ids }.single().ids shouldBe listOf(retire)
        }
    }

    // review-080 B1 — T2 [a standing seat gone with the daemon · its re-seat failed: no session · session-request remove · POOL-8 · seat.retire of a seat with no session · Office.read · no start sweep: the seat is not scheduled]
    "a standing seat with no session — its re-seat failed after the daemon's restart — is removed, and its retire is read by the retire itself, not by the start".config(timeout = 15.minutes) {
        val noReseat = object : Seated.Hold {
            @Volatile var armed = false
            override fun operation(request: OperationRequest): String? =
                if (armed && request.operation == "seat.reseat" && request.with.fields["seat"] == kp.engine.Datum.Text("principal-1")) "the spec's: principal-1 is not re-seated" else null
        }
        val office = FixtureOffice(standing = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false)), hold = noReseat).use { s ->
            s.start()
            s.standingReady()
            s.stop()
            noReseat.armed = true
            s.start()
            s.until("principal-1's re-seat failed") { s.lines().filterIsInstance<Op>().any { it.op == "seat.reseat" && it.phase == "failed" && it.reason?.contains("principal-1 is not re-seated") == true } }
            s.running!!.seated!!.seats.idle("principal-1") shouldBe false
            s.byTheTeamLead("""{"kind": "session-request", "subject": "remove principal-1", "args": {"action": "remove", "seat": "principal-1"}}""")
            s.until("principal-1 retired") { s.fold().machine("seat", "principal-1")?.state == "retired" }
            val retire = s.messages().last { it.kind == "retire" && it.arg("seat") == "principal-1" }.id.value
            s.until("the retire of principal-1 ended") { s.retireEnded(retire) }
            s.fold().unread("principal-1") shouldNotContain retire
            s.lines().filterIsInstance<Read>().filter { it.seat == "principal-1" && retire in it.ids }.single().ids shouldBe listOf(retire)
            // The start's sweep reads only scheduled seats: it said nothing of this one.
            s.said.none { "principal-1" in it && "unread retires" in it } shouldBe true
        }
    }

    // S5.17 T10, review-087 B1 — [engagement.yaml read_with_a_retire · Seats.readRetires · seat.retire caused by Bora's remove · Office.read]
    "a retire carried out records read with it the seat's unread remove and break — kinds read_with_a_retire names (the kill: AKillIsReadWithTheRetireSpec) — and leaves its tell unread".config(timeout = 15.minutes) {
        val noReseat = object : Seated.Hold {
            @Volatile var armed = false
            override fun operation(request: OperationRequest): String? =
                if (armed && request.operation == "seat.reseat" && request.with.fields["seat"] == kp.engine.Datum.Text("principal-1")) "the spec's: principal-1 is not re-seated" else null
        }
        val office = FixtureOffice(standing = true)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false)), hold = noReseat).use { s ->
            s.start()
            s.standingReady()
            s.stop()
            noReseat.armed = true
            s.start()
            s.until("principal-1's re-seat failed") { s.lines().filterIsInstance<Op>().any { it.op == "seat.reseat" && it.phase == "failed" && it.reason?.contains("principal-1 is not re-seated") == true } }
            // With no session, what reaches the seat stays unread: Bora's tell and break.
            s.kp("tell", "principal-1", "a word for later", root = true).code shouldBe 0
            s.kp("break", "principal-1", root = true).code shouldBe 0
            val mail = listOf("tell", "break").associateWith { kind -> s.messages().last { it.kind == kind && it.to.value == "principal-1" }.id.value }
            s.fold().unread("principal-1").filter { it in mail.values } shouldBe mail.values.toList()

            s.kp("remove", "principal-1", root = true).code shouldBe 0
            val remove = s.messages().last { it.kind == "remove" && it.to.value == "principal-1" }.id.value
            s.until("the retire of principal-1 ended") { s.lines().filterIsInstance<Op>().any { it.op == "seat.retire" && it.cause == remove && it.phase == "ok" } }
            // One `read` record, the retire's: the remove that was carried out and the break — and not the tell.
            s.lines().filterIsInstance<Read>().single { it.seat == "principal-1" && remove in it.ids }.ids.sorted() shouldBe listOf(remove, mail.getValue("break")).sorted()
            s.fold().unread("principal-1") shouldBe listOf(mail.getValue("tell"))
        }
    }

    // T3 [Seats.start after the fold · a scheduled seat the log holds retired · its unread retires recorded read, once · the journal]
    "the retires already on a log: two scheduled seats retired with their retires unread, a start reads both and says so, and a second start writes nothing".config(timeout = 15.minutes) {
        // The daemon before this stage: a retire carried out, read by no one. Here its operation fails before it begins, which
        // leaves the log as that daemon left dsk's — the seat retired, its retire unread.
        val unreadRetires = object : Seated.Hold {
            @Volatile var armed = true
            override fun operation(request: OperationRequest): String? =
                if (armed && request.operation == "seat.retire") "the daemon of master: a retire that reads nothing" else null
        }
        val office = FixtureOffice(standing = true, scheduled = LINGER)
        val markers = office.folder.resolve("markers").createDirectories()
        Serviced(office, mapOf("reaper-1" to FakeScripts.scheduled(office, markers, "reaper-1"), "deputy-1" to FakeScripts.scheduled(office, markers, "deputy-1"),
            "teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false)), hold = unreadRetires).use { s ->
            s.start()
            s.standingReady()
            s.kp("tell", "reaper-1", "scan now", root = true).code shouldBe 0
            s.kp("tell", "deputy-1", "a look", root = true).code shouldBe 0
            s.until("reaper-1's attack-plan") { s.plans().size == 1 }
            s.until("both idle") { listOf("reaper-1", "deputy-1").all { s.running?.seated?.seats?.idle(it) == true } }
            s.clock.pass(Duration.ofMinutes(3))
            s.until("both retired") { listOf("reaper-1", "deputy-1").all { s.fold().machine("seat", it)?.state == "retired" } }
            val retires = listOf("reaper-1", "deputy-1").associateWith { seat -> s.messages().last { it.kind == "retire" && it.arg("seat") == seat }.id.value }
            s.until("both retires' operations failed") { retires.values.all { id -> s.lines().filterIsInstance<Op>().any { it.op == "seat.retire" && it.cause == id && it.phase == "failed" } } }
            retires.forEach { (seat, id) -> s.fold().unread(seat) shouldContain id }
            s.stop()
            unreadRetires.armed = false

            s.start()
            s.until("the start read the retires") { retires.all { (seat, id) -> id !in s.fold().unread(seat) } }
            retires.forEach { (seat, id) -> s.lines().filterIsInstance<Read>().filter { it.seat == seat && id in it.ids }.single().ids shouldBe listOf(id) }
            // In the pool's order: reaper-1, then deputy-1.
            s.said.filter { "unread retires" in it } shouldBe listOf(
                "seats: reaper-1 is retired; its unread retires recorded read: 1 (${retires.getValue("reaper-1")})",
                "seats: deputy-1 is retired; its unread retires recorded read: 1 (${retires.getValue("deputy-1")})",
            )
            val reads = s.lines().filterIsInstance<Read>().size
            s.stop()
            s.start()
            s.running!!.office.settle()
            s.lines().filterIsInstance<Read>().size shouldBe reads
            s.said.count { "unread retires" in it } shouldBe 2
        }
    }
})

private const val LINGER = "2m"

/** The fixture office with dsk's standing and scheduled seats, the Reaper's script given; [schedule] the scan's time. */
private fun scheduled(schedule: String? = null): Serviced {
    val office = FixtureOffice(standing = true, scheduled = LINGER, schedule = schedule)
    val markers = office.folder.resolve("markers").createDirectories()
    return Serviced(office, mapOf("reaper-1" to FakeScripts.scheduled(office, markers, "reaper-1"), "deputy-1" to FakeScripts.scheduled(office, markers, "deputy-1"),
        "teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false)))
}

/** Waits until the office's three standing seats are ready. */
private fun Serviced.standingReady() = until("the three standing seats ready", seconds = 600) {
    STANDING.all { (seat, _) -> fold().machine("seat", seat)?.state == "ready" }
}

/** [seat], its job done, passes the linger by the case's clock and is retired by POOL-24; its retire's operation ended. The retire's id. */
private fun Serviced.retiredAfterTheLinger(seat: String): String {
    until("$seat idle") { running?.seated?.seats?.idle(seat) == true }
    clock.pass(Duration.ofMinutes(3))
    until("$seat retired after the linger") { fold().machine("seat", seat)?.state == "retired" }
    val retire = messages().last { it.kind == "retire" && it.arg("seat") == seat }
    retire.by shouldBe "robot:POOL-24"
    until("the retire of $seat ended") { retireEnded(retire.id.value) }
    return retire.id.value
}

/** Whether the `seat.retire` caused by [retire] has its result, `ok`, on the log. */
private fun Serviced.retireEnded(retire: String): Boolean =
    lines().filterIsInstance<Op>().any { it.op == "seat.retire" && it.cause == retire && it.phase == "ok" }

/** The Reaper's attack-plans on the log. */
private fun Serviced.plans(): List<Message> = messages().filter { it.kind == "attack-plan" && it.by == "seat:reaper-1" }

/** The session of each start of [seat] that ended `ok`. */
private fun Serviced.sessions(seat: String): List<String> = lines().filterIsInstance<Op>()
    .filter { it.op == "seat.start" && it.phase == "ok" && (it.result?.get("seat") as? JsonPrimitive)?.contentOrNull == seat }
    .mapNotNull { (it.result?.get("session") as? JsonPrimitive)?.contentOrNull }

/** The prompts [seat]'s fake agent was given, in order. */
private fun Serviced.prompts(seat: String): List<String> =
    agents.received(seat).filter { (it["event"] as? JsonPrimitive)?.contentOrNull == "session/prompt" }.mapNotNull { (it["text"] as? JsonPrimitive)?.contentOrNull }

/** The kinds of the mail [prompts] handed, in order. */
private fun Serviced.mailIn(prompts: List<String>): List<String> {
    val byId = messages().associateBy { it.id.value }
    return prompts.flatMap { prompt -> Regex("Mail (m-[a-z0-9]+-[0-9]+): ").findAll(prompt).mapNotNull { byId[it.groupValues[1]]?.kind }.toList() }
}

private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull

/** [json] sent by the TeamLead's seat, as its `send` sends it: the message's id. */
private fun Serviced.byTheTeamLead(json: String): String {
    val before = messages().size
    running!!.office.submit(kp.mailroom.Sender.Seat("teamlead-1"), kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject)
    return messages().drop(before).first { it.by == "seat:teamlead-1" }.id.value
}
