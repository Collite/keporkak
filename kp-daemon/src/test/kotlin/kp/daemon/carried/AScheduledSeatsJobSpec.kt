package kp.daemon.carried

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kp.daemon.seats.Seated
import kp.model.Envelope
import kp.model.Fact
import kp.model.Message
import kp.model.Op
import kp.model.Read
import kp.model.Record
import kp.model.Transition
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P5/S5.3 T1 (level 2) — a scheduled seat's job is a record of the log, and survives a restart (contracts.md §2.2, §9 "For
 * S5.3", Amendment 124; D-434, D-435, D-463; the Principal's triages m-dsk-025015 and m-dsk-025054). The seam: S3.5's fixture
 * office started as the service ([Serviced]) with dsk's standing and scheduled seats, each S2.1's fake agent, the scheduled
 * seats' `job` as the worked rule edit gives dsk's ([SCHEDULED_JOBS]); Bora at the command line by the case; the clock moves
 * only when the case moves it. Each case waits on the log, never on the machine's speed or its clock (D-303).
 *
 * A restart in the middle of a job takes master's path for a seat that died (D-326, D-327; m-dsk-025054): the seat is `gone`,
 * `seat.job_done` is true for it and POOL-24 retires it — the retire closes no job — and the open job is work that waits, so
 * POOL-23 starts it fresh, its first prompt the job, not the retire (#203).
 */
class AScheduledSeatsJobSpec : StringSpec({
    // (a) [REAP-1 · job asked, promised 30 min · attack-plan → job closed · seat.job_done after the close and the linger · POOL-24]
    "REAP-1's wake asks reaper-1's job, its attack-plan closes it, and seat.job_done is true only after the close and the linger".config(timeout = 15.minutes) {
        reaper(schedule = "00:00").use { s ->
            s.start()
            s.until("reaper-1's attack-plan") { s.plans().size == 1 }
            val asked = s.jobs().first()
            asked.text("phase") shouldBe "asked"
            asked.text("seat") shouldBe "reaper-1"
            asked.text("job")!! shouldMatch Regex("^j-[a-z]+-[0-9]{6,}$")
            asked.text("deadline") shouldBe java.time.Instant.parse(asked.at.value).plus(Duration.ofMinutes(30)).toString()
            asked.text("notes") shouldBe "notes/reaper-1.md"
            s.until("reaper-1's job closed") { s.jobs().any { it.text("phase") == "closed" } }
            val closed = s.jobs().single { it.text("phase") == "closed" }
            closed.text("cause") shouldBe s.plans().single().id.value
            s.until("reaper-1 idle") { s.running?.seated?.seats?.idle("reaper-1") == true }
            s.clock.pass(Duration.ofMinutes(3))
            s.until("reaper-1 retired after the linger") { s.fold().machine("seat", "reaper-1")?.state == "retired" }
            val done = s.lines().filterIsInstance<Fact>().first { it.fact == "seat.job_done" && it.subject == "reaper-1" && it.value == JsonPrimitive(true) }
            (done.seq > closed.seq) shouldBe true
        }
    }

    // (b) T5 T6 T10 [the daemon stopped in the turn of REAP-1's wake · Seats.start: gone · seat.job_done on gone · POOL-24 · SEAT-46 · job asked_again · pool.scheduled_owed by the job · POOL-23 · SEAT-66 · the first prompt the job]
    "a restart in the middle: asked again at the start, retired as gone with the job left open, started fresh, its first prompt the job — the wake's text, its id, its promise, its notes — and no retire".config(timeout = 20.minutes) {
        val hangs = java.nio.file.Files.createTempDirectory("reaper-hangs-").resolve("hangs")
        reaper(schedule = "00:00", hangsOnce = hangs).use { s ->
            s.start()
            s.until("reaper-1 in the turn of REAP-1's wake") { hangs.exists() }
            val job = s.jobs().single().text("job")!!
            // T10: kp status shows the open job, one line, before anything asks it again.
            s.kp("status").text.lines().filter { "job $job" in it }.single() shouldContain "asked again 0 times"
            val before = s.prompts("reaper-1").size
            s.stop()
            s.start()
            s.until("reaper-1's attack-plan, from a fresh session", seconds = 300) { s.plans().isNotEmpty() }
            s.jobs().filter { it.text("phase") == "asked_again" }.map { it.text("job") } shouldBe listOf(job)
            s.moves("reaper-1") shouldContainInOrder listOf("SEAT-01", "SEAT-02", "SEAT-06", "SEAT-46", "SEAT-66", "SEAT-02")
            // The retire closed nothing: the job was closed by the attack-plan alone.
            s.until("reaper-1's job closed") { s.jobs().any { it.text("phase") == "closed" } }
            s.jobs().single { it.text("phase") == "closed" }.text("cause") shouldBe s.plans().single().id.value
            val fresh = s.prompts("reaper-1").drop(before)
            val first = fresh.first()
            first shouldContain "Wake REAP-1: your mode scan."
            first shouldContain job
            first shouldContain s.jobs().single { it.text("phase") == "asked_again" }.text("deadline")!!
            first shouldContain "notes/reaper-1.md"
            s.mailIn(fresh) shouldNotContainKind "retire"
            // Once per start per job: a start with the job closed asks nothing again.
            s.until("reaper-1 idle") { s.running?.seated?.seats?.idle("reaper-1") == true }
            s.stop()
            s.start()
            s.running!!.office.settle()
            s.jobs().count { it.text("phase") == "asked_again" } shouldBe 1
        }
    }

    // (c) [the session dies in the job · gone · seat.job_done · POOL-24 · the retire closes no job · POOL-23 by the job · SEAT-66 · the first prompt the job]
    "the seat's session dies with the job open: gone, retired with the job left open — the retire closes no job — started fresh, and its first prompt is the job".config(timeout = 15.minutes) {
        val hangs = java.nio.file.Files.createTempDirectory("reaper-hangs-").resolve("hangs")
        reaper(schedule = "00:00", hangsOnce = hangs).use { s ->
            s.start()
            s.until("reaper-1 in the turn of REAP-1's wake") { hangs.exists() }
            val job = s.jobs().single().text("job")!!
            val before = s.prompts("reaper-1").size
            s.agents.die("reaper-1") shouldBe true
            s.until("reaper-1's attack-plan, from a fresh session") { s.plans().isNotEmpty() }
            s.moves("reaper-1") shouldContainInOrder listOf("SEAT-06", "SEAT-46", "SEAT-66", "SEAT-02")
            s.until("reaper-1's job closed") { s.jobs().any { it.text("phase") == "closed" } }
            val retire = s.messages().last { it.kind == "retire" && it.arg("seat") == "reaper-1" }.id.value
            s.jobs().single { it.text("phase") == "closed" }.let { closed -> closed.text("job") shouldBe job; closed.text("cause") shouldNotBe retire }
            val first = s.prompts("reaper-1").drop(before).first()
            first shouldContain "Wake REAP-1: your mode scan."
            first shouldContain job
        }
    }

    // (d) [Bora's tell to a retired scheduled seat → job asked · POOL-23 · the first prompt the tell · the job closed at the end of the turn that read it]
    "Bora's tell to the retired reaper-1 opens a job whose first prompt is the tell; it closes at the end of the turn that read it".config(timeout = 15.minutes) {
        reaper().use { s ->
            s.start()
            s.standingReady()
            s.kp("tell", "reaper-1", "scan now", root = true).code shouldBe 0
            s.until("reaper-1's first attack-plan") { s.plans().size == 1 }
            s.until("the first tell's job closed") { s.jobs().count { it.text("phase") == "closed" } == 1 }
            s.until("reaper-1 idle") { s.running?.seated?.seats?.idle("reaper-1") == true }
            s.clock.pass(Duration.ofMinutes(3))
            s.until("reaper-1 retired after the linger") { s.fold().machine("seat", "reaper-1")?.state == "retired" }
            val before = s.prompts("reaper-1").size
            s.kp("tell", "reaper-1", "scan again", root = true).code shouldBe 0
            val tell = s.messages().last { it.kind == "tell" }.id.value
            s.until("the second tell's job asked") { s.jobs().any { it.text("phase") == "asked" && it.text("cause") == tell } }
            val job = s.jobs().single { it.text("cause") == tell }.text("job")!!
            s.until("the second tell's job closed") { s.jobs().any { it.text("phase") == "closed" && it.text("job") == job } }
            val closed = s.jobs().single { it.text("phase") == "closed" && it.text("job") == job }
            closed.text("cause") shouldBe tell
            val first = s.prompts("reaper-1").drop(before).first()
            first shouldContain "Bora's word to you (sudo kp tell)"
            first shouldContain job
            // Closed at the turn's end: after the attack-plan the turn sent.
            (closed.seq > s.plans().last().seq) shouldBe true
        }
    }

    // T6 [only the session's first prompt is the job: a later prompt, with a job open, is the text S5.1 sends (B2, review-083)]
    // Taken out on Bora's word (D-312): it failed by chance in CI run 52284529887 (expected 1, was 2), on code master's
    // run 52282740923 passed; no issue names it yet — KT S3.1's Found line asks for one, and for what puts it back.
    "a later prompt of the session, with a job open, is S5.1's text alone: reaper-1's second tell, in the session the first one started, has no job header".config(enabled = false, timeout = 15.minutes) {
        reaper().use { s ->
            s.start()
            s.standingReady()
            s.kp("tell", "reaper-1", "scan now", root = true).code shouldBe 0
            s.until("the first tell's job closed") { s.jobs().count { it.text("phase") == "closed" } == 1 }
            s.until("reaper-1 idle") { s.running?.seated?.seats?.idle("reaper-1") == true }
            val before = s.prompts("reaper-1").size
            before shouldBe 1
            // The clock stands: the linger has not passed, and the second tell meets the same session.
            val moved = s.moves("reaper-1").size
            s.kp("tell", "reaper-1", "scan again", root = true).code shouldBe 0
            val tell = s.messages().last { it.kind == "tell" }.id.value
            s.until("the second tell's job asked") { s.jobs().any { it.text("phase") == "asked" && it.text("cause") == tell } }
            val job = s.jobs().single { it.text("cause") == tell }.text("job")!!
            s.until("the second tell prompted") { s.prompts("reaper-1").size > before }
            val second = s.prompts("reaper-1")[before]
            second.startsWith("Bora's word to you (sudo kp tell)") shouldBe true
            second shouldContain "Mail $tell: tell from bora"
            (job in second) shouldBe false
            ("Your job" in second) shouldBe false
            // The same session: between the two prompts the seat was neither gone (SEAT-06) nor retired (SEAT-46).
            s.moves("reaper-1").drop(moved).filter { it == "SEAT-06" || it == "SEAT-46" }.shouldBeEmpty()
        }
    }

    // T5 [Seats.start: a retired scheduled seat's unread retires recorded read (S5.1 T3), then its open job asked again — in that order]
    "at a start the retires are read first, then the jobs asked again: reaper-1 retired with its retire unread and its job open — its first prompt the job".config(timeout = 15.minutes) {
        // The log as a daemon left it that retired reaper-1 in its job and read nothing of the retire: POOL-24's retire delivered and
        // unread, the seat retired (SEAT-46), REAP-1's wake given, and its job open. Seeded before the daemon's first start.
        reaper().use { s ->
            val at = java.time.Instant.now().minus(Duration.ofHours(1)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
            val retire = "m-$FIXTURE_OFFICE-000001"
            seed(s.office, at, listOf(
                """{"id":"$retire","thread":"$retire","from":"pool","to":"reaper-1","kind":"retire","subject":"retire (robot:POOL-24)","args":{"seat":"reaper-1"},"created":"$at","by":"robot:POOL-24"}""",
                """{"event":"delivered","id":"$retire","to":["reaper-1"],"class":"A","rule":"SEAT-46"}""",
                """{"event":"transition","machine":"seat","subject":"reaper-1","from":"gone","to":"retired","rule":"SEAT-46","cause":"$retire"}""",
                """{"event":"op","op":"seat.wake","phase":"requested","cause":"clock.due(name=reaper-scan)","with":{"role":"reaper","mode":"scan","rule":"REAP-1"}}""",
                """{"event":"op","op":"seat.wake","phase":"ok","cause":"clock.due(name=reaper-scan)","result":{"role":"reaper","rule":"REAP-1","mode":"scan"}}""",
                """{"event":"job","job":"j-$FIXTURE_OFFICE-000006","phase":"asked","seat":"reaper-1","cause":"clock.due(name=reaper-scan)","deadline":"${at.plus(Duration.ofMinutes(30))}","notes":"notes/reaper-1.md"}""",
            ))
            s.start()
            s.until("the job asked again") { s.jobs().any { it.text("phase") == "asked_again" } }
            val read = s.lines().filterIsInstance<Read>().first { it.seat == "reaper-1" && retire in it.ids }
            val again = s.jobs().single { it.text("phase") == "asked_again" }
            again.text("job") shouldBe "j-$FIXTURE_OFFICE-000006"
            (read.seq < again.seq) shouldBe true
            s.said.filter { "asked again at the start" in it } shouldBe listOf("seats: the open jobs asked again at the start: 1 (j-$FIXTURE_OFFICE-000006)")
            // Started fresh for the job: its first prompt is the job, and no retire.
            s.until("reaper-1's attack-plan") { s.plans().isNotEmpty() }
            val first = s.prompts("reaper-1").first()
            first shouldContain "Wake REAP-1: your mode scan."
            first shouldContain "j-$FIXTURE_OFFICE-000006"
            s.mailIn(s.prompts("reaper-1")) shouldNotContainKind "retire"
        }
    }
})

private const val LINGER = "2m"

/** The fixture office with dsk's standing and scheduled seats, the Reaper's script given — one that [hangsOnce], when named. */
private fun reaper(schedule: String? = null, hangsOnce: java.nio.file.Path? = null, hold: Seated.Hold? = null): Serviced {
    val office = FixtureOffice(standing = true, scheduled = LINGER, schedule = schedule)
    val markers = office.folder.resolve("markers").createDirectories()
    return Serviced(office, mapOf("reaper-1" to FakeScripts.scheduled(office, markers, "reaper-1", hangsOnce = hangsOnce),
        "teamlead-1" to FakeScripts.teamlead(office, markers, proposes = false)), hold = hold)
}

/**
 * [lines] as the office's log holds them before the daemon's first start: each its own judgement, numbered from 1, at [at] — in
 * the office's file of that month.
 */
private fun seed(office: FixtureOffice, at: java.time.Instant, lines: List<String>) {
    val file = office.project.resolve("mail/_office/$FIXTURE_OFFICE-%04d-%02d.jsonl".format(at.atZone(java.time.ZoneOffset.UTC).year, at.atZone(java.time.ZoneOffset.UTC).monthValue))
    java.nio.file.Files.createDirectories(file.parent)
    var seq = 0
    val text = lines.joinToString("") { line ->
        val first = ++seq
        """{"v":1,"seq":$first,"at":"$at",""" + line.removePrefix("{") + "\n" + """{"v":1,"seq":${++seq},"at":"$at","event":"judged","first":$first}""" + "\n"
    }
    java.nio.file.Files.writeString(file, text)
}

/** Waits until the office's three standing seats are ready. */
private fun Serviced.standingReady() = until("the three standing seats ready", seconds = 600) {
    STANDING.all { (seat, _) -> fold().machine("seat", seat)?.state == "ready" }
}

/** The log's `job` records, in order. */
private fun Serviced.jobs(): List<Record> = lines().filterIsInstance<Record>().filter { it.event == "job" }

/** The Reaper's attack-plans on the log. */
private fun Serviced.plans(): List<Message> = messages().filter { it.kind == "attack-plan" && it.by == "seat:reaper-1" }

/** The rules that moved [seat], in order. */
private fun Serviced.moves(seat: String): List<String> = lines().filterIsInstance<Transition>().filter { it.machine == "seat" && it.subject == seat }.mapNotNull { it.rule }

/** The prompts [seat]'s fake agent was given, in order. */
private fun Serviced.prompts(seat: String): List<String> =
    agents.received(seat).filter { (it["event"] as? JsonPrimitive)?.contentOrNull == "session/prompt" }.mapNotNull { (it["text"] as? JsonPrimitive)?.contentOrNull }

/** The kinds of the mail [prompts] handed, in order. */
private fun Serviced.mailIn(prompts: List<String>): List<String> {
    val byId = messages().associateBy { it.id.value }
    return prompts.flatMap { prompt -> Regex("Mail (m-[a-z0-9]+-[0-9]+): ").findAll(prompt).mapNotNull { byId[it.groupValues[1]]?.kind }.toList() }
}

private infix fun List<String>.shouldNotContainKind(kind: String) = filter { it == kind }.shouldBeEmpty()

private fun Message.arg(name: String): String? = (args?.get(name) as? JsonPrimitive)?.contentOrNull

private fun Envelope.text(name: String): String? = (json[name] as? JsonPrimitive)?.contentOrNull
